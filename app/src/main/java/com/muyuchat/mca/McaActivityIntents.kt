package com.muyuchat.mca

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import com.muyuchat.core.dsh.contract.console.DshScreenCaptureConsentCodes
import com.muyuchat.feature.chat.WorldBookImportScope

/**
 * Every system file picker and consent dialog the app opens, plus the "what is the user picking
 * for" state those callbacks consume.
 *
 * ## Why this is not inside `McaApp`
 *
 * These thirteen launchers must be registered on the **Activity's** registry before it reaches
 * `STARTED`, so they cannot live in a composable: `registerForActivityResult` after that point
 * throws. They also share mutable state — the pending world-book scope, knowledge-base id, vision
 * projector id, import owner — which each callback reads, clears and then acts on. Keeping that
 * state next to the launchers is what makes "the pending intent is consumed exactly once" true.
 *
 * Extracted from `MainActivity` to bring that file back under its line budget (EX-001). The
 * behaviour is unchanged, including the order in which each pending field is read, cleared and used.
 *
 * ## Why the lambdas stayed behind
 *
 * The composition root still decides *how* each picker is launched: MIME types, generated export
 * filenames, and the mapping from the UI's scope enum to the persisted one. Only the launchers and
 * their pending state moved here, so those decisions did not have to be duplicated. This class
 * therefore exposes launch primitives, not user-level actions.
 */
