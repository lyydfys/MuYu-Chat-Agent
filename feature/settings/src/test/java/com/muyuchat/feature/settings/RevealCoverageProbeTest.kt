package com.muyuchat.feature.settings

import com.muyuchat.feature.settings.search.SettingsSearchEntries
import org.junit.Test

class RevealCoverageProbeTest {
    @Test
    fun probe() {
        val rowIds = SettingsSearchEntries.map { it.spotId }.filterNot { it.startsWith("hub.") }
        val wired = SettingsRevealOrder.runtime.filterNotNull().toSet() +
            SettingsRevealOrder.about.toSet() + SettingsRevealLayouts.rows
        val missing = rowIds.filter { it !in wired && it !in SettingsRevealDegradation.keys }.sorted()
        println("PROBE rowLevel=" + rowIds.size + " wired=" + wired.size +
            " degraded=" + SettingsRevealDegradation.size + " missing=" + missing)
        SettingsSection.entries.forEach { s ->
            val ids = rowIds.filter { id ->
                wired.contains(id) && SettingsSearchEntries.first { it.spotId == id }.section == s
            }
            println("PROBE   " + s.wireName.padEnd(12) + " wired=" + ids.size + " -> " + ids.sorted())
        }
    }
}
