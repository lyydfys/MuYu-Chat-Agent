package com.muyuchat.mca

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Production network-class check for the two-phase accelerator sweep (SP-FAST-UPDATE).
 *
 * Phase 2 pulls 4 MB per line (about 25 MB per 6 h sweep). On a mobile data connection that is a
 * real cost, so the prober shrinks phase 2 to 2 x 1 MB. The judgment is a transport check rather
 * than a usage-history heuristic: Wi-Fi, ethernet and VPN-over-them count as unmetered; cellular,
 * Bluetooth and unknown transports count as metered.
 *
 * Only the *sample size* depends on this; line eligibility and the download itself never do. The
 * probe remains fully functional on a metered network, just with a cheaper sample.
 *
 * This is the only Android-facing piece of the probe; [GitHubAcceleratorProber] takes the check as
 * an injectable `() -> UpdateNetworkCost`, so JVM tests never call ConnectivityManager.
 */
internal fun updateNetworkCost(context: Context): UpdateNetworkCost {
    val manager = runCatching {
        context.getSystemService(ConnectivityManager::class.java)
    }.getOrNull() ?: return UpdateNetworkCost.UNMETERED
    val network = runCatching { manager.activeNetwork }.getOrNull()
        ?: return UpdateNetworkCost.UNMETERED
    val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
        ?: return UpdateNetworkCost.UNMETERED
    val unmetered = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    return if (unmetered) UpdateNetworkCost.UNMETERED else UpdateNetworkCost.METERED
}
