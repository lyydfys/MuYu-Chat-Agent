package com.muyuchat.mca.peer

import android.content.Context

/** Only retire the old routing flag. Do not change the host, its API key or saved connectors. */
internal fun retireLegacyImageTakeover(context: Context) {
    val prefs = context.getSharedPreferences("mca_api", Context.MODE_PRIVATE)
    val key = "peer_remote_image_enabled"
    if (prefs.contains(key)) prefs.edit().remove(key).apply()
}
