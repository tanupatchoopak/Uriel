package com.archangel.assistant.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.archangel.assistant.BuildConfig
import com.archangel.assistant.MainActivity
import com.archangel.assistant.R
import com.archangel.assistant.apps.InstalledAppsRepository
import com.archangel.assistant.command.Action
import com.archangel.assistant.command.AlarmActionParser
import com.archangel.assistant.command.AppSearchParser
import com.archangel.assistant.command.ActionExecutor
import com.archangel.assistant.command.KeywordDeepActionParser
import com.archangel.assistant.command.LlmActionParser
import com.archangel.assistant.command.RuleBasedActionParser
import com.archangel.assistant.contacts.ContactMatcher
import com.archangel.assistant.contacts.DeviceContactsRepository
import com.archangel.assistant.llm.LlmEngine
import com.archangel.assistant.llm.LlmModelManager
import com.archangel.assistant.settings.ArchangelPrefs
import com.archangel.assistant.voice.VoiceInputManager
import com.archangel.assistant.voice.VoiceOutputManager
import com.archangel.assistant.wakeword.WakeThresholds
import com.archangel.assistant.wakeword.WakeWordListener
import com.archangel.assistant.wakeword.WakeWordModelManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Foreground service that draws Archangel's floating bubble over other apps.
 * Tapping the bubble expands a small panel with a text field and a mic button;
 * either one is routed through [ActionExecutor] to resolve and launch an app.
 * Dragging the bubble to a dismiss target at the bottom-center of the screen
 * (Messenger-chat-head style) stops Archangel entirely.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var voiceOutputManager: VoiceOutputManager
    private lateinit var voiceInputManager: VoiceInputManager
    private lateinit var actionExecutor: ActionExecutor
    private lateinit var wakeWordModelManager: WakeWordModelManager
    private lateinit var llmEngine: LlmEngine
    private lateinit var contactsRepository: DeviceContactsRepository
    private var wakeWordListener: WakeWordListener? = null

    /** Read through on each use, so a change in the settings screen reaches this
     *  already-running service without a restart or a change listener. */
    private val prefs by lazy { ArchangelPrefs(this) }

    private var bubbleView: View? = null
    private var panelView: View? = null
    private var panelVisible = false
    private var dismissZoneView: View? = null
    private var replyView: TextView? = null
    private var debugReceiver: BroadcastReceiver? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Incremented for every turn started and every panel teardown, so a slow turn that
     * finishes after the user already closed the panel (or started another turn) can
     * tell that it is stale and do nothing.
     */
    private var turnId = 0

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        voiceOutputManager = VoiceOutputManager(this)
        voiceInputManager = VoiceInputManager(this)
        val appsRepository = InstalledAppsRepository(this)
        wakeWordModelManager = WakeWordModelManager(this)
        llmEngine = LlmEngine(this, LlmModelManager(this))
        contactsRepository = DeviceContactsRepository(this)
        // Wrapped unconditionally: LlmActionParser degrades to pure rule-based matching
        // whenever the model is missing or the engine failed, so there is no "which
        // parser do I build" branch here and no need to restart the service after the
        // model finishes downloading.
        actionExecutor = ActionExecutor(
            this,
            appsRepository,
            voiceOutputManager,
            // Outermost, above the model: "ตั้งปลุก 7 โมง" carries the time in the
            // user's own words, and the model answers it with APP: นาฬิกาปลุก — opening
            // the clock and setting nothing. See AlarmActionParser.
            AlarmActionParser(
                // Same reason one layer in: "หาคลิปแมวในยูทูป" carries its query in the
                // user's words, and the model answers APP: ยูทูป. See AppSearchParser.
                AppSearchParser(LlmActionParser(
                    // The keyword layer sits between the LLM and the Phase 1 matcher, so
                    // deep actions work in their explicit phrasings even with no model
                    // downloaded — and so the LLM's own fallback paths have somewhere
                    // useful to land.
                    fallback = KeywordDeepActionParser(
                        fallback = RuleBasedActionParser(appsRepository),
                        contacts = contactsRepository,
                    ),
                    llmClient = llmEngine,
                    // The user's toggle is applied *here*, not inside LlmEngine: the
                    // engine's own isAvailable() also gates generate(), so putting the
                    // preference in there would silently disable the DEBUG_LLM probe and
                    // make tools/llm-eval.sh unmeasurable whenever the switch was off.
                    isLlmAvailable = { prefs.llmEnabled && llmEngine.isAvailable() },
                    contacts = contactsRepository,
                ))
            ),
        )

        startForeground(NOTIFICATION_ID, buildNotification())
        addBubble()
        maybeStartWakeWordListening()
        if (BuildConfig.DEBUG) registerDebugReceiver()
        // Only after startForeground: model initialization takes ~10s, and missing the
        // 5s foreground-service deadline would be a guaranteed ANR. warmUp() itself
        // returns immediately, queueing the work onto the engine's own thread.
        //
        // Skipped when the user has switched the model off, so a disabled feature does
        // not load 2.6GB and sit on ~2.7GB of RAM. Turning it back on warms up on the
        // next command, since generate() calls warmUp() itself.
        if (prefs.llmEnabled) llmEngine.warmUp()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /**
     * Debug-only adb hook, so the whole command pipeline can be driven repeatably
     * without speaking and without competing for the microphone:
     * ```
     * adb shell am broadcast -a com.archangel.assistant.action.DEBUG_COMMAND -e text "เปิดยูทูป"
     * adb shell am broadcast -a com.archangel.assistant.action.DEBUG_SPEAK   -e text "สวัสดีค่ะ"
     * ```
     * A receiver rather than an exported service: the service must stay unexported
     * (anything on the device could otherwise drive the assistant), and this receiver
     * exists only in debug builds and only while the service is running.
     */
    private fun registerDebugReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val text = intent?.getStringExtra(EXTRA_TEXT) ?: return
                when (intent.action) {
                    ACTION_DEBUG_COMMAND -> {
                        if (!panelVisible) addPanel()
                        runCommand(listOf(text))
                    }
                    ACTION_DEBUG_SPEAK -> {
                        if (!panelVisible) addPanel()
                        showReply(text)
                        actionExecutor.execute(Action.Speak(text)) { finishTurn(it) }
                    }
                    // Runs one raw turn straight through the model, bypassing parsing
                    // and the panel entirely, so the engine can be measured on its own.
                    // Contact resolution is the one piece with no unit-test coverage of
                    // the real data — the address book is what it is. This shows which
                    // person a spoken name lands on without going near the dialer.
                    // Points the Spotify client at an unresolvable host, so the
                    // offline fallback can be exercised without cutting the network the
                    // development machine is tethered through.
                    ACTION_DEBUG_OFFLINE -> {
                        val on = text.trim() != "off"
                        com.archangel.assistant.spotify.SpotifyPlayer.simulateOffline = on
                        Log.d(TAG, "DEBUG_OFFLINE simulateOffline=$on")
                    }

                    // "<service class>|<query>" — probes whether Spotify's
                    // MediaBrowserService lets this app in at all.
                    ACTION_DEBUG_BROWSER -> {
                        val parts = text.split("|", limit = 2)
                        if (parts.size == 2) {
                            com.archangel.assistant.spotify.MediaBrowserProbe(this@OverlayService)
                                .run(parts[0], parts[1])
                        }
                    }

                    ACTION_DEBUG_CONTACT -> {
                        val match = ContactMatcher.resolve(text, contactsRepository)
                        Log.d(TAG, "DEBUG_CONTACT '$text' → $match")
                    }
                    ACTION_DEBUG_LLM -> {
                        val startedAt = System.currentTimeMillis()
                        llmEngine.generate(text) { output ->
                            Log.d(
                                TAG,
                                "DEBUG_LLM (${System.currentTimeMillis() - startedAt}ms) " +
                                    "in='$text' out='$output'",
                            )
                        }
                    }
                }
            }
        }
        debugReceiver = receiver
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter().apply {
                addAction(ACTION_DEBUG_COMMAND)
                addAction(ACTION_DEBUG_SPEAK)
                addAction(ACTION_DEBUG_LLM)
                addAction(ACTION_DEBUG_CONTACT)
                addAction(ACTION_DEBUG_OFFLINE)
                addAction(ACTION_DEBUG_BROWSER)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        debugReceiver?.let { runCatching { unregisterReceiver(it) } }
        debugReceiver = null
        voiceInputManager.stopListening()
        wakeWordListener?.destroy()
        voiceOutputManager.shutdown()
        llmEngine.shutdown()
        contactsRepository.release()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        panelView?.let { runCatching { windowManager.removeView(it) } }
        dismissZoneView?.let { runCatching { windowManager.removeView(it) } }
    }

    /**
     * Starts always-on wake-word spotting if the onboarding model download already
     * finished (it gates "start assistant" in [com.archangel.assistant.MainActivity],
     * so this should always be true in practice — the check just keeps the service
     * safe to start standalone, e.g. after a device reboot restarts it before the app
     * UI has run).
     */
    private fun maybeStartWakeWordListening() {
        if (!wakeWordModelManager.isModelReady()) return

        // The lambda re-reads the settings on every decode, so the sensitivity slider
        // takes effect on the next utterance without restarting this service.
        val listener = WakeWordListener(wakeWordModelManager.modelDir) {
            WakeThresholds(
                withContext = prefs.wakeConfidencePercent / 100.0,
                alone = prefs.wakeConfidenceAlonePercent / 100.0,
            )
        }
        wakeWordListener = listener
        listener.start(
            onWakeWordDetected = { onWakeWordDetected() },
            onError = { /* transient recognizer errors are not user-actionable; keep listening */ },
        )
    }

    private fun onWakeWordDetected() {
        // A turn is already running (panel up, possibly mid-TTS or mid-recognition).
        // Re-entering here would restart the acknowledgment and recognition underneath
        // it, which is what made the panel appear to flicker open/closed when ambient
        // speech re-triggered the wake word mid-turn.
        if (panelVisible) return

        wakeWordListener?.pause()
        addPanel()

        val ackPhrases = resources.getStringArray(R.array.wake_ack_phrases)
        val ack = ackPhrases[Random.nextInt(ackPhrases.size)]
        voiceOutputManager.speak(ack, onDone = { listenForCommand() })
    }

    /**
     * Starts one command-recognition turn. Wake-word listening resumes once it settles,
     * via [removePanel] (the single place every "close the panel" path goes through).
     */
    private fun listenForCommand() {
        wakeWordListener?.pause()
        voiceInputManager.startListening(
            onResult = { hypotheses -> runCommand(hypotheses) },
            onError = { message ->
                voiceOutputManager.speak(message) { removePanel() }
            },
        )
    }

    /**
     * Runs one command to completion: hand it to [ActionExecutor], then tear the panel
     * down only once the turn has actually finished speaking.
     *
     * The teardown must wait, because [removePanel] resumes the wake-word listener and
     * parsing is allowed to be slow (Phase 2's on-device LLM takes seconds). Tearing
     * down as soon as `execute` returned would open the microphone while text-to-speech
     * was still talking, and the assistant would hear itself — the same self-triggering
     * failure already fixed once inside `WakeWordListener.resume()`.
     *
     * [hypotheses] is the recognizer's ranked guesses for the same utterance, most
     * likely first. Only the first one drives parsing; the rest are passed through as
     * [ActionExecutor]'s retry material for a playlist/liked-songs search that comes
     * back not-found, since the correct word is sometimes present only at a lower rank
     * (measured: "โปรด" showed up third, behind two English-sounding misreads).
     */
    private fun runCommand(hypotheses: List<String>) {
        // The command has been captured; release the microphone for the rest of the turn.
        voiceInputManager.stopListening()
        showThinking()

        val myTurn = ++turnId
        // Nothing downstream is guaranteed to call back — a wedged recognizer or a TTS
        // engine that never reports completion would otherwise strand the panel on
        // screen with the wake word paused, i.e. a silently dead assistant.
        val watchdog = Runnable {
            if (myTurn == turnId) {
                Log.w(TAG, "turn $myTurn timed out; forcing teardown")
                removePanel()
            }
        }
        mainHandler.postDelayed(watchdog, TURN_WATCHDOG_MS)

        actionExecutor.execute(
            hypotheses.first(),
            hypotheses.drop(1),
            // Show a spoken answer the moment it is known, so it can be read while it
            // is being said — not only after the voice has finished.
            onParsed = { action ->
                if (myTurn == turnId && action is Action.Speak) showReply(action.text)
            },
        ) { action ->
            if (myTurn != turnId) return@execute
            mainHandler.removeCallbacks(watchdog)
            finishTurn(action)
        }
    }

    /** Teardown policy, which differs by outcome: a spoken answer is left on screen
     *  briefly to be read, while a launched app should not be covered by a stale panel. */
    private fun finishTurn(action: Action) {
        when (action) {
            is Action.Speak -> {
                showReply(action.text)
                val myTurn = turnId
                mainHandler.postDelayed(
                    { if (myTurn == turnId && panelVisible) removePanel() },
                    REPLY_LINGER_MS,
                )
            }
            else -> removePanel()
        }
    }

    private fun buildNotification(): android.app.Notification {
        val channelId = "archangel_overlay"
        // minSdk 30 already exceeds O (26), where NotificationChannel was introduced.
        val channel = NotificationChannel(
            channelId, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_text))
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.stop_archangel), stopIntent)
            .setOngoing(true)
            .build()
    }

    // minSdk 30 already exceeds O (26), so TYPE_APPLICATION_OVERLAY is always available.
    private fun overlayWindowType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun addBubble() {
        val bubbleSizePx = (56 * resources.displayMetrics.density).toInt()

        val bubble = FrameLayout(this).apply {
            background = androidx.core.content.ContextCompat.getDrawable(
                this@OverlayService, R.drawable.bubble_background
            )
            // The touch listener below drives dragging, but taps must still go through
            // performClick() so accessibility services (e.g. TalkBack) can trigger it too.
            setOnClickListener { togglePanel() }
            // Second, non-gesture way to stop the service: dragging onto the dismiss
            // zone is fiddly on a tall screen, and the notification action is invisible
            // if notifications are muted, so neither alone is a dependable way out.
            setOnLongClickListener {
                voiceOutputManager.speak(getString(R.string.stopping_archangel))
                stopSelf()
                true
            }
            // The app's mark, so the bubble reads as Uriel rather than a stray dot.
            addView(
                ImageView(this@OverlayService).apply {
                    setImageResource(R.drawable.ic_bubble_mark)
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        val params = WindowManager.LayoutParams(
            bubbleSizePx, bubbleSizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 300
        }

        var downX = 0f
        var downY = 0f
        var downParamX = 0
        var downParamY = 0
        var dragged = false

        bubble.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    downParamX = params.x
                    downParamY = params.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        if (!dragged) showDismissZone()
                        dragged = true
                    }
                    params.x = downParamX + dx
                    params.y = downParamY + dy
                    windowManager.updateViewLayout(view, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        hideDismissZone()
                        if (isOverDismissZone(event.rawX, event.rawY)) stopSelf()
                    } else {
                        view.performClick()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubble, params)
        bubbleView = bubble
    }

    /**
     * Messenger-chat-head-style dismiss target shown at the bottom-center of the screen
     * while the bubble is being dragged; dropping the bubble on it stops Archangel
     * entirely (same as the notification's "Stop Archangel" action) — this is the drag
     * gesture users expect from a floating bubble, alongside that notification action.
     */
    private fun showDismissZone() {
        if (dismissZoneView != null) return
        val density = resources.displayMetrics.density
        val sizePx = (DISMISS_ZONE_SIZE_DP * density).toInt()

        val zone = FrameLayout(this).apply {
            background = androidx.core.content.ContextCompat.getDrawable(
                this@OverlayService, R.drawable.dismiss_zone_background
            )
            addView(
                ImageView(this@OverlayService).apply {
                    setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                    setColorFilter(Color.WHITE)
                },
                FrameLayout.LayoutParams(
                    (24 * density).toInt(), (24 * density).toInt(), Gravity.CENTER
                )
            )
        }

        val params = WindowManager.LayoutParams(
            sizePx, sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (DISMISS_ZONE_MARGIN_BOTTOM_DP * density).toInt()
        }

        windowManager.addView(zone, params)
        dismissZoneView = zone
    }

    private fun hideDismissZone() {
        dismissZoneView?.let { runCatching { windowManager.removeView(it) } }
        dismissZoneView = null
    }

    /**
     * Whether the finger ([rawX], [rawY], raw *screen* coordinates) was released close
     * enough to the bottom-center dismiss zone to count as "dropped on it".
     *
     * Deliberately uses raw touch coordinates rather than the bubble's
     * [WindowManager.LayoutParams] x/y: those are window-relative and are offset from
     * screen coordinates by the system bar insets (observed ~174px on this device),
     * so comparing them against the screen-positioned zone never matched and made the
     * gesture impossible to complete. The threshold is a full zone width rather than a
     * radius, since dropping a 56dp bubble on a 72dp target needs some slack.
     */
    private fun isOverDismissZone(rawX: Float, rawY: Float): Boolean {
        val density = resources.displayMetrics.density
        val zoneSizePx = DISMISS_ZONE_SIZE_DP * density
        val bounds = windowManager.currentWindowMetrics.bounds
        val zoneCenterX = bounds.exactCenterX()
        val zoneCenterY = bounds.bottom - (DISMISS_ZONE_MARGIN_BOTTOM_DP * density) - zoneSizePx / 2f
        val distance = hypot((rawX - zoneCenterX).toDouble(), (rawY - zoneCenterY).toDouble())
        Log.d(TAG, "drop at ($rawX,$rawY) zone ($zoneCenterX,$zoneCenterY) dist=$distance")
        return distance <= zoneSizePx
    }

    private fun togglePanel() {
        if (panelVisible) removePanel() else addPanel()
    }

    private fun addPanel() {
        val density = resources.displayMetrics.density
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
            background = androidx.core.content.ContextCompat.getDrawable(
                this@OverlayService, R.drawable.panel_background
            )
        }

        val input = EditText(this).apply {
            hint = getString(R.string.type_command_hint)
            setHintTextColor(getColor(R.color.archangel_muted))
            setTextColor(getColor(R.color.archangel_text))
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        // A default Button reserves ~88dp of min-width, which in this narrow panel
        // squeezed the text field down to a few visible characters; the icon buttons
        // beside it need no such floor either.
        val sendButton = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_send)
            setColorFilter(getColor(R.color.archangel_primary))
            background = null
            minimumWidth = 0
            setOnClickListener {
                val text = input.text.toString()
                if (text.isNotBlank()) {
                    input.setText("")
                    runCommand(listOf(text))
                }
            }
        }

        val micButton = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(getColor(R.color.archangel_primary))
            background = null
            setOnClickListener {
                voiceOutputManager.speak(getString(R.string.listening), onDone = { listenForCommand() })
            }
        }

        // Always-available manual escape hatch: the panel otherwise only closes via a
        // completed command round trip, so if that round trip ever stalls (a hung
        // recognizer, a TTS callback that never fires), this is the only way out.
        val closeButton = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(getColor(R.color.archangel_muted))
            background = null
            setOnClickListener { removePanel() }
        }

        // Shows "thinking…" and then the spoken reply. Speaking a multi-sentence answer
        // with nothing on screen is both poor UX and impossible to debug — when the
        // model returns nonsense, this is where the nonsense becomes visible.
        val reply = TextView(this).apply {
            setTextColor(getColor(R.color.archangel_text))
            visibility = View.GONE
            maxLines = 8
            movementMethod = ScrollingMovementMethod()
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        replyView = reply

        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sendButton)
        row.addView(micButton)
        row.addView(closeButton)
        panel.addView(
            reply,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        panel.addView(row)

        // Unlike the bubble, the panel must be focusable (no FLAG_NOT_FOCUSABLE) so its
        // EditText can take input focus and bring up the soft keyboard.
        val params = WindowManager.LayoutParams(
            (320 * density).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 380
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        windowManager.addView(panel, params)
        panelView = panel
        panelVisible = true
    }

    /** Both null-guarded: the user may have closed the panel while a turn was still
     *  running, in which case the answer is still spoken, just not shown. */
    private fun showThinking() {
        replyView?.apply {
            text = getString(R.string.llm_thinking)
            visibility = View.VISIBLE
        }
    }

    private fun showReply(message: String) {
        replyView?.apply {
            text = message
            visibility = View.VISIBLE
        }
    }

    /** The single place every "close the panel" path goes through — also where wake-word
     *  listening resumes, whatever ended the command turn (result, error, the user tapping
     *  close mid-turn, or just collapsing the panel manually). */
    private fun removePanel() {
        // Invalidates any turn still in flight, so its completion can't tear down a
        // panel the user has since reopened.
        turnId++
        voiceInputManager.stopListening()
        panelView?.let { runCatching { windowManager.removeView(it) } }
        panelView = null
        replyView = null
        panelVisible = false
        wakeWordListener?.resume()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.archangel.assistant.action.STOP"
        private const val DISMISS_ZONE_SIZE_DP = 72
        private const val DISMISS_ZONE_MARGIN_BOTTOM_DP = 48
        private const val TAG = "OverlayService"

        /** Backstop for a turn whose completion callback never arrives. Generous
         *  because a cold on-device LLM turn legitimately takes several seconds. */
        private const val TURN_WATCHDOG_MS = 20_000L

        /** How long a spoken answer stays on screen to be read after TTS finishes.
         *  The wake-word listener stays paused for this window; any tap on close or
         *  the bubble cuts it short. */
        private const val REPLY_LINGER_MS = 6_000L

        private const val ACTION_DEBUG_COMMAND = "com.archangel.assistant.action.DEBUG_COMMAND"
        private const val ACTION_DEBUG_SPEAK = "com.archangel.assistant.action.DEBUG_SPEAK"
        private const val ACTION_DEBUG_LLM = "com.archangel.assistant.action.DEBUG_LLM"
        private const val ACTION_DEBUG_CONTACT = "com.archangel.assistant.action.DEBUG_CONTACT"
        private const val ACTION_DEBUG_OFFLINE = "com.archangel.assistant.action.DEBUG_OFFLINE"
        private const val ACTION_DEBUG_BROWSER = "com.archangel.assistant.action.DEBUG_BROWSER"
        private const val EXTRA_TEXT = "text"
    }
}
