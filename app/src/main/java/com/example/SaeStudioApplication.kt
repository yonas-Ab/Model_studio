package com.example

import android.app.Application
import com.example.data.db.SaeDatabase
import com.example.data.db.SaeRepository
import com.example.data.prefs.AppPreferencesStore
import com.example.engine.DeviceResourceMonitor
import com.example.engine.InferenceCoordinator
import com.example.engine.ModelDownloadManager
import com.example.engine.ModelImporter
import com.example.security.ApiKeyManager
import com.example.server.SaeHttpServer
import com.example.service.SaeRuntimeService
import com.sae.llama.LlamaEngine
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SaeStudioApplication : Application() {

    private val appExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    lateinit var database: SaeDatabase
        private set
    lateinit var repository: SaeRepository
        private set
    lateinit var prefsStore: AppPreferencesStore
        private set
    lateinit var apiKeyManager: ApiKeyManager
        private set
    lateinit var resourceMonitor: DeviceResourceMonitor
        private set
    lateinit var llamaEngine: LlamaEngine
        private set
    lateinit var coordinator: InferenceCoordinator
        private set
    lateinit var modelImporter: ModelImporter
        private set
    lateinit var downloadManager: ModelDownloadManager
        private set
    lateinit var httpServer: SaeHttpServer
        private set

    override fun onCreate() {
        super.onCreate()
        runCatching { SaeRuntimeService.ensureChannels(this) }

        database = SaeDatabase.getInstance(this)
        repository = SaeRepository(database, this)
        prefsStore = AppPreferencesStore(this)
        apiKeyManager = ApiKeyManager(this)
        resourceMonitor = DeviceResourceMonitor(this)
        llamaEngine = LlamaEngine(this)
        coordinator = InferenceCoordinator(this, llamaEngine, repository, prefsStore, resourceMonitor)
        modelImporter = ModelImporter(this, repository)
        downloadManager = ModelDownloadManager(this, repository)
        httpServer = SaeHttpServer(coordinator, repository, prefsStore, apiKeyManager)

        appScope.launch {
            runCatching { repository.verifyModelFilesOnDisk() }
            runCatching { coordinator.refreshSystemDiagnostics() }
            // Mark any previously interrupted DOWNLOADING records as PAUSED so user can resume cleanly
            runCatching {
                val downloads = repository.getAllDownloadsOnce()
                for (dl in downloads) {
                    if (dl.status == "DOWNLOADING" || dl.status == "QUEUED") {
                        repository.upsertDownload(dl.copy(status = "PAUSED"))
                    }
                }
            }
        }
    }
}
