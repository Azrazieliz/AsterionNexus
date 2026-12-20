package com.ailm.android.runtime.ai

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.workers.ModelDownloadWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import org.json.JSONObject

class LocalAiManager(
    context: Context,
    database: LocalDatabase,
    scope: CoroutineScope,
) {
    private val runtimeScope = scope
    private val appContext = context.applicationContext
    private val activeModelDownloads = ConcurrentHashMap.newKeySet<String>()
    private val repository = LocalAiRepository(database)
    private val settingsManager = LocalAiSettingsManager(repository)
    private val hardwareDetector = LocalAiHardwareDetector(appContext)
    private val backendManager = LocalAiBackendManager()
    private val providerPackageManager = RuntimeProviderPackageManager(
        context = appContext,
        repository = repository,
        backendManager = backendManager,
        modelResolver = { modelId, version ->
            if (version.isBlank()) repository.getModel(modelId) else repository.getModel(modelId, version)
        },
    )
    private val resourceManager = LocalAiResourceManager(
        hardwareProvider = { hardwareDetector.detectProfile() },
        settingsProvider = { settingsManager.getSettings() },
    )
    private val validationService = LocalAiValidationService(repository, backendManager, resourceManager)
    private val runtimeGateway = DefaultLocalAiRuntimeGateway(
        validationService = validationService,
    )
    private val modelRegistry = LocalAiModelRegistry(repository)
    private val packageInspector = ModelPackageInspector()
    private val runtimeSelector = LocalAiRuntimeSelector(
        hardwareProvider = { hardwareDetector.detectProfile() },
    )
    private val backendSelector = LocalAiBackendSelector(backendManager)
    private val resultValidator = LocalAiResultValidator()
    private val executionQueue = LocalAiExecutionQueue(
        repository = repository,
        settingsProvider = { settingsManager.getSettings() },
    )
    private val modelCache = LocalAiModelCache(repository)
    private val executionCache = LocalAiExecutionCache(appContext, modelCache, resultValidator) { id, version ->
        repository.getModel(id, version)
    }
    private val sessionCache = LocalAiSessionCache(modelCache)
    private val executionHistory = LocalAiExecutionHistory(repository)
    private val progressManager = LocalAiProgressManager(executionQueue, executionHistory)
    private val retryManager = LocalAiRetryManager { settingsManager.getSettings() }
    private val memoryManager = LocalAiMemoryManager(
        hardwareProvider = { hardwareDetector.detectProfile() },
        settingsProvider = { settingsManager.getSettings() },
        cacheBytesProvider = modelCache::totalBytes,
    )
    private val executionPlanner = LocalAiExecutionPlanner(
        modelsForTask = modelRegistry::compatibleInstalledModels,
        packageBlocker = ::packageBlocker,
        hardwareProvider = { hardwareDetector.detectProfile() },
        memoryStateProvider = memoryManager::currentState,
        concurrentTaskProvider = { repository.listTasks(limit = 200).count { it.status == "running" } },
        availableBackendsProvider = backendManager::snapshotBackends,
    )
    private val modelLifetimeManager = LocalAiModelLifetimeManager(
        sessionCache = sessionCache,
        hardwareProvider = { hardwareDetector.detectProfile() },
        memoryStateProvider = memoryManager::currentState,
        scope = runtimeScope,
    )
    private val runtimeHealthMonitor = LocalAiRuntimeHealthMonitor(repository)
    private val taskDispatcher = LocalAiTaskDispatcher(
        queue = executionQueue,
        repository = repository,
        backendManager = backendManager,
        runtimeSelector = runtimeSelector,
        backendSelector = backendSelector,
        runtimeGateway = runtimeGateway,
        validationService = validationService,
        resultValidator = resultValidator,
        progressManager = progressManager,
        retryManager = retryManager,
        executionHistory = executionHistory,
        executionCache = executionCache,
        sessionCache = sessionCache,
        memoryManager = memoryManager,
        modelLifetimeManager = modelLifetimeManager,
        runtimeHealthMonitor = runtimeHealthMonitor,
        settingsProvider = { settingsManager.getSettings() },
    )
    private val queueOwnerControl = Any()
    private val executionScheduler = LocalAiExecutionScheduler(
        queue = executionQueue,
        dispatcher = taskDispatcher,
        settingsProvider = { settingsManager.getSettings() },
        scope = scope,
    )

    @Volatile
    private var initialized = false

    private val bundledTaggerInstall = BundledModelInstallGate()
    fun bundledArtworkTaggerState():String=bundledTaggerInstall.state
    internal val modelSetup get() = bundledTaggerInstall.publication
    @Volatile var modelSetupProblem: String = ""
        private set

    fun initialize() {
        if (initialized) {
            return
        }
        synchronized(this) {
            if (initialized) {
                return
            }
            recoverInterruptedLocalImports()
            bootstrapNativeBackends()
            providerPackageManager.discover()
            bootstrapAssetCapabilities()
            settingsManager.getSettings()
            val savedQueuePause = queueOwnerPreferences().all[QUEUE_OWNER_PAUSE]
            executionScheduler.start(initialOwnerPause = savedQueuePause != null && savedQueuePause != false)
            initialized = true
            runCatching { retireInstalledQwenModels() }.onFailure {
                Log.w(TAG, "Could not retire one or more legacy Qwen model records", it)
            }
            // Never unpack or import a 300+ MB model during startup. A
            // first-frame gallery handoff explicitly schedules this later.
        }
    }

    /** Defer model extraction until the gallery has actually become visible. */
    /** Install only the release-bundled, reference-tested OCR graph package.
     * User-installed models remain untouched. Called from the book worker. */
    @Synchronized
    fun ensureBundledBookOcr(): Boolean {
        ensureInitialized()
        val id = "asterion-ppocrv5-cjk"
        val version = "5.0.1"
        if (modelTaskExecutionReadiness(id, version, "ocr")["ready"] == true) return true
        val asset = "bundled_ppocrv5_cjk.zip"
        if (appContext.assets.list("")?.contains(asset) != true) return false
        val dir = File(appContext.filesDir, "bundled-model-staging").apply { mkdirs() }
        val staged = File(dir, asset)
        val part = File(dir, "$asset.part")
        return try {
            part.delete()
            appContext.assets.open(asset).use { input ->
                part.outputStream().use { output -> input.copyTo(output) }
            }
            check(part.length() > 1_000_000L)
            staged.delete()
            check(part.renameTo(staged))
            val result = importLocalModel(mapOf("model_id" to id, "version" to version,
                "display_name" to "PP-OCRv5 CJK mobile", "source_path" to staged.absolutePath,
                "source_uri" to "apk-assets://$asset"))
            result["ok"] == true && modelTaskExecutionReadiness(id, version, "ocr")["ready"] == true
        } catch (e: Exception) {
            Log.w(TAG, "Bundled book OCR unavailable", e)
            false
        } finally {
            part.delete()
            staged.delete()
        }
    }

    fun requestBundledArtworkTaggerInstallation(): Boolean {
        if (!initialized) return false
        val repair = bundledTaggerInstall.state == "ready" &&
            repository.getModel(BUNDLED_TAGGER_ID, BUNDLED_TAGGER_VERSION)?.let {
                it.sourceUri == BUNDLED_TAGGER_URI && !modelArtifactsPresent(it)
            } != false
        if (!bundledTaggerInstall.begin(android.os.SystemClock.elapsedRealtime(), repair)) return false
        runtimeScope.launch(Dispatchers.IO) {
            runCatching { bootstrapBundledArtworkTagger() }.onFailure {
                modelSetupProblem = it.message.orEmpty().ifBlank { "Bundled classifier setup failed. Check storage." }
                bundledTaggerInstall.finish("failed", android.os.SystemClock.elapsedRealtime())
                Log.e(TAG, "Bundled visual model setup will retry after cooldown", it)
            }
        }
        return true
    }

    /**
     * Alternate release embeds the real ONNX weights plus their exact label
     * order. Install them into app-private persistent model storage once,
     * without replacing any existing user model or blocking the Gallery UI.
     */
    private fun bootstrapBundledArtworkTagger() {
        val existing = repository.getModel(BUNDLED_TAGGER_ID, BUNDLED_TAGGER_VERSION)
        if (existing != null) {
            val ready = modelTaskExecutionReadiness(BUNDLED_TAGGER_ID, BUNDLED_TAGGER_VERSION, "tag_prediction")
            when (BundledModelInstallGate.existing(ready["ready"] == true,
                existing.sourceUri == BUNDLED_TAGGER_URI, ready["provider_unavailable"] == true)) {
                BundledModelInstallGate.Existing.PREPARED -> {
                    bundledTaggerInstall.finish("ready", android.os.SystemClock.elapsedRealtime())
                    return
                }
                BundledModelInstallGate.Existing.KEEP_OTHER_MODEL -> {
                    modelSetupProblem = "The installed classifier was preserved. " +
                        ready["message"]?.toString().orEmpty().ifBlank { "Check its files and dependencies." }
                    bundledTaggerInstall.finish("unavailable", android.os.SystemClock.elapsedRealtime())
                    return
                }
                BundledModelInstallGate.Existing.WAIT_FOR_PROVIDER -> {
                    modelSetupProblem = "Bundled classifier files are installed. No compatible local provider is available yet."
                    bundledTaggerInstall.finish("failed", android.os.SystemClock.elapsedRealtime())
                    return
                }
                BundledModelInstallGate.Existing.REPAIR_BUNDLED_FILES -> Unit
            }
        }
        if (appContext.assets.list("")?.contains(BUNDLED_TAGGER_ASSET) != true) {
            modelSetupProblem = "This build has no bundled artwork classifier."
            bundledTaggerInstall.finish("unavailable", android.os.SystemClock.elapsedRealtime())
            Log.w("AsterionBundledTagger", "Alternate bundled model asset is missing")
            return
        }
        val stagingDir = File(appContext.filesDir, "bundled-model-staging").apply { mkdirs() }
        val staged = File(stagingDir, "bundled_wd_vit_v3_3_0_1.zip")
        val temporary = File(stagingDir, "$BUNDLED_TAGGER_ASSET.part")
        try {
            appContext.assets.open(BUNDLED_TAGGER_ASSET).use { input ->
                temporary.outputStream().use { output -> input.copyTo(output) }
            }
            check(temporary.isFile && temporary.length() > 300_000_000L) { "Bundled visual model is truncated" }
            check(!staged.exists() || staged.delete()) { "Bundled model staging could not be replaced" }
            check(temporary.renameTo(staged)) { "Bundled model staging could not be finalized" }
            val installed = importLocalModel(mapOf(
                "model_id" to BUNDLED_TAGGER_ID,
                "version" to BUNDLED_TAGGER_VERSION,
                "display_name" to "WD ViT v3 specialist artwork classifier",
                "source_path" to staged.absolutePath,
                "source_uri" to BUNDLED_TAGGER_URI,
            ))
            check(installed["ok"] == true) { "Bundled visual model import failed: ${installed["message"]}" }
            val readiness = modelTaskExecutionReadiness(BUNDLED_TAGGER_ID, BUNDLED_TAGGER_VERSION, "tag_prediction")
            check(readiness["ready"] == true) {
                "Bundled visual model not execution ready: ${readiness["message"]}"
            }
            bundledTaggerInstall.finish("ready", android.os.SystemClock.elapsedRealtime())
            Log.i("AsterionBundledTagger", "Installed and registered WD ViT v3 for native Fusion tagging")
        } finally {
            temporary.delete()
            staged.delete()
        }
    }

    fun executionChain(): Map<String, Any> {
        return mapOf(
            "entrypoint" to "StandaloneRuntime",
            "manager" to "LocalAiManager",
            "chain" to listOf(
                "StandaloneRuntime",
                "LocalAiManager",
                "LocalAiExecutionScheduler",
                "LocalAiExecutionQueue",
                "LocalAiRuntimeSelector",
                "LocalAiBackendSelector",
                "LocalAiTaskDispatcher",
                "LocalAiResultValidator",
                "LocalAiExecutionCache",
                "LocalAiRepository",
                "Caller",
            ),
            "module4_components" to mapOf(
                "ai_manager" to "LocalAiManager",
                "repository" to "LocalAiRepository",
                "schema" to "LocalAiSchema",
                "runtime_gateway" to "DefaultLocalAiRuntimeGateway",
                "backend_registry" to "LocalAiBackendManager",
                "queue" to "LocalAiExecutionQueue",
                "cache" to "LocalAiModelCache",
                "settings_manager" to "LocalAiSettingsManager",
                "hardware_detector" to "LocalAiHardwareDetector",
                "resource_manager" to "LocalAiResourceManager",
                "validation_service" to "LocalAiValidationService",
            ),
            "module5_components" to mapOf(
                "execution_scheduler" to "LocalAiExecutionScheduler",
                "task_dispatcher" to "LocalAiTaskDispatcher",
                "runtime_selector" to "LocalAiRuntimeSelector",
                "backend_selector" to "LocalAiBackendSelector",
                "execution_session" to "AiExecutionSessionRecord",
                "progress_manager" to "LocalAiProgressManager",
                "retry_manager" to "LocalAiRetryManager",
                "result_validator" to "LocalAiResultValidator",
                "execution_history" to "LocalAiExecutionHistory",
                "model_lifetime_manager" to "LocalAiModelLifetimeManager",
                "memory_manager" to "LocalAiMemoryManager",
                "execution_cache" to "LocalAiExecutionCache",
                "session_cache" to "LocalAiSessionCache",
                "runtime_health_monitor" to "LocalAiRuntimeHealthMonitor",
                "model_registry" to "LocalAiModelRegistry",
                "execution_planner" to "LocalAiExecutionPlanner",
            ),
        )
    }

    fun overview(): Map<String, Any> {
        ensureInitialized()
        val available = repository.listModels(installedOnly = false).size
        val installed = repository.listModels(installedOnly = true).size
        val tasks = repository.listTasks(limit = 500)
        val cacheBytes = repository.totalCacheBytes()
        val plugins = repository.listPlugins().size
        val capabilities = repository.listCapabilities().size
        return mapOf(
            "status" to "ok",
            "available_models" to available,
            "installed_models" to installed,
            "queue_pending" to tasks.count { it.status == "pending" },
            "queue_running" to tasks.count { it.status == "running" },
            "queue_paused" to tasks.count { it.status == "paused" },
            "queue_failed" to tasks.count { it.status == "failed" },
            "cache_bytes" to cacheBytes,
            "plugins" to plugins,
            "capabilities" to capabilities,
            "backends" to backendManager.listBackends(),
            "execution_sessions" to repository.listExecutionSessions(limit = 500).size,
            "runtime_health_samples" to repository.listRuntimeHealthSnapshots(limit = 200).size,
            "execution_chain" to executionChain(),
        )
    }

    fun detectHardwareProfile(): Map<String, Any> {
        ensureInitialized()
        val profile = hardwareDetector.detectProfile()
        repository.saveHardwareProfile(profile)
        return profile.toMap()
    }

    fun latestHardwareProfile(): Map<String, Any> {
        ensureInitialized()
        val profile = repository.latestHardwareProfile() ?: hardwareDetector.detectProfile()
        return profile.toMap()
    }

    fun getSettings(): Map<String, Any> {
        ensureInitialized()
        return settingsManager.getSettings().toMap()
    }

    fun updateSettings(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return settingsManager.updateSettings(payload).toMap()
    }

    fun listBackends(): List<Map<String, Any>> {
        ensureInitialized()
        return backendManager.listBackends()
    }

    fun taskExecutionReadiness(
        taskTypes: List<String>,
        imageInputTasks: Set<String> = emptySet(),
    ): Map<String, Any> {
        ensureInitialized()
        val normalizedTasks = taskTypes
            .map(AiTaskTypes::normalize)
            .filter(AiTaskTypes::isExecutionTask)
            .distinct()
        val normalizedImageInputTasks = imageInputTasks.map(AiTaskTypes::normalize).toSet()
        val providers = backendManager.snapshotProviders(availableOnly = true)

        val taskPlans = normalizedTasks.associateWith { taskType ->
            val candidates = modelRegistry.compatibleInstalledModels(taskType)
                .filter { packageBlocker(it) == null }
                .filter { model ->
                    taskType !in normalizedImageInputTasks || modelSupportsImageInput(model, taskType)
                }
            val selected = candidates.firstNotNullOfOrNull { model ->
                val runtimes = providers
                    .filter { provider ->
                        provider.supportsModel(model) &&
                            taskType in provider.queryCapabilities().supportedTasks.map(AiTaskTypes::normalize)
                    }
                    .map { it.runtimeId }
                    .distinct()
                if (runtimes.isEmpty()) null else model to runtimes
            }
            mapOf(
                "ready" to (selected != null),
                "model_id" to (selected?.first?.modelId ?: ""),
                "version" to (selected?.first?.version ?: ""),
                "runtime_candidates" to (selected?.second ?: emptyList<String>()),
            )
        }
        val missing = normalizedTasks.filter { taskPlans[it]?.get("ready") != true }
        return mapOf(
            "ready" to missing.isEmpty(),
            "tasks" to taskPlans,
            "ready_tasks" to normalizedTasks.filterNot(missing::contains),
            "missing_tasks" to missing,
        )
    }

    fun modelTaskExecutionReadiness(
        modelId: String,
        version: String,
        taskType: String,
    ): Map<String, Any> {
        ensureInitialized()
        val normalizedTask = AiTaskTypes.normalize(taskType)
        val model = if (version.isBlank()) repository.getModel(modelId) else repository.getModel(modelId, version)
        if (model == null || !model.installed) {
            return mapOf(
                "ready" to false,
                "model_id" to modelId,
                "version" to version,
                "task_type" to normalizedTask,
                "runtime_candidates" to emptyList<String>(),
            )
        }
        val issue = packageBlocker(model) ?: if (!AiTaskTypes.isExecutionTask(normalizedTask) ||
            !AiModelTaskSupport.supports(model, normalizedTask)) "Package does not support $normalizedTask." else null
        if (issue != null) {
            return mapOf(
                "ready" to false, "model_id" to model.modelId, "version" to model.version,
                "task_type" to normalizedTask, "runtime_candidates" to emptyList<String>(), "message" to issue,
            )
        }
        val runtimes = backendManager.snapshotProviders(availableOnly = true)
            .filter { provider ->
                provider.supportsModel(model) &&
                    normalizedTask in provider.queryCapabilities().supportedTasks.map(AiTaskTypes::normalize)
            }
            .map { it.runtimeId }
            .distinct()
        return mapOf(
            "ready" to runtimes.isNotEmpty(),
            "model_id" to model.modelId,
            "version" to model.version,
            "task_type" to normalizedTask,
            "runtime_candidates" to runtimes,
            "provider_unavailable" to runtimes.isEmpty(),
            "message" to if (runtimes.isEmpty()) "No available provider supports $normalizedTask." else "",
        )
    }

    private fun modelArtifactsPresent(model: AiModelDescriptor) =
        LocalModelEligibility.artifactProblem(model) == null

    private fun packageBlocker(model: AiModelDescriptor): String? {
        if (isRetiredQwen(model)) return "This model is retired."
        val installed = if (model.dependencies.isEmpty()) emptyList()
            else repository.listModels(installedOnly = true).filterNot(::isRetiredQwen)
        return LocalModelEligibility.packageProblem(model, installed)
    }

    private data class SelectionPlan(
        val tasks: Map<String, List<String>> = emptyMap(),
        val reason: String = "",
    )

    /** No inference, downloads, or activation. Intersect live providers with
     * actual package capabilities instead of trusting a manifest ready flag. */
    private fun selectionPlan(model: AiModelDescriptor): SelectionPlan {
        packageBlocker(model)?.let { return SelectionPlan(reason = it) }
        val errors = validationService.validateModelDescriptor(model).issues.filter { it.severity == "error" }
        if (errors.isNotEmpty()) return SelectionPlan(reason = errors.joinToString { it.message.ifBlank { it.code } })
        val providers = backendManager.snapshotProviders(availableOnly = true)
            .filter { it.supportsModel(model) }.associate { it.runtimeId to it.queryCapabilities().supportedTasks }
        val tasks = LocalModelEligibility.runtimeTasks(model, providers)
        if (tasks.isEmpty()) {
            val required = (model.supportedRuntimes + model.requiredRuntime).filter(String::isNotBlank)
                .distinct().joinToString().ifBlank { "compatible runtime" }
            return SelectionPlan(reason = "No available $required provider supports these tasks on this device.")
        }
        return SelectionPlan(tasks)
    }

    fun installedModelChoices(): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listModels(installedOnly = true).filterNot(::isRetiredQwen).map { model ->
            val plan = try {
                selectionPlan(model)
            } catch (error: Exception) {
                SelectionPlan(reason = error.message.orEmpty().ifBlank { "Could not check runtime dependencies." })
            }
            val latest = repository.latestVerification(model.modelId, model.version)
            val verified = LocalModelEligibility.currentVerification(model, latest)
            val failure = latest?.takeIf { it.createdAtMs >= model.updatedAtMs && it.status == "failed" }
            val reason = when {
                plan.reason.isNotBlank() -> plan.reason
                expectedInstalledArtifactHash(model).isBlank() -> "Re-import the original package to verify its artifact hash."
                failure != null -> failure.errorMessage.ifBlank { "Verification failed. Check the package and verify again." }
                !verified -> "Verify the installed files before assigning this model."
                else -> ""
            }
            model.toMap() + mapOf(
                "verified" to verified, "readiness_message" to reason,
                "ready_tasks" to if (verified) plan.tasks.keys.toList() else emptyList<String>(),
                "can_verify" to (plan.tasks.isNotEmpty() && expectedInstalledArtifactHash(model).isNotBlank()),
            )
        }
    }

    private fun modelSupportsImageInput(model: AiModelDescriptor, taskType: String): Boolean {
        val contracts = model.metadata["inference_contracts"] as? Map<*, *> ?: return false
        val contract = contracts[AiTaskTypes.normalize(taskType)] as? Map<*, *> ?: return false
        val inputs = contract["inputs"] as? List<*> ?: emptyList<Any>()
        if (inputs.any { raw ->
                val input = raw as? Map<*, *> ?: return@any false
                input["source"]?.toString()?.equals("image", ignoreCase = true) == true
            }
        ) {
            return true
        }
        return (contract["image_preprocessing"] as? Map<*, *>)?.get("enabled") == true
    }

    fun discoverRuntimeProviderPackages(): List<Map<String, Any>> {
        ensureInitialized()
        return providerPackageManager.discover().map(RuntimeProviderPackageResult::toMap)
    }

    fun installRuntimeProviderPackage(packagePath: String): Map<String, Any> {
        ensureInitialized()
        return providerPackageManager.install(File(packagePath)).toMap()
    }

    fun updateRuntimeProviderPackage(packagePath: String): Map<String, Any> {
        ensureInitialized()
        return providerPackageManager.update(File(packagePath)).toMap()
    }

    fun removeRuntimeProviderPackage(providerId: String): Map<String, Any> {
        ensureInitialized()
        return providerPackageManager.remove(providerId).toMap()
    }

    fun setRuntimeProviderPackageEnabled(providerId: String, enabled: Boolean): Map<String, Any> {
        ensureInitialized()
        return providerPackageManager.setEnabled(providerId, enabled).toMap()
    }

    fun runtimeProviderPackageHealth(): List<Map<String, Any>> {
        ensureInitialized()
        return providerPackageManager.health()
    }

    fun registerAvailableModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val descriptor = payloadToModelDescriptor(
            payload = payload,
            installed = false,
            installState = payload["install_state"]?.toString()?.ifBlank { "available" } ?: "available",
            installPath = "",
        )
        if (isRetiredQwen(descriptor)) return mapOf(
            "ok" to false, "status" to "unsupported",
            "message" to "Qwen models are retired from Asterion Core.",
        )
        val validation = validationService.validateModelDescriptor(descriptor)
        if (!validation.valid) {
            return mapOf(
                "ok" to false,
                "status" to "incompatible",
                "message" to "Model descriptor is invalid",
                "validation" to validation.toMap(),
            )
        }

        repository.upsertModel(descriptor)
        return mapOf(
            "ok" to true,
            "model" to descriptor.toMap(),
            "validation" to validation.toMap(),
        )
    }

    private fun isRetiredQwen(model: AiModelDescriptor): Boolean =
        model.modelId.contains("qwen", ignoreCase = true) ||
            model.displayName.contains("qwen", ignoreCase = true)

    /** Deactivate legacy Qwen records. Never delete model bytes or user files
     * as a side effect of navigation, startup, or a routine Core upgrade.
     * Data removal remains a separate explicit user action. */
    private fun retireInstalledQwenModels() {
        repository.listModels(installedOnly = true).filter(::isRetiredQwen).forEach { model ->
            repository.setModelInstallState(
                modelId = model.modelId, version = model.version,
                installed = false, installState = "retired", installPath = model.installPath,
            )
        }
    }

    fun listAvailableModels(): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listModels(installedOnly = false).filterNot(::isRetiredQwen).map { it.toMap() }
    }

    internal fun bundledCoreFallbackRecord(): Map<String, Any>? {
        ensureInitialized()
        return repository.getModel(BUNDLED_TAGGER_ID, BUNDLED_TAGGER_VERSION)
            ?.takeIf(::modelArtifactsPresent)?.toMap()
    }

    fun listInstalledModels(): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listModels(installedOnly = true).filterNot(::isRetiredQwen).map { it.toMap() }
    }

    fun importLocalModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        if (modelId.contains("qwen", ignoreCase = true)) return mapOf(
            "ok" to false, "status" to "unsupported",
            "message" to "Qwen has been retired from Asterion Core.",
        )
        val version = payload["version"]?.toString()?.trim().orEmpty().ifBlank { "1.0.0" }
        val sourcePath = payload["source_path"]?.toString()?.trim().orEmpty()
        if (modelId.isBlank() || sourcePath.isBlank()) {
            return mapOf(
                "ok" to false,
                "message" to "model_id and source_path are required",
            )
        }

        val sourceFile = File(sourcePath)
        if (!sourceFile.exists()) {
            return mapOf(
                "ok" to false,
                "message" to "Model package source does not exist: $sourcePath",
            )
        }

        val installId = payload["install_id"]?.toString()?.trim().orEmpty()
            .ifBlank { UUID.randomUUID().toString() }
        val now = System.currentTimeMillis()
        val existingRun = repository.getInstallRun(installId)
        val expectedHash = payload["hash_sha256"]?.toString()?.trim().orEmpty().lowercase()
        val installAction = payload["install_action"]?.toString()?.trim().orEmpty().ifBlank { "local_import" }
        val sourceUri = payload["source_uri"]?.toString()?.trim().orEmpty().ifBlank { sourcePath }

        repository.upsertInstallRun(
            AiInstallRunRecord(
                installId = installId,
                modelId = modelId,
                version = version,
                action = installAction,
                sourceUri = sourceUri,
                expectedHash = expectedHash,
                actualHash = "",
                status = "running",
                details = payload,
                retryCount = existingRun?.retryCount ?: 0,
                createdAtMs = existingRun?.createdAtMs ?: now,
                startedAtMs = now,
                finishedAtMs = 0L,
                errorMessage = "",
            ),
        )

        val extractionDirectory = File(appContext.filesDir, "model-packages/$installId")
        // SAF documents are already copied to app-private staging. Only this exact
        // staging directory is eligible for a zero-copy move; arbitrary user files
        // are never moved or removed.
        val stagingRoot = File(appContext.filesDir, "document-imports/models").canonicalFile
        val ownedStaging = payload["app_owned_staging"] == true &&
            sourceFile.canonicalFile.parentFile == stagingRoot
        val rawArtifact = sourceFile.isFile &&
            sourceFile.extension.lowercase() in setOf("onnx", "tflite", "lite", "gguf")
        val result = runCatching {
            val hintedHash = payload["source_transfer_sha256"]?.toString()?.trim()?.lowercase().orEmpty()
            val packageHash = if (sourceFile.isFile) {
                if (ownedStaging && hintedHash.matches(Regex("[0-9a-f]{64}"))) hintedHash
                else sha256Hex(sourceFile)
            } else ""
            if (expectedHash.isNotBlank() && sourceFile.isFile && !packageHash.equals(expectedHash, ignoreCase = true)) {
                val details = mapOf(
                    "source_path" to sourcePath,
                    "size_bytes" to sourceFile.length(),
                )
                repository.updateInstallRun(
                    installId = installId,
                    status = "failed",
                    actualHash = packageHash,
                    details = details,
                    errorMessage = "SHA-256 mismatch",
                    retryCount = 0,
                    startedAtMs = now,
                    finishedAtMs = System.currentTimeMillis(),
                )
                return@runCatching mapOf(
                    "ok" to false,
                    "message" to "SHA-256 mismatch",
                    "install_id" to installId,
                    "expected_hash" to expectedHash,
                    "actual_hash" to packageHash,
                )
            }

            // The old single-file path pointed into document-imports/, which the
            // caller deleted immediately after registering the model. Persist raw
            // artifacts inside model-packages/ before inspection instead.
            var inspectionSource = sourceFile
            if (rawArtifact) {
                require(!extractionDirectory.exists()) { "Model installation path already exists." }
                require(extractionDirectory.mkdirs()) { "Unable to prepare permanent model folder." }
                val target = File(extractionDirectory, sourceFile.name)
                if (!(ownedStaging && sourceFile.renameTo(target))) {
                    sourceFile.copyTo(target, overwrite = false)
                }
                inspectionSource = target
            } else if (ownedStaging && sourceFile.isDirectory) {
                // Both locations are under filesDir; a rename normally avoids an
                // additional full copy of a multi-gigabyte cloud model folder.
                if (!extractionDirectory.exists() && sourceFile.renameTo(extractionDirectory)) {
                    inspectionSource = extractionDirectory
                }
            }
            val inspection = packageInspector.inspect(inspectionSource, extractionDirectory, modelIdHint = modelId)
            if (!inspection.valid) {
                val issueSummary = inspection.issues.joinToString("; ") { "${it.code}: ${it.message}" }
                val errorMessage = "Model package inspection failed: $issueSummary"
                repository.updateInstallRun(
                    installId = installId,
                    status = "failed",
                    actualHash = packageHash,
                    details = inspection.toMap(),
                    errorMessage = errorMessage,
                    retryCount = 0,
                    startedAtMs = now,
                    finishedAtMs = System.currentTimeMillis(),
                )
                return@runCatching mapOf(
                    "ok" to false,
                    "status" to "rejected",
                    "message" to "Model package cannot be executed from its distributed files",
                    "inspection" to inspection.toMap(),
                    "error" to errorMessage,
                )
            }

            val primary = inspection.artifact ?: throw IllegalStateException("No executable artifact found in package")
            val sizeBytes = primary.length()
            // A raw artifact's bytes were already hashed during SAF transfer,
            // or directly before the local copy; don't reread gigabytes.
            val artifactHash = if (rawArtifact && packageHash.isNotBlank()) packageHash else sha256Hex(primary)
            val computedHash = artifactHash
            val inspectedMetadata = payload["metadata"].toStringMap() + inspection.metadata + mapOf(
                "package_source_path" to sourcePath,
                "package_hash_sha256" to packageHash,
                "artifact_hash_sha256" to artifactHash,
            )

            // Record artifact path and dependencies so runtimes can load auxiliary files.
            val artifactFiles = listOf(primary.absolutePath)
            val dependencyPaths = emptyList<String>()

            val descriptor = payloadToModelDescriptor(
                payload = payload + mapOf(
                    "version" to version,
                    "size_bytes" to sizeBytes,
                    "hash_sha256" to computedHash,
                    "source_uri" to sourceUri,
                    "source_path" to primary.absolutePath,
                    "required_runtime" to inspection.runtime,
                    "supported_runtimes" to listOf(inspection.runtime),
                    "supported_tasks" to inspection.supportedTasks,
                    "metadata" to inspectedMetadata + mapOf("artifact_files" to artifactFiles),
                    "dependencies" to dependencyPaths,
                ),
                installed = true,
                installState = "installed",
                installPath = primary.absolutePath,
            )

            val validation = validationService.validateModelDescriptor(descriptor)
            val executionReadinessBlocked =
                inspection.metadata["execution_readiness"].toStringMap()["ready"] == false
            val blockingValidationIssues = validation.issues.filter { issue ->
                issue.severity == "error" &&
                    !(executionReadinessBlocked && issue.code == "inference_contract_invalid")
            }
            if (blockingValidationIssues.isNotEmpty()) {
                val reason = blockingValidationIssues.joinToString(" | ") { issue ->
                    "descriptor_validation_failed:${issue.code}:${issue.message}"
                }
                repository.updateInstallRun(
                    installId = installId,
                    status = "failed",
                    actualHash = computedHash,
                    details = validation.toMap(),
                    errorMessage = reason.ifBlank { "Model descriptor validation failed" },
                    retryCount = 0,
                    startedAtMs = now,
                    finishedAtMs = System.currentTimeMillis(),
                )
                return@runCatching mapOf(
                    "ok" to false,
                    "status" to "rejected",
                    "message" to reason.ifBlank { "Model package validation failed" },
                    "validation" to validation.toMap(),
                )
            }

            fun publishReceipt(): Boolean {
                registerModelCapabilities(descriptor, inspection)
                return repository.updateInstallRun(
                    installId = installId,
                    status = "succeeded",
                    actualHash = computedHash,
                    details = mapOf(
                        "source_path" to sourcePath,
                        "artifact_path" to primary.absolutePath,
                        "size_bytes" to sizeBytes,
                        "package" to inspection.toMap(),
                        "imported_at_ms" to System.currentTimeMillis(),
                    ),
                    errorMessage = "",
                    retryCount = 0,
                    startedAtMs = now,
                    finishedAtMs = System.currentTimeMillis(),
                )
            }
            if (installAction == "download" && payload[LocalModelEligibility.REGISTERED_DOWNLOAD_ID] == installId) {
                check(repository.publishRegisteredModelInstall(installId, descriptor, ::publishReceipt)) {
                    "The model download selection changed before installation."
                }
            } else {
                repository.upsertModel(descriptor)
                publishReceipt()
            }

            // Local import is storage + registration only. Do not enqueue model work here:
            // execution/benchmarking must happen only after explicit readiness verification/activation.
            mapOf(
                "ok" to true,
                "install_id" to installId,
                "model" to descriptor.toMap(),
            )
        }.getOrElse { error ->
            repository.updateInstallRun(
                installId = installId,
                status = "failed",
                actualHash = "",
                details = mapOf("source_path" to sourcePath),
                errorMessage = error.message ?: error.javaClass.simpleName,
                retryCount = 0,
                startedAtMs = now,
                finishedAtMs = System.currentTimeMillis(),
            )
            mapOf(
                "ok" to false,
                "install_id" to installId,
                "message" to (error.message ?: error.javaClass.simpleName),
            )
        }

        if (result["ok"] != true) {
            extractionDirectory.deleteRecursively()
        }
        return result
    }

    fun registerModelDownload(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val version = payload["version"]?.toString()?.trim().orEmpty().ifBlank { "1.0.0" }
        val sourceUri = payload["source_uri"]?.toString()?.trim().orEmpty()
        val expectedHash = payload["hash_sha256"]?.toString()?.trim().orEmpty().lowercase()
        if (modelId.isBlank()) {
            return mapOf("ok" to false, "message" to "model_id is required")
        }
        if (Uri.parse(sourceUri).scheme?.lowercase() != "https") {
            return mapOf("ok" to false, "message" to "source_uri must be a direct HTTPS model package URL")
        }
        if (!expectedHash.matches(Regex("[0-9a-f]{64}"))) {
            return mapOf("ok" to false, "message" to "hash_sha256 must be the expected 64-character SHA-256 for the package")
        }

        val installId = UUID.randomUUID().toString()
        val binding = LocalModelEligibility.REGISTERED_DOWNLOAD_ID
        val descriptor = payloadToModelDescriptor(
            payload = payload + mapOf(
                "version" to version,
                "metadata" to (payload["metadata"].toStringMap() + (binding to installId)),
            ),
            installed = false,
            installState = "queued",
            installPath = "",
        )
        val validation = validationService.validateModelDescriptor(descriptor)
        if (!validation.valid) {
            return mapOf(
                "ok" to false,
                "status" to "incompatible",
                "message" to "Model descriptor validation failed",
                "validation" to validation.toMap(),
            )
        }

        val now = System.currentTimeMillis()
        val run = AiInstallRunRecord(
            installId = installId, modelId = modelId, version = version, action = "download",
            sourceUri = sourceUri, expectedHash = expectedHash, actualHash = "", status = "registered",
            details = payload + (binding to installId), retryCount = 0, createdAtMs = now,
            startedAtMs = 0L, finishedAtMs = 0L, errorMessage = "",
        )
        repository.registerModelDownload(descriptor, run)
        val admission = scheduleRegisteredModelDownload(run)
        if (admission == DownloadSchedule.UNCONFIRMED) {
            // Recover on this process without waiting for another launch;
            // the deferred setup worker also covers process death here.
            runtimeScope.launch(Dispatchers.IO) {
                for (waitMs in listOf(1_000L, 3_000L, 10_000L)) {
                    delay(waitMs)
                    val current = repository.getInstallRun(installId)
                    if (current?.status != "registered" ||
                        !LocalModelEligibility.currentDownloadRequest(repository.getModel(modelId, version), current)) break
                    if (scheduleRegisteredModelDownload(current) != DownloadSchedule.UNCONFIRMED) break
                }
            }
        }
        return mapOf(
            "ok" to (admission != DownloadSchedule.SUPERSEDED),
            "install_id" to installId,
            "status" to when (admission) {
                DownloadSchedule.QUEUED -> "queued"
                DownloadSchedule.UNCONFIRMED -> "registered"
                DownloadSchedule.SUPERSEDED -> "registration_superseded"
            },
            "message" to when (admission) {
                DownloadSchedule.QUEUED -> "Android confirmed the model download."
                DownloadSchedule.UNCONFIRMED -> "Model download recorded. Android has not confirmed scheduling yet."
                DownloadSchedule.SUPERSEDED -> "The model download selection changed."
            },
            "model" to descriptor.toMap(),
        )
    }

    internal fun recoverRegisteredModelDownloads(): Boolean {
        ensureInitialized()
        var allScheduled = true
        for (run in repository.registeredModelDownloads()) {
            if (scheduleRegisteredModelDownload(run) == DownloadSchedule.UNCONFIRMED) allScheduled = false
        }
        return allScheduled
    }

    private enum class DownloadSchedule { QUEUED, UNCONFIRMED, SUPERSEDED }

    private fun scheduleRegisteredModelDownload(run: AiInstallRunRecord): DownloadSchedule {
        fun stillRegistered(): Boolean {
            val current = repository.getInstallRun(run.installId) ?: return false
            return current.status == "registered" &&
                LocalModelEligibility.currentDownloadRequest(repository.getModel(run.modelId, run.version), current)
        }
        if (!stillRegistered()) return DownloadSchedule.SUPERSEDED
        try {
            val manager = WorkManager.getInstance(appContext)
            val name = "ailm.model.download.${run.installId}"
            val exactTag = "ailm_model_download:${run.installId}"
            fun confirmed(includeFinished: Boolean = false) =
                manager.getWorkInfosForUniqueWork(name).get(5L, TimeUnit.SECONDS).any {
                    exactTag in it.tags && (it.state in setOf(
                        WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED) ||
                        (includeFinished && it.state == WorkInfo.State.SUCCEEDED))
                }
            if (confirmed()) return DownloadSchedule.QUEUED
            if (!stillRegistered()) return DownloadSchedule.SUPERSEDED
            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf(ModelDownloadWorker.INSTALL_ID_KEY to run.installId))
                .addTag("ailm_model_download")
                .addTag(exactTag)
                .build()
            manager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).result.get(5L, TimeUnit.SECONDS)
            // KEEP may have retained a concurrent scheduler's exact request.
            // Neither a failed read nor the enqueue acknowledgment alone is proof.
            return when {
                confirmed(includeFinished = true) -> DownloadSchedule.QUEUED
                !stillRegistered() -> DownloadSchedule.SUPERSEDED
                else -> DownloadSchedule.UNCONFIRMED
            }
        } catch (failure: Exception) {
            val cause = (failure as? java.util.concurrent.ExecutionException)?.cause ?: failure
            if (cause is CancellationException) throw cause
            if (cause is InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Model download scheduling interrupted").apply { initCause(cause) }
            }
            Log.w(TAG, "Registered model download scheduling remains unconfirmed: ${failure.javaClass.simpleName}")
            return DownloadSchedule.UNCONFIRMED
        }
    }

    private fun requireModelTransferActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException("Model download interrupted")
    }

    private fun downloadPackage(run: AiInstallRunRecord): File {
        requireModelTransferActive()
        val sourceUri = Uri.parse(run.sourceUri)
        require(sourceUri.scheme?.lowercase() == "https") { "Model downloads require an HTTPS source URI" }
        val extension = sourceUri.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.matches(Regex("[a-z0-9]{1,16}")) }
            ?: throw IllegalArgumentException("Model download URL must identify a package file extension")
        val downloadsDirectory = File(appContext.filesDir, "model-downloads").apply { mkdirs() }
        val target = File(downloadsDirectory, "${run.installId}.$extension")
        val temporary = File(downloadsDirectory, "${run.installId}.$extension.part")
        temporary.delete()

        val connection = (URL(run.sourceUri).openConnection() as? HttpURLConnection)
            ?: throw IOException("Model download URL is not an HTTP connection")
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.requestMethod = "GET"
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IOException("Model download failed with HTTP $responseCode")
            }
            connection.inputStream.use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        requireModelTransferActive()
                        val count = input.read(buffer)
                        requireModelTransferActive()
                        if (count < 0) break
                        if (count == 0) throw IOException("Model package stream stalled.")
                        output.write(buffer, 0, count)
                    }
                }
            }
            requireModelTransferActive()
            target.delete()
            if (!temporary.renameTo(target)) {
                throw IOException("Could not finalize downloaded model package")
            }
            return target
        } finally {
            temporary.delete()
            connection.disconnect()
        }
    }

    private fun ownsDownloadInstallPath(installId: String, path: String): Boolean? {
        if (path.isBlank()) return false
        return try {
            val root = File(appContext.filesDir, "model-packages").canonicalFile
            val installation = File(root, installId).canonicalFile
            installation.parentFile == root && installation.name == installId &&
                File(path).canonicalPath.startsWith(installation.path + File.separator)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun downloadRegisteredModel(installId: String): Map<String, Any> {
        ensureInitialized()
        // Android can replace a stopped worker before its blocking network
        // read unwinds. Only one delivery may touch this install's .part file
        // or extraction directory; unrelated installs remain independent.
        if (!activeModelDownloads.add(installId)) return mapOf(
            "ok" to false, "status" to "previous_download_finishing", "retryable" to true,
            "message" to "Waiting for the previous attempt for this exact model download to finish.",
        )
        return try {
            downloadRegisteredModelOwned(installId)
        } finally {
            activeModelDownloads.remove(installId)
        }
    }

    private fun downloadRegisteredModelOwned(installId: String): Map<String, Any> {
        requireModelTransferActive()
        val run = repository.getInstallRun(installId)
            ?: return mapOf("ok" to false, "message" to "Model download run was not found", "retryable" to false)
        if (run.action != "download") {
            return mapOf("ok" to false, "message" to "Install run is not a model download", "retryable" to false)
        }

        val installed = repository.getModel(run.modelId, run.version)
        val ownsInstalledPath = if (installed?.installed == true)
            ownsDownloadInstallPath(run.installId, installed.installPath) else false
        if (run.status == "succeeded") {
            // Android can retry after the exact package and journal were
            // committed but before the worker delivered Result.success().
            // Re-importing the raw file under this same ID rejects the existing
            // directory, and the importer's cleanup could delete that model.
            if (installed != null && ownsInstalledPath == true && LocalModelEligibility.currentDownloadReceipt(installed, run) &&
                modelArtifactsPresent(installed) &&
                repository.getModel(run.modelId, run.version) == installed && repository.getInstallRun(installId) == run) {
                return mapOf("ok" to true, "status" to "already_installed", "install_id" to run.installId,
                    "model" to installed.toMap())
            }
            return mapOf("ok" to false, "status" to "installed_receipt_unconfirmed", "retryable" to false,
                "message" to "This download already finished. Check the current installed model before retrying.")
        }
        // Older versions could register the package before finishing the
        // install journal. Never reopen or delete that published directory.
        if (ownsInstalledPath != false) return mapOf(
            "ok" to false, "status" to "installed_receipt_unconfirmed", "retryable" to false,
            "message" to "The installed files were retained. Check the exact model in Models before retrying.",
        )

        // Old Android requests already enqueued before this binding was
        // introduced retain their existing behavior. Newly admitted requests
        // cannot download into a replacement registration with the same label.
        val binding = run.details[LocalModelEligibility.REGISTERED_DOWNLOAD_ID]
        fun superseded() = mapOf("ok" to false, "status" to "registration_superseded", "retryable" to false,
            "message" to "The model download selection changed. The previous request was not installed.")
        fun stillSelected(): Boolean {
            val model = repository.getModel(run.modelId, run.version)
            if (binding != null)
                return binding == run.installId && LocalModelEligibility.currentDownloadRequest(model, run)
            // Legacy jobs may still run only while their unbound queued
            // selection is current. They cannot overwrite a newer bound one.
            return model != null && !model.installed && model.installState == "queued" &&
                model.metadata[LocalModelEligibility.REGISTERED_DOWNLOAD_ID] == null &&
                model.sourceUri == run.sourceUri && model.hashSha256 == run.expectedHash
        }
        if (!stillSelected()) return superseded()
        return runCatching {
            val downloaded = downloadPackage(run)
            requireModelTransferActive()
            if (!stillSelected()) return@runCatching superseded()
            importLocalModel(
                run.details + mapOf(
                    "install_id" to run.installId,
                    "install_action" to "download",
                    "source_uri" to run.sourceUri,
                    "source_path" to downloaded.absolutePath,
                    "hash_sha256" to run.expectedHash,
                ),
            )
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            requireModelTransferActive()
            repository.updateInstallRun(
                installId = run.installId,
                status = "failed",
                actualHash = "",
                details = run.details + mapOf("source_uri" to run.sourceUri),
                errorMessage = error.message ?: error.javaClass.simpleName,
                retryCount = run.retryCount + 1,
                startedAtMs = System.currentTimeMillis(),
                finishedAtMs = System.currentTimeMillis(),
            )
            mapOf(
                "ok" to false,
                "message" to (error.message ?: error.javaClass.simpleName),
                "retryable" to (error is IOException),
            )
        }
    }

    fun removeModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        if (modelId.isBlank()) {
            return mapOf("ok" to false, "message" to "model_id is required")
        }
        val version = payload["version"]?.toString()?.trim().orEmpty()
        val deleteFile = payload["delete_file"].toBooleanValue(defaultValue = false)

        val target = if (version.isBlank()) {
            repository.listModels(installedOnly = true)
                .filter { it.modelId == modelId }
                .maxWithOrNull(compareBy<AiModelDescriptor> { it.version })
        } else {
            repository.getModel(modelId, version)
        }

        if (target == null) {
            return mapOf("ok" to false, "message" to "Model not found")
        }

        if (deleteFile && target.installPath.isNotBlank()) {
            runCatching {
                val file = File(target.installPath)
                if (file.exists() && file.isFile) {
                    file.delete()
                }
            }.onFailure {
                Log.w(TAG, "Failed to delete model file: ${target.installPath}", it)
            }
        }

        repository.setModelInstallState(
            modelId = target.modelId,
            version = target.version,
            installed = false,
            installState = "removed",
            installPath = "",
        )

        val cacheEntries = modelCache.listEntries(limit = 500).filter { it.modelId == target.modelId }
        cacheEntries.forEach { modelCacheEntry ->
            repository.removeCacheEntry(modelCacheEntry.cacheKey)
        }

        return mapOf(
            "ok" to true,
            "model_id" to target.modelId,
            "version" to target.version,
            "cache_entries_removed" to cacheEntries.size,
            "file_deleted" to deleteFile,
        )
    }

    fun verifyInstalledModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val version = payload["version"]?.toString()?.trim().orEmpty()
        if (modelId.isBlank() || version.isBlank()) {
            return mapOf(
                "ok" to false,
                "message" to "model_id and version are required",
            )
        }

        val report = try {
            validationService.validateInstalledModel(modelId, version)
        } catch (error: Exception) {
            AiValidationReport(false, listOf(AiValidationIssue("artifact_unreadable",
                error.message.orEmpty().ifBlank { "Unable to read the installed files. Check read access." })))
        }
        val status = if (report.valid) "succeeded" else "failed"
        val failureMessage = report.issues
            .filter { it.severity == "error" }
            .joinToString(" | ") { issue -> "${issue.code}: ${issue.message}" }
            .ifBlank { if (report.valid) "" else "Verification failed" }
        val now = System.currentTimeMillis()
        val installId = UUID.randomUUID().toString()
        repository.upsertInstallRun(
            AiInstallRunRecord(
                installId = installId,
                modelId = modelId,
                version = version,
                action = "verify",
                sourceUri = "",
                expectedHash = "",
                actualHash = "",
                status = status,
                details = report.toMap(),
                retryCount = 0,
                createdAtMs = now,
                startedAtMs = now,
                finishedAtMs = now,
                errorMessage = failureMessage,
            ),
        )

        return mapOf(
            "ok" to report.valid,
            "status" to status,
            "install_id" to installId,
            "message" to failureMessage,
            "validation" to report.toMap(),
        )
    }

    fun activateInstalledModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val version = payload["version"]?.toString()?.trim().orEmpty()
        val taskType = AiTaskTypes.normalize(payload["task_type"]?.toString()?.trim().orEmpty())
        if (modelId.isBlank() || version.isBlank()) {
            return mapOf("ok" to false, "status" to "invalid", "message" to "model_id and version are required")
        }

        val model = repository.getModel(modelId, version)
            ?: return mapOf("ok" to false, "status" to "not_found", "message" to "Model $modelId@$version is not registered")

        val plan = selectionPlan(model)
        if (plan.tasks.isEmpty() || (taskType.isNotBlank() && taskType !in plan.tasks) ||
            expectedInstalledArtifactHash(model).isBlank()) {
            return mapOf("ok" to false, "status" to "not_ready",
                "message" to plan.reason.ifBlank {
                    if (expectedInstalledArtifactHash(model).isBlank()) "Re-import the original package to verify the artifact."
                    else "No compatible provider for task '$taskType'."
                })
        }

        val verification = verifyInstalledModel(mapOf("model_id" to modelId, "version" to version))
        if (verification["ok"] != true) {
            return verification + ("status" to "verification_failed")
        }

        if (repository.getModel(modelId, version) != model) {
            return mapOf("ok" to false, "status" to "changed",
                "message" to "The installed package changed during verification. Refresh and verify again.")
        }

        val suffix = if (taskType.isBlank()) "" else ".$taskType"
        val settings = settingsManager.getSettings().toMap().toMutableMap().apply {
            this["active_model_id$suffix"] = model.modelId
            this["active_model_version$suffix"] = model.version
        }

        return mapOf(
            "ok" to true,
            "status" to "selected",
            "activation_scope" to "session",
            "runtime_initialized" to false,
            "model_id" to model.modelId,
            "version" to model.version,
            "task_type" to taskType,
            "settings" to settings,
            "validation" to (verification["validation"] ?: emptyMap<String, Any>()),
        )
    }

    fun detectModelUpdates(): List<Map<String, Any>> {
        ensureInitialized()
        val all = repository.listModels(installedOnly = null)
        val byModelId = all.groupBy { it.modelId }
        val updates = mutableListOf<Map<String, Any>>()

        byModelId.forEach { (modelId, versions) ->
            val installedVersions = versions.filter { it.installed }
            if (installedVersions.isEmpty()) {
                return@forEach
            }
            val availableVersions = versions
            if (availableVersions.isEmpty()) {
                return@forEach
            }
            val installedLatest = installedVersions.maxWithOrNull { a, b -> compareVersions(a.version, b.version) } ?: return@forEach
            val availableLatest = availableVersions.maxWithOrNull { a, b -> compareVersions(a.version, b.version) } ?: return@forEach
            if (compareVersions(availableLatest.version, installedLatest.version) > 0) {
                updates += mapOf(
                    "model_id" to modelId,
                    "installed_version" to installedLatest.version,
                    "latest_version" to availableLatest.version,
                    "installed" to installedLatest.toMap(),
                    "latest" to availableLatest.toMap(),
                )
            }
        }

        return updates.sortedBy { it["model_id"]?.toString() }
    }

    fun enqueueTask(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val taskType = AiTaskTypes.normalize(payload["task_type"]?.toString()?.trim().orEmpty().ifBlank { "custom" })
        val requestedModelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val requestedVersion = payload["version"]?.toString()?.trim().orEmpty()
        val executionPlan = if (AiTaskTypes.isExecutionTask(taskType)) {
            executionPlanner.plan(taskType, requestedModelId, requestedVersion)
        } else {
            null
        }
        if (AiTaskTypes.isExecutionTask(taskType) && executionPlan?.model == null) {
            return mapOf(
                "ok" to false,
                "status" to "incompatible",
                "task_type" to taskType,
                "message" to "No installed ONNX or TensorFlow Lite model is compatible with '$taskType'",
            )
        }
        val modelId = executionPlan?.model?.modelId ?: requestedModelId
        val version = executionPlan?.model?.version ?: requestedVersion
        val runtimeHint = executionPlan?.runtimeCandidates?.firstOrNull().orEmpty()
        val priority = (payload["priority"] as? Number)?.toInt() ?: 0
        val maxRetries = (payload["max_retries"] as? Number)?.toInt() ?: settingsManager.getSettings().maxQueueRetries
        val timeoutMs = (payload["timeout_ms"] as? Number)?.toLong() ?: settingsManager.getSettings().defaultTaskTimeoutMs
        val dependencyTaskIds = ((payload["dependency_task_ids"] as? List<*>)
            ?: (payload["depends_on"] as? List<*>))
            ?.mapNotNull { it?.toString()?.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        val taskPayload = ((payload["payload"] as? Map<*, *>)?.toStringKeyMap() ?: payload) +
            (executionPlan?.let { mapOf("execution_plan" to it.toMap()) } ?: emptyMap())

        val task = executionScheduler.enqueue(
            taskType = taskType,
            modelId = modelId,
            version = version,
            runtimeHint = runtimeHint,
            priority = priority,
            maxRetries = maxRetries,
            timeoutMs = timeoutMs,
            dependencyTaskIds = dependencyTaskIds,
            payload = taskPayload,
        )
        return task.toMap()
    }

    /** A search pins one existing, installed pair scorer across every page. */
    internal fun artworkRanker(): LocalAiExecutionPlanner.Plan {
        ensureInitialized()
        val plan = executionPlanner.plan("text_reranking")
        val model = plan.model
        check(model != null && model.hashSha256.isNotBlank()) {
            "Description search needs an installed text-pair reranker. Use tags or by-image search instead."
        }
        val contract = ModelInferenceContract.resolve(model,"text_reranking")
        check(contract.inputs.any { it.source=="text_ids" } && contract.confidence.type=="identity") {
            "The installed model cannot score independent text pairs."
        }
        return plan
    }

    internal fun rankArtwork(
        plan: LocalAiExecutionPlanner.Plan, query: String, candidates: List<Map<String,Any>>,
        stillCurrent: () -> Boolean,
    ): List<Map<String,Any>> {
        val model = requireNotNull(plan.model)
        fun checkModel() = check(repository.getModel(model.modelId,model.version)?.let {
            it.installed && it.hashSha256==model.hashSha256 && it.updatedAtMs==model.updatedAtMs
        } == true) { "Ranking model changed. Refresh the search." }
        checkModel()
        val payload = mapOf("query" to query,"candidates" to candidates,
            "model_sha256" to model.hashSha256,"ranking_contract" to ArtworkPairRanking.SCHEMA)
        val admitted = ArtworkPairRanking.documents(payload)
        val timeout = 60_000L
        val task = executionScheduler.enqueue(
            taskType = "text_reranking", modelId = model.modelId, version = model.version,
            runtimeHint = plan.runtimeCandidates.firstOrNull().orEmpty().ifBlank { model.requiredRuntime },
            priority = 20, maxRetries = 0, timeoutMs = timeout, payload = payload,
        )
        val finished = awaitTaskTerminalState(task.taskId,timeout+TASK_SETTLE_WINDOW_MS,stillCurrent)
            ?: error("Description ranking interrupted. Retry with the current filters.")
        checkModel()
        check(finished.status=="succeeded" && finished.result["ranking_contract"]==ArtworkPairRanking.SCHEMA) {
            "Description ranking did not finish. Check model readiness or narrow the filters."
        }
        val matches = extractSemanticMatches(finished.result)
        check(matches.size==admitted.size && matches.map { it["image_id"].toIntOrNullValue() }.toSet()==admitted.map { it.id }.toSet()) {
            "The description model did not return every compared artwork."
        }
        return matches
    }

    fun semanticSearch(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val rawCandidates = (payload["candidates"] as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.toStringKeyMap() }
            ?.filter { candidate -> candidate["image_id"]?.toIntOrNullValue() != null }
            ?: emptyList()
        if (rawCandidates.isEmpty()) {
            return mapOf(
                "ok" to true,
                "status" to "succeeded",
                "matches" to emptyList<Map<String, Any>>(),
                "result" to mapOf("matches" to emptyList<Map<String, Any>>()),
                "message" to "No candidates were provided for semantic ranking",
            )
        }

        val topKDefault = minOf(200, rawCandidates.size)
        val topK = payload["top_k"].toIntValue(defaultValue = topKDefault)
            .coerceIn(1, rawCandidates.size)
        val timeoutMs = payload["timeout_ms"].toLongValue(defaultValue = DEFAULT_SEMANTIC_TIMEOUT_MS)
            .coerceIn(1_000L, 60_000L)

        val plan = executionPlanner.plan("similarity_search")
        val model = plan.model ?: return mapOf(
            "ok" to false,
            "status" to "incompatible",
            "matches" to emptyList<Map<String, Any>>(),
            "result" to mapOf("matches" to emptyList<Map<String, Any>>()),
            "message" to "No installed ONNX or TensorFlow Lite model is compatible with similarity_search",
        )
        val taskPayload = linkedMapOf<String, Any>(
            "query" to payload["query"]?.toString().orEmpty(),
            "candidates" to rawCandidates,
            "top_k" to topK,
        )
        val queryEmbedding = (payload["query_embedding"] as? List<*>)
            ?.mapNotNull { it.toDoubleOrNullValue() }
            ?: emptyList()
        if (queryEmbedding.isNotEmpty()) {
            taskPayload["query_embedding"] = queryEmbedding
            taskPayload["candidate_embeddings"] = rawCandidates.flatMap { candidate ->
                (candidate["embedding"] as? List<*>)?.mapNotNull { it.toDoubleOrNullValue() }.orEmpty()
            }
        }
        // Never read a cached result from the old query-only decoder.
        taskPayload["similarity_contract_revision"] = 2

        val task = executionScheduler.enqueue(
            taskType = "similarity_search",
            modelId = model.modelId,
            version = model.version,
            runtimeHint = plan.runtimeCandidates.firstOrNull().orEmpty().ifBlank { model.requiredRuntime },
            priority = 20,
            maxRetries = 0,
            timeoutMs = timeoutMs,
            payload = taskPayload,
        )

        val completedTask = awaitTaskTerminalState(task.taskId, timeoutMs + TASK_SETTLE_WINDOW_MS)
            ?: return mapOf(
                "ok" to false,
                "status" to "timeout",
                "task_id" to task.taskId,
                "matches" to emptyList<Map<String, Any>>(),
                "result" to mapOf("matches" to emptyList<Map<String, Any>>()),
                "message" to "Semantic search task timed out while waiting for completion",
            )

        val matches = extractSemanticMatches(completedTask.result).take(topK)
        val ok = completedTask.status == "succeeded"
        val fallbackMessage = if (ok) {
            "Semantic search completed"
        } else {
            completedTask.errorMessage.ifBlank { "Semantic search failed" }
        }
        val message = completedTask.result["message"]?.toString().orEmpty().ifBlank { fallbackMessage }

        return mapOf(
            "ok" to ok,
            "status" to completedTask.status,
            "task_id" to completedTask.taskId,
            "matches" to matches,
            "result" to mapOf("matches" to matches),
            "message" to message,
        )
    }

    fun runPipeline(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        if (payload["items"] is List<*>) {
            return runBatchPipeline(payload)
        }

        val normalizedTaskType = AiTaskTypes.normalize(
            payload["task_type"]?.toString()
                ?: payload["pipeline_type"]?.toString()
                ?: "",
        )
        if (normalizedTaskType.isBlank()) {
            return mapOf("ok" to false, "status" to "invalid", "message" to "task_type is required")
        }
        if (!AiTaskTypes.isExecutionTask(normalizedTaskType)) {
            return mapOf(
                "ok" to false,
                "status" to "unsupported",
                "message" to "task_type '$normalizedTaskType' is not supported by execution pipeline",
            )
        }

        val stages = resolvePipelineStages(normalizedTaskType, payload)
        if (stages.isEmpty()) {
            return mapOf(
                "ok" to false,
                "status" to "invalid",
                "message" to "No executable stages resolved for task_type '$normalizedTaskType'",
            )
        }

        val requestedModelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val requestedVersion = payload["version"]?.toString()?.trim().orEmpty()
        val priority = payload["priority"].toIntValue(defaultValue = DEFAULT_PIPELINE_PRIORITY)
        val maxRetries = payload["max_retries"].toIntValue(defaultValue = 1).coerceAtLeast(0)
        val timeoutMs = payload["timeout_ms"].toLongValue(defaultValue = DEFAULT_PIPELINE_STAGE_TIMEOUT_MS)
            .coerceIn(1_000L, 180_000L)
        val pipelineId = payload["pipeline_id"]?.toString()?.trim().orEmpty().ifBlank { UUID.randomUUID().toString() }

        return executePipelineStages(
            pipelineId = pipelineId,
            pipelineType = normalizedTaskType,
            payload = payload,
            stages = stages,
            requestedModelId = requestedModelId,
            requestedVersion = requestedVersion,
            priority = priority,
            maxRetries = maxRetries,
            timeoutMs = timeoutMs,
        )
    }

    fun runBatchPipeline(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val rawItems = (payload["items"] as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.toStringKeyMap() }
            ?: emptyList()
        if (rawItems.isEmpty()) {
            return mapOf("ok" to false, "status" to "invalid", "message" to "items are required for batch execution")
        }
        if (rawItems.size > MAX_BATCH_ITEMS) {
            return mapOf(
                "ok" to false,
                "status" to "invalid",
                "message" to "batch size ${rawItems.size} exceeds max $MAX_BATCH_ITEMS",
            )
        }

        val shared = payload.toMutableMap().apply { remove("items") }
        val results = mutableListOf<Map<String, Any>>()
        rawItems.forEachIndexed { index, item ->
            val merged = linkedMapOf<String, Any>()
            merged.putAll(shared)
            merged.putAll(item)
            merged.remove("items")
            if (merged["task_type"] == null && merged["pipeline_type"] == null) {
                val fallbackTaskType = payload["task_type"]?.toString()?.trim().orEmpty()
                    .ifBlank { payload["pipeline_type"]?.toString()?.trim().orEmpty() }
                if (fallbackTaskType.isNotBlank()) {
                    merged["task_type"] = fallbackTaskType
                }
            }

            val itemResult = runPipeline(merged)
            results += mapOf(
                "index" to index,
                "ok" to (itemResult["ok"] as? Boolean ?: false),
                "result" to itemResult,
            )
        }

        val succeeded = results.count { it["ok"] == true }
        val failed = results.size - succeeded
        return mapOf(
            "ok" to (failed == 0),
            "status" to if (failed == 0) "succeeded" else "partial",
            "batch_size" to results.size,
            "succeeded" to succeeded,
            "failed" to failed,
            "items" to results,
        )
    }

    fun executeKnowledgePack(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val merged = linkedMapOf<String, Any>()
        merged.putAll(payload)
        merged["task_type"] = "knowledge_pack_execution"
        return runPipeline(merged)
    }

    fun runMultiStagePipeline(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val stages = (payload["stages"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim() }
            ?.filter { it.isNotBlank() }
            ?.map(AiTaskTypes::normalize)
            ?.filter(AiTaskTypes::isExecutionTask)
            ?.distinct()
            ?: emptyList()
        if (stages.isEmpty()) {
            return mapOf("ok" to false, "status" to "invalid", "message" to "stages are required for multi-stage pipeline")
        }

        val pipelineType = payload["pipeline_type"]?.toString()?.trim().orEmpty()
            .ifBlank { payload["task_type"]?.toString()?.trim().orEmpty() }
            .ifBlank { "multi_stage" }
        val requestedModelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val requestedVersion = payload["version"]?.toString()?.trim().orEmpty()
        val priority = payload["priority"].toIntValue(defaultValue = DEFAULT_PIPELINE_PRIORITY)
        val maxRetries = payload["max_retries"].toIntValue(defaultValue = 1).coerceAtLeast(0)
        val timeoutMs = payload["timeout_ms"].toLongValue(defaultValue = DEFAULT_PIPELINE_STAGE_TIMEOUT_MS)
            .coerceIn(1_000L, 180_000L)
        val pipelineId = payload["pipeline_id"]?.toString()?.trim().orEmpty().ifBlank { UUID.randomUUID().toString() }

        return executePipelineStages(
            pipelineId = pipelineId,
            pipelineType = pipelineType,
            payload = payload,
            stages = stages,
            requestedModelId = requestedModelId,
            requestedVersion = requestedVersion,
            priority = priority,
            maxRetries = maxRetries,
            timeoutMs = timeoutMs,
        )
    }

    fun cancelActiveAutomationInference(beforeGeneration: Long) {
        NativeInferenceCancellation.cancelAutomation(beforeGeneration)
    }

    fun resetActiveAutomationInferenceCancellation() {
        // Each request owns fresh RunOptions; no cancelled flag can leak into
        // the next image or an independent selected-image request.
    }

    fun cancelTask(taskId: String): Boolean {
        ensureInitialized()
        return executionScheduler.cancelTask(taskId)
    }

    fun pauseTask(taskId: String): Boolean {
        ensureInitialized()
        return executionScheduler.pauseTask(taskId)
    }

    fun resumeTask(taskId: String): Boolean {
        ensureInitialized()
        return executionScheduler.resumeTask(taskId)
    }

    fun retryTask(taskId: String): Boolean {
        ensureInitialized()
        return executionScheduler.retryTask(taskId)
    }

    fun listTasks(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return executionScheduler.listTasks(limit).map { it.toMap() }
    }

    fun resumeQueue() {
        ensureInitialized()
        synchronized(queueOwnerControl) {
            retainQueueOwnerPause(false)
            executionScheduler.resume()
        }
    }

    internal fun wakeQueue() {
        ensureInitialized()
        executionScheduler.wake()
    }

    fun pauseQueueForAutomation() {
        ensureInitialized()
        executionScheduler.pauseForAutomation()
    }

    internal suspend fun awaitAutomationQueueIdle(timeoutMs: Long, keepWaiting: () -> Boolean): Boolean {
        ensureInitialized()
        return executionScheduler.awaitAutomationIdle(timeoutMs, keepWaiting)
    }

    fun resumeQueueAfterAutomation() {
        ensureInitialized()
        executionScheduler.resumeAfterAutomation()
    }

    fun pauseQueue() {
        ensureInitialized()
        synchronized(queueOwnerControl) {
            executionScheduler.pause()
            retainQueueOwnerPause(true)
        }
    }

    // Keep an owner control out of the model settings map: arbitrary
    // model options are replaced from snapshots and cannot own this pause.
    private fun queueOwnerPreferences() = appContext.getSharedPreferences(QUEUE_OWNER_CONTROL_PREFS, Context.MODE_PRIVATE)

    private fun retainQueueOwnerPause(paused: Boolean) {
        check(queueOwnerPreferences().edit().putBoolean(QUEUE_OWNER_PAUSE, paused).commit()) {
            "Could not retain AI queue control."
        }
    }

    fun listInstallRuns(limit: Int = 100): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listInstallRuns(limit).map { it.toMap() }
    }

    fun listExecutionSessions(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return executionHistory.listSessions(limit).map { it.toMap() }
    }

    fun listExecutionEvents(sessionId: String, limit: Int = 500): List<Map<String, Any>> {
        ensureInitialized()
        return executionHistory.listEvents(sessionId, limit).map { it.toMap() }
    }

    fun listRuntimeHealthSnapshots(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return runtimeHealthMonitor.listSnapshots(limit).map { it.toMap() }
    }

    fun registerPlugin(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val now = System.currentTimeMillis()
        val pluginId = payload["plugin_id"]?.toString()?.trim().orEmpty()
        if (pluginId.isBlank()) {
            return mapOf("ok" to false, "message" to "plugin_id is required")
        }
        val plugin = AiPluginDescriptor(
            pluginId = pluginId,
            version = payload["version"]?.toString()?.trim().orEmpty().ifBlank { "1.0.0" },
            displayName = payload["display_name"]?.toString()?.trim().orEmpty().ifBlank { pluginId },
            enabled = payload["enabled"].toBooleanValue(defaultValue = true),
            capabilities = (payload["capabilities"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList(),
            metadata = payload["metadata"].toStringMap(),
            registeredAtMs = (payload["registered_at_ms"] as? Number)?.toLong() ?: now,
            updatedAtMs = now,
        )
        repository.upsertPlugin(plugin)
        return mapOf("ok" to true, "plugin" to plugin.toMap())
    }

    fun listPlugins(enabledOnly: Boolean? = null): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listPlugins(enabledOnly).map { it.toMap() }
    }

    fun registerCapability(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val now = System.currentTimeMillis()
        val capabilityId = payload["capability_id"]?.toString()?.trim().orEmpty()
        if (capabilityId.isBlank()) {
            return mapOf("ok" to false, "message" to "capability_id is required")
        }
        val capability = AiCapabilityDescriptor(
            capabilityId = capabilityId,
            providerId = payload["provider_id"]?.toString()?.trim().orEmpty().ifBlank { "local_ai_manager" },
            capabilityType = payload["capability_type"]?.toString()?.trim().orEmpty().ifBlank { "generic" },
            status = payload["status"]?.toString()?.trim().orEmpty().ifBlank { "available" },
            metadata = payload["metadata"].toStringMap(),
            registeredAtMs = (payload["registered_at_ms"] as? Number)?.toLong() ?: now,
            updatedAtMs = now,
        )
        repository.upsertCapability(capability)
        return mapOf("ok" to true, "capability" to capability.toMap())
    }

    fun listCapabilities(providerId: String = ""): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listCapabilities(providerId.trim()).map { it.toMap() }
    }

    fun listCacheEntries(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return modelCache.listEntries(limit).map { it.toMap() }
    }

    fun upsertCacheEntry(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val cacheKey = payload["cache_key"]?.toString()?.trim().orEmpty()
        val artifactPath = payload["artifact_path"]?.toString()?.trim().orEmpty()
        val sizeBytes = (payload["size_bytes"] as? Number)?.toLong() ?: File(artifactPath).length()
        if (modelId.isBlank() || cacheKey.isBlank() || artifactPath.isBlank()) {
            return mapOf("ok" to false, "message" to "model_id, cache_key, and artifact_path are required")
        }

        modelCache.upsertEntry(
            modelId = modelId,
            cacheKey = cacheKey,
            artifactPath = artifactPath,
            sizeBytes = sizeBytes,
            pinned = payload["pinned"].toBooleanValue(defaultValue = false),
            metadata = payload["metadata"].toStringMap(),
        )
        return mapOf("ok" to true, "cache_key" to cacheKey)
    }

    fun pruneCache(): Map<String, Any> {
        ensureInitialized()
        val budget = resourceManager.computeCacheBudgetBytes()
        return modelCache.pruneToBudget(budget)
    }

    fun validateInfrastructure(): Map<String, Any> {
        ensureInitialized()
        val infrastructure = validationService.validateInfrastructureSnapshot()
        val installedReports = repository.listModels(installedOnly = true).map {
            val report = validationService.validateInstalledModel(it.modelId, it.version)
            mapOf(
                "model_id" to it.modelId,
                "version" to it.version,
                "valid" to report.valid,
                "issues" to report.issues.map { issue ->
                    mapOf(
                        "code" to issue.code,
                        "message" to issue.message,
                        "severity" to issue.severity,
                    )
                },
            )
        }
        val sessions = repository.listExecutionSessions(limit = 200)
        val runtimeHealth = repository.listRuntimeHealthSnapshots(limit = 200)

        return mapOf(
            "ok" to (infrastructure.valid && installedReports.none { (it["valid"] as? Boolean) == false }),
            "infrastructure" to infrastructure.toMap(),
            "models" to installedReports,
            "execution_history" to mapOf(
                "total_sessions" to sessions.size,
                "failed_sessions" to sessions.count { it.status == "failed" },
                "paused_sessions" to sessions.count { it.status == "paused" },
                "retry_scheduled_sessions" to sessions.count { it.status == "retry_scheduled" },
            ),
            "runtime_health" to mapOf(
                "samples" to runtimeHealth.size,
                "unhealthy_samples" to runtimeHealth.count { !it.healthy },
            ),
            "supported_execution_task_types" to AiTaskTypes.EXECUTION_TASKS.sorted(),
        )
    }

    private fun bootstrapAssetCapabilities() {
        runCatching {
            val modelCapabilities = loadAssetJson("model_manager_capabilities.json")
            if (modelCapabilities != null) {
                val supports = modelCapabilities.optJSONArray("supports")
                if (supports != null) {
                    for (i in 0 until supports.length()) {
                        val capability = supports.optString(i, "").trim()
                        if (capability.isBlank()) {
                            continue
                        }
                        repository.upsertCapability(
                            AiCapabilityDescriptor(
                                capabilityId = "asset.support.$capability",
                                providerId = "asset:model_manager_capabilities",
                                capabilityType = "model_support",
                                status = "available",
                                metadata = mapOf("value" to capability),
                                registeredAtMs = System.currentTimeMillis(),
                                updatedAtMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                }

                val operations = modelCapabilities.optJSONArray("operations")
                if (operations != null) {
                    for (i in 0 until operations.length()) {
                        val operation = operations.optString(i, "").trim()
                        if (operation.isBlank()) {
                            continue
                        }
                        repository.upsertCapability(
                            AiCapabilityDescriptor(
                                capabilityId = "asset.operation.$operation",
                                providerId = "asset:model_manager_capabilities",
                                capabilityType = "model_operation",
                                status = "available",
                                metadata = mapOf("value" to operation),
                                registeredAtMs = System.currentTimeMillis(),
                                updatedAtMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
            }

            val storageSupport = loadAssetJson("storage_support.json")
            if (storageSupport != null) {
                val providers = storageSupport.optJSONArray("android_storage")
                val implemented = storageSupport.optJSONArray("implemented_storage")
                    ?.let { values ->
                        buildSet {
                            for (i in 0 until values.length()) {
                                values.optString(i, "").trim().takeIf(String::isNotBlank)?.let(::add)
                            }
                        }
                    }
                    ?: emptySet()
                val integration = storageSupport.optString("integration", "adapter_only")
                    .trim()
                    .ifBlank { "adapter_only" }
                if (providers != null) {
                    for (i in 0 until providers.length()) {
                        val provider = providers.optString(i, "").trim()
                        if (provider.isBlank()) {
                            continue
                        }
                        repository.upsertCapability(
                            AiCapabilityDescriptor(
                                capabilityId = "asset.storage.$provider",
                                providerId = "asset:storage_support",
                                capabilityType = "storage_provider",
                                status = if (provider in implemented) "available" else integration,
                                metadata = mapOf(
                                    "value" to provider,
                                    "integration" to integration,
                                    "implemented" to (provider in implemented),
                                ),
                                registeredAtMs = System.currentTimeMillis(),
                                updatedAtMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to bootstrap AI capabilities from assets", it)
        }
    }

    private fun bootstrapNativeBackends() {
        val resolver: (String, String) -> AiModelDescriptor? = { modelId, version ->
            if (version.isBlank()) repository.getModel(modelId) else repository.getModel(modelId, version)
        }
        listOf(
            OnnxRuntimeBackend(resolver, appContext),
            TensorFlowLiteBackend(resolver, appContext),
        ).forEach { backend ->
            if (backendManager.snapshotBackends().none { it.runtimeId.equals(backend.runtimeId, ignoreCase = true) }) {
                backendManager.registerBackend(backend)
            }
        }
    }

    private fun executePipelineStages(
        pipelineId: String,
        pipelineType: String,
        payload: Map<String, Any>,
        stages: List<String>,
        requestedModelId: String,
        requestedVersion: String,
        priority: Int,
        maxRetries: Int,
        timeoutMs: Long,
    ): Map<String, Any> {
        val stageRecords = mutableListOf<Map<String, Any>>()
        val stageOutputs = linkedMapOf<String, Map<String, Any>>()
        val taskIds = mutableListOf<String>()
        val continueOnStageError = payload["continue_on_stage_error"].toBooleanValue(defaultValue = false)
        // Automation is strictly sequential and already runs on a WorkManager
        // IO thread. Dispatch through the real existing runtime immediately:
        // it must not sit in a potentially backlogged/dormant global scheduler.
        // Keep the persistent task journal and its atomic running transition.
        val inlineAutomation = payload["direct_automation_dispatch"] == true
        var dependencyTaskId = ""
        var finalStageModel: AiModelDescriptor? = null
        var succeededStageCount = 0

        stages.forEachIndexed { index, stageType ->
            val stagePlan = executionPlanner.plan(stageType, requestedModelId, requestedVersion)
            val stageModel = stagePlan.model
            if (stageModel == null) {
                val missing = mapOf(
                    "stage_type" to stageType,
                    "status" to "incompatible",
                    "message" to "No installed model is compatible with '$stageType'",
                )
                stageRecords += missing
                if (continueOnStageError) {
                    dependencyTaskId = ""
                    return@forEachIndexed
                }
                return mapOf(
                    "ok" to false,
                    "status" to "incompatible",
                    "pipeline_id" to pipelineId,
                    "pipeline_type" to pipelineType,
                    "task_ids" to taskIds,
                    "stages" to stageRecords,
                    "message" to missing["message"].toString(),
                )
            }
            val stageRuntimeHint = stagePlan.runtimeCandidates.firstOrNull().orEmpty()
                .ifBlank { stageModel.requiredRuntime }
            val stagePayload = buildStagePayload(
                payload = payload,
                pipelineId = pipelineId,
                pipelineType = pipelineType,
                stageType = stageType,
                stageIndex = index + 1,
                stageTotal = stages.size,
                stageOutputs = stageOutputs,
            )
            val task = if (inlineAutomation) {
                executionQueue.enqueueTask(
                    taskType = stageType,
                    modelId = stageModel.modelId,
                    version = stageModel.version,
                    runtimeHint = stageRuntimeHint,
                    priority = priority,
                    maxRetries = maxRetries,
                    timeoutMs = timeoutMs,
                    dependencyTaskIds = if (dependencyTaskId.isBlank()) emptyList() else listOf(dependencyTaskId),
                    payload = stagePayload,
                    inlineArtwork = true,
                )
            } else {
                executionScheduler.enqueue(
                    taskType = stageType,
                    modelId = stageModel.modelId,
                    version = stageModel.version,
                    runtimeHint = stageRuntimeHint,
                    priority = priority,
                    maxRetries = maxRetries,
                    timeoutMs = timeoutMs,
                    dependencyTaskIds = if (dependencyTaskId.isBlank()) emptyList() else listOf(dependencyTaskId),
                    payload = stagePayload,
                )
            }
            taskIds += task.taskId
            finalStageModel = stageModel

            if (inlineAutomation) {
                // The runtime gateway owns a per-request native deadline and
                // real ONNX termination. It cannot cancel an unrelated image.
                val directError = runCatching {
                    runBlocking { taskDispatcher.dispatch(task, inlineArtwork = true) }
                }.exceptionOrNull()
                if (directError is SQLiteException) throw directError
                if (directError != null) {
                    executionScheduler.cancelTask(task.taskId)
                    val message = "Direct model runtime failed: " +
                        (directError.message ?: directError.javaClass.simpleName)
                    Log.e(TAG, "Inline automation stage $stageType failed", directError)
                    stageRecords += mapOf(
                        "stage_type" to stageType, "task_id" to task.taskId,
                        "status" to "failed", "message" to message,
                    )
                    return mapOf(
                        "ok" to false, "status" to "failed",
                        "pipeline_id" to pipelineId, "pipeline_type" to pipelineType,
                        "task_ids" to taskIds, "stages" to stageRecords,
                        "message" to message,
                    )
                }
            }

            val completedTask = awaitTaskTerminalState(task.taskId, timeoutMs + TASK_SETTLE_WINDOW_MS)
            if (completedTask == null) {
                stageRecords += mapOf(
                    "stage_type" to stageType,
                    "task_id" to task.taskId,
                    "status" to "timeout",
                    "message" to "Model stage was not dispatched or did not complete before the timeout; queued task was cancelled for clean retry.",
                )
                return mapOf(
                    "ok" to false,
                    "status" to "timeout",
                    "pipeline_id" to pipelineId,
                    "pipeline_type" to pipelineType,
                    "task_ids" to taskIds,
                    "stages" to stageRecords,
                )
            }

            stageRecords += mapOf(
                "stage_type" to stageType,
                "task_id" to completedTask.taskId,
                "model_id" to stageModel.modelId,
                "model_version" to stageModel.version,
                "runtime_hint" to stageRuntimeHint,
                "status" to completedTask.status,
                "message" to completedTask.result["message"]?.toString().orEmpty().ifBlank {
                    completedTask.errorMessage.ifBlank { completedTask.status }
                },
            )

            if (completedTask.status != "succeeded") {
                if (continueOnStageError) {
                    dependencyTaskId = ""
                    return@forEachIndexed
                }
                return mapOf(
                    "ok" to false,
                    "status" to completedTask.status,
                    "pipeline_id" to pipelineId,
                    "pipeline_type" to pipelineType,
                    "task_ids" to taskIds,
                    "stages" to stageRecords,
                    "result" to completedTask.result,
                    "message" to completedTask.errorMessage.ifBlank { "Pipeline stage '$stageType' failed" },
                )
            }

            stageOutputs[stageType] = completedTask.result
            succeededStageCount += 1
            dependencyTaskId = completedTask.taskId
        }

        if (succeededStageCount == 0 || finalStageModel == null) {
            return mapOf(
                "ok" to false,
                "status" to "failed",
                "pipeline_id" to pipelineId,
                "pipeline_type" to pipelineType,
                "task_ids" to taskIds,
                "stages" to stageRecords,
                "message" to "No automation stage completed successfully",
            )
        }

        val finalStage = stages.lastOrNull { it in stageOutputs } ?: stageOutputs.keys.last()
        val finalStageOutput = stageOutputs[finalStage] ?: emptyMap()
        // Core owns its exact original/visual checkpoint and commits Fusion
        // separately. Do not overwrite the generic latest-result alias after
        // that Core request's approval could have been withdrawn.
        val cacheReceipt = if (com.ailm.android.runtime.CoreArtworkFallbackPolicy.TASK_AUTHORITY in payload)
            emptyMap() else persistPipelineOutputCache(
            pipelineId = pipelineId,
            pipelineType = pipelineType,
            model = checkNotNull(finalStageModel),
            payload = payload,
            stages = stageRecords,
            finalStageOutput = finalStageOutput,
        )
        val failedStages = stageRecords.filter { it["status"]?.toString() != "succeeded" }

        return mapOf(
            "ok" to true,
            "status" to if (failedStages.isEmpty()) "succeeded" else "partial",
            "pipeline_id" to pipelineId,
            "pipeline_type" to pipelineType,
            "task_ids" to taskIds,
            "stages" to stageRecords,
            "stage_outputs" to stageOutputs,
            "failed_stages" to failedStages,
            "result" to (finalStageOutput["result"] ?: finalStageOutput),
            "raw_result" to finalStageOutput,
            "cache" to cacheReceipt,
        )
    }

    private fun resolvePipelineStages(taskType: String, payload: Map<String, Any>): List<String> {
        val explicit = (payload["stages"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim() }
            ?.filter { it.isNotBlank() }
            ?.map { AiTaskTypes.normalize(it) }
            ?.filter { AiTaskTypes.isExecutionTask(it) }
            ?.distinct()
            ?: emptyList()
        if (explicit.isNotEmpty()) {
            return explicit
        }

        val defaults = when (taskType) {
            "ocr" -> listOf("metadata_extraction", "ocr")
            "captioning" -> listOf("metadata_extraction", "ocr", "captioning")
            "character_recognition" -> listOf("metadata_extraction", "ocr", "character_recognition")
            "series_recognition" -> listOf("metadata_extraction", "ocr", "series_recognition")
            "artist_recognition" -> listOf("metadata_extraction", "ocr", "artist_recognition")
            "tag_prediction" -> listOf("metadata_extraction", "ocr", "tag_prediction")
            "metadata_extraction" -> listOf("metadata_extraction")
            "prompt_generation" -> {
                listOf(
                    "metadata_extraction",
                    "ocr",
                    "captioning",
                    "tag_prediction",
                    "character_recognition",
                    "series_recognition",
                    "artist_recognition",
                    "prompt_generation",
                )
            }
            "embedding_generation" -> listOf("metadata_extraction", "embedding_generation")
            "similarity_search" -> listOf("embedding_generation", "similarity_search")
            "duplicate_detection" -> listOf("metadata_extraction", "embedding_generation", "duplicate_detection")
            "classification" -> listOf("metadata_extraction", "tag_prediction", "classification")
            "detection" -> listOf("metadata_extraction", "detection")
            "face_feature_extraction" -> listOf("metadata_extraction", "detection", "face_feature_extraction")
            "knowledge_pack_execution" -> listOf("knowledge_pack_execution")
            else -> listOf(taskType)
        }

        return defaults
            .map { AiTaskTypes.normalize(it) }
            .filter { AiTaskTypes.isExecutionTask(it) }
            .distinct()
    }

    private fun buildStagePayload(
        payload: Map<String, Any>,
        pipelineId: String,
        pipelineType: String,
        stageType: String,
        stageIndex: Int,
        stageTotal: Int,
        stageOutputs: Map<String, Map<String, Any>>,
    ): Map<String, Any> {
        val stagePayload = linkedMapOf<String, Any>()
        val nestedPayload = (payload["payload"] as? Map<*, *>)?.toStringKeyMap() ?: emptyMap()

        stagePayload.putAll(payload)
        stagePayload.putAll(nestedPayload)
        val coreKey = com.ailm.android.runtime.CoreArtworkFallbackPolicy.TASK_AUTHORITY
        if (coreKey in payload) stagePayload[coreKey] = payload.getValue(coreKey)
        stagePayload.remove("items")
        stagePayload.remove("stages")

        stagePayload["pipeline_id"] = pipelineId
        stagePayload["pipeline_type"] = pipelineType
        stagePayload["stage_type"] = stageType
        stagePayload["stage_index"] = stageIndex
        stagePayload["stage_total"] = stageTotal

        if (stageOutputs.isNotEmpty()) {
            stagePayload["upstream_results"] = stageOutputs
        }

        stageOutputs["metadata_extraction"]?.let { metadataStage ->
            val metadata = extractResultMap(metadataStage)["metadata"].toStringMap()
            if (metadata.isNotEmpty() && stagePayload["metadata"].toStringMap().isEmpty()) {
                stagePayload["metadata"] = metadata
            }
        }

        stageOutputs["tag_prediction"]?.let { tagStage ->
            val tags = extractResultMap(tagStage)["tags"] as? List<*>
            if (tags != null && tags.isNotEmpty() && stagePayload["tags"] !is List<*>) {
                stagePayload["tags"] = tags.mapNotNull { it?.toString() }
            }
        }

        stageOutputs["captioning"]?.let { captionStage ->
            val caption = extractResultMap(captionStage)["caption"]?.toString().orEmpty()
            if (caption.isNotBlank() && stagePayload["caption"]?.toString().orEmpty().isBlank()) {
                stagePayload["caption"] = caption
            }
        }

        stageOutputs["ocr"]?.let { ocrStage ->
            val text = extractResultMap(ocrStage)["text"]?.toString().orEmpty()
            if (text.isNotBlank() && stagePayload["ocr_text"]?.toString().orEmpty().isBlank()) {
                stagePayload["ocr_text"] = text
            }
        }

        stageOutputs["embedding_generation"]?.let { embeddingStage ->
            val embedding = embeddingStage["embedding"] as? List<*>
            if (embedding != null && embedding.isNotEmpty() && stagePayload["query_embedding"] !is List<*>) {
                stagePayload["query_embedding"] = embedding
            }
        }

        stagePayload["task_type"] = stageType
        return stagePayload
    }

    private fun persistPipelineOutputCache(
        pipelineId: String,
        pipelineType: String,
        model: AiModelDescriptor,
        payload: Map<String, Any>,
        stages: List<Map<String, Any>>,
        finalStageOutput: Map<String, Any>,
    ): Map<String, Any> {
        val outputDir = File(appContext.filesDir, "local_ai_pipeline_outputs").apply { mkdirs() }
        val outputFile = File(outputDir, "${pipelineType}_${pipelineId}.json")
        val snapshot = linkedMapOf<String, Any>(
            "pipeline_id" to pipelineId,
            "pipeline_type" to pipelineType,
            "model_id" to model.modelId,
            "model_version" to model.version,
            "payload" to payload,
            "stages" to stages,
            "result" to finalStageOutput,
            "persisted_at_ms" to System.currentTimeMillis(),
        )
        outputFile.writeText(LocalAiJson.encodeMap(snapshot))

        val cacheType = when (pipelineType) {
            "ocr" -> "ocr_results"
            "captioning" -> "caption_results"
            "character_recognition", "series_recognition", "artist_recognition" -> "recognition_results"
            "tag_prediction" -> "tag_results"
            "metadata_extraction" -> "metadata_results"
            "prompt_generation" -> "prompt_results"
            "duplicate_detection" -> "duplicate_results"
            "classification" -> "classification_results"
            "detection" -> "detection_results"
            "face_feature_extraction" -> "face_feature_results"
            "knowledge_pack_execution" -> "knowledge_pack_results"
            else -> "pipeline_results"
        }

        val baseCacheKey = "pipeline_output:${pipelineType}:$pipelineId"
        modelCache.upsertEntry(
            modelId = model.modelId,
            cacheKey = baseCacheKey,
            artifactPath = outputFile.absolutePath,
            sizeBytes = outputFile.length(),
            pinned = false,
            metadata = mapOf(
                "cache_type" to cacheType,
                "pipeline_id" to pipelineId,
                "pipeline_type" to pipelineType,
            ),
        )

        val imageId = payload["image_id"].toIntOrNullValue()
        if (imageId != null) {
            modelCache.upsertEntry(
                modelId = model.modelId,
                cacheKey = "pipeline_output_latest:${pipelineType}:image:$imageId",
                artifactPath = outputFile.absolutePath,
                sizeBytes = outputFile.length(),
                pinned = false,
                metadata = mapOf(
                    "cache_type" to "${cacheType}_latest",
                    "pipeline_type" to pipelineType,
                    "image_id" to imageId,
                ),
            )
        }

        return mapOf(
            "cache_key" to baseCacheKey,
            "artifact_path" to outputFile.absolutePath,
            "size_bytes" to outputFile.length(),
        )
    }

    private fun extractResultMap(stageOutput: Map<String, Any>): Map<String, Any> {
        return (stageOutput["result"] as? Map<*, *>)?.toStringKeyMap() ?: emptyMap()
    }

    private fun awaitTaskTerminalState(taskId: String, timeoutMs: Long, stillCurrent: () -> Boolean = { true }): AiTaskRecord? {
        val deadlineAtMs = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1_000L)
        var latest = repository.getTask(taskId)
        var nextSchedulerHealthCheck = System.currentTimeMillis() + 3_000L
        while (latest != null && !isAiTaskSettled(latest.status, latest.finishedAtMs) &&
            System.currentTimeMillis() < deadlineAtMs) {
            if (!stillCurrent()) {
                executionScheduler.cancelTask(taskId)
                return null
            }
            // Worker inference now waits on Dispatchers.IO rather than
            // monopolizing the Default dispatcher needed by this scheduler.
            if (System.currentTimeMillis() >= nextSchedulerHealthCheck) {
                executionScheduler.wake()
                nextSchedulerHealthCheck = System.currentTimeMillis() + 3_000L
            }
            Thread.sleep(TASK_POLL_INTERVAL_MS)
            latest = repository.getTask(taskId)
        }
        // A pending task is not a completed result. Previously it was
        // returned as a "pending" stage failure and permanently blocked 0/N.
        if (latest == null || !isAiTaskSettled(latest.status, latest.finishedAtMs)) {
            executionScheduler.cancelTask(taskId)
            return null
        }
        return latest
    }

    private fun extractSemanticMatches(result: Map<String, Any>): List<Map<String, Any>> {
        val directMatches = (result["matches"] as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.toStringKeyMap() }
            ?: emptyList()
        if (directMatches.isNotEmpty()) {
            return directMatches
        }

        val nestedResult = (result["result"] as? Map<*, *>)?.toStringKeyMap() ?: return emptyList()
        return (nestedResult["matches"] as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.toStringKeyMap() }
            ?: emptyList()
    }

    private fun registerModelCapabilities(
        model: AiModelDescriptor,
        inspection: ModelPackageInspection,
    ) {
        val now = System.currentTimeMillis()
        inspection.capabilities.forEach { capability ->
            repository.upsertCapability(
                AiCapabilityDescriptor(
                    capabilityId = "model.${model.modelId}.${model.version}.$capability",
                    providerId = "model:${model.modelId}@${model.version}",
                    capabilityType = "model_capability",
                    status = "available",
                    metadata = mapOf(
                        "model_id" to model.modelId,
                        "version" to model.version,
                        "runtime" to model.requiredRuntime,
                        "tasks" to model.supportedTasks,
                        "package_files" to inspection.files,
                    ),
                    registeredAtMs = now,
                    updatedAtMs = now,
                ),
            )
        }
    }

    private fun payloadToModelDescriptor(
        payload: Map<String, Any>,
        installed: Boolean,
        installState: String,
        installPath: String,
    ): AiModelDescriptor {
        val now = System.currentTimeMillis()
        val modelId = payload["model_id"]?.toString()?.trim().orEmpty()
        val version = payload["version"]?.toString()?.trim().orEmpty().ifBlank { "1.0.0" }
        val supportedTasks = (payload["supported_tasks"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { item -> item.isNotBlank() } }
            ?.map { AiTaskTypes.normalize(it) }
            ?: emptyList()
        val requiredRuntime = payload["required_runtime"]?.toString()?.trim().orEmpty()
        val supportedRuntimes = (payload["supported_runtimes"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.lowercase()?.takeIf { runtime -> runtime.isNotBlank() } }
            ?: if (requiredRuntime.isNotBlank()) listOf(requiredRuntime.lowercase()) else emptyList()
        val dependencies = (payload["dependencies"] as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { dependency -> dependency.isNotBlank() } }
            ?: emptyList()

        val sizeBytes = (payload["size_bytes"] as? Number)?.toLong() ?: payload["size_bytes"]?.toString()?.toLongOrNull() ?: 0L
        val metadata = modelRegistryMetadata(
            payload = payload,
            sizeBytes = sizeBytes,
            requiredRuntime = requiredRuntime,
            supportedRuntimes = supportedRuntimes,
            installed = installed,
            installState = installState,
        )
        return AiModelDescriptor(
            modelId = modelId,
            version = version,
            displayName = payload["display_name"]?.toString()?.trim().orEmpty().ifBlank { modelId },
            sizeBytes = sizeBytes,
            hashSha256 = payload["hash_sha256"]?.toString()?.trim().orEmpty().lowercase(),
            supportedTasks = supportedTasks,
            requiredRuntime = requiredRuntime,
            supportedRuntimes = supportedRuntimes,
            dependencies = dependencies,
            requiredHardware = payload["required_hardware"].toStringMap(),
            compatibility = payload["compatibility"].toStringMap(),
            metadata = metadata,
            source = payload["source"]?.toString()?.trim().orEmpty().ifBlank { "manual" },
            sourceUri = payload["source_uri"]?.toString()?.trim().orEmpty(),
            installed = installed,
            installState = installState,
            installPath = installPath,
            createdAtMs = (payload["created_at_ms"] as? Number)?.toLong() ?: now,
            updatedAtMs = now,
        )
    }

    private fun modelRegistryMetadata(
        payload: Map<String, Any>,
        sizeBytes: Long,
        requiredRuntime: String,
        supportedRuntimes: List<String>,
        installed: Boolean,
        installState: String,
    ): Map<String, Any> {
        val metadata = payload["metadata"].toStringMap().toMutableMap()
        val sourceName = payload["source_path"]?.toString().orEmpty().ifBlank { payload["source_uri"]?.toString().orEmpty() }
        val quantization = payload["quantization"]?.toString()?.trim().orEmpty()
            .ifBlank { Regex("(?i)(q\\d+(?:_[a-z0-9]+)?|fp16|fp32|int8)").find(sourceName)?.value ?: "unknown" }
        val profile = hardwareDetector.detectProfile()
        metadata["quantization"] = quantization
        metadata["context_length"] = payload["context_length"]?.toString()?.toIntOrNull() ?: 0
        metadata["embedding_dimension"] = payload["embedding_dimension"]?.toString()?.toIntOrNull() ?: 0
        // Preserve explicitly declared peaks; mark inferred fallback values so
        // the runtime does not mistake size-based heuristics for measured RAM.
        val declaredMemory = (
            payload["memory_requirement_bytes"]?.toString()?.toLongOrNull()
                ?: metadata["memory_requirement_bytes"]?.toString()?.toLongOrNull()
            )?.takeIf { it > 0L }
        metadata["memory_requirement_bytes"] = declaredMemory
            ?: (sizeBytes.coerceAtMost(Long.MAX_VALUE / 2L) * 2L)
                .coerceAtLeast(16L * 1024L * 1024L)
        metadata["memory_requirement_source"] = if (declaredMemory != null) "declared" else "estimated"
        metadata["preferred_backend"] = requiredRuntime.ifBlank { supportedRuntimes.firstOrNull().orEmpty() }
        metadata["supported_backends"] = supportedRuntimes
        metadata["current_status"] = if (installed) installState else "available"
        metadata["hardware_compatibility"] = mapOf(
            "npu_available" to profile.npuAvailable,
            "gpu_available" to profile.gpuAvailable,
            "cpu_cores" to profile.cpuCores,
            "compatible" to true,
        )
        metadata.putIfAbsent("benchmark_results", mapOf("status" to "not_benchmarked"))
        return metadata
    }

    private fun scheduleIdleBenchmark(model: AiModelDescriptor) {
        runtimeScope.launch {
            repeat(60) {
                val busy = repository.listTasks(limit = 200).any { task -> task.status in setOf("pending", "running") }
                if (!busy) {
                    val refreshed = repository.getModel(model.modelId, model.version) ?: return@launch
                    val benchmark = refreshed.metadata["benchmark_results"] as? Map<*, *>
                    if (benchmark?.get("status") == "estimated_idle") return@launch
                    val estimatedMemory = refreshed.metadata["memory_requirement_bytes"]?.toString()?.toLongOrNull()
                        ?: refreshed.sizeBytes.coerceAtLeast(1L)
                    val score = (100 - (estimatedMemory / (128L * 1024L * 1024L)).toInt()).coerceIn(1, 100)
                    repository.upsertModel(
                        refreshed.copy(
                            metadata = refreshed.metadata + mapOf(
                                "benchmark_results" to mapOf(
                                    "status" to "estimated_idle",
                                    "score" to score,
                                    "measured_at_ms" to System.currentTimeMillis(),
                                ),
                            ),
                            updatedAtMs = System.currentTimeMillis(),
                        ),
                    )
                    return@launch
                }
                delay(1_000L)
            }
        }
    }

    private fun compareVersions(a: String, b: String): Int {
        val aParts = normalizeVersion(a)
        val bParts = normalizeVersion(b)
        val max = maxOf(aParts.size, bParts.size)
        for (i in 0 until max) {
            val left = aParts.getOrElse(i) { 0 }
            val right = bParts.getOrElse(i) { 0 }
            if (left != right) {
                return left.compareTo(right)
            }
        }
        return a.compareTo(b)
    }

    private fun normalizeVersion(raw: String): List<Int> {
        return raw
            .trim()
            .removePrefix("v")
            .split('.')
            .map { segment -> segment.takeWhile { it.isDigit() } }
            .map { it.toIntOrNull() ?: 0 }
    }

    private fun loadAssetJson(assetName: String): JSONObject? {
        return runCatching {
            appContext.assets.open(assetName).bufferedReader().use { reader ->
                JSONObject(reader.readText())
            }
        }.getOrNull()
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) {
                    break
                }
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Any?.toStringMap(): Map<String, Any> {
        return when (this) {
            is Map<*, *> -> this.toStringKeyMap()
            else -> emptyMap()
        }
    }

    private fun Map<*, *>.toStringKeyMap(): Map<String, Any> {
        val result = linkedMapOf<String, Any>()
        this.forEach { (keyRaw, value) ->
            val key = keyRaw?.toString()?.trim().orEmpty()
            if (key.isBlank() || value == null) {
                return@forEach
            }
            result[key] = when (value) {
                is Map<*, *> -> value.toStringKeyMap()
                is List<*> -> value.mapNotNull { it }
                else -> value
            }
        }
        return result
    }

    private fun Any?.toBooleanValue(defaultValue: Boolean): Boolean {
        return when (this) {
            is Boolean -> this
            is Number -> this.toInt() != 0
            else -> this?.toString()?.let { raw ->
                when (raw.trim().lowercase()) {
                    "true", "1", "yes", "on" -> true
                    "false", "0", "no", "off" -> false
                    else -> defaultValue
                }
            } ?: defaultValue
        }
    }

    private fun Any?.toIntOrNullValue(): Int? {
        return when (this) {
            is Number -> this.toInt()
            else -> this?.toString()?.toIntOrNull()
        }
    }

    private fun Any?.toIntValue(defaultValue: Int): Int {
        return toIntOrNullValue() ?: defaultValue
    }

    private fun Any?.toLongValue(defaultValue: Long): Long {
        return when (this) {
            is Number -> this.toLong()
            else -> this?.toString()?.toLongOrNull() ?: defaultValue
        }
    }

    private fun Any?.toDoubleOrNullValue(): Double? {
        return when (this) {
            is Number -> this.toDouble()
            else -> this?.toString()?.toDoubleOrNull()
        }
    }

    private fun recoverInterruptedLocalImports() {
        val now = System.currentTimeMillis()
        repository.listInstallRuns(limit = 500)
            .filter { run ->
                run.status.equals("running", ignoreCase = true) &&
                    run.action.equals("local_import", ignoreCase = true)
            }
            .forEach { run ->
                val packageDirectory = File(appContext.filesDir, "model-packages/${run.installId}")
                val installedModel = repository.getModel(run.modelId, run.version)
                val installedPath = installedModel?.installPath?.takeIf(String::isNotBlank)?.let(::File)
                val packagePath = runCatching { packageDirectory.canonicalPath }
                    .getOrDefault(packageDirectory.absolutePath)
                val installedPathValue = installedPath?.let {
                    runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
                }.orEmpty()
                val installedUsesPackage =
                    installedModel?.installed == true &&
                        installedPath?.isFile == true &&
                        (installedPathValue == packagePath ||
                            installedPathValue.startsWith(packagePath + File.separator))

                if (!installedUsesPackage) {
                    packageDirectory.deleteRecursively()
                }

                val recoveredStatus = if (installedUsesPackage) "succeeded" else "failed"
                val recoveredMessage = if (installedUsesPackage) {
                    ""
                } else {
                    "Local model import was interrupted before completion; partial extracted files were removed."
                }
                repository.updateInstallRun(
                    installId = run.installId,
                    status = recoveredStatus,
                    actualHash = run.actualHash,
                    details = run.details + mapOf(
                        "recovered_after_interruption" to true,
                        "recovered_at_ms" to now,
                    ),
                    errorMessage = recoveredMessage,
                    retryCount = run.retryCount,
                    startedAtMs = run.startedAtMs,
                    finishedAtMs = now,
                )
            }
    }

    private fun ensureInitialized() {
        check(initialized) { "LocalAiManager is not initialized" }
    }

    companion object {
        private const val BUNDLED_TAGGER_ID = "asterion-wd-vit-tagger-v3"
        private const val BUNDLED_TAGGER_VERSION = "3.0.1"
        private const val BUNDLED_TAGGER_ASSET = "bundled_wd_vit_v3.zip"
        private const val BUNDLED_TAGGER_URI = "apk-assets://$BUNDLED_TAGGER_ASSET"
        private const val TAG = "AilmLocalAiManager"
        private const val QUEUE_OWNER_CONTROL_PREFS = "asterion_native_queue_owner_control_v1"
        private const val QUEUE_OWNER_PAUSE = "owner_paused"
        private const val DEFAULT_SEMANTIC_TIMEOUT_MS = 7_500L
        private const val DEFAULT_PIPELINE_STAGE_TIMEOUT_MS = 12_000L
        private const val DEFAULT_PIPELINE_PRIORITY = 12
        private const val TASK_SETTLE_WINDOW_MS = 1_500L
        private const val TASK_POLL_INTERVAL_MS = 25L
        private const val MAX_BATCH_ITEMS = 500

    }
}
