package com.blissless.projectsuki

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Empty BroadcastReceiver that exists only to be discovered by the
 * MangaClient app.
 */
class ExtensionBeaconReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        // No-op
    }
}