internal class McaActivityIntents(
    private val activity: Activity,
    private val registry: ActivityResultRegistry,
    private val startup: AppStartupViewModel
) {

    private var pendingChatExportSessionId: String? = null
    private var pendingVisionProjectorModelId: String? = null
    private var pendingKnowledgeBaseId: String? = null
    private var pendingKnowledgeDocumentOwner: ContentImportOwner? = null
    private var pendingWorldBookImportScope: WorldBookScope = WorldBookScope.GLOBAL
    private var pendingAssistantCardOwner: ContentImportOwner? = null
    private var pendingWorldBookOwner: ContentImportOwner? = null
    private var pendingModelImportTextOnly: Boolean = false

    private val importLauncher: ActivityResultLauncher<Unit> =
        registry.register(KEY_IMPORT, OpenModelDocumentsContract()) { uris ->
            if (uris.isNotEmpty()) {
                startup.whenReady {
                    it.importModel(uris, pendingModelImportTextOnly, persistModelImportAccess(uris))
                }
            }
        }

    private val modelDirectoryLauncher: ActivityResultLauncher<Uri?> =
        registry.register(KEY_MODEL_DIRECTORY, ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                startup.whenReady {
                    it.importModelDirectory(
                        uri,
                        pendingModelImportTextOnly,
                        persistModelImportAccess(listOf(uri))
                    )
                }
            }
        }

    private val offlineTranslationImportLauncher: ActivityResultLauncher<Uri?> =
        registry.register(KEY_OFFLINE_TRANSLATION, ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                persistModelImportAccess(listOf(uri))
                startup.whenReady { it.importOfflinePromptTranslationBundle(uri) }
            }
        }

    private val localImageModelImportLauncher: ActivityResultLauncher<Array<String>> =
        registry.register(KEY_LOCAL_IMAGE_MODEL, ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) startup.whenReady { it.importLocalImageModel(uri) }
        }

    private val assistantCardImportLauncher: ActivityResultLauncher<Unit> =
        registry.register(KEY_ASSISTANT_CARD, OpenAnyDocumentContract()) { uri ->
            val owner = pendingAssistantCardOwner
            pendingAssistantCardOwner = null
            if (uri != null) startup.whenReady { it.importAssistantCardFile(uri.toString(), owner) }
        }

    private val worldBookImportLauncher: ActivityResultLauncher<Unit> =
        registry.register(KEY_WORLD_BOOK, OpenAnyDocumentsContract()) { uris ->
            val scope = pendingWorldBookImportScope
            val owner = pendingWorldBookOwner
            pendingWorldBookImportScope = WorldBookScope.GLOBAL
            pendingWorldBookOwner = null
            if (uris.isNotEmpty()) {
                startup.whenReady {
                    it.importWorldBookFiles(uris.map(Uri::toString), scope, owner)
                }
            }
        }

    private val knowledgeDocumentImportLauncher: ActivityResultLauncher<Unit> =
        registry.register(KEY_KNOWLEDGE_DOCUMENT, OpenAnyDocumentContract()) { uri ->
            val baseId = pendingKnowledgeBaseId
            val owner = pendingKnowledgeDocumentOwner
            pendingKnowledgeBaseId = null
            pendingKnowledgeDocumentOwner = null
            if (uri != null && baseId != null) {
                startup.whenReady {
                    it.importKnowledgeDocument(baseId, uri.toString(), owner)
                }
            }
        }

    private val visionProjectorImportLauncher: ActivityResultLauncher<Array<String>> =
        registry.register(KEY_VISION_PROJECTOR, ActivityResultContracts.OpenDocument()) { uri ->
            val modelId = pendingVisionProjectorModelId
            pendingVisionProjectorModelId = null
            if (uri != null && modelId != null) {
                startup.whenReady { it.attachVisionProjector(modelId, uri) }
            }
        }

    private val diagnosticExportLauncher: ActivityResultLauncher<String> =
        registry.register(
            KEY_DIAGNOSTIC_EXPORT,
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            if (uri != null) startup.whenReady { it.exportDiagnosticReport(uri) }
        }

    /**
     * User-initiated backup manifest (settings -> logs/privacy).
     *
     * The file is a versioned, verifiable envelope built by `McaBackupCoordinator`; it is never a
     * database dump.
     */
    private val backupExportLauncher: ActivityResultLauncher<String> =
        registry.register(
            KEY_BACKUP_EXPORT,
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            if (uri != null) startup.whenReady { it.exportBackup(uri) }
        }

    /**
     * Restore of a picked backup.
     *
     * The settings card shows a destructive confirmation before this launcher opens; the restore
     * itself runs inside one database transaction and rolls back on any failure, so binding it to
     * the Activity needs no extra state here.
     */
    private val backupPreviewLauncher: ActivityResultLauncher<Array<String>> =
        registry.register(KEY_BACKUP_PREVIEW, ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) startup.whenReady { it.restoreBackup(uri) }
        }

    private val chatExportLauncher: ActivityResultLauncher<String> =
        registry.register(
            KEY_CHAT_EXPORT,
            ActivityResultContracts.CreateDocument("text/markdown")
        ) { uri ->
            val sessionId = pendingChatExportSessionId
            pendingChatExportSessionId = null
            if (uri != null && sessionId != null) {
                startup.whenReady { it.exportChatSession(sessionId, uri) }
            }
        }

    /**
     * D15 virtual screen: the system `MediaProjection` consent dialog.
     *
     * The launcher stays registered for the Activity lifetime so Android can deliver a result after
     * recreation; the result itself is applied by the app consent owner, never by this Activity.
     */
    private val screenCaptureLauncher: ActivityResultLauncher<Intent> =
        registry.register(
            KEY_SCREEN_CAPTURE,
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            startup.whenReady { model ->
                model.onDshScreenCaptureResult(result.resultCode, result.data)
            }
        }

    // ---- launch primitives the composition root calls ---------------------------------------

    fun launchImport(textOnly: Boolean) {
        pendingModelImportTextOnly = textOnly
        importLauncher.launch(Unit)
    }

    fun launchModelDirectory(textOnly: Boolean) {
        pendingModelImportTextOnly = textOnly
        modelDirectoryLauncher.launch(null)
    }

    fun launchLocalImageModel(mimeTypes: Array<String>) {
        localImageModelImportLauncher.launch(mimeTypes)
    }

    fun launchOfflineTranslation() {
        offlineTranslationImportLauncher.launch(null)
    }

    fun launchAssistantCard() {
        pendingAssistantCardOwner = viewModel().captureContentImportOwner()
        assistantCardImportLauncher.launch(Unit)
    }

    fun launchWorldBook(scope: WorldBookScope) {
        pendingWorldBookImportScope = scope
        pendingWorldBookOwner = viewModel().captureContentImportOwner()
        worldBookImportLauncher.launch(Unit)
    }

    fun launchKnowledgeDocument(baseId: String) {
        pendingKnowledgeBaseId = baseId
        pendingKnowledgeDocumentOwner = viewModel().captureContentImportOwner()
        knowledgeDocumentImportLauncher.launch(Unit)
    }

    fun launchVisionProjector(modelId: String, mimeTypes: Array<String>) {
        pendingVisionProjectorModelId = modelId
        visionProjectorImportLauncher.launch(mimeTypes)
    }

    fun launchDiagnosticExport(fileName: String) {
        diagnosticExportLauncher.launch(fileName)
    }

    fun launchBackupExport(fileName: String) {
        backupExportLauncher.launch(fileName)
    }

    fun launchBackupPreview(mimeTypes: Array<String>) {
        backupPreviewLauncher.launch(mimeTypes)
    }

    fun launchChatExport(sessionId: String, fileName: String) {
        pendingChatExportSessionId = sessionId
        chatExportLauncher.launch(fileName)
    }

    /**
     * Prepares the capture foreground service, then launches the one system dialog.
     *
     * The id is claimed exactly once by the ViewModel, so recomposition or recreation cannot open
     * two dialogs for the same request.
     */
    fun launchDshScreenCapture(requestId: Long) {
        if (!viewModel().beginDshScreenCaptureConsent(requestId)) return
        val consentIntent = runCatching {
            activity.getSystemService(MediaProjectionManager::class.java)
                ?.createScreenCaptureIntent()
        }.getOrNull()
        if (consentIntent == null) {
            viewModel().rejectDshScreenCaptureConsent(
                requestId,
                DshScreenCaptureConsentCodes.MEDIA_PROJECTION_UNAVAILABLE
            )
            return
        }
        if (runCatching { screenCaptureLauncher.launch(consentIntent) }.isFailure) {
            viewModel().rejectDshScreenCaptureConsent(
                requestId,
                DshScreenCaptureConsentCodes.CONSENT_DIALOG_UNAVAILABLE
            )
        }
    }

    // ---- persisted pending state ------------------------------------------------------------

    /**
     * Restores the pending-intent fields after a configuration change.
     *
     * A picker can return after the Activity was recreated, and at that point the callback needs to
     * know what the user was picking for. The keys are the ones the inline version used, so a
     * saved state written by an older build still restores.
     */
    fun restorePendingState(state: Bundle?) {
        pendingWorldBookImportScope =
            WorldBookScope.fromWireName(state?.getString(PEND_WORLD_BOOK_SCOPE))
        pendingModelImportTextOnly = state?.getBoolean(PEND_MODEL_IMPORT_TEXT_ONLY) ?: false
        pendingAssistantCardOwner =
            ContentImportOwner.fromJsonOrNull(state?.getString(PEND_ASSISTANT_CARD_OWNER))
        pendingWorldBookOwner =
            ContentImportOwner.fromJsonOrNull(state?.getString(PEND_WORLD_BOOK_OWNER))
        pendingKnowledgeDocumentOwner =
            ContentImportOwner.fromJsonOrNull(state?.getString(PEND_KNOWLEDGE_DOCUMENT_OWNER))
    }

    /** Writes the pending-intent fields into the saved state; see [restorePendingState]. */
    fun savePendingState(state: Bundle) {
        state.putString(PEND_WORLD_BOOK_SCOPE, pendingWorldBookImportScope.wireName)
        state.putBoolean(PEND_MODEL_IMPORT_TEXT_ONLY, pendingModelImportTextOnly)
        state.putString(PEND_ASSISTANT_CARD_OWNER, pendingAssistantCardOwner?.toJsonString())
        state.putString(PEND_WORLD_BOOK_OWNER, pendingWorldBookOwner?.toJsonString())
        state.putString(
            PEND_KNOWLEDGE_DOCUMENT_OWNER,
            pendingKnowledgeDocumentOwner?.toJsonString()
        )
    }

    /**
     * Takes a persistable read grant for each picked URI.
     *
     * Returns `true` only when **every** URI was persisted: a partially-granted import would
     * silently lose access to some files on the next process start, so the caller is told the truth
     * rather than a per-file breakdown it does not use.
     */
    private fun persistModelImportAccess(uris: List<Uri>): Boolean {
        val resolver: ContentResolver = activity.contentResolver
        return uris.map { uri -> takePersistableRead(resolver, uri) }.all { it }
    }

    private fun takePersistableRead(resolver: ContentResolver, uri: Uri): Boolean =
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)

    private fun viewModel(): MainViewModel = requireNotNull(startup.state.value.model)

    private companion object {
        // Stable keys: a result delivered after process death is routed by these, so they must never
        // change while a picker can still be open.
        const val KEY_IMPORT = "import"
        const val KEY_MODEL_DIRECTORY = "model-directory"
        const val KEY_OFFLINE_TRANSLATION = "offline-translation"
        const val KEY_LOCAL_IMAGE_MODEL = "local-image-model"
        const val KEY_ASSISTANT_CARD = "assistant-card"
        const val KEY_WORLD_BOOK = "world-book"
        const val KEY_KNOWLEDGE_DOCUMENT = "knowledge-document"
        const val KEY_VISION_PROJECTOR = "vision-projector"
        const val KEY_DIAGNOSTIC_EXPORT = "diagnostic-export"
        const val KEY_BACKUP_EXPORT = "backup-export"
        const val KEY_BACKUP_PREVIEW = "backup-preview"
        const val KEY_CHAT_EXPORT = "chat-export"
        const val KEY_SCREEN_CAPTURE = "screen-capture"

        const val PEND_WORLD_BOOK_SCOPE = "pending_world_book_scope"
        const val PEND_MODEL_IMPORT_TEXT_ONLY = "pending_model_import_text_only"
        const val PEND_ASSISTANT_CARD_OWNER = "pending_assistant_card_owner"
        const val PEND_WORLD_BOOK_OWNER = "pending_world_book_owner"
        const val PEND_KNOWLEDGE_DOCUMENT_OWNER = "pending_knowledge_document_owner"
    }
}

