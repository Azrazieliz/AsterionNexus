package com.ailm.android.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.ailm.android.workers.LibraryAutomationWorker
import com.ailm.android.runtime.AutomationStartPolicy
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.ai.LocalAiJson
import com.ailm.android.runtime.ai.LocalModelEligibility
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class AppUiState(
    val loading: Boolean = false,
    val health: Map<String, Any> = emptyMap(),
    val stats: Map<String, Any> = emptyMap(),
    val images: List<Map<String, Any>> = emptyList(),
    val collectionItems: List<Map<String, Any>> = emptyList(),
    val collectionUri: String = "",
    val collectionTotal: Int = 0,
    val collectionLoading: Boolean = false,
    val collectionError: String? = null,
    val galleryWindow:ArtworkWindow?=null,
    val folderWindow:ArtworkWindow?=null,
    val filteredWindow:ArtworkWindow?=null,
    val filteredRequest:Map<String,Any> = emptyMap(),
    val galleryLoadingMore: Boolean = false,
    val galleryHasMore: Boolean = false,
    val galleryPagingError: String? = null,
    val searchResults: List<Map<String, Any>> = emptyList(),
    val appliedArtworkSearch:Map<String,Any> = emptyMap(),
    val artworkCoverage:Map<String,Int> = emptyMap(),
    val artworkPage:Int=0,
    val artworkViewStamp:String?=null,
    val artworkAnchorId:Int?=null,
    val artworkAnchorOffset:Int=0,
    val searchLoadingMore: Boolean = false,
    val searchPagingError: String? = null,
    val totalResults: Int = 0,
    val libraryFolders: List<Map<String, Any>> = emptyList(),
    val scanRuns: List<Map<String, Any>> = emptyList(),
    val downloads: List<Map<String, Any>> = emptyList(),
    val knowledgePacks: List<Map<String, Any>> = emptyList(),
    val knowledgeSummary: Map<String, Any> = emptyMap(),
    val reviewQueue: List<Map<String, Any>> = emptyList(),
    val reviewActionBusy: Boolean = false,
    val reviewQueueLoaded: Boolean = false,
    val reviewQueueLoading: Boolean = false,
    val reviewQueueError: String? = null,
    val lowRatingSuggestions: List<Map<String, Any>> = emptyList(),
    val lowRatingLoading: Boolean = false,
    val lowRatingScanning: Boolean = false,
    val lowRatingKept: Boolean = false,
    val lowRatingHasMore: Boolean = false,
    val lowRatingNextCursor: Int = 0,
    val lowRatingAppliedThreshold: Int = 25,
    val lowRatingStatus: String = "",
    val lowRatingExamples: Pair<Int, Int>? = null,
    val reviewCanonicalFamily: String = "",
    val reviewCanonicalOptions: List<Map<String, String>> = emptyList(),
    val canonicalTagPickerFamilies: List<Map<String, Any>> = emptyList(),
    val tags: List<String> = emptyList(),
    val tagEditorQuery: String = "",
    val tagEditorGeneration: Long = 0L,
    val tagEditorFailure: String? = null,
    val tagEditorFamilies: List<Map<String, Any>> = emptyList(),
    val tagEditorMatches: List<Map<String, Any>> = emptyList(),
    val tagEditorMessage: String? = null,
    val aiOverview: Map<String, Any> = emptyMap(),
    val aiExecutionChain: Map<String, Any> = emptyMap(),
    val aiHardwareProfile: Map<String, Any> = emptyMap(),
    val aiBackends: List<Map<String, Any>> = emptyList(),
    val aiSettings: Map<String, Any> = emptyMap(),
    val aiAvailableModels: List<Map<String, Any>> = emptyList(),
    val aiInstalledModels: List<Map<String, Any>> = emptyList(),
    val modelChoices: List<Map<String, Any>> = emptyList(),
    val modelRegistryStatus: String = "idle",
    val modelRegistryProblem: String = "",
    val modelActionNotice: String = "",
    val modelActionPending: Boolean = false,
    val modelInstallId: String = "",
    val aiTasks: List<Map<String, Any>> = emptyList(),
    val aiInstallRuns: List<Map<String, Any>> = emptyList(),
    val aiExecutionSessions: List<Map<String, Any>> = emptyList(),
    val aiRuntimeHealthSnapshots: List<Map<String, Any>> = emptyList(),
    val aiPlugins: List<Map<String, Any>> = emptyList(),
    val aiCapabilities: List<Map<String, Any>> = emptyList(),
    val aiCacheEntries: List<Map<String, Any>> = emptyList(),
    val aiLastPipelineResult: Map<String, Any> = emptyMap(),
    val modelTransferStatus: String = "idle",
    val modelTransferBytes: Long = 0L,
    val modelTransferTotalBytes: Long = 0L,
    val modelTransferFileName: String = "",
    val modelTransferFilesCompleted: Int = 0,
    val knowledgeAutomationStatus: String? = null,
    val settingsValues: Map<String, String> = emptyMap(),
    val teraBoxStatus: Map<String, Any> = emptyMap(),
    val lastMaintenanceResult: Map<String, Any> = emptyMap(),
    val lastActionMessage: String? = null,
    val selectedLibraryUri: String = "",
    val scanStatus: String = "idle",
    val scanProgress: Double = 0.0,
    val scanDiscoveredImages: Int = 0,
    val selectedImage: Map<String, Any>? = null,
    val artworkRating: Map<String, Any> = emptyMap(),
    val viewerDetails: StandaloneRuntime.ViewerDetails? = null,
    val activeViewerContext: List<Map<String, Any>> = emptyList(),
    val fileOperationPreview: List<Map<String, Any>> = emptyList(),
    val fileOperationResults: List<Map<String, Any>> = emptyList(),
    val fileOperationProgress: Double = 0.0,
    val fileOperationRunning: Boolean = false,
    val fileOperationUndoAvailable: Boolean = false,
    val firstLaunchCompleted: Boolean = false,
    val errorMessage: String? = null,
)

/** Apply only measured bounds of the still-selected original. A delayed
 * database row must not replace newer labels, scores or recognition state. */
internal fun AppUiState.withArtworkGeometry(imageId: Int, row: Map<String, Any>): AppUiState {
    val selected = checkNotNull(selectedImage) { "No artwork selected" }
    val uri = selected["uri"] as? String
    check(imageId > 0 && !uri.isNullOrBlank() && row["uri"] == uri &&
        selected["image_id"]?.toString()?.toIntOrNull() == imageId &&
        row["image_id"]?.toString()?.toIntOrNull() == imageId) {
        "The artwork selection changed. Reopen its metadata."
    }
    val previous = checkNotNull(selected["metadata"] as? Map<*, *>)
    val measured = checkNotNull(row["metadata"] as? Map<*, *>)
    val merged = mutableMapOf<Any?, Any?>()
    for ((key, value) in previous) merged[key] = value
    for (key in listOf("width", "height", "resolution", "aspect_ratio", "orientation")) {
        measured[key]?.let { merged[key] = it }
    }
    val updated = selected + ("metadata" to merged)
    return copy(selectedImage = updated, activeViewerContext = activeViewerContext.map {
        if (it["image_id"] == selected["image_id"] && it["uri"] == uri) updated else it
    })
}

private const val VM_TRACE_TAG = "AilmTraceVM"
private const val FILE_OP_TIMING_TAG = "AilmFileOpTiming"

private data class LocalAiSnapshot(
    val overview: Map<String, Any>,
    val executionChain: Map<String, Any>,
    val hardwareProfile: Map<String, Any>,
    val backends: List<Map<String, Any>>,
    val settings: Map<String, Any>,
    val availableModels: List<Map<String, Any>>,
    val installedModels: List<Map<String, Any>>,
    val tasks: List<Map<String, Any>>,
    val installRuns: List<Map<String, Any>>,
    val executionSessions: List<Map<String, Any>>,
    val runtimeHealthSnapshots: List<Map<String, Any>>,
    val plugins: List<Map<String, Any>>,
    val capabilities: List<Map<String, Any>>,
    val cacheEntries: List<Map<String, Any>>,
    val reviewQueue: List<Map<String, Any>>,
)

class AppViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()
    private var scanPollingJob: Job? = null
    private val modelImportMutex = Mutex()
    private val aiSnapshotMutex = Mutex()
    private val aiSnapshotPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val dashboardRefreshActive = java.util.concurrent.atomic.AtomicBoolean(false)
    private val dashboardRefreshPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private var galleryGeneration = 0
    private var collectionGeneration = 0
    @Volatile private var searchGeneration = 0
    private var searchCancellation:android.os.CancellationSignal?=null
    private var activeSearchRequest:Map<String,Any> = emptyMap()

    private var bootstrapClaimed = false

    /** Navigation recreates ScreenScaffold, not the application runtime. */
    fun claimBootstrapOnce(): Boolean {
        if (bootstrapClaimed) return false
        bootstrapClaimed = true
        return true
    }

    fun initializeConfiguration(libraryUri: String) {
        _uiState.value = _uiState.value.copy(
            selectedLibraryUri = libraryUri,
            firstLaunchCompleted = libraryUri.isNotBlank(),
        )
    }

    /** Show real initialization progress; never mislabel a live library as empty. */
    fun reportStartupPreparing() {
        _uiState.value = _uiState.value.copy(
            loading = true,
            errorMessage = null,
        )
    }

    /** Preserve the gallery state and make fatal background startup visible. */
    fun reportStartupFailure(message: String) {
        _uiState.value = _uiState.value.copy(
            loading = false,
            errorMessage = message,
        )
    }

    /**
     * Explicit, non-destructive suggestions from learned user preferences.
     * Each page processes a bounded set of existing Fusion profiles without
     * reopening or rerunning AI models on the entire gallery.
     */
    private var lowRatingCancellation:android.os.CancellationSignal?=null

    fun cancelLowRatingScan() { lowRatingCancellation?.cancel() }

    fun keepLowRatedArtwork(item:Map<String,Any>) = reviewLowRating(item,null)

    fun openLowRatedArtwork(item:Map<String,Any>,onOpened:()->Unit) = reviewLowRating(item,onOpened)

    private fun reviewLowRating(item:Map<String,Any>,onOpened:(()->Unit)?) {
        val state=_uiState.value
        if(state.lowRatingLoading || item !in state.lowRatingSuggestions)return
        _uiState.value=state.copy(lowRatingLoading=true)
        runIoAction {
            try {
                if(onOpened!=null) {
                    val image=StandaloneRuntime.openRatingReview(item)
                    withContext(Dispatchers.Main) {
                        _uiState.value=_uiState.value.copy(lowRatingLoading=false)
                        setActiveViewerContext(listOf(image))
                        selectImage(image)
                        onOpened()
                    }
                } else {
                    val retained=StandaloneRuntime.keepLowRatedArtwork(item)
                    withContext(Dispatchers.Main) {
                        val current=_uiState.value
                        _uiState.value=current.copy(lowRatingLoading=false,
                            lowRatingSuggestions=current.lowRatingSuggestions-item,
                            lowRatingStatus=if(retained)"Kept. Open Kept artwork to undo this dismissal."
                                else "Keep undone. Find suggestions again to check the current rating.")
                    }
                }
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(_:Exception) {
                withContext(Dispatchers.Main) {
                    val current=_uiState.value
                    _uiState.value=current.copy(lowRatingLoading=false,
                        lowRatingSuggestions=current.lowRatingSuggestions-item,
                        lowRatingStatus="Couldn't verify the current artwork and rating. Refresh the list.")
                }
            }
        }
    }

    fun findLowRatedArtwork(threshold: Int, reset: Boolean, kept:Boolean) {
        val state=_uiState.value
        if(threshold !in 1..100 || state.lowRatingLoading)return
        if(!reset && (!state.lowRatingHasMore || threshold!=state.lowRatingAppliedThreshold ||
            kept!=state.lowRatingKept))return
        val cursor=if(reset)0 else state.lowRatingNextCursor
        val signal=android.os.CancellationSignal()
        lowRatingCancellation=signal
        _uiState.value=state.copy(lowRatingLoading=true,lowRatingScanning=true,
            lowRatingAppliedThreshold=threshold,lowRatingKept=kept,
            lowRatingSuggestions=if(reset)emptyList() else state.lowRatingSuggestions,
            lowRatingHasMore=!reset,lowRatingNextCursor=cursor,
            lowRatingStatus=if(reset)"Checking saved ratings…" else "Checking next batch…",
            lowRatingExamples=null)
        runIoAction {
            val response=try {
                StandaloneRuntime.lowRatingDeletionSuggestions(threshold,cursor,12,kept,signal)
            } catch(cancelled:CancellationException) { throw cancelled }
              catch(_:Exception) { emptyMap() }
            withContext(Dispatchers.Main) {
                if(lowRatingCancellation!==signal)return@withContext
                lowRatingCancellation=null
                val current=_uiState.value
                if(signal.isCanceled || response["ready"]!=true) {
                    _uiState.value=current.copy(lowRatingLoading=false,lowRatingScanning=false,
                        lowRatingStatus=if(signal.isCanceled)"Stopped. No decisions were changed."
                            else "Rating review unavailable. Retry this batch.")
                    return@withContext
                }
                @Suppress("UNCHECKED_CAST")
                val rows=response["suggestions"] as? List<Map<String,Any>> ?: emptyList()
                val scanned=(response["scanned"] as? Number)?.toInt() ?: 0
                val available=(response["training_examples"] as? Number)?.toInt()
                val required=(response["minimum_examples"] as? Number)?.toInt()
                _uiState.value=current.copy(lowRatingLoading=false,lowRatingScanning=false,
                    lowRatingSuggestions=rows,lowRatingHasMore=response["has_more"]==true,
                    lowRatingNextCursor=(response["next_cursor"] as? Number)?.toInt() ?: cursor,
                    lowRatingExamples=if(!kept && available!=null && required!=null)available to required else null,
                    lowRatingStatus=response["message"].toString()+
                        " Checked $scanned saved profiles in this batch."+
                        if(rows.isEmpty())" No matches here." else "")
            }
        }
    }

    /** Refresh the durable review queue independently of automation run counters. */
    fun refreshReviewQueue() {
        if (_uiState.value.reviewQueueLoading) return
        _uiState.value = _uiState.value.copy(reviewQueueLoading = true, reviewQueueError = null)
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { StandaloneRuntime.getReviewQueue() }
            withContext(Dispatchers.Main) {
                result.onSuccess { refreshed ->
                    _uiState.value = _uiState.value.copy(reviewQueue = refreshed,
                        reviewQueueLoaded = true, reviewQueueLoading = false, reviewQueueError = null)
                }.onFailure { failure ->
                    Log.w("AsterionReview", "Review refresh unavailable; cached entries retained.", failure)
                    _uiState.value = _uiState.value.copy(reviewQueueLoading = false,
                        reviewQueueError = "Review queue unavailable. Retry without resetting saved data.")
                }
            }
        }
    }

    fun setLibraryUri(uri: String) {
        val normalized = uri.trim()
        _uiState.value = _uiState.value.copy(
            selectedLibraryUri = normalized,
            firstLaunchCompleted = normalized.isNotBlank(),
        )
    }

    fun refreshDashboard() {
        if (!dashboardRefreshActive.compareAndSet(false, true)) {
            dashboardRefreshPending.set(true)
            return
        }
        // Invalidate page requests issued before the current catalog refresh.
        // A stale cloud page must never reappear after a rescan or a deletion.
        val generation = ++galleryGeneration
        viewModelScope.launch(Dispatchers.IO) {
            try {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    loading = true,
                    errorMessage = null,
                )
            }

            try {
                val first=artworkSlice(null,1,null,emptyList())
                val images=first.rows
                withContext(Dispatchers.Main) {
                    if (generation != galleryGeneration) return@withContext
                    val current = _uiState.value
                    val selectedImageId = current.selectedImage?.resolvedImageIdOrZero() ?: 0
                    val search=if(current.appliedArtworkSearch.isNotEmpty()||current.filteredWindow!=null)current.searchResults
                        else reconcileSearchResults(current.images,current.searchResults,images)
                    _uiState.value = current.copy(
                        loading = false,
                        images = images,
                        galleryWindow=first.bounds,
                        galleryLoadingMore = false,
                        galleryHasMore = first.bounds.hasLater,
                        galleryPagingError = null,
                        searchResults = search,
                        totalResults=if(current.appliedArtworkSearch.isNotEmpty()||current.filteredWindow!=null)current.totalResults else search.size,
                        selectedImage = images.firstOrNull { it.resolvedImageIdOrZero() == selectedImageId }
                            ?: current.selectedImage,
                    )
                }
                val health = StandaloneRuntime.healthStatus()
                val stats = StandaloneRuntime.libraryStatistics()
                val folders = StandaloneRuntime.listLibraryFolders(includeDisabled = true)
                val scanRuns = StandaloneRuntime.scanStatistics(limit = 100)
                val downloads = StandaloneRuntime.listDownloads()
                val knowledgePacks = StandaloneRuntime.listKnowledgePacks()
                val knowledgeSummary = StandaloneRuntime.knowledgeSummary()
                val reviewQueue = StandaloneRuntime.getReviewQueue()
                val tags = StandaloneRuntime.getTags()
                val teraBoxStatus = emptyMap<String, Any>()

                withContext(Dispatchers.Main) {
                    if (generation != galleryGeneration) return@withContext
                    val current = _uiState.value
                    _uiState.value = current.copy(
                        loading = false,
                        health = health,
                        stats = stats,
                        collectionItems = current.collectionItems,
                        collectionUri = current.collectionUri,
                        collectionTotal = current.collectionTotal,
                        collectionLoading = current.collectionLoading,
                        collectionError = current.collectionError,
                        galleryHasMore = current.galleryWindow?.hasLater==true,
                        libraryFolders = folders,
                        scanRuns = scanRuns,
                        downloads = downloads,
                        knowledgePacks = knowledgePacks,
                        knowledgeSummary = knowledgeSummary,
                        reviewQueue = reviewQueue,
                        reviewQueueLoaded = true, reviewQueueError = null,
                        tags = tags,
                        aiLastPipelineResult = current.aiLastPipelineResult,
                        knowledgeAutomationStatus = current.knowledgeAutomationStatus,
                        settingsValues = current.settingsValues,
                        teraBoxStatus = teraBoxStatus,
                        lastMaintenanceResult = current.lastMaintenanceResult,
                        lastActionMessage = current.lastActionMessage,
                        selectedLibraryUri = current.selectedLibraryUri,
                        scanStatus = current.scanStatus,
                        scanProgress = current.scanProgress,
                        scanDiscoveredImages = current.scanDiscoveredImages,
                        fileOperationPreview = current.fileOperationPreview,
                        fileOperationResults = current.fileOperationResults,
                        fileOperationProgress = current.fileOperationProgress,
                        fileOperationRunning = current.fileOperationRunning,
                        fileOperationUndoAvailable = current.fileOperationUndoAvailable,
                        firstLaunchCompleted = current.firstLaunchCompleted,
                        errorMessage = null,
                    )
                }
                refreshLocalAiStateInternal()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                withContext(Dispatchers.Main) {
                    // Never restore a stale whole-screen snapshot when an
                    // asynchronous refresh fails after the user has switched
                    // tabs, paged, or updated gallery/automation state.
                    if (generation != galleryGeneration) return@withContext
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        errorMessage = t.message ?: t.javaClass.simpleName,
                    )
                }
            }
            } finally {
                dashboardRefreshActive.set(false)
                if (dashboardRefreshPending.getAndSet(false)) {
                    withContext(Dispatchers.Main) { refreshDashboard() }
                }
            }
        }
    }

    /** A pinned page of real rows, shared by Dashboard and connected
     * folder grids. Do not append all pages to a process-lifetime list. */
    private fun artworkSlice(folder:String?,page:Int,window:ArtworkWindow?,
                             existing:List<Map<String,Any>>):ArtworkWindow.Slice{
        val request=buildMap<String,Any>{
            put("sort_by","import_order");put("sort_direction","desc")
            put("page",page);put("page_size",200)
            if(folder==null)put("include_hidden",true) else put("collection",folder)
            if(window!=null)put("view_stamp",window.stamp)
        }
        val result=StandaloneRuntime.readArtworkPage(request,android.os.CancellationSignal(),
            {!Thread.currentThread().isInterrupted},window?.total){_,_->}
        return ArtworkWindow.read(page,200,result,window,existing)
    }

    fun loadMoreGallery(page:Int) {
        val existing=_uiState.value
        val prior=existing.galleryWindow?:return
        if(existing.galleryLoadingMore||!prior.adjacent(page)||existing.images.isEmpty())return
        val generation=galleryGeneration
        _uiState.value=existing.copy(galleryLoadingMore=true,galleryPagingError=null)
        viewModelScope.launch(Dispatchers.IO){
            val result=runCatching{artworkSlice(null,page,prior,existing.images)}
            val retained=result.isSuccess||runCatching{StandaloneRuntime.artworkViewStamp()==prior.stamp}.getOrDefault(false)
            withContext(Dispatchers.Main){
                if(generation!=galleryGeneration)return@withContext
                val current=_uiState.value
                if(current.galleryWindow!=prior)return@withContext
                result.fold(onSuccess={slice->
                    _uiState.value=current.copy(images=slice.rows,galleryWindow=slice.bounds,
                        galleryLoadingMore=false,galleryHasMore=slice.bounds.hasLater,galleryPagingError=null)
                },onFailure={error->
                    _uiState.value=current.copy(images=if(retained)current.images else emptyList(),
                        galleryWindow=if(retained)prior else null,galleryLoadingMore=false,
                        galleryPagingError=error.message?.takeIf(String::isNotBlank)?.take(180)
                            ?:"Unable to read this artwork window. Refresh the gallery.")
                })
            }
        }
    }

    fun startScan() {
        val root = _uiState.value.selectedLibraryUri.trim()
        if (root.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Choose a library folder first.")
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                StandaloneRuntime.startScan(root)
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        scanStatus = "running",
                        errorMessage = null,
                        lastActionMessage = "Scan started.",
                    )
                }
                refreshScanStatus()
                ensureScanPolling()
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(errorMessage = t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    fun pauseScan() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { StandaloneRuntime.pauseScan() }
            refreshScanStatus()
            ensureScanPolling()
        }
    }

    fun resumeScan() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { StandaloneRuntime.resumeScan() }
            refreshScanStatus()
            ensureScanPolling()
        }
    }

    fun cancelScan() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { StandaloneRuntime.cancelScan() }
            refreshScanStatus()
        }
    }

    fun refreshScanStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            updateScanState()
        }
    }

    fun searchByFilename(query:String){
        runAdvancedSearch(mapOf("query" to query.trim(),"page" to 1,"page_size" to 200,
            "sort_by" to "filename","sort_direction" to "asc"))
    }

    /** Open an indexed artwork by its stable ID without assuming the remote
     * original is currently readable. */
    fun openImageById(imageId: Int, onOpened: () -> Unit) {
        if (imageId <= 0) return
        runIoAction {
            val image = StandaloneRuntime.searchByImageId(imageId)
            withContext(Dispatchers.Main) {
                if (image == null) {
                    _uiState.value = _uiState.value.copy(
                        lastActionMessage = "Image #$imageId is not indexed.")
                } else {
                    setActiveViewerContext(listOf(image))
                    selectImage(image)
                    onOpened()
                }
            }
        }
    }

    fun searchByImageId(rawId:String){
        val id=rawId.trim().toIntOrNull()
        if(id==null||id<=0){
            clearSearchResults()
            if(rawId.isNotBlank())_uiState.value=_uiState.value.copy(searchPagingError="Enter a positive image ID.")
            return
        }
        runAdvancedSearch(mapOf("image_id" to id,"page" to 1,"page_size" to 1))
    }

    fun runAdvancedSearch(payload: Map<String, Any>) {
        val previous = _uiState.value
        val append = payload["append"] == true
        val navigate=payload["artwork_navigate"]==true
        val continuing=append||navigate
        val stream=payload["library_stream"]==true
        val page=(payload["page"] as? Number)?.toInt()?:1
        val request=payload-"page"-"append"-"artwork_navigate"-"view_stamp"
        if(continuing){
            if(previous.searchLoadingMore||previous.artworkViewStamp==null||activeSearchRequest!=request)return
            if(append&&(!stream||previous.filteredWindow?.adjacent(page)!=true||request.containsKey("artwork_route")))return
            if(navigate&&(page<1||request["artwork_route"]=="semantic"||
                previous.appliedArtworkSearch!=request||kotlin.math.abs(previous.artworkPage-page)!=1))return
        }
        val input=request+("page" to page)+
            (if(continuing)mapOf("view_stamp" to requireNotNull(previous.artworkViewStamp))else emptyMap())
        val generation=++searchGeneration
        activeSearchRequest=request
        searchCancellation?.cancel()
        val signal=android.os.CancellationSignal()
        searchCancellation=signal
        _uiState.value = previous.copy(
            appliedArtworkSearch=if(payload.containsKey("artwork_route"))request else emptyMap(),
            filteredWindow=if(stream&&append)previous.filteredWindow else null,
            filteredRequest=if(stream)request else emptyMap(),
            artworkCoverage=if(continuing)previous.artworkCoverage else emptyMap(),
            artworkPage=if(continuing)previous.artworkPage else 0,
            artworkViewStamp=if(continuing)previous.artworkViewStamp else null,
            artworkAnchorId=if(continuing)previous.artworkAnchorId else null,
            artworkAnchorOffset=if(continuing)previous.artworkAnchorOffset else 0,
            searchResults = if (continuing) previous.searchResults else emptyList(),
            totalResults = if (continuing) previous.totalResults else 0,
            searchLoadingMore = true,
            searchPagingError = null,
        )
        runIoAction {
            val job = kotlinx.coroutines.currentCoroutineContext()
            val result = runCatching {
                val count=if(continuing)previous.filteredWindow?.total?:previous.totalResults else null
                val response=StandaloneRuntime.readArtworkPage(input,signal,
                    { generation==searchGeneration && job.isActive },count) { done,total ->
                    viewModelScope.launch(Dispatchers.Main) {
                        if (generation==searchGeneration && _uiState.value.searchLoadingMore) {
                            _uiState.value=_uiState.value.copy(artworkCoverage=mapOf("compared" to done,"candidates" to total))
                        }
                    }
                }
                if(stream){
                    val slice=ArtworkWindow.read(page,200,response,
                        if(append)previous.filteredWindow else null,previous.searchResults)
                    response+mapOf("items" to slice.rows,"bounds" to slice.bounds)
                }else response
            }
            withContext(Dispatchers.Main) {
                if (generation != searchGeneration) return@withContext
                val current = _uiState.value
                result.fold(
                    onSuccess = { response ->
                        @Suppress("UNCHECKED_CAST")
                        val batch = response["items"] as? List<Map<String, Any>> ?: emptyList()
                        @Suppress("UNCHECKED_CAST")
                        val coverage=response["coverage"] as? Map<String,Int>?:emptyMap()
                        _uiState.value = current.copy(
                            artworkPage=page,
                            artworkViewStamp=response["view_stamp"] as? String,
                            artworkAnchorId=null,artworkAnchorOffset=0,
                            artworkCoverage=if(continuing)current.artworkCoverage else coverage,
                            filteredWindow=response["bounds"] as? ArtworkWindow,
                            searchResults = batch,
                            totalResults = response["count"].asIntOrZero(),
                            searchLoadingMore = false,
                            searchPagingError = null,
                            errorMessage = null,
                        )
                    },
                    onFailure = { error ->
                        _uiState.value = current.copy(
                            searchLoadingMore = false,
                            // A failed read cannot certify its preceding window.
                            artworkViewStamp=null,artworkPage=0,artworkAnchorId=null,artworkAnchorOffset=0,
                            filteredWindow=null,
                            searchResults=emptyList(),totalResults=0,
                            searchPagingError=when{
                                error is android.database.sqlite.SQLiteException&&payload.containsKey("full_text")->
                                    "Full-text search failed. Check the expression or index, then retry."
                                error is android.database.sqlite.SQLiteException->"Artwork index unavailable. Check the library and retry."
                                else->error.message?.takeIf(String::isNotBlank)?.take(240)
                                    ?: "Artwork search failed. Check your filters and retry."
                            },
                        )
                    },
                )
            }
        }
    }

    /** The screen may have been retained while a folder, account, source
     * or observed tag changed. Never revive old rows into a different view.
     * A semantic rerun always needs an explicit user action. */
    suspend fun confirmArtworkView(stamp:String,anchor:Int?=null,offset:Int=0):Boolean{
        val generation=searchGeneration
        val live=withContext(Dispatchers.IO){
            runCatching{stamp==StandaloneRuntime.artworkViewStamp()}.getOrDefault(false)
        }
        val state=_uiState.value
        if(generation!=searchGeneration||state.artworkViewStamp!=stamp||state.searchLoadingMore)return false
        if(!live){
            _uiState.value=state.copy(searchResults=emptyList(),totalResults=0,artworkPage=0,
                artworkViewStamp=null,artworkAnchorId=null,artworkAnchorOffset=0,artworkCoverage=emptyMap(),
                filteredWindow=null,
                searchPagingError="Artwork index or access changed. Refresh your search.")
            return false
        }
        if(anchor!=null){
            val id=state.searchResults.getOrNull(anchor)?.get("image_id") as? Number?:return false
            _uiState.value=state.copy(artworkAnchorId=id.toInt(),artworkAnchorOffset=offset.coerceAtLeast(0))
        }
        return true
    }

    /**
     * Folder collections have their own bounded result state. Reusing Search's
     * results caused a selected folder to show unrelated artwork whenever the
     * user visited Search and returned to Collections.
     */
    fun browseCollection(folderUri:String,page:Int=0){
        val uri=folderUri.trim()
        if(uri.isBlank())return
        val existing=_uiState.value
        // A row tap or explicit refresh starts at zero. Page one can also
        // be reached by reverse scrolling from a later retained window.
        if(existing.collectionLoading&&existing.collectionUri==uri)return
        val prior=existing.folderWindow?.takeIf{page>0&&existing.collectionUri==uri}
        if(prior!=null&&!prior.adjacent(page))return
        val generation=++collectionGeneration
        _uiState.value=existing.copy(collectionUri=uri,collectionLoading=true,collectionError=null,
            folderWindow=prior,collectionTotal=prior?.total?:0,
            collectionItems=if(prior==null)emptyList() else existing.collectionItems)
        runIoAction {
            val result=runCatching{artworkSlice(uri,if(prior==null)1 else page,prior,existing.collectionItems)}
            val retained=prior!=null&&(result.isSuccess||
                runCatching{StandaloneRuntime.artworkViewStamp()==prior.stamp}.getOrDefault(false))
            withContext(Dispatchers.Main){
                if(generation!=collectionGeneration)return@withContext
                val current=_uiState.value
                result.fold(onSuccess={slice->
                    _uiState.value=current.copy(collectionItems=slice.rows,folderWindow=slice.bounds,
                        collectionTotal=slice.bounds.total,collectionLoading=false,collectionError=null)
                },onFailure={error->
                    _uiState.value=current.copy(collectionItems=if(retained)current.collectionItems else emptyList(),
                        folderWindow=if(retained)prior else null,collectionTotal=if(retained)current.collectionTotal else 0,
                        collectionLoading=false,collectionError=error.message?.take(180)?:"Unable to open collection.")
                })
            }
        }
    }

    fun runSemanticSearch(query:String){
        runAdvancedSearch(mapOf("query" to query.trim(),"artwork_route" to "semantic","page" to 1,
            "page_size" to 100,"sort_by" to "import_order","sort_direction" to "desc","include_inactive" to false))
    }

    fun clearSearchResults(){
        ++searchGeneration
        searchCancellation?.cancel()
        searchCancellation=null
        activeSearchRequest=emptyMap()
        _uiState.value=_uiState.value.copy(appliedArtworkSearch=emptyMap(),artworkCoverage=emptyMap(),
            filteredRequest=emptyMap(),filteredWindow=null,
            artworkPage=0,artworkViewStamp=null,artworkAnchorId=null,artworkAnchorOffset=0,searchLoadingMore=false,searchPagingError=null,
            searchResults=emptyList(),totalResults=0)
    }

    fun configureTeraBox(clientId: String, clientSecret: String, privateSecret: String) {
        runIoAction {
            val result = StandaloneRuntime.configureTeraBox(clientId, clientSecret, privateSecret)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    teraBoxStatus = StandaloneRuntime.teraBoxStatus(),
                    lastActionMessage = result["message"]?.toString().orEmpty(),
                    errorMessage = if (result["ok"] == true) null else result["message"]?.toString(),
                )
            }
        }
    }

    fun teraBoxAuthorizationUrl(): String {
        return runCatching { StandaloneRuntime.teraBoxAuthorizationUrl() }.getOrDefault("")
    }

    fun refreshTeraBoxStatus() {
        runIoAction {
            val status = StandaloneRuntime.teraBoxStatus()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(teraBoxStatus = status)
            }
        }
    }

    fun disconnectTeraBox() {
        runIoAction {
            StandaloneRuntime.disconnectTeraBox()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    teraBoxStatus = StandaloneRuntime.teraBoxStatus(),
                    lastActionMessage = "TeraBox disconnected.",
                    errorMessage = null,
                )
            }
        }
    }

    fun addTeraBoxLibraryRoot(path: String) {
        runIoAction {
            val result = StandaloneRuntime.addTeraBoxLibraryRoot(path)
            val ok = result["ok"] == true
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = result["message"]?.toString().orEmpty(),
                    errorMessage = if (ok) null else result["message"]?.toString(),
                )
            }
            if (ok) refreshDashboard()
        }
    }

    fun addLibraryFolder(folderUri: String) {
        val uri = folderUri.trim()
        if (uri.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Folder URI is required.")
            return
        }
        runIoAction {
            val ok = StandaloneRuntime.addLibraryFolder(uri)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "Folder added." else "Folder was not added.",
                )
            }
            refreshDashboard()
        }
    }

    fun importCloudImages(uris: List<Uri>) {
        if (uris.isEmpty()) {
            return
        }
        val root = _uiState.value.selectedLibraryUri.trim()
        if (root.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Choose a writable library folder before importing cloud images.")
            return
        }
        runIoAction {
            val result = StandaloneRuntime.importCloudImages(uris, root)
            val failed = (result["failed"] as? Number)?.toInt() ?: 0
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = result["message"]?.toString().orEmpty().ifBlank { "Cloud import completed." },
                    errorMessage = if (failed > 0 && result["imported"] == 0) {
                        result["message"]?.toString() ?: "Cloud import failed."
                    } else null,
                )
            }
            refreshDashboard()
        }
    }

    fun setLibraryFolderEnabled(folderUri: String, enabled: Boolean) {
        runIoAction {
            val ok = StandaloneRuntime.setLibraryFolderEnabled(folderUri, enabled)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) {
                        if (enabled) "Folder enabled." else "Folder disabled."
                    } else {
                        "Folder update failed."
                    },
                )
            }
            refreshDashboard()
        }
    }

    fun removeLibraryFolder(folderUri: String) {
        runIoAction {
            val ok = StandaloneRuntime.removeLibraryFolder(folderUri)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "Folder removed." else "Folder remove failed.",
                )
            }
            refreshDashboard()
        }
    }

    fun rescanFolder(folderUri: String) {
        runIoAction {
            val result = StandaloneRuntime.rescanFolder(folderUri)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) {
                        "Folder refresh completed."
                    } else {
                        result["message"]?.toString() ?: "Folder refresh failed."
                    },
                )
            }
            refreshDashboard()
        }
    }

    fun rescanEnabledFolders() {
        runIoAction {
            val runs = StandaloneRuntime.rescanEnabledFolders()
            val succeeded = runs.count { it["ok"].asBooleanOrFalse() }
            val failed = runs.size - succeeded
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (failed == 0) {
                        "Refreshed $succeeded enabled folder(s)."
                    } else {
                        "Refreshed $succeeded folder(s); $failed failed."
                    },
                )
            }
            refreshDashboard()
        }
    }

    fun setImageTags(imageId: Int, tagsCsv: String) {
        if (imageId <= 0) {
            _uiState.value = _uiState.value.copy(errorMessage = "Invalid image selection for tag update.")
            return
        }
        val tags = tagsCsv
            .split(',', '|')
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }
        Log.d(VM_TRACE_TAG, "ViewModel receives tags: imageId=$imageId input=$tagsCsv parsed=${tags.joinToString("|")}")
        runIoAction {
            val ok = StandaloneRuntime.setImageTags(imageId, tags)
            Log.d(VM_TRACE_TAG, "ViewModel tags runtime result: imageId=$imageId ok=$ok")
            var updatedImage: Map<String, Any>? = null
            withContext(Dispatchers.Main) {
                if (ok) {
                    updatedImage = updateImageState(imageId) { image ->
                        val metadata = (image["metadata"] as? Map<*, *>)
                            ?.mapNotNull { (key, value) -> (key as? String)?.let { it to value } }
                            ?.toMap()
                            ?.toMutableMap()
                            ?: mutableMapOf()
                        metadata["tags"] = tags
                        metadata["user_tags"] = tags.joinToString("|")
                        image.toMutableMap().apply {
                            this["metadata"] = metadata
                        }
                    }
                    Log.d(VM_TRACE_TAG, "ViewModel tags state staged: imageId=$imageId updatedImage=${imageSummary(updatedImage)}")
                } else {
                    val currentSelectedId = _uiState.value.selectedImage?.get("image_id")
                    Log.d(
                        VM_TRACE_TAG,
                        "Tags update failed: requestedImageId=$imageId currentUISelectedImageId=$currentSelectedId selectedImage=${imageSummary(_uiState.value.selectedImage)}",
                    )
                }
                _uiState.value = _uiState.value.copy(lastActionMessage = if (ok) "Tags updated." else "Tag update failed.")
            }
            if (ok) {
                refreshImageInState(imageId, updatedImage)
                refreshOperationSummaries(includeTags = true)
            }
        }
    }

    fun rebuildSearchIndex() {
        runIoAction {
            val ok = StandaloneRuntime.rebuildSearchIndex()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "Search index rebuilt." else "Search index rebuild failed.",
                )
            }
            refreshDashboard()
        }
    }

    fun optimizeDatabase() {
        runIoAction {
            val ok = StandaloneRuntime.optimizeDatabase()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "Database optimized." else "Database optimization failed.",
                )
            }
            refreshDashboard()
        }
    }

    fun maintainThumbnailCache(maxMb: Int) {
        val safeMb = maxMb.coerceAtLeast(1)
        runIoAction {
            val result = StandaloneRuntime.manageThumbnailCache(safeMb.toLong() * 1024L * 1024L)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastMaintenanceResult = result,
                    lastActionMessage = "Thumbnail cache maintenance completed.",
                )
            }
        }
    }

    fun clearThumbnailCache() {
        runIoAction {
            val result = StandaloneRuntime.manageThumbnailCache(0)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastMaintenanceResult = result,
                    lastActionMessage = "Thumbnail cache cleared.",
                )
            }
        }
    }

    fun refreshScanStatistics() {
        runIoAction {
            val runs = StandaloneRuntime.scanStatistics(limit = 100)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(scanRuns = runs)
            }
        }
    }

    fun updateLibrarySetting(key: String, value: String) {
        val normalizedKey = key.trim()
        if (normalizedKey.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Setting key is required.")
            return
        }
        runIoAction {
            val ok = StandaloneRuntime.updateSetting(normalizedKey, value)
            withContext(Dispatchers.Main) {
                val currentSettings = _uiState.value.settingsValues.toMutableMap()
                currentSettings[normalizedKey] = value
                _uiState.value = _uiState.value.copy(
                    settingsValues = currentSettings,
                    lastActionMessage = if (ok) "Setting saved." else "Setting save failed.",
                )
            }
        }
    }

    fun loadLibrarySetting(key: String, defaultValue: String = "") {
        val normalizedKey = key.trim()
        if (normalizedKey.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Setting key is required.")
            return
        }
        runIoAction {
            val value = StandaloneRuntime.getSetting(normalizedKey, defaultValue)
            withContext(Dispatchers.Main) {
                val currentSettings = _uiState.value.settingsValues.toMutableMap()
                currentSettings[normalizedKey] = value
                _uiState.value = _uiState.value.copy(
                    settingsValues = currentSettings,
                    lastActionMessage = "Setting loaded.",
                )
            }
        }
    }

    private var modelRegistryJob: Job? = null

    /** This screen must work even when an unrelated gallery/dashboard query fails. */
    fun refreshModelChoices() {
        modelRegistryJob?.cancel()
        _uiState.update { it.copy(modelRegistryStatus = "loading", modelRegistryProblem = "") }
        modelRegistryJob = viewModelScope.launch {
            try {
                val (choices, runs) = withContext(Dispatchers.IO) {
                    StandaloneRuntime.installedModelChoices() to StandaloneRuntime.listAiInstallRuns(limit = 120)
                }
                _uiState.update { it.copy(
                    modelChoices = choices, aiInstallRuns = runs, modelRegistryStatus = "loaded",
                    aiSettings = LocalModelEligibility.retainSelections(it.aiSettings, choices),
                ) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val detail = error.message.orEmpty().ifBlank { "Check storage and try again." }
                _uiState.update { it.copy(modelChoices = emptyList(), modelRegistryStatus = "failed",
                    modelRegistryProblem = "Could not read the local model registry. $detail") }
            }
        }
    }

    private fun modelAction(label: String, operation: suspend () -> Unit) {
        if (_uiState.value.modelActionPending) return
        _uiState.update { it.copy(modelActionPending = true, modelActionNotice = label) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { operation() }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val detail = error.message.orEmpty().ifBlank { "Check access to the installed package." }
                _uiState.update { it.copy(modelActionNotice = "Model operation failed. $detail") }
            } finally {
                _uiState.update { it.copy(modelActionPending = false) }
                if (isActive) refreshModelChoices()
            }
        }
    }

    fun refreshLocalAiState() {
        runIoAction {
            refreshLocalAiStateInternal(clearError = true)
        }
    }

    /** Lightweight status heartbeat: no 250-task, model, Fusion or cache scans. */
    private val heartbeatActive=java.util.concurrent.atomic.AtomicBoolean(false)
    fun refreshAutomationHeartbeat() {
        if(!heartbeatActive.compareAndSet(false,true))return
        runIoAction {
            try {
            // A full model/Knowledge snapshot can take minutes on a large
            // library. The generation/time merge already rejects old results.
            // Publish queue state before waiting for model readiness.
            val status = StandaloneRuntime.automationStatus()
            _uiState.update { state ->
                state.copy(aiOverview = AutomationSnapshotPolicy.merge(state.aiOverview, status))
            }
            // The verified-backup / FTS repair job runs after startup.
            // Refresh readiness while Organize is visible so its button
            // enables once migration succeeds (or shows the real blocker).
            val readiness = runCatching { StandaloneRuntime.automationReadiness() }
                .getOrElse { failure ->
                    Log.w("AsterionAutomation", "Readiness refresh unavailable; cannot reuse stale ready=true.", failure)
                    mapOf<String, Any>(
                        "ready" to false,
                        "state" to "unavailable",
                        "message" to "Analysis readiness could not be verified. Retrying automatically.",
                    )
                }
                .mapKeys { (key, _) -> "automation_readiness_$key" }
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiOverview = AutomationSnapshotPolicy.merge(_uiState.value.aiOverview, status + readiness),
                )
            }
            } finally { heartbeatActive.set(false) }
        }
    }

    fun clearFinishedAiDiagnostics() {
        runIoAction {
            val result = StandaloneRuntime.clearFinishedAiDiagnostics()
            refreshLocalAiStateInternal()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = result["message"]?.toString().orEmpty(),
                    errorMessage = if (result["ok"] == true) null else "Failed to hide historical diagnostics.",
                )
            }
        }
    }

    fun detectAiHardwareProfile() {
        runIoAction {
            val profile = StandaloneRuntime.detectAiHardwareProfile()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiHardwareProfile = profile,
                    lastActionMessage = "AI hardware profile refreshed.",
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun validateLocalAiInfrastructure() {
        runIoAction {
            val result = StandaloneRuntime.validateLocalAiInfrastructure()
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Local AI infrastructure is healthy."
                    } else {
                        "Local AI infrastructure validation failed."
                    },
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    private val automationStartActive=java.util.concurrent.atomic.AtomicBoolean(false)
    /** Inspect only live work; a long library run can have thousands of
     * completed predecessors. Never infer absence from a timeout. */
    internal fun automationWorkActive(context: Context): Boolean? = runCatching {
        WorkManager.getInstance(context.applicationContext).getWorkInfos(
            androidx.work.WorkQuery.Builder.fromUniqueWorkNames(listOf(LibraryAutomationWorker.UNIQUE_WORK_NAME))
                .addStates(listOf(androidx.work.WorkInfo.State.ENQUEUED, androidx.work.WorkInfo.State.RUNNING,
                    androidx.work.WorkInfo.State.BLOCKED)).build()
        ).get(1500, java.util.concurrent.TimeUnit.MILLISECONDS).isNotEmpty()
    }.getOrNull()

    /** The owner explicitly chose Resume on a retained but unscheduled run.
     * Re-register the same generation, not a new scan. The admission mutex
     * excludes a competing Start / watchdog; Pause and Stop still fence work
     * at the registration boundary even during the scheduler query. */
    internal fun restoreAutomationWorker(context: Context, expected: Long) {
        val app = context.applicationContext
        if (!automationStartActive.compareAndSet(false, true)) return
        runIoAction {
            try {
                StandaloneRuntime.withAutomationAdmission {
                    val active = automationWorkActive(app)
                    check(active != null) { "Android’s queue is unavailable. Try Resume again." }
                    val saved = StandaloneRuntime.automationCheckpoint()
                    if (!AutomationStartPolicy.canRestoreWorker(expected, StandaloneRuntime.automationStatus(),
                            saved, StandaloneRuntime.automationPauseRequested(), active)) return@withAutomationAdmission
                    val work = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                        .setInputData(workDataOf(LibraryAutomationWorker.FORCE_ALL_KEY to (saved["force_all"] == true),
                            LibraryAutomationWorker.GENERATION_KEY to expected)).build()
                    if (!StandaloneRuntime.registerAutomationWork(expected) {
                        LibraryAutomationWorker.ensureRecoveryScheduled(app)
                        WorkManager.getInstance(app).enqueueUniqueWork(
                            LibraryAutomationWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, work
                        ).result.get()
                    }) return@withAutomationAdmission
                    _uiState.update { it.copy(errorMessage = null) }
                }
            } finally {
                automationStartActive.set(false)
                refreshAutomationHeartbeat()
            }
        }
    }

    internal fun retryAutomationSource(context: Context, generation: Long, observedUpdate: Long) {
        val app = context.applicationContext
        if (!automationStartActive.compareAndSet(false, true)) return
        runIoAction {
            try {
                if (LibraryAutomationWorker.retrySourceNow(app, generation, observedUpdate))
                    _uiState.update { it.copy(errorMessage = null) }
            } finally {
                automationStartActive.set(false)
                refreshAutomationHeartbeat()
            }
        }
    }

    fun startLibraryAutomation(
        context: Context,
        forceAll: Boolean = false,
        resumeRequested: Boolean = false,
        restartFromBeginning: Boolean = false,
        failedOnly: Boolean = false,
    ) {
        // All SQLite counting and model readiness work is off the UI thread.
        val appContext = context.applicationContext
        if(!automationStartActive.compareAndSet(false,true))return
        runIoAction {
            try {
            StandaloneRuntime.initialize(appContext)
            val requestedGeneration = StandaloneRuntime.automationGeneration()
            StandaloneRuntime.withAutomationAdmission {
            if (StandaloneRuntime.automationGeneration() != requestedGeneration) return@withAutomationAdmission
            // KEEP alone is insufficient: resetting the persistent cursor
            // BEFORE enqueueUniqueWork could corrupt a still-running job.
            val manager = WorkManager.getInstance(appContext)
            val alreadyActive = manager.getWorkInfosForUniqueWork(
                LibraryAutomationWorker.UNIQUE_WORK_NAME
            ).get().any { !it.state.isFinished }
            val controlStatus = StandaloneRuntime.automationStatus()["automation_status"]
            val terminalControl=controlStatus in setOf("completed","failed","blocked","stopped","interrupted",
                "no_work","completed_with_errors","more_pending","review_pending")
            if (alreadyActive && (terminalControl || (resumeRequested && controlStatus in setOf("paused", "pausing")))) {
                // Retire only stale/finishing terminal work or explicitly
                // resumed paused work under the current generation guard.
                // A healthy queued/running generation must remain untouched.
                if (!StandaloneRuntime.finishAutomationControl(requestedGeneration) {
                    manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
                }) return@withAutomationAdmission
            } else if (alreadyActive) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        lastActionMessage = "Automation is already running or queued; its checkpoint was preserved.",
                    )
                }
                refreshLocalAiStateInternal()
                return@withAutomationAdmission
            }
            StandaloneRuntime.invalidateAutomationReadiness()
            val readiness = StandaloneRuntime.automationReadiness()
            // The migration snapshot/reconciliation is a transient dependency.
            // Preserve the user's Start request as a WorkManager job instead
            // of marking all 22K+ images failed before any was attempted.
            val startDecision = AutomationStartPolicy.decide(readiness)
            val waitingForKnowledge = startDecision == AutomationStartPolicy.Decision.WAIT_FOR_KNOWLEDGE
            val waitingForModel = startDecision == AutomationStartPolicy.Decision.WAIT_FOR_MODEL
            val waitingForSetup = waitingForKnowledge || waitingForModel
            if (startDecision == AutomationStartPolicy.Decision.BLOCKED) {
                val message = readiness["message"]?.toString().orEmpty()
                    .ifBlank { "Automation prerequisites are not execution-ready." }
                val previous = StandaloneRuntime.automationStatus()
                val generation = StandaloneRuntime.beginAutomationRun(requestedGeneration) ?: return@withAutomationAdmission
                StandaloneRuntime.updateAutomationStatus(
                    expectedGeneration = generation,
                    status = "failed",
                    total = (previous["automation_total"] as? Number)?.toInt() ?: 0,
                    processed = (previous["automation_processed"] as? Number)?.toInt() ?: 0,
                    failed = (previous["automation_failed"] as? Number)?.toInt() ?: 0,
                    review = (previous["automation_review"] as? Number)?.toInt() ?: 0,
                    skipped = (previous["automation_skipped"] as? Number)?.toInt() ?: 0,
                    message = message,
                )
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(lastActionMessage = "Automation blocked.", errorMessage = message)
                }
                refreshLocalAiStateInternal()
                return@withAutomationAdmission
            }
            if (!waitingForSetup) StandaloneRuntime.repairLegacyIncompleteAutomationStates()
            val previous = StandaloneRuntime.automationStatus()
            val checkpoint = StandaloneRuntime.automationCheckpoint()
            val status = previous["automation_status"]?.toString().orEmpty()
            val resumePlan = AutomationStartPolicy.resumePlan(status, checkpoint, forceAll,
                resumeRequested, restartFromBeginning, failedOnly)
            val resume = resumePlan.resume
            val effectiveForceAll = resumePlan.forceAll
            // An interrupted/failed previous run may contain retry_required
            // images BEFORE the durable cursor. Restart the keyset scan from
            // zero for pending rows, never skip unresolved past failures.
            val retryPending = resumePlan.retryPending
            val total = if (waitingForSetup && !(resume && !retryPending)) {
                // Real image count is refreshed by the worker after the
                // database migration finishes. Never reuse a stale 22K count.
                0
            } else if (resume && !retryPending) {
                (previous["automation_total"] as? Number)?.toInt() ?: 0
            } else {
                StandaloneRuntime.countAutomationImages(effectiveForceAll, failedOnly = resumePlan.failedOnly)
            }
            val completed = if (resume && !retryPending) (previous["automation_processed"] as? Number)?.toInt() ?: 0 else 0
            if (!StandaloneRuntime.finishAutomationControl(requestedGeneration) {
                LibraryAutomationWorker.ensureRecoveryScheduled(appContext)
            }) return@withAutomationAdmission
            val generation = StandaloneRuntime.prepareAutomationRun(
                expectedGeneration = requestedGeneration,
                resetCheckpoint = !resume || retryPending,
                forceAll = effectiveForceAll,
                failedOnly = resumePlan.failedOnly,
                total = total,
                processed = completed,
                failed = if (resume && !retryPending) (previous["automation_failed"] as? Number)?.toInt() ?: 0 else 0,
                review = if (resume && !retryPending) (previous["automation_review"] as? Number)?.toInt() ?: 0 else 0,
                skipped = if (resume && !retryPending) (previous["automation_skipped"] as? Number)?.toInt() ?: 0 else 0,
                message = if (waitingForKnowledge)
                    "Analysis queued; automatic start after safe Knowledge reconciliation. No image failed."
                    else if(waitingForModel) "Analysis queued; automatic start after visual model verification."
                    else if (resume) "Resuming automation from last saved image checkpoint."
                    else if (total == 0) "Analysis queued; preparing the authorised artwork catalogue."
                    else if (failedOnly) "Retrying $total failed or retryable image(s)."
                    else if (restartFromBeginning) "Starting from the first artwork; manual corrections are preserved."
                    else "Queued $total image(s) for paged automation.",
            ) ?: return@withAutomationAdmission
            val request = OneTimeWorkRequestBuilder<LibraryAutomationWorker>()
                .setInputData(workDataOf(LibraryAutomationWorker.FORCE_ALL_KEY to effectiveForceAll,
                    LibraryAutomationWorker.GENERATION_KEY to generation))
                .build()
            if (!StandaloneRuntime.registerAutomationWork(generation) {
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                // Repeated Start taps must never cancel a healthy 14K+ job.
                LibraryAutomationWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request,
            ).result.get()
            }) return@withAutomationAdmission
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (waitingForKnowledge)
                        "Analysis queued; awaiting safe Knowledge reconciliation."
                    else if(waitingForModel) "Analysis queued; preparing the visual model."
                    else if (resume) "Automation resumed." else "Automation queued.",
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
            }
            } finally { automationStartActive.set(false) }
        }
    }

    fun pauseLibraryAutomation(context: Context) {
        val appContext = context.applicationContext
        runIoAction {
            StandaloneRuntime.initialize(appContext)
            val generation = StandaloneRuntime.requestAutomationPause()
            val manager = WorkManager.getInstance(appContext)
            if (!StandaloneRuntime.finishAutomationControl(generation) {
            manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
            manager.cancelUniqueWork(LibraryAutomationWorker.RECOVERY_WORK_NAME).result.get()
            val current = StandaloneRuntime.automationStatus()
            com.ailm.android.workers.AutomationNotificationReceiver.showPausedNotification(appContext,
                (current["automation_processed"] as? Number)?.toInt() ?: 0,
                (current["automation_total"] as? Number)?.toInt() ?: 0)
            }) return@runIoAction
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(lastActionMessage = "Automation paused; checkpoint retained.")
            }
            refreshLocalAiStateInternal()
        }
    }

    fun resumeLibraryAutomation(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            (appContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                .cancel(com.ailm.android.workers.AutomationNotificationReceiver.PAUSED_NOTIFICATION_ID)
        }
        startLibraryAutomation(context, forceAll = false, resumeRequested = true)
    }

    fun stopLibraryAutomation(context: Context) {
        val appContext = context.applicationContext
        runIoAction {
            StandaloneRuntime.initialize(appContext)
            // Durable epoch changes before WorkManager cancellation. A late
            // result cannot publish counters, cursor, or a running status.
            val generation = StandaloneRuntime.stopAutomationRun()
            val manager = WorkManager.getInstance(appContext)
            if (!StandaloneRuntime.finishAutomationControl(generation) {
            manager.cancelUniqueWork(LibraryAutomationWorker.UNIQUE_WORK_NAME).result.get()
            manager.cancelUniqueWork(LibraryAutomationWorker.RECOVERY_WORK_NAME).result.get()
            runCatching {
                (appContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
                    .cancel(com.ailm.android.workers.AutomationNotificationReceiver.PAUSED_NOTIFICATION_ID)
            }
            }) return@runIoAction
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(lastActionMessage = "Automation stopped; checkpoint retained.", errorMessage = null)
            }
            refreshLocalAiStateInternal()
        }
    }

    fun pauseAiQueue() {
        runIoAction {
            val ok = StandaloneRuntime.pauseAiQueue()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "AI queue paused." else "Failed to pause AI queue.",
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun resumeAiQueue() {
        runIoAction {
            val ok = StandaloneRuntime.resumeAiQueue()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "AI queue resumed." else "Failed to resume AI queue.",
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun updateAiSetting(settingKey: String, settingValue: String) {
        val rawKey = settingKey.trim()
        if (rawKey.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "AI setting key is required.")
            return
        }
        val key = normalizeAiSettingKey(rawKey)
        val value = parseAiSettingValue(key, settingValue)

        runIoAction {
            val updated = StandaloneRuntime.updateAiSettings(mapOf(key to value))
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiSettings = updated.filterKeys { !LocalModelEligibility.sessionKey(it) } +
                        _uiState.value.aiSettings.filterKeys(LocalModelEligibility::sessionKey),
                    lastActionMessage = "AI setting updated: $key",
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun detectAiModelUpdates() {
        runIoAction {
            val updates = StandaloneRuntime.detectAiModelUpdates()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = mapOf(
                        "ok" to true,
                        "updates" to updates,
                        "count" to updates.size,
                    ),
                    lastActionMessage = "Detected ${updates.size} AI model update candidate(s).",
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun pruneAiCache() {
        runIoAction {
            val result = StandaloneRuntime.pruneAiCache()
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) "AI cache pruned." else "AI cache prune returned errors.",
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun verifyInstalledAiModel(modelId: String, version: String) {
        val normalizedModelId = modelId.trim()
        val normalizedVersion = version.trim()
        if (normalizedModelId.isBlank() || normalizedVersion.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id and version are required.")
            return
        }
        modelAction("Verifying $normalizedModelId@$normalizedVersion") {
            val result = StandaloneRuntime.verifyInstalledAiModel(
                mapOf(
                    "model_id" to normalizedModelId,
                    "version" to normalizedVersion,
                ),
            )
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                val notice = if (ok) "Verified $normalizedModelId@$normalizedVersion." else
                    result["message"]?.toString().orEmpty().ifBlank { "Verification failed. Check the installed package." }
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result, modelActionNotice = notice,
                    lastActionMessage = notice, errorMessage = if (ok) null else notice,
                )
            }
        }
    }

    fun removeInstalledAiModel(modelId: String, version: String = "") {
        val normalizedModelId = modelId.trim()
        if (normalizedModelId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id is required.")
            return
        }
        val normalizedVersion = version.trim()
        modelAction("Removing $normalizedModelId from the registry") {
            val payload = mutableMapOf<String, Any>(
                "model_id" to normalizedModelId,
                "delete_file" to false,
            )
            if (normalizedVersion.isNotBlank()) {
                payload["version"] = normalizedVersion
            }
            val result = StandaloneRuntime.removeAiModel(payload)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    modelActionNotice = if (ok) "Model unregistered. Local files retained." else
                        result["message"]?.toString().orEmpty().ifBlank { "Model could not be removed." },
                    lastActionMessage = if (ok) {
                        if (normalizedVersion.isBlank()) {
                            "Removed installed model: $normalizedModelId"
                        } else {
                            "Removed installed model: $normalizedModelId@$normalizedVersion"
                        }
                    } else {
                        "Failed to remove model: $normalizedModelId"
                    },
                    errorMessage = null,
                )
            }
        }
    }

    fun registerAvailableAiModel(form: Map<String, String>) {
        val normalizedModelId = form["model_id"]?.trim().orEmpty()
        if (normalizedModelId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id is required for model registration.")
            return
        }

        runIoAction {
            val payload = buildAiModelPayloadFromForm(form)
            val result = StandaloneRuntime.registerAvailableAiModel(payload)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Registered available model: $normalizedModelId"
                    } else {
                        "Failed to register available model: $normalizedModelId"
                    },
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun importLocalAiModel(form: Map<String, String>) {
        val normalizedModelId = form["model_id"]?.trim().orEmpty()
        val sourcePath = form["source_path"]?.trim().orEmpty()
        if (normalizedModelId.isBlank() || sourcePath.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id and source_path are required for local model import.")
            return
        }

        runIoAction {
            importLocalAiModelInternal(form, normalizedModelId, sourcePath)
        }
    }

    fun importLocalAiModelDocument(context: Context, uri: Uri, form: Map<String, String>) {
        val normalizedModelId = form["model_id"]?.trim().orEmpty()
        if (normalizedModelId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id is required for local model import.")
            return
        }

        runIoAction {
            modelImportMutex.withLock {
                _uiState.update { it.copy(modelInstallId = "", modelActionNotice = "") }
                var sourcePath = ""
                try {
                    val staged = stageModelDocument(context, uri)
                    sourcePath = staged.first
                    updateModelTransfer("installing", fileName = File(sourcePath).name)
                    importLocalAiModelInternal(
                        form = form + mapOf(
                            "source_uri" to uri.toString(),
                            "app_owned_staging" to "true",
                            "source_transfer_sha256" to staged.second,
                        ),
                        modelId = normalizedModelId,
                        sourcePath = sourcePath,
                    )
                } catch (error: Exception) {
                    updateModelTransfer("failed")
                    if (error is CancellationException) throw error
                    val reason = if (error is SecurityException) "Read permission expired. Choose the package again."
                        else error.message.orEmpty().ifBlank { "Could not copy the package. Check read access and free space." }
                    _uiState.update { it.copy(modelActionNotice = reason) }
                } finally {
                    if (sourcePath.isNotBlank()) File(sourcePath).deleteRecursively()
                }
            }
        }
    }

    fun importLocalAiModelPackageTree(context: Context, uri: Uri, form: Map<String, String>) {
        val normalizedModelId = form["model_id"]?.trim().orEmpty()
        if (normalizedModelId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id is required for local model import.")
            return
        }

        runIoAction {
            modelImportMutex.withLock {
                _uiState.update { it.copy(modelInstallId = "", modelActionNotice = "") }
                var sourcePath = ""
                try {
                    sourcePath = copyDocumentTreeToAppStorage(context, uri, "models")
                    updateModelTransfer("installing", fileName = File(sourcePath).name)
                    importLocalAiModelInternal(
                        form = form + mapOf(
                            "source_uri" to uri.toString(),
                            "app_owned_staging" to "true",
                        ),
                        modelId = normalizedModelId,
                        sourcePath = sourcePath,
                    )
                } catch (error: Exception) {
                    updateModelTransfer("failed")
                    if (error is CancellationException) throw error
                    val reason = if (error is SecurityException) "Read permission expired. Choose the package again."
                        else error.message.orEmpty().ifBlank { "Could not copy the package. Check read access and free space." }
                    _uiState.update { it.copy(modelActionNotice = reason) }
                } finally {
                    if (sourcePath.isNotBlank()) File(sourcePath).deleteRecursively()
                }
            }
        }
    }

    fun registerAiModelDownload(form: Map<String, String>) {
        val normalizedModelId = form["model_id"]?.trim().orEmpty()
        if (normalizedModelId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id is required for download registration.")
            return
        }

        runIoAction {
            val payload = buildAiModelPayloadFromForm(form).toMutableMap()
            form["priority"]?.trim()?.toIntOrNull()?.let { payload["priority"] = it }
            val result = StandaloneRuntime.registerAiModelDownload(payload)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Registered model download: $normalizedModelId"
                    } else {
                        "Failed to register model download: $normalizedModelId"
                    },
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
            refreshResourceArtifacts()
        }
    }

    fun setActiveAiModel(modelId: String, version: String = "", taskType: String = "") {
        val normalizedModelId = modelId.trim()
        val normalizedVersion = version.trim()
        if (normalizedModelId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "model_id is required to set active model.")
            return
        }
        if (normalizedVersion.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "version is required to activate an installed model.")
            return
        }

        val normalizedTaskType = normalizeTaskType(taskType)
        modelAction("Checking $normalizedModelId@$normalizedVersion for this session") {
            val result = StandaloneRuntime.activateInstalledAiModel(
                buildMap {
                    put("model_id", normalizedModelId)
                    put("version", normalizedVersion)
                    if (normalizedTaskType.isNotBlank()) {
                        put("task_type", normalizedTaskType)
                    }
                },
            )
            val ok = result["ok"].asBooleanOrFalse()
            val message = result["message"]?.toString()?.trim().orEmpty()
            val suffix = if (normalizedTaskType.isBlank()) "" else ".$normalizedTaskType"
            val activated = ok && result["activation_scope"] == "session" &&
                result["model_id"] == normalizedModelId && result["version"] == normalizedVersion &&
                result["task_type"] == normalizedTaskType
            withContext(Dispatchers.Main) {
                val previous = _uiState.value.aiSettings
                _uiState.value = _uiState.value.copy(
                    aiSettings = if (activated) previous + mapOf(
                        "active_model_id$suffix" to normalizedModelId,
                        "active_model_version$suffix" to normalizedVersion,
                    ) else previous,
                    modelActionNotice = if (activated) "Selected $normalizedModelId@$normalizedVersion for " +
                        normalizedTaskType.ifBlank { "compatible tasks" } + " this session."
                        else message.ifBlank { "The requested selection was not confirmed." },
                    aiLastPipelineResult = result,
                    lastActionMessage = if (activated) {
                        if (normalizedTaskType.isBlank()) {
                            "Active model set to $normalizedModelId@$normalizedVersion."
                        } else {
                            "Active model set for $normalizedTaskType: $normalizedModelId@$normalizedVersion."
                        }
                    } else {
                        message.ifBlank { "Model activation was rejected safely." }
                    },
                    errorMessage = if (activated) null else message.ifBlank {
                        "Model activation was rejected safely."
                    },
                )
            }
            // Keep successful activation session-scoped. A full settings refresh would
            // intentionally discard it because persistent active-model state is disabled until
            // runtime initialization is proven crash-safe.
        }
    }

    fun clearActiveAiModel(taskType: String = "") {
        val normalizedTaskType = normalizeTaskType(taskType)
        val suffix = if (normalizedTaskType.isBlank()) "" else ".$normalizedTaskType"
        val keysToClear = setOf(
            "active_model_id$suffix",
            "active_model_version$suffix",
        )
        val updated = _uiState.value.aiSettings.filterKeys { it !in keysToClear }
        _uiState.value = _uiState.value.copy(
            aiSettings = updated,
            modelActionNotice = "Session selection cleared.",
            lastActionMessage = if (normalizedTaskType.isBlank()) {
                "Cleared session model selection."
            } else {
                "Cleared session model selection for $normalizedTaskType."
            },
            errorMessage = null,
        )
    }

    fun importFusionDatabasePayload(payload: String, format: String = "json", replaceExisting: Boolean = false) {
        val sourcePayload = payload.trim()
        if (sourcePayload.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Fusion import payload is required.")
            return
        }

        runIoAction {
            importFusionDatabaseInternal(sourcePayload, format, replaceExisting)
        }
    }

    fun importFusionDatabaseDocument(context: Context, uri: Uri, format: String = "json", replaceExisting: Boolean = false) {
        runIoAction {
            importFusionDatabaseInternal(readDocumentText(context, uri), format, replaceExisting)
        }
    }

    fun exportFusionDatabaseSnapshot(format: String = "json", pretty: Boolean = true) {
        runIoAction {
            val exportPayload = StandaloneRuntime.exportFusionDatabase(
                format = format.trim().ifBlank { "json" },
                pretty = pretty,
            )
            val result = mapOf(
                "ok" to true,
                "action" to "export_fusion_database",
                "format" to format.trim().ifBlank { "json" },
                "pretty" to pretty,
                "bytes" to exportPayload.toByteArray().size,
                "preview" to exportPayload.take(4000),
            )
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = "Fusion database exported to in-memory payload preview.",
                    errorMessage = null,
                )
            }
        }
    }

    fun refreshFusionManagement() {
        runIoAction {
            val result = StandaloneRuntime.fusionManagementStatus() + mapOf("kind" to "fusion_management")
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastMaintenanceResult = result,
                    errorMessage = null,
                )
            }
        }
    }

    fun exportFusionManagement() {
        // Internal exports are backups only; the caller must use Android's
        // CreateDocument picker to obtain a user-accessible destination.
        runIoAction {
            val export = StandaloneRuntime.exportFusionDatabaseFile()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastMaintenanceResult = StandaloneRuntime.fusionManagementStatus() +
                        export + mapOf("kind" to "fusion_management"),
                    lastActionMessage = "Fusion backup saved internally.",
                    errorMessage = null,
                )
            }
        }
    }

    fun exportFusionManagementToUri(context: Context, targetUri: Uri) {
        runIoAction {
            try {
                val export = StandaloneRuntime.exportFusionDatabaseFile()
                val path = export["path"]?.toString().orEmpty()
                val backup = File(path)
                require(backup.isFile && backup.length() > 0) {
                    "Fusion export produced no readable file."
                }
                val output = context.contentResolver.openOutputStream(targetUri, "w")
                    ?: error("Cannot write to selected destination")
                val bytes = backup.inputStream().use { source ->
                    output.use { destination -> source.copyTo(destination, bufferSize = 131072) }
                }
                require(bytes > 0) { "Export destination is empty." }
                // Read through Android's selected provider. A successful copy
                // is not sufficient evidence that the exported file is usable.
                val expectedHash = export["sha256"]?.toString().orEmpty()
                val digest = MessageDigest.getInstance("SHA-256")
                val reopened = context.contentResolver.openInputStream(targetUri)
                    ?: error("Cannot reopen saved Fusion backup for verification.")
                val checkedBytes = reopened.use { source ->
                    val buffer = ByteArray(131072)
                    var count = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            digest.update(buffer, 0, read)
                            count += read
                        }
                    }
                    count
                }
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                require(checkedBytes == bytes && actualHash == expectedHash) {
                    "Saved backup failed readback verification. Original Fusion data is unchanged."
                }
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        lastMaintenanceResult = export + mapOf(
                            "kind" to "fusion_management", "destination_uri" to targetUri.toString(),
                            "exported_bytes" to bytes, "exported" to true,
                        ),
                        lastActionMessage = "Fusion backup saved and verified (" + bytes + " bytes).",
                        errorMessage = null,
                    )
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        errorMessage = "Fusion export failed: " +
                            (error.message ?: error.javaClass.simpleName),
                    )
                }
            }
        }
    }

    fun rebuildFusionManagement() {
        runIoAction {
            val result = StandaloneRuntime.rebuildFusionOptimizations() + mapOf("kind" to "fusion_management")
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastMaintenanceResult = result,
                    lastActionMessage = if (ok) "Fusion optimized structures rebuilt." else "Fusion rebuild requires attention.",
                    errorMessage = null,
                )
            }
        }
    }

    fun validateFusionDatabase() {
        runIoAction {
            val result = StandaloneRuntime.validateFusionDatabase()
            val ok = result["ok"].asBooleanOrFalse() || result["valid"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) "Fusion database validation passed." else "Fusion database validation reported issues.",
                    errorMessage = null,
                )
            }
        }
    }

    fun previewExternalImport(form: Map<String, String>) {
        val payload = buildExternalImportPayload(form) ?: return
        runIoAction {
            previewExternalImportInternal(payload)
        }
    }

    fun previewExternalImportDocument(context: Context, uri: Uri, form: Map<String, String>) {
        runIoAction {
            val payload = buildExternalImportPayload(form + mapOf("source" to readExternalImportDocument(context, uri, form)))
                ?: return@runIoAction
            previewExternalImportInternal(payload)
        }
    }

    fun previewKnowledgePackDocument(context: Context, uri: Uri, form: Map<String, String>) {
        runIoAction {
            val raw = readExternalImportDocument(context, uri, form)
            val result = StandaloneRuntime.previewKnowledgePackDocument(raw, uri.lastPathSegment.orEmpty())
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result + mapOf("kind" to "knowledge_pack_preview"),
                    lastActionMessage = result["message"]?.toString() ?: "Knowledge Pack preview ready.",
                    errorMessage = null,
                )
            }
        }
    }

    fun validateExternalImport(form: Map<String, String>) {
        val payload = buildExternalImportPayload(form) ?: return
        runIoAction {
            validateExternalImportInternal(payload)
        }
    }

    fun validateExternalImportDocument(context: Context, uri: Uri, form: Map<String, String>) {
        runIoAction {
            val payload = buildExternalImportPayload(form + mapOf("source" to readExternalImportDocument(context, uri, form)))
                ?: return@runIoAction
            validateExternalImportInternal(payload)
        }
    }

    fun validateKnowledgePackDocument(context: Context, uri: Uri, form: Map<String, String>) {
        runIoAction {
            val raw = readExternalImportDocument(context, uri, form)
            val result = StandaloneRuntime.validateKnowledgePackDocument(raw, uri.lastPathSegment.orEmpty())
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result + mapOf("kind" to "knowledge_pack_validation"),
                    lastActionMessage = result["message"]?.toString() ?: "Knowledge Pack validation completed.",
                    errorMessage = null,
                )
            }
        }
    }

    fun importExternalDatabase(form: Map<String, String>) {
        val payload = buildExternalImportPayload(form) ?: return
        runIoAction {
            importExternalDatabaseInternal(payload)
        }
    }

    fun importExternalDatabaseDocument(context: Context, uri: Uri, form: Map<String, String>) {
        runIoAction {
            val payload = buildExternalImportPayload(form + mapOf("source" to readExternalImportDocument(context, uri, form)))
                ?: return@runIoAction
            importExternalDatabaseInternal(payload)
        }
    }

    fun importKnowledgePackDocuments(uris: List<Uri>) {
        if (uris.isEmpty()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Choose at least one Knowledge file.")
            return
        }
        runIoAction {
            val results = StandaloneRuntime.importKnowledgePackDocuments(uris)
            val successful = results.filter { result -> result["ok"].asBooleanOrFalse() }
            val failures = results.filterNot { result -> result["ok"].asBooleanOrFalse() }
            val reference = successful.firstOrNull { result ->
                result["kind"]?.toString() == "immutable_knowledge_release"
            }
            val installedPacks = successful.count { result ->
                result["kind"]?.toString() != "immutable_knowledge_release"
            }
            val message = when {
                reference != null -> {
                    val series = (reference["series_entries"] as? Number)?.toInt() ?: 0
                    val tags = (reference["tag_entries"] as? Number)?.toInt() ?: 0
                    val characters = (reference["character_entries"] as? Number)?.toInt() ?: 0
                    val ignoredAliases = (reference["series_aliases_ignored"] as? Number)?.toInt() ?: 0
                    "Reference Knowledge imported: $series series, $tags taxonomy/tag entries" +
                        (if (characters > 0) ", $characters characters" else "") +
                        (if (ignoredAliases > 0) ", $ignoredAliases ambiguous series alias(es) ignored" else "") +
                        "."
                }
                installedPacks > 0 -> "Imported $installedPacks Knowledge Pack(s)."
                failures.isNotEmpty() -> "Knowledge import failed."
                else -> "No Knowledge content was imported."
            }
            val failureMessage = failures
                .mapNotNull { it["message"]?.toString()?.trim()?.takeIf(String::isNotBlank) }
                .distinct()
                .joinToString("\n")
                .takeIf(String::isNotBlank)

            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = mapOf("kind" to "knowledge_pack_import", "results" to results),
                    lastActionMessage = message,
                    knowledgeAutomationStatus = if (successful.isNotEmpty()) {
                        "Knowledge changed\nPending Fusion rebuild"
                    } else {
                        _uiState.value.knowledgeAutomationStatus
                    },
                    errorMessage = failureMessage,
                )
            }
            refreshResourceArtifacts()
        }
    }

    fun previewKnowledgePack(filename: String) {
        runIoAction {
            val result = StandaloneRuntime.previewKnowledgePack(filename)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result + mapOf("kind" to "knowledge_pack_preview"),
                    lastActionMessage = result["message"]?.toString() ?: "Knowledge Pack preview ready.",
                    errorMessage = null,
                )
            }
        }
    }

    fun replaceKnowledgePackDocument(filename: String, uri: Uri) {
        runIoAction {
            val result = StandaloneRuntime.replaceKnowledgePackDocument(filename, uri)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result + mapOf("kind" to "knowledge_pack_replace"),
                    lastActionMessage = result["message"]?.toString() ?: if (ok) "Knowledge Pack replaced." else "Knowledge Pack replacement failed.",
                    knowledgeAutomationStatus = if (ok) "Knowledge changed\nPending Fusion rebuild" else _uiState.value.knowledgeAutomationStatus,
                    errorMessage = null,
                )
            }
            if (ok) refreshResourceArtifacts()
        }
    }

    fun removeKnowledgePack(filename: String) {
        runIoAction {
            val ok = StandaloneRuntime.removeKnowledgePack(filename)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) "Knowledge Pack removed." else "Knowledge Pack removal failed.",
                    knowledgeAutomationStatus = if (ok) "Knowledge changed\nPending Fusion rebuild" else _uiState.value.knowledgeAutomationStatus,
                    errorMessage = null,
                )
            }
            if (ok) refreshResourceArtifacts()
        }
    }

    fun rollbackExternalImport(importId: String = "") {
        runIoAction {
            val normalized = importId.trim().ifBlank { null }
            val result = StandaloneRuntime.rollbackImport(normalized)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Rollback import completed."
                    } else {
                        "Rollback import was not applied."
                    },
                    errorMessage = null,
                )
            }
            refreshDashboard()
        }
    }

    fun cancelExternalImport(importId: String) {
        val normalized = importId.trim()
        if (normalized.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "import_id is required to cancel import.")
            return
        }

        runIoAction {
            val ok = StandaloneRuntime.cancelImport(normalized)
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = mapOf(
                        "ok" to ok,
                        "action" to "cancel_import",
                        "import_id" to normalized,
                    ),
                    lastActionMessage = if (ok) {
                        "Import cancellation requested: $normalized"
                    } else {
                        "Unable to request import cancellation: $normalized"
                    },
                    errorMessage = null,
                )
            }
        }
    }

    fun controlAiTask(taskId: String, action: String) {
        val normalizedTaskId = taskId.trim()
        val normalizedAction = action.trim().lowercase()
        if (normalizedTaskId.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "task_id is required.")
            return
        }
        if (normalizedAction !in setOf("cancel", "pause", "resume", "retry")) {
            _uiState.value = _uiState.value.copy(errorMessage = "Unsupported task action: $normalizedAction")
            return
        }

        runIoAction {
            val ok = when (normalizedAction) {
                "cancel" -> StandaloneRuntime.cancelAiTask(normalizedTaskId)
                "pause" -> StandaloneRuntime.pauseAiTask(normalizedTaskId)
                "resume" -> StandaloneRuntime.resumeAiTask(normalizedTaskId)
                "retry" -> StandaloneRuntime.retryAiTask(normalizedTaskId)
                else -> false
            }
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    lastActionMessage = if (ok) {
                        "Task ${normalizedAction.replaceFirstChar { it.uppercase() }} succeeded: $normalizedTaskId"
                    } else {
                        "Task ${normalizedAction.replaceFirstChar { it.uppercase() }} failed: $normalizedTaskId"
                    },
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    fun runSelectedImageAiPipeline(taskType: String, promptHint: String = "") {
        val normalizedTaskType = normalizeTaskType(taskType)
        if (normalizedTaskType.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "task_type is required.")
            return
        }
        val selected = _uiState.value.selectedImage
        val imageId = selected?.get("image_id").asIntOrZero()
        if (imageId <= 0) {
            _uiState.value = _uiState.value.copy(errorMessage = "Select an image before running AI pipelines.")
            return
        }

        runIoAction {
            val payload = linkedMapOf<String, Any>(
                "image_id" to imageId,
            )
            val prompt = promptHint.trim()
            if (prompt.isNotBlank()) {
                payload["prompt"] = prompt
                payload["style_hint"] = prompt
                payload["context"] = prompt
            }
            val payloadWithModelHint = withActiveModelHint(payload, normalizedTaskType)

            val result = when (normalizedTaskType) {
                "ocr" -> StandaloneRuntime.runOcrPipeline(payloadWithModelHint)
                "captioning" -> StandaloneRuntime.runCaptioningPipeline(payloadWithModelHint)
                "character_recognition" -> StandaloneRuntime.runCharacterRecognitionPipeline(payloadWithModelHint)
                "series_recognition" -> StandaloneRuntime.runSeriesRecognitionPipeline(payloadWithModelHint)
                "artist_recognition" -> StandaloneRuntime.runArtistRecognitionPipeline(payloadWithModelHint)
                "tag_prediction" -> StandaloneRuntime.runTagPredictionPipeline(payloadWithModelHint)
                "metadata_extraction" -> StandaloneRuntime.runMetadataExtractionPipeline(payloadWithModelHint)
                "prompt_generation" -> StandaloneRuntime.runPromptGenerationPipeline(payloadWithModelHint)
                "embedding_generation" -> StandaloneRuntime.runEmbeddingGenerationPipeline(payloadWithModelHint)
                "duplicate_detection" -> StandaloneRuntime.runDuplicateDetectionPipeline(payloadWithModelHint)
                "classification" -> StandaloneRuntime.runClassificationPipeline(payloadWithModelHint)
                "detection" -> StandaloneRuntime.runDetectionPipeline(payloadWithModelHint)
                "face_feature_extraction" -> StandaloneRuntime.runFaceFeatureExtractionPipeline(payloadWithModelHint)
                "knowledge_pack_execution" -> StandaloneRuntime.runKnowledgePackExecution(payloadWithModelHint)
                else -> StandaloneRuntime.runAiPipeline(payloadWithModelHint + mapOf("task_type" to normalizedTaskType))
            }

            val ok = result["ok"].asBooleanOrFalse()
            val resultMessage = result["message"]?.toString()?.trim().orEmpty()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "${humanTaskName(normalizedTaskType)} completed for image #$imageId."
                    } else {
                        buildString {
                            append("${humanTaskName(normalizedTaskType)} failed for image #$imageId")
                            if (resultMessage.isNotBlank()) append(": ").append(resultMessage)
                        }
                    },
                    errorMessage = if (ok) null else resultMessage.takeIf(String::isNotBlank),
                )
            }

            if (ok) {
                refreshImageInState(imageId)
                val latestTags = StandaloneRuntime.getTags()
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(tags = latestTags)
                }
            }
            refreshLocalAiStateInternal()
        }
    }

    fun runSelectedImageMultiStagePipeline(promptHint: String = "") {
        val selected = _uiState.value.selectedImage
        val imageId = selected?.get("image_id").asIntOrZero()
        if (imageId <= 0) {
            _uiState.value = _uiState.value.copy(errorMessage = "Select an image before running multi-stage AI pipelines.")
            return
        }

        val stages = listOf(
            "ocr",
            "captioning",
            "character_recognition",
            "series_recognition",
            "artist_recognition",
            "tag_prediction",
            "metadata_extraction",
            "classification",
            "detection",
            "face_feature_extraction",
            "prompt_generation",
        )

        runIoAction {
            val payload = linkedMapOf<String, Any>(
                "image_id" to imageId,
                "stages" to stages,
            )
            val prompt = promptHint.trim()
            if (prompt.isNotBlank()) {
                payload["prompt"] = prompt
                payload["style_hint"] = prompt
                payload["context"] = prompt
            }
            val payloadWithModelHint = withActiveModelHint(payload, "multi_stage")

            val result = StandaloneRuntime.runMultiStageAiPipeline(payloadWithModelHint)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Multi-stage AI pipeline completed for image #$imageId."
                    } else {
                        "Multi-stage AI pipeline failed for image #$imageId."
                    },
                    errorMessage = null,
                )
            }

            if (ok) {
                refreshImageInState(imageId)
                val latestTags = StandaloneRuntime.getTags()
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(tags = latestTags)
                }
            }
            refreshLocalAiStateInternal()
        }
    }

    fun runBatchAiPipelineForVisibleImages(taskType: String, maxItems: Int = 24) {
        val normalizedTaskType = normalizeTaskType(taskType)
        if (normalizedTaskType.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "task_type is required for batch pipeline.")
            return
        }

        val current = _uiState.value
        val sourceRows = if (current.searchResults.isNotEmpty()) current.searchResults else current.images
        val limit = maxItems.coerceIn(1, 200)
        val imageIds = sourceRows
            .mapNotNull { row ->
                val id = row["image_id"].asIntOrZero()
                if (id > 0) id else null
            }
            .distinct()
            .take(limit)
        if (imageIds.isEmpty()) {
            _uiState.value = _uiState.value.copy(errorMessage = "No visible images found for batch pipeline execution.")
            return
        }

        runIoAction {
            val items = imageIds.map { imageId ->
                mapOf(
                    "task_type" to normalizedTaskType,
                    "image_id" to imageId,
                )
            }
            val payloadWithModelHint = withActiveModelHint(
                mapOf(
                    "task_type" to normalizedTaskType,
                    "items" to items,
                ),
                normalizedTaskType,
            )
            val result = StandaloneRuntime.runAiBatchPipeline(
                payloadWithModelHint,
            )
            val ok = result["ok"].asBooleanOrFalse()
            val succeeded = result["succeeded"].asIntOrZero()
            val failed = result["failed"].asIntOrZero()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Batch ${humanTaskName(normalizedTaskType)} completed for ${imageIds.size} image(s)."
                    } else {
                        "Batch ${humanTaskName(normalizedTaskType)} finished with issues (ok=$succeeded, failed=$failed)."
                    },
                    errorMessage = null,
                )
            }

            if (normalizedTaskType == "tag_prediction") {
                val latestTags = StandaloneRuntime.getTags()
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(tags = latestTags)
                }
            }

            val selectedImageId = _uiState.value.selectedImage?.get("image_id").asIntOrZero()
            if (selectedImageId > 0 && selectedImageId in imageIds) {
                refreshImageInState(selectedImageId)
            }
            refreshLocalAiStateInternal()
        }
    }

    fun enqueueSelectedImageAiTask(taskType: String) {
        val normalizedTaskType = normalizeTaskType(taskType)
        if (normalizedTaskType.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "task_type is required.")
            return
        }
        val selected = _uiState.value.selectedImage
        val imageId = selected?.get("image_id").asIntOrZero()
        if (imageId <= 0) {
            _uiState.value = _uiState.value.copy(errorMessage = "Select an image before queueing AI tasks.")
            return
        }

        runIoAction {
            val payloadWithModelHint = withActiveModelHint(
                mapOf(
                    "task_type" to normalizedTaskType,
                    "image_id" to imageId,
                ),
                normalizedTaskType,
            )
            val result = StandaloneRuntime.enqueueAiTask(payloadWithModelHint)
            val ok = result["ok"].asBooleanOrFalse()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    aiLastPipelineResult = result,
                    lastActionMessage = if (ok) {
                        "Queued ${humanTaskName(normalizedTaskType)} for image #$imageId."
                    } else {
                        "Failed to queue ${humanTaskName(normalizedTaskType)} for image #$imageId."
                    },
                    errorMessage = null,
                )
            }
            refreshLocalAiStateInternal()
        }
    }

    private var ratingRead:Job?=null
    private var subjectRead:Job?=null
    private var ratingSelection=0L
    private var ratingSource:StandaloneRuntime.NexusRatingSource?=null
    private var ratingImageId:Int?=null

    /** Same immutable, revision-pinned selection the displayed score uses.
     * Do not replace a stale selection by resolving just its ID on tap. */
    internal fun comparisonSource(displayed:Map<String,Any>?):StandaloneRuntime.NexusRatingSource?{
        val selected=_uiState.value.selectedImage?:return null
        if(selected!=displayed)return null
        val source=ratingSource?:return null
        val id=selected["image_id"]?.toString()?.toIntOrNull()?:return null
        val metadata=selected["metadata"] as? Map<*,*>
        val bytes=(metadata?.get("size_bytes") as? Number)?.toLong()
        val modified=((metadata?.get("modified_at_ms")?:metadata?.get("last_modified_ms")) as? Number)?.toLong()
        return source.takeIf{id==ratingImageId && selected["uri"]==source.uri &&
            (bytes==null || bytes==source.bytes) && (modified==null || modified==source.modified)}
    }

    private fun loadRating(imageId:Int){
        ratingRead?.cancel()
        val selection=ratingSelection
        val selected=_uiState.value.selectedImage?:return
        val uri=selected["uri"]?.toString().orEmpty()
        val metadata=selected["metadata"] as? Map<*,*>
        val bytes=(metadata?.get("size_bytes") as? Number)?.toLong()
        val modified=((metadata?.get("modified_at_ms")?:metadata?.get("last_modified_ms")) as? Number)?.toLong()
        val expected=ratingSource
        ratingRead=viewModelScope.launch {
            fun stillSelected()=selection==ratingSelection&&
                _uiState.value.selectedImage?.get("image_id")?.toString()?.toIntOrNull()==imageId&&
                _uiState.value.selectedImage?.get("uri")==uri
            try{
                val (source,manual)=com.ailm.android.runtime.NexusMetadataRead.read{
                    val pinned=StandaloneRuntime.selectedRatingSource(imageId,uri,bytes,modified)
                    check(expected==null||expected==pinned)
                    val value=StandaloneRuntime.manualArtworkRating(imageId)
                    check(StandaloneRuntime.nexusRatingSource(imageId)==pinned)
                    pinned to value
                }
                if(!stillSelected())return@launch
                ratingSource=source
                ratingImageId=imageId
                _uiState.value=_uiState.value.copy(artworkRating=_uiState.value.artworkRating+
                    mapOf("manual_score" to manual,"read_state" to "checking"))
                val scores=com.ailm.android.runtime.NexusMetadataRead.read{
                    StandaloneRuntime.artworkRating(imageId).also{
                        check(StandaloneRuntime.nexusRatingSource(imageId)==source)
                    }
                }
                if(stillSelected())_uiState.value=_uiState.value.copy(artworkRating=scores+("read_state" to "loaded"))
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(stillSelected())_uiState.value=_uiState.value.copy(artworkRating=
                    _uiState.value.artworkRating+("read_state" to "unavailable"))
            }
        }
    }

    fun selectImage(image: Map<String, Any>) {
        ratingSelection++
        ratingSource=null
        ratingImageId=null
        ratingRead?.cancel()
        subjectRead?.cancel()
        val normalized = normalizeSelectedImage(image)
        val id = (normalized["image_id"] as? Number)?.toInt()
            ?: normalized["image_id"]?.toString()?.toIntOrNull()
        _uiState.value = _uiState.value.copy(
            selectedImage=normalized,artworkRating=mapOf("read_state" to "checking"),viewerDetails=null,
            errorMessage=null,lastActionMessage=null,
        )
        if (id != null && id > 0) {
            // Subject resolution may be unavailable without preventing a
            // retained score or technical suggestion from loading.
            loadRating(id)
            subjectRead=viewModelScope.launch{
                try{refreshViewerDetails(id)}
                catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){
                    if(_uiState.value.selectedImage?.get("image_id")?.toString()?.toIntOrNull()==id)
                        _uiState.value=_uiState.value.copy(errorMessage="Recognition details unavailable. Reopen the artwork to retry.")
                }
            }
        }
    }

    private suspend fun refreshViewerDetails(imageId: Int) {
        val details=com.ailm.android.runtime.NexusMetadataRead.read{StandaloneRuntime.viewerDetails(imageId)}
        withContext(Dispatchers.Main) {
            if (_uiState.value.selectedImage?.get("image_id")?.toString()?.toIntOrNull() == imageId) {
                _uiState.value = _uiState.value.copy(viewerDetails = details)
            }
        }
    }

    fun setArtworkFavorite(imageId: Int, favorite: Boolean) {
        runIoAction {
            if (StandaloneRuntime.setArtworkFavorite(imageId, favorite)) refreshViewerDetails(imageId)
        }
    }

    /** Precision overall score: 0..100; -1 clears the manual score. */
    fun rateArtwork(imageId: Int, stars: Int) {
        if (imageId <= 0 || stars !in -1..100) return
        val selected=_uiState.value.selectedImage?:return
        if(selected["image_id"]?.toString()?.toIntOrNull()!=imageId||
            _uiState.value.artworkRating["write_state"]=="saving")return
        val selection=ratingSelection
        val pinned=ratingSource?:return
        val source=pinned.uri
        if(selected["uri"]!=source)return
        ratingRead?.cancel()
        _uiState.value=_uiState.value.copy(artworkRating=_uiState.value.artworkRating+("write_state" to "saving"))
        viewModelScope.launch {
            val ok=try{
                withContext(Dispatchers.IO){
                    StandaloneRuntime.setSelectedArtworkRating(imageId,stars,pinned)&&
                        StandaloneRuntime.manualArtworkRating(imageId)==stars&&
                        StandaloneRuntime.nexusRatingSource(imageId)==pinned
                }
            }catch(cancelled:CancellationException){
                // Cancellation of this screen must not resurrect its UI. A
                // source cancelling its own operation, however, must release
                // the active slider instead of leaving it permanently saving.
                if(!isActive)throw cancelled
                false
            }catch(_:OutOfMemoryError){
                // A failed post-write preference update is not evidence that
                // SQLite rolled back. Do not retry a write or claim success.
                false
            }catch(_:Exception){false}
            val now=_uiState.value.selectedImage
            if(selection!=ratingSelection||now?.get("image_id")?.toString()?.toIntOrNull()!=imageId||
                now?.get("uri")!=source)return@launch
            val scores=_uiState.value.artworkRating
            _uiState.value=_uiState.value.copy(
                artworkRating=if(ok)scores+mapOf("manual_score" to stars,"write_state" to "saved")
                    else scores+mapOf("write_state" to "unconfirmed","read_state" to "unavailable"),
                lastActionMessage=if(ok)"Your artwork rating was saved." else null,
                errorMessage=if(ok)null else "Rating not confirmed. Reopen the original to check or retry."
            )
            if(ok)loadRating(imageId)
        }
    }

    fun rateArtworkDimension(imageId: Int, dimension: String, score: Int) {
        if (imageId <= 0 || score !in -1..100) return
        val selection=ratingSelection
        val pinned=ratingSource?:return
        val selected=_uiState.value.selectedImage?:return
        if(selected["image_id"]?.toString()?.toIntOrNull()!=imageId||selected["uri"]!=pinned.uri||
            _uiState.value.artworkRating["write_state"]=="saving")return
        ratingRead?.cancel()
        _uiState.value=_uiState.value.copy(artworkRating=_uiState.value.artworkRating+
            mapOf("write_state" to "saving","write_dimension" to dimension))
        viewModelScope.launch {
            val confirmed=try {
                withContext(Dispatchers.IO){
                    check(StandaloneRuntime.setArtworkRatingDimension(imageId,dimension,score,pinned))
                    val scores=StandaloneRuntime.artworkRating(imageId)
                    val dims=checkNotNull(scores["dimension_scores"] as? Map<*,*>)
                    check(scores["rating_source"]!=null&&scores["rating_source"]!="source_unindexed")
                    check(dims[dimension]==score.takeIf{it>=0}&&StandaloneRuntime.nexusRatingSource(imageId)==pinned)
                    scores
                }
            }catch(cancelled:CancellationException){
                if(!isActive)throw cancelled
                null
            }catch(_:OutOfMemoryError){null}
            catch(_:Exception){null}
            val now=_uiState.value.selectedImage
            if(selection!=ratingSelection||now?.get("image_id")?.toString()?.toIntOrNull()!=imageId||
                now?.get("uri")!=pinned.uri)return@launch
            _uiState.value=_uiState.value.copy(
                artworkRating=if(confirmed!=null)confirmed+("read_state" to "loaded")
                    else _uiState.value.artworkRating+mapOf("write_state" to "unconfirmed","read_state" to "unavailable"),
                lastActionMessage=if(confirmed!=null)"Quality dimension saved." else null,
                errorMessage=if(confirmed==null)"Quality rating not confirmed. Reopen the original to check or retry." else null
            )
        }
    }

    internal fun refreshArtworkGeometry(imageId: Int, row: Map<String, Any>) {
        _uiState.value = _uiState.value.withArtworkGeometry(imageId, row)
    }

    fun setActiveViewerContext(rows: List<Map<String, Any>>) {
        _uiState.value = _uiState.value.copy(activeViewerContext = rows)
    }

    fun clearActiveViewerContext() {
        _uiState.value = _uiState.value.copy(activeViewerContext = emptyList())
    }

    fun selectedImageUrl(): String? {
        val image = _uiState.value.selectedImage ?: return null
        return image["file_url"]?.toString()?.takeIf { it.isNotBlank() }
            ?: image["thumbnail_url"]?.toString()?.takeIf { it.isNotBlank() }
            ?: image["path"]?.toString()?.takeIf { it.isNotBlank() }
            ?: image["uri"]?.toString()?.takeIf { it.isNotBlank() }
    }

    fun previewFileOperations(payload: Map<String, Any>) {
        runIoAction {
            val response = StandaloneRuntime.previewFileOperations(payload)
            val ok = response["ok"] as? Boolean ?: false
            val preview = response["operations"] as? List<Map<String, Any>> ?: emptyList()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    fileOperationPreview = preview,
                    fileOperationResults = emptyList(),
                    fileOperationProgress = 0.0,
                    fileOperationRunning = false,
                    lastActionMessage = if (ok) "Prepared ${preview.size} operation(s)." else (response["message"]?.toString() ?: "Preview failed."),
                )
            }
        }
    }

    fun executeFileOperations(payload: Map<String, Any>) {
        runIoAction {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    fileOperationRunning = true,
                    fileOperationProgress = 0.0,
                    lastActionMessage = "Executing file operations...",
                )
            }
            try {
                val response = StandaloneRuntime.executeFileOperations(payload)
                val results = response["results"] as? List<Map<String, Any>> ?: emptyList()
                val undoAvailable = response["undo_available"] as? Boolean ?: false
                val ok = response["ok"] as? Boolean ?: false
                val hasSuccessfulResults = results.any { it["ok"] == true }
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        fileOperationResults = results,
                        fileOperationProgress = if (results.isEmpty()) 0.0 else 1.0,
                        fileOperationRunning = false,
                        fileOperationUndoAvailable = undoAvailable,
                        lastActionMessage = if (ok) {
                            response["message"]?.toString() ?: "Executed ${results.size} operation(s)."
                        } else {
                            response["message"]?.toString() ?: "Execution failed."
                        },
                        selectedImage = _uiState.value.selectedImage,
                        searchResults = _uiState.value.searchResults,
                        totalResults = _uiState.value.totalResults,
                    )
                }
                if (hasSuccessfulResults) {
                    applyFileOperationResultsToUi(payload, results)
                    refreshOperationSummaries(includeTags = true)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    if (_uiState.value.fileOperationRunning) {
                        _uiState.value = _uiState.value.copy(fileOperationRunning = false)
                    }
                }
            }
        }
    }

    fun executeFileOperationSequence(payloads: List<Map<String, Any>>) {
        if (payloads.isEmpty()) {
            return
        }
        runIoAction {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    fileOperationRunning = true,
                    fileOperationProgress = 0.0,
                    lastActionMessage = "Executing file operations...",
                )
            }

            try {
                val mergedResults = mutableListOf<Map<String, Any>>()
                var overallOk = true
                var undoAvailable = false

                for (payload in payloads) {
                    val response = StandaloneRuntime.executeFileOperations(payload)
                    val results = response["results"] as? List<Map<String, Any>> ?: emptyList()
                    val ok = response["ok"] as? Boolean ?: false
                    mergedResults += results
                    overallOk = overallOk && ok
                    if (response["undo_available"] as? Boolean == true) {
                        undoAvailable = true
                    }
                    if (results.any { it["ok"] == true }) {
                        applyFileOperationResultsToUi(payload, results)
                    }
                    if (!ok) {
                        break
                    }
                }

                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        fileOperationResults = mergedResults,
                        fileOperationProgress = if (mergedResults.isEmpty()) 0.0 else 1.0,
                        fileOperationRunning = false,
                        fileOperationUndoAvailable = undoAvailable,
                        lastActionMessage = if (overallOk) {
                            "Executed ${mergedResults.size} operation(s)."
                        } else {
                            "Execution failed."
                        },
                        selectedImage = _uiState.value.selectedImage,
                        searchResults = _uiState.value.searchResults,
                        totalResults = _uiState.value.totalResults,
                    )
                }

                if (mergedResults.any { it["ok"] == true }) {
                    refreshOperationSummaries(includeTags = true)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    if (_uiState.value.fileOperationRunning) {
                        _uiState.value = _uiState.value.copy(fileOperationRunning = false)
                    }
                }
            }
        }
    }

    fun undoLastFileOperations() {
        runIoAction {
            val response = StandaloneRuntime.undoLastFileOperations()
            val results = response["results"] as? List<Map<String, Any>> ?: emptyList()
            val ok = response["ok"] as? Boolean ?: false
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    fileOperationResults = results,
                    fileOperationUndoAvailable = false,
                    lastActionMessage = if (ok) "Undo executed (${results.size} operation(s))." else (response["message"]?.toString() ?: "Undo failed."),
                    selectedImage = _uiState.value.selectedImage,
                    searchResults = _uiState.value.searchResults,
                    totalResults = _uiState.value.totalResults,
                )
            }
            if (ok) {
                applyGroupedFileOperationResultsToUi(results)
                refreshOperationSummaries(includeTags = true)
            }
        }
    }

    private suspend fun applyGroupedFileOperationResultsToUi(results: List<Map<String, Any>>) {
        val successful = results.filter { it["ok"] == true }
        if (successful.isEmpty()) {
            return
        }
        val grouped = successful.groupBy { it["action"]?.toString()?.trim()?.lowercase().orEmpty() }
        grouped.forEach { (action, rows) ->
            if (action.isBlank()) {
                return@forEach
            }
            applyFileOperationResultsToUi(mapOf("action" to action), rows)
        }
    }

    private suspend fun applyFileOperationResultsToUi(payload: Map<String, Any>, results: List<Map<String, Any>>) {
        val successful = results.filter { it["ok"] == true }
        if (successful.isEmpty()) {
            return
        }

        val action = payload["action"]?.toString()?.trim()?.lowercase().orEmpty()
        when (action) {
            "rename_image", "batch_rename_images", "move_images", "batch_move" -> {
                val totalStart = SystemClock.elapsedRealtime()
                val operationName = when (action) {
                    "rename_image", "batch_rename_images" -> "rename"
                    else -> "move"
                }
                val ids = successful.mapNotNull { (it["image_id"] as? Number)?.toInt() }.distinct()
                if (ids.isNotEmpty()) {
                    val stage9Start = SystemClock.elapsedRealtime()
                    val latestById = ids.mapNotNull { id -> StandaloneRuntime.searchByImageId(id)?.let { id to it } }.toMap()
                    val stage9Ms = SystemClock.elapsedRealtime() - stage9Start
                    withContext(Dispatchers.Main) {
                        val stage8Start = SystemClock.elapsedRealtime()
                        val current = _uiState.value
                        val images = replaceRenamedImageRows(current.images, latestById)
                        val search = replaceRenamedImageRows(current.searchResults, latestById)
                        var selected = current.selectedImage
                        for ((id, latestRow) in latestById) {
                            if (selected?.resolvedImageIdOrZero() == id) {
                                selected = latestRow
                            }
                        }
                        _uiState.value = current.copy(
                            images = images,
                            searchResults = search,
                            selectedImage = selected,
                            totalResults = if (search.isEmpty()) current.totalResults else search.size,
                        )
                        val stage8Ms = SystemClock.elapsedRealtime() - stage8Start
                        val totalMs = SystemClock.elapsedRealtime() - totalStart
                        Log.d(FILE_OP_TIMING_TAG, "$operationName stage8_ui_refresh_ms=$stage8Ms")
                        Log.d(FILE_OP_TIMING_TAG, "$operationName stage9_post_processing_ms=$stage9Ms")
                        Log.d(FILE_OP_TIMING_TAG, "$operationName stage1to9_total_ms=$totalMs")
                    }
                }
            }
            "copy_images", "batch_copy" -> {
                val copiedIds = successful.mapNotNull { (it["copied_image_id"] as? Number)?.toInt() }
                    .filter { it > 0 }
                    .distinct()
                if (copiedIds.isNotEmpty()) {
                    val copiedRows = copiedIds.mapNotNull { StandaloneRuntime.searchByImageId(it) }
                    withContext(Dispatchers.Main) {
                        val current = _uiState.value
                        val existingIds = current.images.map { it["image_id"].asIntOrZero() }.toSet()
                        val toAdd = copiedRows.filter { it["image_id"].asIntOrZero() !in existingIds }
                        _uiState.value = current.copy(
                            images = current.images + toAdd,
                            searchResults = current.searchResults,
                            totalResults = current.totalResults,
                        )
                    }
                }
            }
            "delete_images", "batch_delete" -> {
                val deletedIds = successful.mapNotNull { (it["image_id"] as? Number)?.toInt() }.distinct().toSet()
                if (deletedIds.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        val current = _uiState.value
                        val images = current.images.filter { it["image_id"].asIntOrZero() !in deletedIds }
                        val search = current.searchResults.filter { it["image_id"].asIntOrZero() !in deletedIds }
                        val selected = current.selectedImage?.takeIf { it["image_id"].asIntOrZero() !in deletedIds }
                        _uiState.value = current.copy(
                            images = images,
                            searchResults = search,
                            selectedImage = selected,
                            totalResults = if (search.isEmpty()) current.totalResults else search.size,
                        )
                    }
                }
            }
            "rename_folder", "create_folder", "delete_folder" -> {
                applyFolderOperationResultsToUi(action, successful)
            }
        }
    }

    private fun replaceRenamedImageRows(
        rows: List<Map<String, Any>>,
        latestById: Map<Int, Map<String, Any>>,
    ): List<Map<String, Any>> {
        val replacedIds = mutableSetOf<Int>()
        return rows.mapNotNull { row ->
            val imageId = row.resolvedImageIdOrZero()
            val latest = latestById[imageId] ?: return@mapNotNull row
            if (replacedIds.add(imageId)) latest else null
        }
    }

    private suspend fun applyFolderOperationResultsToUi(action: String, results: List<Map<String, Any>>) {
        withContext(Dispatchers.Main) {
            val current = _uiState.value
            var folders = current.libraryFolders
            when (action) {
                "rename_folder" -> {
                    val replacements = results.mapNotNull { row ->
                        val oldUri = row["old_uri"]?.toString()?.trim().orEmpty()
                        val newUri = row["new_uri"]?.toString()?.trim().orEmpty()
                        if (oldUri.isBlank() || newUri.isBlank()) null else oldUri to newUri
                    }
                    if (replacements.isNotEmpty()) {
                        val replacementMap = replacements.toMap()
                        folders = folders.map { folder ->
                            val oldUri = folder["folder_uri"]?.toString().orEmpty()
                            val newUri = replacementMap[oldUri] ?: return@map folder
                            folder + mapOf("folder_uri" to newUri)
                        }
                    }
                }
                "create_folder" -> {
                    val existingUris = folders.mapNotNull { it["folder_uri"]?.toString() }.toSet()
                    val toAdd = results.mapNotNull { row ->
                        val uri = row["folder_uri"]?.toString()?.trim().orEmpty()
                        if (uri.isBlank() || uri in existingUris) {
                            null
                        } else {
                            mapOf(
                                "folder_uri" to uri,
                                "enabled" to true,
                                "added_at_ms" to System.currentTimeMillis(),
                                "last_scan_started_ms" to 0L,
                                "last_scan_completed_ms" to 0L,
                                "last_scan_status" to "",
                                "last_scan_count" to 0,
                            )
                        }
                    }
                    if (toAdd.isNotEmpty()) {
                        folders = folders + toAdd
                    }
                }
                "delete_folder" -> {
                    val removed = results.mapNotNull { it["folder_uri"]?.toString()?.trim() }
                        .filter { it.isNotBlank() }
                        .toSet()
                    if (removed.isNotEmpty()) {
                        folders = folders.filterNot { (it["folder_uri"]?.toString().orEmpty()) in removed }
                    }
                }
            }

            _uiState.value = current.copy(
                libraryFolders = folders,
                stats = current.stats + mapOf(
                    "total_folders" to folders.size,
                ),
            )
        }
    }

    fun clearFileOperationPreview() {
        _uiState.value = _uiState.value.copy(
            fileOperationPreview = emptyList(),
            fileOperationResults = emptyList(),
            fileOperationProgress = 0.0,
            fileOperationRunning = false,
        )
    }

    /** Read the full native Fusion family catalog, without using the
     * separate Review name/ID autocomplete state. */
    fun loadCanonicalTagPickerFamilies() {
        runIoAction {
            val snapshot = StandaloneRuntime.tagCategorySuggestions("")
            @Suppress("UNCHECKED_CAST")
            val families = snapshot["families"] as? List<Map<String, Any>> ?: emptyList()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(canonicalTagPickerFamilies = families)
            }
        }
    }

    fun selectReviewCanonicalFamily(family: String) {
        val key = family.trim().uppercase(java.util.Locale.ROOT)
        if (!Regex("^[A-Z]{2}$").matches(key)) return
        _uiState.value = _uiState.value.copy(
            reviewCanonicalFamily = key, reviewCanonicalOptions = emptyList())
        runIoAction {
            val options = StandaloneRuntime.canonicalFamilyOptions(key)
            withContext(Dispatchers.Main) {
                if (_uiState.value.reviewCanonicalFamily == key) {
                    _uiState.value = _uiState.value.copy(reviewCanonicalOptions = options)
                }
            }
        }
    }

    fun approveReview(itemId: String, note: String) {
        submitReviewAction(itemId, "approve", mapOf("note" to note))
    }

    fun dismissProcessing(itemId:String,type:String,updated:Long){
        submitReviewAction(itemId,"dismiss_processing",mapOf("type" to type,"updated" to updated))
    }

    fun saveReviewNote(itemId: String, note: String) {
        submitReviewAction(itemId, "note", mapOf("note" to note))
    }

    /**
     * Discard every pending Review notice in ONE SQLite update. Never invoke
     * hundreds of per-image recognition/completeness audits or a full gallery
     * refresh from this action: both can starve the UI while automation runs.
     * This does not delete images or suppress their saved tags.
     */
    fun discardAllReviews() {
        if (_uiState.value.reviewActionBusy) return
        _uiState.value = _uiState.value.copy(reviewActionBusy = true)
        runIoAction {
            try {
                val dismissed = StandaloneRuntime.discardAllPendingReviews()
                val queue = StandaloneRuntime.getReviewQueue()
                val liveStatus = StandaloneRuntime.automationStatus()
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        reviewQueue = queue,
                        aiOverview = _uiState.value.aiOverview + liveStatus,
                        lastActionMessage = "$dismissed Review notices discarded. Images, tags and corrections preserved.",
                    )
                }
            } finally {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(reviewActionBusy = false)
                }
            }
        }
    }

    /** One serialized queue update; never launch hundreds of competing
     * UI refreshes and database writers from a bulk Review button. */
    fun resolveReviews(itemIds: List<String>, action: String) {
        if (action !in setOf("approve", "reject") || _uiState.value.reviewActionBusy) return
        val ids = itemIds.map(String::trim).filter(String::isNotBlank).distinct().take(250)
        if (ids.isEmpty()) return
        _uiState.value = _uiState.value.copy(reviewActionBusy = true)
        runIoAction {
            var changed = 0
            var skipped = 0
            try {
                changed=StandaloneRuntime.resolveOptionalReviews(ids,action=="approve")
                skipped=(ids.size-changed).coerceAtLeast(0)
                val refreshed = StandaloneRuntime.getReviewQueue()
                val liveStatus = StandaloneRuntime.automationStatus()
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        reviewQueue = refreshed,
                        aiOverview = _uiState.value.aiOverview + liveStatus,
                        lastActionMessage = "$changed review decisions saved; $skipped require individual attention.",
                    )
                }
                // A rejection changes only Review rows. Never reload the
                // full gallery and all models after a bulk dismissal.
                if (action == "approve") refreshDashboard()
            } finally {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(reviewActionBusy = false)
                }
            }
        }
    }

    private var tagLookup: Job? = null

    /** Only an answer from the current query and registry publication may enable edits. */
    fun suggestNativeTag(input: String) {
        val query = input.take(100)
        val current = StandaloneRuntime.tagPreparation.value
        tagLookup?.cancel()
        _uiState.value = _uiState.value.copy(
            tagEditorQuery = query, tagEditorGeneration = 0L, tagEditorFailure = null,
            tagEditorFamilies = emptyList(), tagEditorMatches = emptyList(),
            tagEditorMessage = _uiState.value.tagEditorMessage.takeIf { _uiState.value.tagEditorQuery == query },
        )
        if (!current.ready) return
        tagLookup = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { StandaloneRuntime.tagEditorSuggestions(query) }
                if (StandaloneRuntime.tagPreparation.value !== current || _uiState.value.tagEditorQuery != query) return@launch
                @Suppress("UNCHECKED_CAST")
                val families = result["families"] as? List<Map<String, Any>> ?: emptyList()
                @Suppress("UNCHECKED_CAST")
                val matches = result["matches"] as? List<Map<String, Any>> ?: emptyList()
                check(families.isNotEmpty()) { "The category index returned no definitions." }
                _uiState.value = _uiState.value.copy(
                    tagEditorFamilies = families, tagEditorMatches = matches,
                    tagEditorGeneration = current.generation,
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (StandaloneRuntime.tagPreparation.value === current && _uiState.value.tagEditorQuery == query) {
                    _uiState.value = _uiState.value.copy(
                        tagEditorFailure = error.message.orEmpty().ifBlank { "Could not read the category index." },
                    )
                }
            }
        }
    }

    fun createNativeTag(name: String, familyCode: String) {
        runIoAction {
            val result = StandaloneRuntime.createNativeTag(name, familyCode)
            val message = result["message"]?.toString().orEmpty()
            val success = result["ok"] == true
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    tagEditorMessage = message,
                    lastActionMessage = if (success) message else _uiState.value.lastActionMessage,
                    errorMessage = if (success || result["status"] == "already_exists")
                        null else message,
                )
                suggestNativeTag(_uiState.value.tagEditorQuery)
            }
        }
    }

    fun renameNativeTag(tagId: String, name: String) {
        editNativeTag(tagId, name, rename = true)
    }

    fun addNativeTagAlias(tagId: String, alias: String) {
        editNativeTag(tagId, alias, rename = false)
    }

    private fun editNativeTag(tagId: String, value: String, rename: Boolean) {
        runIoAction {
            val result = if (rename) StandaloneRuntime.renameNativeTag(tagId, value)
                else StandaloneRuntime.addNativeTagAlias(tagId, value)
            val message = result["message"]?.toString().orEmpty()
            withContext(Dispatchers.Main) {
                val success = result["ok"] == true
                _uiState.value = _uiState.value.copy(
                    tagEditorMessage = message,
                    lastActionMessage = if (success) message else _uiState.value.lastActionMessage,
                    errorMessage = if (success) null else message,
                )
                suggestNativeTag(_uiState.value.tagEditorQuery)
            }
        }
    }

    fun editImageTag(imageId: Int, tagId: String, include: Boolean, subjectIndex: Int? = null) {
        val canonicalId = tagId.trim().uppercase()
        if (imageId <= 0 ||
            !Regex("[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*").matches(canonicalId)) {
            _uiState.value = _uiState.value.copy(
                errorMessage = "Enter a valid two-letter canonical tag ID, e.g. HC001.")
            return
        }
        if (_uiState.value.reviewActionBusy) return
        _uiState.value = _uiState.value.copy(reviewActionBusy = true)
        runIoAction {
            try {
            val ok = StandaloneRuntime.correctImageTag(imageId, canonicalId, include, subjectIndex)
            if (ok) refreshViewerDetails(imageId)
            val refreshed = if (ok) StandaloneRuntime.getReviewQueue() else emptyList()
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    reviewQueue = if (ok) refreshed else _uiState.value.reviewQueue,
                    lastActionMessage = if (ok) {
                        (if (include) "Added" else "Rejected") + " $canonicalId on image #$imageId."
                    } else "Select the correct character before editing its tags, or verify this canonical ID.",
                    errorMessage = if (ok) null else "Unable to correct tag $canonicalId.",
                )
            }
            } finally {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(reviewActionBusy = false)
                }
            }
        }
    }

    fun correctReview(itemId: String, charactersText: String, originalCharacter: Boolean, subjectIndex: Int?) {
        val characters = charactersText
            .split('|')
            .map(String::trim)
            .filter(String::isNotBlank)
        val correction = buildMap<String, Any> {
            put("original_character", originalCharacter)
            if (subjectIndex != null && characters.size <= 1) put("subject_index", subjectIndex)
            if (!originalCharacter && characters.isNotEmpty()) put("characters", characters)
        }
        submitReviewAction(
            itemId = itemId,
            action = "correct",
            payload = mapOf("correction" to correction),
        )
    }

    fun rejectReview(itemId: String, note: String) {
        submitReviewAction(itemId, "reject", mapOf("note" to note))
    }

    fun undoReview(itemId: String) {
        submitReviewAction(itemId, "undo")
    }

    override fun onCleared() {
        lowRatingCancellation?.cancel()
        searchCancellation?.cancel()
        scanPollingJob?.cancel()
        super.onCleared()
    }

    private fun ensureScanPolling() {
        if (scanPollingJob?.isActive == true) {
            return
        }
        scanPollingJob = viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                val state = _uiState.value.scanStatus
                if (state !in setOf("running", "paused", "queued", "in_progress")) {
                    break
                }
                updateScanState()
                delay(1200)
            }
        }
    }

    private suspend fun updateScanState() {
        try {
            val status = StandaloneRuntime.scanStatus()
            val state = status["status"]?.toString()?.ifBlank { "idle" } ?: "idle"
            val progress = status["progress"].asDoubleOrZero()
            val discovered = status["discovered_images"].asIntOrZero()

            val shouldRefreshData = state == "completed"
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(
                    scanStatus = state,
                    scanProgress = progress,
                    scanDiscoveredImages = discovered,
                    errorMessage = status["error"]?.toString()?.takeIf(String::isNotBlank),
                )
            }

            if (shouldRefreshData) {
                refreshDashboard()
            }
        } catch (t: Throwable) {
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(errorMessage = t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun Any?.asDoubleOrZero(): Double = when (this) {
        is Number -> this.toDouble()
        is String -> this.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    private fun Any?.asIntOrZero(): Int = when (this) {
        is Number -> this.toInt()
        is String -> this.toIntOrNull()
            ?: this.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toInt()
            ?: 0
        else -> 0
    }

    private fun Map<String, Any>.resolvedImageIdOrZero(): Int {
        val primary = this["image_id"].asIntOrZero()
        if (primary > 0) {
            return primary
        }
        val fallback = this["id"].asIntOrZero()
        if (fallback > 0) {
            return fallback
        }
        val metadata = this["metadata"] as? Map<*, *> ?: return 0
        val metadataImageId = metadata["image_id"].asIntOrZero()
        if (metadataImageId > 0) {
            return metadataImageId
        }
        return metadata["id"].asIntOrZero()
    }

    private fun reconcileSearchResults(
        currentImages: List<Map<String, Any>>,
        currentSearchResults: List<Map<String, Any>>,
        refreshedImages: List<Map<String, Any>>,
    ): List<Map<String, Any>> {
        val currentImageIds = currentImages.map { it.resolvedImageIdOrZero() }.filter { it > 0 }.toSet()
        val currentSearchIds = currentSearchResults.map { it.resolvedImageIdOrZero() }.filter { it > 0 }.toSet()
        if (currentSearchResults.isEmpty() || currentSearchIds == currentImageIds) {
            return refreshedImages
        }

        val refreshedById = refreshedImages.associateBy { it.resolvedImageIdOrZero() }
        val retainedIds = mutableSetOf<Int>()
        return currentSearchResults.mapNotNull { row ->
            val imageId = row.resolvedImageIdOrZero()
            // A 200-row dashboard refresh is NOT an authoritative snapshot of
            // a filtered/paged library. Keep already displayed results and
            // thumbnails even when they fall outside the new first page.
            val refreshed = refreshedById[imageId] ?: row
            if (imageId > 0 && !retainedIds.add(imageId)) null else refreshed
        }
    }

    private fun normalizeSelectedImage(image: Map<String, Any>): Map<String, Any> {
        val resolvedId = image.resolvedImageIdOrZero()
        if (resolvedId <= 0 || image["image_id"].asIntOrZero() == resolvedId) {
            return image
        }
        return image + mapOf("image_id" to resolvedId)
    }

    private fun updateImageState(imageId: Int, update: (Map<String, Any>) -> Map<String, Any>): Map<String, Any>? {
        val current = _uiState.value
        var updatedImage: Map<String, Any>? = null
        val updatedImages = current.images.map { image ->
            if (image.resolvedImageIdOrZero() == imageId) {
                val next = update(image)
                if (updatedImage == null) {
                    updatedImage = next
                }
                next
            } else {
                image
            }
        }
        val updatedSearchResults = current.searchResults.map { image ->
            if (image.resolvedImageIdOrZero() == imageId) {
                update(image)
            } else {
                image
            }
        }
        val updatedSelected = current.selectedImage?.let { image ->
            if (image.resolvedImageIdOrZero() == imageId) {
                update(image)
            } else {
                image
            }
        }
        _uiState.value = current.copy(
            images = updatedImages,
            searchResults = updatedSearchResults,
            selectedImage = updatedSelected,
        )
        return updatedImage
    }

    private fun submitReviewAction(
        itemId: String,
        action: String,
        payload: Map<String, Any> = emptyMap(),
    ) {
        if (_uiState.value.reviewActionBusy) return
        _uiState.value = _uiState.value.copy(reviewActionBusy = true)
        runIoAction {
            try {
                val updated = StandaloneRuntime.updateReview(
                    itemId = itemId, action = action, payload = payload,
                )
                val refreshed = if (updated) StandaloneRuntime.getReviewQueue() else null
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        reviewQueue = refreshed ?: _uiState.value.reviewQueue,
                        lastActionMessage = if (updated) {
                            when(action){
                                "note" -> "Review explanation saved."
                                "dismiss_processing" -> "Notice dismissed. Processing status and originals unchanged."
                                else -> "Review updated."
                            }
                        } else "Review change was not applied; the item remains pending.",
                    )
                }
                if (updated && action != "note") refreshDashboard()
            } finally {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(reviewActionBusy = false)
                }
            }
        }
    }

    private suspend fun refreshOperationSummaries(includeTags: Boolean) {
        val refreshedStats = runCatching { StandaloneRuntime.libraryStatistics() }.getOrNull()
        val refreshedFolders = runCatching { StandaloneRuntime.listLibraryFolders(includeDisabled = true) }.getOrNull()
        val refreshedTags = if (includeTags) runCatching { StandaloneRuntime.getTags() }.getOrNull() else null

        withContext(Dispatchers.Main) {
            val current = _uiState.value
            _uiState.value = current.copy(
                stats = refreshedStats ?: current.stats,
                libraryFolders = refreshedFolders ?: current.libraryFolders,
                tags = refreshedTags ?: current.tags,
            )
        }
    }

    private suspend fun refreshResourceArtifacts() {
        val refreshedDownloads = runCatching { StandaloneRuntime.listDownloads() }.getOrNull()
        val refreshedKnowledgePacks = runCatching { StandaloneRuntime.listKnowledgePacks() }.getOrNull()
        val refreshedKnowledgeSummary = runCatching { StandaloneRuntime.knowledgeSummary() }.getOrNull()

        withContext(Dispatchers.Main) {
            val current = _uiState.value
            _uiState.value = current.copy(
                downloads = refreshedDownloads ?: current.downloads,
                knowledgePacks = refreshedKnowledgePacks ?: current.knowledgePacks,
                knowledgeSummary = refreshedKnowledgeSummary ?: current.knowledgeSummary,
            )
        }
    }

    private suspend fun refreshLocalAiStateInternal(clearError: Boolean = false) {
        // A bounded single flight is shared with the heartbeat and dashboard.
        // Repeated refresh requests coalesce into one subsequent fresh read.
        // Publish demand before competing for the gate. The post-unlock check
        // closes the last-read/unlock race: a request is either consumed here
        // or owns the newly available gate itself, never silently abandoned.
        aiSnapshotPending.set(true)
        do {
            if (!aiSnapshotMutex.tryLock()) return
            try {
                while (aiSnapshotPending.getAndSet(false)) {
                    val snapshot = collectLocalAiSnapshot(_uiState.value)
                    withContext(Dispatchers.Main) {
                        _uiState.value = applyLocalAiSnapshot(_uiState.value, snapshot).copy(
                            errorMessage = if (clearError) null else _uiState.value.errorMessage,
                        )
                    }
                }
            } finally {
                aiSnapshotMutex.unlock()
            }
        } while (aiSnapshotPending.get())
    }

    private fun collectLocalAiSnapshot(fallback: AppUiState): LocalAiSnapshot {
        return LocalAiSnapshot(
            // Independent snapshots: a failed readiness probe must not hide fresh
            // progress or resurrect an older true readiness flag.
            overview = runCatching { StandaloneRuntime.localAiOverview() }
                .getOrElse { fallback.aiOverview } +
                runCatching { StandaloneRuntime.automationStatus() }.getOrDefault(emptyMap()) +
                runCatching { StandaloneRuntime.automationReadiness() }
                    .getOrElse {
                        mapOf<String, Any>(
                            "ready" to false,
                            "state" to "unavailable",
                            "message" to "Analysis readiness could not be verified. Retrying automatically.",
                        )
                    }.mapKeys { (key, _) -> "automation_readiness_$key" },
            executionChain = runCatching { StandaloneRuntime.localAiExecutionChain() }.getOrElse { fallback.aiExecutionChain },
            hardwareProfile = runCatching { StandaloneRuntime.latestAiHardwareProfile() }.getOrElse { fallback.aiHardwareProfile },
            backends = runCatching { StandaloneRuntime.listAiBackends() }.getOrElse { fallback.aiBackends },
            settings = runCatching { StandaloneRuntime.aiSettings() }.getOrElse { fallback.aiSettings },
            availableModels = runCatching { StandaloneRuntime.listAvailableAiModels() }.getOrElse { fallback.aiAvailableModels },
            installedModels = runCatching { StandaloneRuntime.listInstalledAiModels() }.getOrElse { fallback.aiInstalledModels },
            tasks = runCatching { StandaloneRuntime.listAiTasks(limit = 250) }.getOrElse { fallback.aiTasks },
            installRuns = runCatching { StandaloneRuntime.listAiInstallRuns(limit = 120) }.getOrElse { fallback.aiInstallRuns },
            executionSessions = runCatching { StandaloneRuntime.listAiExecutionSessions(limit = 200) }.getOrElse { fallback.aiExecutionSessions },
            runtimeHealthSnapshots = runCatching { StandaloneRuntime.listAiRuntimeHealthSnapshots(limit = 200) }.getOrElse { fallback.aiRuntimeHealthSnapshots },
            plugins = runCatching { StandaloneRuntime.listAiPlugins() }.getOrElse { fallback.aiPlugins },
            capabilities = runCatching { StandaloneRuntime.listAiCapabilities() }.getOrElse { fallback.aiCapabilities },
            cacheEntries = runCatching { StandaloneRuntime.listAiCacheEntries(limit = 200) }.getOrElse { fallback.aiCacheEntries },
            reviewQueue = runCatching { StandaloneRuntime.getReviewQueue() }.getOrElse { fallback.reviewQueue },
        )
    }

    private fun applyLocalAiSnapshot(state: AppUiState, snapshot: LocalAiSnapshot): AppUiState {
        return state.copy(
            aiOverview = AutomationSnapshotPolicy.merge(state.aiOverview, snapshot.overview),
            aiExecutionChain = snapshot.executionChain,
            aiHardwareProfile = snapshot.hardwareProfile,
            aiBackends = snapshot.backends,
            aiSettings = snapshot.settings.filterKeys { !LocalModelEligibility.sessionKey(it) } +
                state.aiSettings.filterKeys(LocalModelEligibility::sessionKey),
            aiAvailableModels = snapshot.availableModels,
            aiInstalledModels = snapshot.installedModels,
            aiTasks = snapshot.tasks,
            aiInstallRuns = snapshot.installRuns,
            aiExecutionSessions = snapshot.executionSessions,
            aiRuntimeHealthSnapshots = snapshot.runtimeHealthSnapshots,
            aiPlugins = snapshot.plugins,
            aiCapabilities = snapshot.capabilities,
            aiCacheEntries = snapshot.cacheEntries,
            reviewQueue = snapshot.reviewQueue,
        )
    }

    private fun normalizeAiSettingKey(input: String): String {
        val key = input.trim()
        if (key.startsWith("ai.")) {
            return key.removePrefix("ai.")
        }
        return key
    }

    private fun parseAiSettingValue(key: String, input: String): Any {
        val value = input.trim()
        if (key == "preferred_runtime_order") {
            return value
                .split(',', '|')
                .map { it.trim() }
                .filter { it.isNotBlank() }
        }
        if (value.equals("true", ignoreCase = true)) {
            return true
        }
        if (value.equals("false", ignoreCase = true)) {
            return false
        }
        value.toIntOrNull()?.let { return it }
        value.toLongOrNull()?.let { return it }
        value.toDoubleOrNull()?.let { return it }
        return value
    }

    private fun parseCsvValues(raw: String): List<String> {
        return raw
            .split(',', '|', ';', '\n', '\t')
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun parseBooleanInput(raw: String, defaultValue: Boolean = false): Boolean {
        val value = raw.trim().lowercase()
        if (value.isBlank()) {
            return defaultValue
        }
        return value in setOf("true", "1", "yes", "on")
    }

    private fun buildAiModelPayloadFromForm(form: Map<String, String>): Map<String, Any> {
        val payload = linkedMapOf<String, Any>()
        val modelId = form["model_id"]?.trim().orEmpty()
        if (modelId.isNotBlank()) {
            payload["model_id"] = modelId
        }
        val version = form["version"]?.trim().orEmpty()
        if (version.isNotBlank()) {
            payload["version"] = version
        }
        val displayName = form["display_name"]?.trim().orEmpty()
        if (displayName.isNotBlank()) {
            payload["display_name"] = displayName
        }
        val requiredRuntime = form["required_runtime"]?.trim().orEmpty()
        if (requiredRuntime.isNotBlank()) {
            payload["required_runtime"] = requiredRuntime
        }

        val supportedTasks = parseCsvValues(form["supported_tasks"].orEmpty())
        if (supportedTasks.isNotEmpty()) {
            payload["supported_tasks"] = supportedTasks
        }
        val supportedRuntimes = parseCsvValues(form["supported_runtimes"].orEmpty())
        if (supportedRuntimes.isNotEmpty()) {
            payload["supported_runtimes"] = supportedRuntimes
        }
        val dependencies = parseCsvValues(form["dependencies"].orEmpty())
        if (dependencies.isNotEmpty()) {
            payload["dependencies"] = dependencies
        }

        val source = form["source"]?.trim().orEmpty()
        if (source.isNotBlank()) {
            payload["source"] = source
        }
        val sourceUri = form["source_uri"]?.trim().orEmpty()
        if (sourceUri.isNotBlank()) {
            payload["source_uri"] = sourceUri
        }
        val hash = form["hash_sha256"]?.trim().orEmpty()
        if (hash.isNotBlank()) {
            payload["hash_sha256"] = hash
        }
        form["size_bytes"]?.trim()?.toLongOrNull()?.takeIf { it >= 0L }?.let {
            payload["size_bytes"] = it
        }

        val metadata = form["metadata_json"]?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(::parseModelMetadata)
            ?.toMutableMap()
            ?: linkedMapOf()
        form["inference_contracts_json"]?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let(::parseModelMetadata)
            ?.let { metadata["inference_contracts"] = it }
        if (metadata.isNotEmpty()) {
            payload["metadata"] = metadata
        }

        return payload
    }

    private fun parseModelMetadata(raw: String): Map<String, Any> {
        val parsed = LocalAiJson.fromJsonValue(JSONObject(raw)) as? Map<*, *>
            ?: throw IllegalArgumentException("Model metadata must be a JSON object.")
        return parsed.entries.associate { (key, value) ->
            key.toString() to (value ?: "")
        }
    }

    private fun buildExternalImportPayload(form: Map<String, String>): Map<String, Any>? {
        val source = form["source"]?.trim().orEmpty()
        if (source.isBlank()) {
            _uiState.value = _uiState.value.copy(errorMessage = "Import source is required.")
            return null
        }

        val payload = linkedMapOf<String, Any>(
            "source" to source,
            "replace_existing" to parseBooleanInput(form["replace_existing"].orEmpty(), defaultValue = false),
        )
        val importId = form["import_id"]?.trim().orEmpty()
        if (importId.isNotBlank()) {
            payload["import_id"] = importId
        }
        val sourceType = form["source_type"]?.trim().orEmpty()
        if (sourceType.isNotBlank()) {
            payload["source_type"] = sourceType
        }
        val conflict = form["conflict_strategy"]?.trim().orEmpty()
        if (conflict.isNotBlank()) {
            payload["conflict_strategy"] = conflict
        }
        val csvTable = form["csv_table_name"]?.trim().orEmpty()
        if (csvTable.isNotBlank()) {
            payload["csv_table_name"] = csvTable
        }
        return payload
    }

    private suspend fun importLocalAiModelInternal(
        form: Map<String, String>,
        modelId: String,
        sourcePath: String,
    ) {
        val payload = buildAiModelPayloadFromForm(form).toMutableMap()
        payload["source_path"] = sourcePath
        if (form["app_owned_staging"] == "true") {
            payload["app_owned_staging"] = true
            form["source_transfer_sha256"]?.trim()?.takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }?.let {
                payload["source_transfer_sha256"] = it.lowercase()
            }
        }

        // Generate an explicit install_id so we can observe progress while the runtime imports.
        val installId = java.util.UUID.randomUUID().toString()
        payload["install_id"] = installId
        _uiState.update { it.copy(modelInstallId = installId) }

        // Start a lightweight poller to refresh the install runs so the UI can show live status.
        val pollJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val runs = runCatching { StandaloneRuntime.listAiInstallRuns(limit = 120) }.getOrElse { emptyList() }
                    withContext(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(aiInstallRuns = runs)
                    }
                    val myRun = runs.firstOrNull { run -> run["install_id"]?.toString() == installId }
                    val status = myRun?.get("status")?.toString()?.lowercase().orEmpty()
                    if (status.isNotBlank() && status in setOf("succeeded", "failed", "cancelled", "removed")) {
                        break
                    }
                    kotlinx.coroutines.delay(400)
                }
            } catch (_: Throwable) {
            }
        }

        val result = runCatching { StandaloneRuntime.importLocalAiModel(payload) }.getOrElse { error ->
            mapOf("ok" to false, "message" to (error.message ?: error.javaClass.simpleName))
        }

        // Ensure poller finishes and we've got a final snapshot
        pollJob.cancel()
        pollJob.join()

        val ok = result["ok"].asBooleanOrFalse()
        val failureReason = sequenceOf(result["error"], result["message"])
            .mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
            .firstOrNull()
            .orEmpty()
        if (form["app_owned_staging"] == "true") {
            updateModelTransfer(if (ok) "completed" else "failed")
        }
        withContext(Dispatchers.Main) {
            _uiState.value = _uiState.value.copy(
                aiLastPipelineResult = result,
                modelActionNotice = if (ok) "Imported $modelId. Verify the installed files before selecting tasks."
                    else failureReason.ifBlank { "Import failed. Check the package format and read access." },
                lastActionMessage = if (ok) {
                    "Imported local model: $modelId"
                } else if (failureReason.isNotBlank()) {
                    "Failed to import local model: $modelId — $failureReason"
                } else {
                    "Failed to import local model: $modelId"
                },
                errorMessage = if (ok) null else failureReason.takeIf(String::isNotBlank),
            )
        }

        withContext(Dispatchers.Main) { refreshModelChoices() }
        refreshResourceArtifacts()
    }

    private suspend fun importFusionDatabaseInternal(payload: String, format: String, replaceExisting: Boolean) {
        val result = StandaloneRuntime.importFusionDatabase(
            payload = payload.trim(),
            format = format.trim().ifBlank { "json" },
            replaceExisting = replaceExisting,
        )
        val ok = result["ok"].asBooleanOrFalse()
        withContext(Dispatchers.Main) {
            _uiState.value = _uiState.value.copy(
                aiLastPipelineResult = result,
                lastActionMessage = if (ok) "Fusion database import completed." else "Fusion database import failed.",
                errorMessage = null,
            )
        }
        refreshResourceArtifacts()
        refreshDashboard()
    }

    private suspend fun previewExternalImportInternal(payload: Map<String, Any>) {
        val result = StandaloneRuntime.previewImport(payload)
        val ok = result["ok"].asBooleanOrFalse()
        withContext(Dispatchers.Main) {
            _uiState.value = _uiState.value.copy(
                aiLastPipelineResult = result,
                lastActionMessage = if (ok) "Import preview generated." else "Import preview failed.",
                errorMessage = null,
            )
        }
    }

    private suspend fun validateExternalImportInternal(payload: Map<String, Any>) {
        val result = StandaloneRuntime.validateImport(payload)
        val ok = result["ok"].asBooleanOrFalse()
        withContext(Dispatchers.Main) {
            _uiState.value = _uiState.value.copy(
                aiLastPipelineResult = result,
                lastActionMessage = if (ok) "Import validation passed." else "Import validation failed.",
                errorMessage = null,
            )
        }
    }

    private suspend fun importExternalDatabaseInternal(payload: Map<String, Any>) {
        val result = StandaloneRuntime.importDatabase(payload)
        val ok = result["ok"].asBooleanOrFalse()
        withContext(Dispatchers.Main) {
            _uiState.value = _uiState.value.copy(
                aiLastPipelineResult = result,
                lastActionMessage = if (ok) "External database import completed." else "External database import failed.",
                errorMessage = null,
            )
        }
        refreshResourceArtifacts()
        refreshDashboard()
    }

    private fun readExternalImportDocument(context: Context, uri: Uri, form: Map<String, String>): String {
        return if (form["source_type"]?.trim()?.lowercase() == "sqlite") {
            copyDocumentToAppStorage(context, uri, "knowledge-packs")
        } else {
            readDocumentText(context, uri)
        }
    }

    private fun readDocumentText(context: Context, uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Unable to open selected document.")
        return input.bufferedReader().use { it.readText() }
    }

    private fun copyDocumentToAppStorage(context: Context, uri: Uri, category: String): String {
        val directory = File(context.filesDir, "document-imports/$category")
        require(directory.exists() || directory.mkdirs()) { "Unable to prepare import storage." }
        val destination = File(directory, "${System.currentTimeMillis()}-${safeDocumentFileName(uri)}")
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Unable to open selected document.")
        input.use { source ->
            destination.outputStream().use { target -> source.copyTo(target) }
        }
        return destination.absolutePath
    }


    // Stream a cloud file exactly once into owned storage. Round Sync can expose
    // a slow, non-seekable remote content:// stream; no random seeks, cloud
    // rereads, or unnecessary metadata walks are performed.
    private fun updateModelTransfer(
        status: String,
        bytes: Long? = null,
        totalBytes: Long? = null,
        fileName: String? = null,
        filesCompleted: Int? = null,
    ) {
        _uiState.update { current -> current.copy(
            modelTransferStatus = status,
            modelTransferBytes = bytes ?: current.modelTransferBytes,
            modelTransferTotalBytes = totalBytes ?: current.modelTransferTotalBytes,
            modelTransferFileName = fileName ?: current.modelTransferFileName,
            modelTransferFilesCompleted = filesCompleted ?: current.modelTransferFilesCompleted,
        ) }
    }

    private fun stageModelDocument(context: Context, uri: Uri): Pair<String, String> {
        val directory = File(context.filesDir, "document-imports/models")
        require(directory.exists() || directory.mkdirs()) { "Unable to prepare model import storage." }
        val sourceName = runCatching { DocumentFile.fromSingleUri(context, uri)?.name }
            .getOrNull().orEmpty().ifBlank { safeDocumentFileName(uri) }
            .replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "model.bin" }
        val destination = File(directory, "${UUID.randomUUID()}-$sourceName")
        val expectedSize = runCatching { DocumentFile.fromSingleUri(context, uri)?.length() ?: 0L }
            .getOrDefault(0L).coerceAtLeast(0L)
        updateModelTransfer("transferring", bytes = 0L, totalBytes = expectedSize, fileName = sourceName, filesCompleted = 0)
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        var lastPublished = 0L
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Round Sync did not provide a readable model stream.")
            input.use { source ->
                destination.outputStream().buffered(256 * 1024).use { target ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        target.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read
                        if (copied - lastPublished >= 4L * 1024L * 1024L) {
                            updateModelTransfer("transferring", bytes = copied)
                            lastPublished = copied
                        }
                    }
                }
            }
            require(copied > 0L) { "The selected model file is empty." }
            if (expectedSize > 0 && copied != expectedSize) {
                throw java.io.IOException("Incomplete cloud transfer: received $copied of $expectedSize bytes.")
            }
            updateModelTransfer("transferring", bytes = copied, filesCompleted = 1)
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            return destination.absolutePath to hash
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    private fun copyDocumentTreeToAppStorage(context: Context, uri: Uri, category: String): String {
        val sourceRoot = DocumentFile.fromTreeUri(context, uri)
            ?: throw IllegalArgumentException("Unable to open selected model package folder.")
        val directory = File(context.filesDir, "document-imports/$category")
        require(directory.exists() || directory.mkdirs()) { "Unable to prepare import storage." }
        val destination = File(directory, UUID.randomUUID().toString())
        require(destination.mkdirs()) { "Unable to prepare package destination." }
        var totalCopied = 0L
        var lastPublished = 0L
        var completed = 0
        updateModelTransfer("transferring", bytes = 0L, totalBytes = 0L, fileName = "Model folder", filesCompleted = 0)

        fun copyChildren(source: DocumentFile, target: File) {
            source.listFiles().forEach { child ->
                val name = child.name?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.ifBlank { "package-file" }
                    ?: "package-file"
                val childTarget = File(target, name)
                require(childTarget.canonicalPath.startsWith(destination.canonicalPath + File.separator)) {
                    "Invalid package file path."
                }
                require(!childTarget.exists()) { "Package contains duplicate storage name: $name." }
                if (child.isDirectory) {
                    require(childTarget.mkdirs() || childTarget.isDirectory) {
                        "Unable to create package directory '$name'."
                    }
                    copyChildren(child, childTarget)
                } else if (child.isFile) {
                    updateModelTransfer("transferring", fileName = name)
                    val input = context.contentResolver.openInputStream(child.uri)
                        ?: throw IllegalArgumentException("Unable to read package file '$name'.")
                    input.use { sourceInput ->
                        childTarget.outputStream().buffered(256 * 1024).use { output ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                val read = sourceInput.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                totalCopied += read
                                if (totalCopied - lastPublished >= 4L * 1024L * 1024L) {
                                    updateModelTransfer("transferring", bytes = totalCopied)
                                    lastPublished = totalCopied
                                }
                            }
                        }
                    }
                    completed++
                    updateModelTransfer("transferring", bytes = totalCopied, filesCompleted = completed)
                }
            }
        }
        try {
            copyChildren(sourceRoot, destination)
            require(completed > 0) { "The model folder contains no readable files." }
            return destination.absolutePath
        } catch (error: Exception) {
            destination.deleteRecursively()
            throw error
        }
    }

    private fun safeDocumentFileName(uri: Uri): String {
        val candidate = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        return candidate.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "import.bin" }
    }

    private fun withActiveModelHint(payload: Map<String, Any>, taskType: String): Map<String, Any> {
        val current = _uiState.value
        val (id, version) = LocalModelEligibility.selection(current.aiSettings, current.modelChoices, taskType)
            ?: return payload
        return payload + mapOf("model_id" to id, "version" to version)
    }

    private fun normalizeTaskType(taskType: String): String {
        return taskType
            .trim()
            .lowercase()
            .replace('-', '_')
            .replace(' ', '_')
            .replace(Regex("_+"), "_")
    }

    private fun humanTaskName(taskType: String): String {
        return normalizeTaskType(taskType)
            .split('_')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
            .ifBlank { "AI task" }
    }

    private fun Any?.asBooleanOrFalse(): Boolean {
        return when (this) {
            is Boolean -> this
            is Number -> this.toInt() != 0
            is String -> this.equals("true", ignoreCase = true) || this == "1"
            else -> false
        }
    }

    private suspend fun refreshImageInState(imageId: Int, fallback: Map<String, Any>? = null) {
        val latestFromRepo = StandaloneRuntime.searchByImageId(imageId)
        Log.d(
            VM_TRACE_TAG,
            "ViewModel immediate SELECT result: imageId=$imageId repo=${imageSummary(latestFromRepo)} fallback=${imageSummary(fallback)}",
        )
        val latest = latestFromRepo ?: fallback ?: return
        withContext(Dispatchers.Main) {
            val current = _uiState.value
            Log.d(VM_TRACE_TAG, "selectedImage before replacement: imageId=$imageId value=${imageSummary(current.selectedImage)}")
            val updatedImages = current.images.map { image ->
                if (image.resolvedImageIdOrZero() == imageId) latest else image
            }
            val updatedSearchResults = current.searchResults.map { image ->
                if (image.resolvedImageIdOrZero() == imageId) latest else image
            }
            val updatedSelected = current.selectedImage?.let { image ->
                if (image.resolvedImageIdOrZero() == imageId) latest else image
            }
            _uiState.value = current.copy(
                images = updatedImages,
                searchResults = updatedSearchResults,
                selectedImage = updatedSelected,
            )
            Log.d(VM_TRACE_TAG, "selectedImage after replacement: imageId=$imageId value=${imageSummary(updatedSelected)}")
            Log.d(VM_TRACE_TAG, "ViewModel state updated: imageId=$imageId")
        }
    }

    private fun imageSummary(image: Map<String, Any>?): String {
        if (image == null) {
            return "null"
        }
        val metadata = image["metadata"] as? Map<*, *>
        val tags = when (val nested = metadata?.get("tags")) {
            is List<*> -> nested.mapNotNull { it?.toString() }.joinToString("|")
            is String -> nested
            else -> ""
        }
        return "id=${image["image_id"]} tags=$tags"
    }

    private fun runIoAction(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(errorMessage = t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }
}
