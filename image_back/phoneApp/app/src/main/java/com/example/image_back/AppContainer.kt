package com.example.image_back

import android.content.Context
import com.example.image_back.data.OperationRepository
import com.example.image_back.data.local.AppDatabase
import com.example.image_back.data.media.BackupStatusRepository
import com.example.image_back.data.media.FingerprintService
import com.example.image_back.data.media.MediaStoreSource
import com.example.image_back.data.media.OnlineMediaSessions
import com.example.image_back.data.remote.ApiClient
import com.example.image_back.data.settings.SettingsStore
import com.example.image_back.domain.LocalOperationState
import com.example.image_back.transfer.UploadEngine
import com.example.image_back.transfer.UploadForegroundService
import com.example.image_back.transfer.RestoreEngine
import com.example.image_back.transfer.RestoreForegroundService
import com.example.image_back.transfer.SystemGalleryPublisher
import com.example.image_back.ui.components.buildMediaImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Manual dependency graph shared by the activity-scoped view models and service. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: AppDatabase = AppDatabase.open(appContext)
    val json = ApiClient.defaultJson()
    val settingsStore = SettingsStore(appContext)
    val api = ApiClient(json = json)
    val mediaSource = MediaStoreSource(appContext)
    val imageLoader by lazy { buildMediaImageLoader(appContext) }
    val fingerprintService = FingerprintService(appContext, database.fingerprintDao(), mediaSource)
    val statusRepository = BackupStatusRepository(database.statusCacheDao(), api, settingsStore, json)
    val operationRepository = OperationRepository(database, settingsStore, json)
    val uploadEngine = UploadEngine(
        appContext,
        database,
        api,
        settingsStore,
        operationRepository,
        mediaSource,
    )
    val onlineMediaSessions = OnlineMediaSessions(appContext)
    val restoreEngine = RestoreEngine(
        appContext,
        database,
        api,
        settingsStore,
        SystemGalleryPublisher(appContext),
    )

    /** Incremented after server settings are saved or cleared. */
    val settingsRevision = MutableStateFlow(0)

    fun notifySettingsChanged() {
        settingsRevision.value += 1
        appScope.launch(Dispatchers.IO) {
            onlineMediaSessions.clear()
            restoreEngine.cancelTasksNotForCurrentServer()
        }
    }

    fun startUploads() {
        UploadForegroundService.start(appContext)
    }

    fun startRestores() {
        RestoreForegroundService.start(appContext)
    }

    /**
     * Activity onStart hook. A process that came back after a system kill has
     * no serviceAvailable flag; active tasks become PAUSED_SYSTEM briefly and
     * are then automatically resumed, while a manual PAUSED_USER is untouched.
     */
    fun onAppForeground() {
        appScope.launch {
            restoreEngine.prepareAfterProcessStart()
            val profile = try {
                settingsStore.currentProfile()
            } catch (_: Exception) {
                null
            }
            if (profile != null && restoreEngine.hasRunnableFor(profile.baseUrl)) startRestores()
        }
        appScope.launch {
            if (!uploadEngine.serviceAvailable) {
                operationRepository.markAllActiveSystemPaused()
                val base = settingsStore.currentBaseUrl() ?: return@launch
                if (operationRepository.hasSystemPaused(base)) {
                    operationRepository.resumeSystemPaused(base)
                    startUploads()
                }
            } else {
                val profile = try {
                    settingsStore.currentProfile()
                } catch (_: Exception) {
                    null
                }
                if (profile != null && operationRepository.hasRunnable(profile.baseUrl)) {
                    startUploads()
                }
            }
        }
    }

    suspend fun resumeOperation(localId: String) {
        val op = operationRepository.get(localId)?.operation ?: return
        val state = LocalOperationState.valueOf(op.localState)
        if (state != LocalOperationState.PAUSED_USER && state != LocalOperationState.PAUSED_SYSTEM) return
        uploadEngine.allowResume(localId)
        operationRepository.clearError(localId)
        operationRepository.setLocalState(localId, LocalOperationState.UPLOADING)
        startUploads()
    }
}
