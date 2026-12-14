package com.archangel.assistant.llm

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.archangel.assistant.util.logPrivate
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One text-in/text-out turn against the on-device model. Separated from [LlmEngine]
 * so command parsing can be unit tested against a fake with no Android or native
 * dependencies at all.
 */
fun interface LlmClient {
    /**
     * Runs [userText] through the model. [onResult] is always invoked on the main
     * thread; `null` means "no usable answer" — model missing, engine failed to
     * initialize, inference threw, or it exceeded the timeout. Callers are expected
     * to fall back rather than surface an error.
     */
    fun generate(userText: String, onResult: (String?) -> Unit)
}

/**
 * Owns the LiteRT-LM [Engine] lifecycle. The only file in the app that touches the
 * LiteRT-LM API, so swapping inference runtimes later stays a one-file change.
 *
 * Everything runs on a single-thread executor. [Engine] and its conversations are not
 * documented as thread-safe, and initialization, inference and close must not overlap;
 * one serial executor is the smallest correct way to guarantee that. It also removes
 * the need for an "is it ready yet" branch — a command that arrives during the ~10s
 * initialization simply queues behind it, bounded by the cold timeout.
 */
class LlmEngine(
    private val context: Context,
    private val modelManager: LlmModelManager,
) : LlmClient {

    private enum class State { NotStarted, Initializing, Ready, Failed }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "archangel-llm")
    }

    @Volatile private var state = State.NotStarted
    private var engine: Engine? = null

    /** True once the model is on disk and initialization has not permanently failed. */
    fun isAvailable(): Boolean = state != State.Failed && modelManager.isModelReady()

    /**
     * Queues model initialization. Returns immediately; safe to call repeatedly, which
     * is what lets the engine come up after the user downloads the model without
     * restarting the service.
     */
    fun warmUp() {
        if (state != State.NotStarted || !modelManager.isModelReady()) return
        state = State.Initializing
        executor.execute { initializeBlocking() }
    }

    override fun generate(userText: String, onResult: (String?) -> Unit) {
        if (!isAvailable()) {
            mainHandler.post { onResult(null) }
            return
        }
        warmUp()

        // Deliver exactly once, whichever of inference or the timeout finishes first.
        // Deliberately not Future.get(timeout): that would block the caller's thread,
        // and this is called from the main thread.
        val delivered = AtomicBoolean(false)
        val timeoutMs = if (state == State.Ready) WARM_TIMEOUT_MS else COLD_TIMEOUT_MS
        val timeout = Runnable {
            if (delivered.compareAndSet(false, true)) {
                Log.w(TAG, "timed out after ${timeoutMs}ms")
                onResult(null)
            }
        }
        mainHandler.postDelayed(timeout, timeoutMs)

        executor.execute {
            val startedAt = System.currentTimeMillis()
            val text = runCatching { generateBlocking(userText) }
                .onFailure { Log.e(TAG, "inference failed", it) }
                .getOrNull()
            val elapsed = System.currentTimeMillis() - startedAt
            mainHandler.post {
                if (delivered.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(timeout)
                    Log.d(TAG, "generated in ${elapsed}ms")
                    logPrivate(TAG) { "  out: '$text'" }
                    onResult(text)
                }
            }
        }
    }

    /** Posted through the executor so it can never race an in-flight inference. */
    fun shutdown() {
        executor.execute {
            runCatching { engine?.close() }
            engine = null
            state = State.NotStarted
        }
        executor.shutdown()
    }

    /** Runs on [executor]. */
    private fun initializeBlocking() {
        val modelPath = modelManager.modelFile.absolutePath
        // GPU first: on this class of device it is both faster and uses markedly less
        // memory than CPU. NPU is not attempted — the published AAR ships no Qualcomm
        // dispatch library, so requesting it aborts the process rather than failing.
        for (backend in listOf(Backend.GPU(), Backend.CPU())) {
            val startedAt = System.currentTimeMillis()
            val attempt = runCatching {
                Engine(
                    EngineConfig(
                        modelPath = modelPath,
                        backend = backend,
                        cacheDir = context.cacheDir.path,
                    )
                ).also { it.initialize() }
            }
            val created = attempt.getOrNull()
            if (created != null) {
                engine = created
                state = State.Ready
                Log.d(TAG, "initialized on $backend in ${System.currentTimeMillis() - startedAt}ms")
                return
            }
            Log.w(TAG, "init failed on $backend", attempt.exceptionOrNull())
        }

        // Both backends failed: degrade silently and permanently to rule-based parsing.
        // Deliberately not surfaced to the user — a quiet working assistant beats a
        // talkative broken one.
        state = State.Failed
        Log.e(TAG, "no usable backend; LLM disabled for this session")
    }

    /** Runs on [executor]. */
    private fun generateBlocking(userText: String): String? {
        val activeEngine = engine ?: return null
        // A fresh conversation per turn: this is classification, not chat, so history
        // would only contaminate later turns and grow the KV cache without bound.
        return activeEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(LlmPrompt.SYSTEM_INSTRUCTION),
                samplerConfig = SamplerConfig(
                    topK = LlmPrompt.TOP_K,
                    topP = LlmPrompt.TOP_P,
                    temperature = LlmPrompt.TEMPERATURE,
                ),
                enableResponseFormat = LlmPrompt.CONSTRAIN_OUTPUT,
            )
        ).use { conversation ->
            conversation
                .sendMessage(
                    userText,
                    // Constrained decoding restricts the sampler to token sequences
                    // matching the protocol, making a malformed reply unreachable
                    // rather than merely unlikely. Gated behind a flag because it is
                    // undocumented for Kotlin and has crashed the native library on
                    // this device — see LlmPrompt.CONSTRAIN_OUTPUT.
                    responseFormat = if (LlmPrompt.CONSTRAIN_OUTPUT) {
                        ResponseFormat.regex(LlmPrompt.OUTPUT_REGEX)
                    } else {
                        null
                    },
                )
                .textOrNull()
        }
    }

    /** [Message] carries a list of typed parts; for a text-only model turn there is
     *  exactly one [Content.Text], but concatenating is cheap insurance. */
    private fun Message.textOrNull(): String? =
        contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString("") { it.text }
            .takeIf { it.isNotBlank() }

    private companion object {
        const val TAG = "LlmEngine"

        /** Generous: a cold turn can be queued behind a ~10s model initialization. */
        const val COLD_TIMEOUT_MS = 20_000L
        const val WARM_TIMEOUT_MS = 8_000L
    }
}