/**
 * MIME types the local image-model picker accepts.
 *
 * A model package may arrive as a bare binary, a zip, or something the file provider reports
 * loosely, so the catch-all MIME pattern is the last entry: the picker must not hide a usable file
 * behind a filter the platform guessed wrong. Validation happens after the pick, not by the filter.
 */
internal val IMAGE_MODEL_MIME_TYPES: Array<String> = arrayOf(
    "application/octet-stream",
    "application/zip",
    "application/x-zip-compressed",
    "*/*"
)

/** MIME types for the vision-projector sidecar, which is always a bare binary or an alias for one. */
internal val VISION_PROJECTOR_MIME_TYPES: Array<String> = arrayOf(
    "application/octet-stream",
    "*/*"
)

/** MIME types for a backup envelope; `text/json` covers file providers that label JSON as text. */
internal val BACKUP_MIME_TYPES: Array<String> = arrayOf("application/json", "text/json")

/**
 * Maps the chat UI's import scope onto the persisted one.
 *
 * The two enums are declared in different modules on purpose: `WorldBookImportScope` carries a
 * user-facing label for the picker, `WorldBookScope` carries the stable wire name that is written
 * to storage. They describe the same three choices, and this is the one place that connects them.
 */
internal fun WorldBookImportScope.toMcaWorldBookScope(): WorldBookScope = when (this) {
    WorldBookImportScope.CHAT -> WorldBookScope.CHAT
    WorldBookImportScope.ASSISTANT -> WorldBookScope.ASSISTANT
    // GLOBAL, and any future value that is not the two explicit ones, means "no owner": a new scope
    // must not silently attach a file to the currently selected assistant or session.
    WorldBookImportScope.GLOBAL -> WorldBookScope.GLOBAL
}
