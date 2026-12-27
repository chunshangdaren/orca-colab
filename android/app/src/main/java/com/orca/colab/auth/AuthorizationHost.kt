package com.orca.colab.auth

import android.app.PendingIntent
import android.content.Intent

/** Implemented by the foreground Activity so AuthorizationClient can show its consent resolution. */
interface AuthorizationHost {
    fun launchAuthorization(pendingIntent: PendingIntent, onResult: (Intent?) -> Unit)
}
