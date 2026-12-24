package com.muyuchat.mca

import android.content.Context
import androidx.room.withTransaction
import com.muyuchat.core.modelstore.ModelIdentityReconciliation
import com.muyuchat.core.modelstore.ModelStoreRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Runs after ModelStoreRepository has durably journaled its id mapping. Each
 * step is idempotent, so a process death can replay the journal on startup.
 */
internal class ModelIdentityReferenceMigration(context: Context) {
    private val appContext = context.applicationContext
    private val modelStore = ModelStoreRepository(appContext)

    private companion object {
        val journalMutex = Mutex()
    }

    suspend fun reconcileAndMigrate(startup: Boolean): ModelIdentityReconciliation = withContext(Dispatchers.IO) {
        val result = if (startup) modelStore.reconcileStartupIdentities() else modelStore.reconcileStableIdentities()
        migratePendingReferences()
        result
    }

    suspend fun migratePendingReferences(): Boolean = journalMutex.withLock { migrateJournal() }

    private suspend fun migrateJournal(): Boolean = withContext(Dispatchers.IO) {
        val pending = modelStore.pendingIdentityReferenceMigration()
        val mapping = pending
            .filter { (old, new) -> old.isNotBlank() && new.isNotBlank() && old != new }
        if (mapping.isEmpty()) {
            modelStore.acknowledgeIdentityReferenceMigration(pending)
            return@withContext false
        }
        val database = McaRoomDatabase.get(appContext)
        database.withTransaction {
            val dao = database.chatSessionDao()
            mapping.forEach { (old, new) ->
                dao.migrateSessionModelId(old, new)
                dao.migrateAssistantDefaultModelId(old, new)
            }
        }
        ModelGenerationProfileStore(appContext).migrateLocalModelIds(mapping)
        migrateLegacyAssistantMirror(mapping)
        modelStore.acknowledgeIdentityReferenceMigration(pending)
        true
    }

    private fun migrateLegacyAssistantMirror(mapping: Map<String, String>) {
        val preferences = appContext.getSharedPreferences("mca_assistants", Context.MODE_PRIVATE)
        val raw = preferences.getString("assistants_json", null) ?: return
        val records = JSONArray(raw)
        var changed = false
        for (index in 0 until records.length()) {
            val record = records.optJSONObject(index) ?: continue
            val old = record.optString("defaultModelId")
            val new = mapping[old] ?: continue
            record.put("defaultModelId", new)
            changed = true
        }
        if (changed) check(preferences.edit().putString("assistants_json", records.toString()).commit()) {
            "Legacy assistant model binding migration was not persisted."
        }
    }
}
