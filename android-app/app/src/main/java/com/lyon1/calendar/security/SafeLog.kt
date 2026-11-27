package com.lyon1.calendar.security

import android.util.Log
import com.lyon1.calendar.BuildConfig

/**
 * Logger strictly muted in release builds. Never pass private URLs, tokens,
 * passwords, cookies, or mail content to any log call.
 */
object SafeLog {
    private const val TAG = "LaDouapp"

    fun d(message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, message)
        }
    }

    fun w(message: String) {
        if (BuildConfig.DEBUG) {
            Log.w(TAG, message)
        }
    }
}
