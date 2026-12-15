package com.muyuchat.mca.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.muyuchat.feature.settings.SettingsModelStorageUiState
import com.muyuchat.mca.MainViewModel
import com.muyuchat.mca.R
import com.muyuchat.mca.localImageModelStore
import com.muyuchat.mca.refreshLocalModels
import com.muyuchat.mca.rewriteModelStorageRoot
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ModelStorageSettingsWiring(
    val uiState: SettingsModelStorageUiState,
    val onRelocateToExternal: () -> Unit,
    val onRelocateToInternal: () -> Unit,
    val onRequestAllFilesAccess: () -> Unit
)

@Composable
internal fun rememberMcaModelStorageWiring(
    viewModel: MainViewModel
): ModelStorageSettingsWiring {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val modelStore = remember(viewModel) { viewModel.localImageModelStore }
    val locationStore = remember(modelStore) { modelStore.storageLocationStore }
    val relocator = remember(locationStore) { ImageModelStorageRelocator(locationStore) }

    fun snapshotUiState(
        migrating: Boolean = false,
        progressFraction: Float? = null,
        progressDetail: String = "",
        statusMessage: String? = null,
        statusIsError: Boolean = false
    ): SettingsModelStorageUiState {
        val mode = locationStore.currentMode()
        return SettingsModelStorageUiState(
            useExternalDownloads = mode == ModelStorageMode.EXTERNAL_DOWNLOADS,
            hasAllFilesAccess = locationStore.hasExternalStorageAccess(),
            internalPath = locationStore.internalImageModelsDir().absolutePath,
            externalPath = locationStore.externalDownloadsImageModelsDir().absolutePath,
            activePath = locationStore.activeImageModelsDir().absolutePath,
            migrating = migrating,
            progressFraction = progressFraction,
            progressDetail = progressDetail,
            statusMessage = statusMessage,
            statusIsError = statusIsError
        )
    }

    var uiState by remember(locationStore) {
        mutableStateOf(snapshotUiState())
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!uiState.migrating) {
            uiState = snapshotUiState(
                statusMessage = uiState.statusMessage,
                statusIsError = uiState.statusIsError
            )
        }
    }

    fun startRelocation(targetMode: ModelStorageMode) {
        if (uiState.migrating) return
        val progressFmt = appContext.getString(R.string.model_storage_relocate_progress_format)
        val successFmt = appContext.getString(R.string.model_storage_relocate_success_format)
        val failureFmt = appContext.getString(R.string.model_storage_relocate_failure_format)
        uiState = snapshotUiState(migrating = true, progressFraction = 0f)
        scope.launch {
            ModelStorageRelocationService.updateProgress(appContext, 0, 0, "")
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    relocator.relocate(
                        targetMode = targetMode,
                        onCommitCatalogRewrite = { oldRoot: File, newRoot: File ->
                            modelStore.rewriteModelStorageRoot(oldRoot, newRoot)
                        },
                        onProgress = { progress ->
                            ModelStorageRelocationService.updateProgress(
                                appContext,
                                progress.completedFiles,
                                progress.totalFiles,
                                progress.currentFileName
                            )
                            val fraction = if (progress.totalBytes > 0L) {
                                progress.copiedBytes.toFloat() / progress.totalBytes.toFloat()
                            } else if (progress.totalFiles > 0) {
                                progress.completedFiles.toFloat() / progress.totalFiles.toFloat()
                            } else {
                                1f
                            }
                            uiState = uiState.copy(
                                migrating = true,
                                progressFraction = fraction,
                                progressDetail = progressFmt.format(
                                    progress.completedFiles,
                                    progress.totalFiles,
                                    progress.currentFileName
                                )
                            )
                        }
                    )
                }
            }
            ModelStorageRelocationService.stop(appContext)
            outcome.fold(
                onSuccess = { result ->
                    val statusMsg = successFmt.format(result.movedFileCount, result.targetRoot.absolutePath)
                    viewModel.refreshLocalModels()
                    uiState = snapshotUiState(
                        migrating = false,
                        statusMessage = statusMsg,
                        statusIsError = false
                    )
                },
                onFailure = { failure ->
                    if (failure is CancellationException) throw failure
                    val message = failureFmt.format(failure.message ?: failure.javaClass.simpleName)
                    uiState = snapshotUiState(
                        migrating = false,
                        statusMessage = message,
                        statusIsError = true
                    )
                }
            )
        }
    }

    LaunchedEffect(relocator) {
        val pendingMode = withContext(Dispatchers.IO) {
            relocator.inspectPendingRelocationMode()
        }
        if (pendingMode != null &&
            (pendingMode != ModelStorageMode.EXTERNAL_DOWNLOADS || locationStore.hasExternalStorageAccess())
        ) {
            startRelocation(pendingMode)
        }
    }

    return ModelStorageSettingsWiring(
        uiState = uiState,
        onRelocateToExternal = { startRelocation(ModelStorageMode.EXTERNAL_DOWNLOADS) },
        onRelocateToInternal = { startRelocation(ModelStorageMode.INTERNAL_APP_PRIVATE) },
        onRequestAllFilesAccess = {
            runCatching {
                context.startActivity(ModelStorageLocationStore.manageAllFilesAccessIntent(context))
            }.onFailure { error ->
                uiState = snapshotUiState(
                    statusMessage = error.message ?: error.javaClass.simpleName,
                    statusIsError = true
                )
            }
        }
    )
}
