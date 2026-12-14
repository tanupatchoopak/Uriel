package com.archangel.assistant.util

import android.util.Log
import com.archangel.assistant.BuildConfig

/**
 * Logs something the user said, or something being said back to them.
 *
 * Through Phase 2 a command was an app name and logging it in full was harmless. From
 * Phase 3 it is a message body, a person's name, or where someone is going, and logcat
 * is readable over a USB cable and by anything holding `READ_LOGS` — so that content is
 * debug-only. [message] is a lambda so a release build does not even build the string.
 *
 * Use [Log] directly for anything describing *what the code did* — which branch ran,
 * how long inference took, why a fallback fired. Those lines are what makes a bug
 * report from a release build worth having, and they carry no content. The pairing to
 * aim for is a plain line naming the step and a private line carrying its payload.
 */
internal inline fun logPrivate(tag: String, message: () -> String) {
    if (BuildConfig.DEBUG) Log.d(tag, message())
}
