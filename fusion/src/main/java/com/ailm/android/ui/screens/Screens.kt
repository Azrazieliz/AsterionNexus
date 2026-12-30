@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package com.ailm.android.ui.screens

import com.ailm.android.runtime.PersonalRating

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.rememberUpdatedState
import com.ailm.android.ui.viewmodel.ArtworkWindow
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.ailm.android.runtime.ArtworkFolderPage
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import com.ailm.android.R
import com.ailm.android.startup.AppBootstrap
import com.ailm.android.runtime.RoundSyncBridge
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.ReviewProcessing
import com.ailm.android.runtime.CoreE08Junk
import com.ailm.android.runtime.AutomationStartPolicy
import com.ailm.android.runtime.FolderUriUtils
import com.ailm.android.ui.components.AsterionEmptyState
import com.ailm.android.ui.components.GalleryGlyph
import com.ailm.android.ui.components.GalleryLineIcon
import com.ailm.android.ui.components.AsterionProgressCard
import com.ailm.android.ui.components.AsterionStatusNotice
import com.ailm.android.ui.components.AsterionSectionHeader
import com.ailm.android.ui.components.AsterionMetric
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.ailm.android.ui.navigation.AppDestination
import com.ailm.android.ui.viewmodel.AppUiState
import com.ailm.android.ui.viewmodel.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlin.math.max
import kotlin.math.roundToInt

private const val PREFS_NAME = "ailm_android"
private const val PREF_LIBRARY_TREE_URI = "library_tree_uri"
private const val SAF_PERMISSION_TAG = "AilmSafPermission"
private const val UI_TRACE_TAG = "AilmTraceUI"

private fun artworkDisplayTitle(item: Map<String, Any>): String {
    val raw = sequenceOf("character_name", "display_title", "title", "filename", "name", "path", "uri")
        .mapNotNull { item[it]?.toString()?.trim()?.takeIf(String::isNotBlank) }
        .firstOrNull().orEmpty()
    if (raw.isBlank()) return "Artwork"
    val leaf = Uri.decode(raw).substringBefore('?').substringAfterLast('/').substringAfterLast('\\')
    val stem = leaf.substringBeforeLast('.', leaf)
    val cleaned = stem.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
    val match = Regex("^illust[ -](\\d+)(?:[ -]\\d+)*$", RegexOption.IGNORE_CASE).matchEntire(cleaned)
    return if (match != null) {
        "Illustration " + match.groupValues[1]
    } else cleaned.take(90).ifBlank { "Artwork" }
}

/**
 * Preserve the source's recorded pixel aspect ratio. No crop or artificial
 * square image framing; only a bounded fallback for missing/corrupt metadata.
 * Thumbnail decoding stays cached so large remote artwork is not repeatedly
 * downloaded while scrolling.
 */
private fun artworkAspectRatio(item: Map<String, Any>): Float {
    val metadata = item["metadata"] as? Map<*, *>
    val width = (metadata?.get("width") as? Number)?.toFloat() ?: 0f
    val height = (metadata?.get("height") as? Number)?.toFloat() ?: 0f
    val provided = (metadata?.get("aspect_ratio") as? Number)?.toFloat()
    val actual = if (width > 0f && height > 0f) width / height else provided ?: 1f
    return actual.takeIf { it.isFinite() && it in 0.1f..10f } ?: 1f
}

@Composable
private fun ArtworkAspectCard(
    item: Map<String, Any>,
    onOpen: () -> Unit,
) {
    val description = artworkDisplayTitle(item)
    val sources = ArtworkPreviewSources.fromImage(item)
    val source = sources.preferred
    // Preserve the source's actual dimensions. Provider thumbnails can have
    // dimensions different from stale database metadata; update layout after
    // decoding, instead of letterboxing inside a fixed Material Card.
    var visibleAspect by remember(source) {
        mutableStateOf(artworkAspectRatio(item))
    }
    val tile = Modifier.fillMaxWidth().aspectRatio(visibleAspect)
    if (source == null) {
        Box(modifier = tile.clickable(onClick = onOpen),
            contentAlignment = Alignment.Center) {
            Text("Preview unavailable", style = MaterialTheme.typography.bodySmall)
        }
    } else {
        ImageTile(
            model = source,
            contentDescription = description,
            modifier = tile.clickable(onClick = onOpen),
            contentScale = ContentScale.Fit,
            preferPreview = true,
            fallbackModel = sources.original,
            onDecodedAspectRatio = { ratio ->
                if (kotlin.math.abs(ratio - visibleAspect) > 0.015f) visibleAspect = ratio
            },
        )
    }
}

@Composable
private fun ArtworkViewerDestination(
    state: AppUiState,
    appViewModel: AppViewModel,
    onNavigate: (AppDestination) -> Unit,
    artworkMetadataOnly: Boolean,
) {
    ImageViewerScreen(
        state = state,
        imageUrl = appViewModel.selectedImageUrl(),
        onSetTags = appViewModel::setImageTags,
        onRateArtwork = appViewModel::rateArtwork,
        onRateArtworkDimension = appViewModel::rateArtworkDimension,
        onLoadTagFamilies = appViewModel::loadCanonicalTagPickerFamilies,
        onSelectTagFamily = appViewModel::selectReviewCanonicalFamily,
        onEditCanonicalTag = appViewModel::editImageTag,
        onFavorite = appViewModel::setArtworkFavorite,
        onSelectImage = appViewModel::selectImage,
        onNavigate = onNavigate,
        metadataOnly=artworkMetadataOnly,
    )
}

@Composable
fun ScreenScaffold(
    destination: AppDestination,
    onNavigate: (AppDestination) -> Unit,
    appViewModel: AppViewModel,
    artworkMetadataOnly:Boolean=false,
    artworkSuggestionsOnly:Boolean=false,
) {
    val state by appViewModel.uiState.collectAsState()
    // Nexus has already registered and selected this one original. Opening
    // its metadata must not also bootstrap the donor dashboard, enumerate
    // the library, poll scans or install unrelated activity launchers.
    if (artworkMetadataOnly && destination == AppDestination.ImageViewer) {
        ArtworkViewerDestination(state, appViewModel, onNavigate, true)
        return
    }
    if(artworkSuggestionsOnly){
        ArtworkPreferenceSuggestions(
            lowRatingSuggestions = state.lowRatingSuggestions,
            lowRatingLoading = state.lowRatingLoading,
            lowRatingScanning = state.lowRatingScanning,
            lowRatingKept = state.lowRatingKept,
            lowRatingHasMore = state.lowRatingHasMore,
            lowRatingStatus = state.lowRatingStatus,
            lowRatingExamples = state.lowRatingExamples,
            lowRatingAppliedThreshold = state.lowRatingAppliedThreshold,
            onKeepLowRated = appViewModel::keepLowRatedArtwork,
            onFindLowRated = appViewModel::findLowRatedArtwork,
            onStop = appViewModel::cancelLowRatingScan,
            onOpenSuggestion={item->appViewModel.openLowRatedArtwork(item){onNavigate(AppDestination.ImageViewer)}}
        )
        return
    }
    val context = LocalContext.current
    val prefs = remember(context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    // Notification permission belongs to the explicit Start/Reprocess action,
    // never to Activity.onCreate or the branded opening animation.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }
    val requestAutomationNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    var cloudOpenFeedback by rememberSaveable { mutableStateOf("") }
    var roundSyncPackage by rememberSaveable {
        mutableStateOf(
            context.getSharedPreferences("asterion_round_sync", Context.MODE_PRIVATE)
                .getString("package", RoundSyncBridge.DEFAULT_PACKAGE).orEmpty().let {
                    if(it=="de.felixnuesse.extract") RoundSyncBridge.DEFAULT_PACKAGE else it
                },
        )
    }
    val roundSyncBridge = remember(context) { RoundSyncBridge(context) }
    var roundSyncFeedback by rememberSaveable { mutableStateOf("") }
    val openRoundSync: () -> Unit = {
        val packageName = roundSyncPackage.trim()
        context.getSharedPreferences("asterion_round_sync", Context.MODE_PRIVATE)
            .edit().putString("package", packageName).apply()
        roundSyncFeedback = roundSyncBridge.openApp(packageName).message
    }

    val fusionExportLauncher = rememberLauncherForActivityResult(
        // Generic binary MIME is accepted by more Android SAF and cloud providers.
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { destination ->
        if (destination != null) appViewModel.exportFusionManagementToUri(context, destination)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val uriText = uri.toString()
            val persisted = persistAndVerifyTreePermission(context, uri)
            if (persisted) {
                prefs.edit().putString(PREF_LIBRARY_TREE_URI, uriText).apply()
                appViewModel.setLibraryUri(uriText)
                cloudOpenFeedback = ""
            } else {
                // Do not erase a previously working library when an experimental
                // cloud provider cannot grant a persistent document tree.
                cloudOpenFeedback = "Folder permission was not granted. Select Asterion TeraBox in the system picker; your existing library is unchanged."
            }
            appViewModel.refreshDashboard()
        }
    }

    val folderManagerAddLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val persisted = persistAndVerifyTreePermission(context, uri)
            if (persisted) {
                val uriText = uri.toString()
                appViewModel.setLibraryUri(uriText)
                appViewModel.addLibraryFolder(uriText)
            }
        }
    }

    // Supports any remotely exposed document (not only artwork), without
    // mirroring TeraBox locally or importing the file into the image database.
    val cloudFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val mimeType = runCatching { context.contentResolver.getType(uri) }
                .getOrNull().orEmpty().ifBlank { "*/*" }
            val viewIntent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mimeType)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            cloudOpenFeedback = try {
                context.startActivity(Intent.createChooser(viewIntent, "Open cloud file"))
                ""
            } catch (error: Exception) {
                "Unable to open cloud file (${error.javaClass.simpleName}). Open Asterion Rounder, connect TeraBox and select its documents in the Android picker."
            }
        }
    }

    val cloudImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                val resolver = context.contentResolver
                val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val persisted = runCatching {
                    resolver.takePersistableUriPermission(uri, readWrite)
                }.isSuccess
                if (!persisted) {
                    runCatching {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            }
            appViewModel.importCloudImages(uris)
        }
    }

    var selectedModelDocument by remember { mutableStateOf<Uri?>(null) }
    var selectedModelPackageTree by remember { mutableStateOf<Uri?>(null) }
    var selectedFusionDocument by remember { mutableStateOf<Uri?>(null) }
    var selectedKnowledgeDocument by remember { mutableStateOf<Uri?>(null) }
    var selectedKnowledgeDocumentName by remember { mutableStateOf("") }
    var selectedKnowledgeDocumentIsArchive by remember { mutableStateOf(false) }
    var selectedKnowledgePackDocuments by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var replacingKnowledgePackName by remember { mutableStateOf("") }

    val modelDocumentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            selectedModelDocument = uri
            selectedModelPackageTree = null
        }
    }

    val modelPackagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        // Immediate copy needs the picker read grant only, never a persisted write grant.
        if (uri != null) {
            selectedModelPackageTree = uri
            selectedModelDocument = null
        }
    }

    val fusionDocumentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            selectedFusionDocument = uri
        }
    }

    val knowledgeDocumentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            selectedKnowledgeDocument = uri
            val displayName = runCatching {
                DocumentFile.fromSingleUri(context, uri)?.name
            }.getOrNull().orEmpty().ifBlank {
                uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            }
            val mime = runCatching {
                context.contentResolver.getType(uri)?.lowercase().orEmpty()
            }.getOrDefault("")
            val hasZipSignature = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val signature = ByteArray(4)
                    val count = input.read(signature)
                    count == 4 &&
                        signature[0] == 0x50.toByte() &&
                        signature[1] == 0x4B.toByte() &&
                        (
                            (signature[2] == 0x03.toByte() && signature[3] == 0x04.toByte()) ||
                                (signature[2] == 0x05.toByte() && signature[3] == 0x06.toByte()) ||
                                (signature[2] == 0x07.toByte() && signature[3] == 0x08.toByte())
                            )
                } ?: false
            }.getOrDefault(false)
            selectedKnowledgeDocumentName = displayName.ifBlank { "Selected document" }
            selectedKnowledgeDocumentIsArchive =
                displayName.lowercase().endsWith(".zip") ||
                    mime in setOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/x-zip",
                    ) ||
                    hasZipSignature
        }
    }

    val knowledgePackDocumentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        selectedKnowledgePackDocuments = uris
    }

    val knowledgePackReplacementPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && replacingKnowledgePackName.isNotBlank()) {
            appViewModel.replaceKnowledgePackDocument(replacingKnowledgePackName, uri)
        }
        replacingKnowledgePackName = ""
    }

    LaunchedEffect(Unit) {
        // ScreenScaffold is composed for every destination; initialize only once
        // per activity-scoped ViewModel, never on each bottom-tab switch.
        if (!appViewModel.claimBootstrapOnce()) return@LaunchedEffect
        val persistedUri = prefs.getString(PREF_LIBRARY_TREE_URI, null).orEmpty()
        val restoredUri = if (persistedUri.isNotBlank() && hasPersistedTreePermission(context, persistedUri)) {
            persistedUri
        } else {
            if (persistedUri.isNotBlank()) {
                Log.w(SAF_PERMISSION_TAG, "Clearing stale SAF URI with missing persisted permission: $persistedUri")
                prefs.edit().remove(PREF_LIBRARY_TREE_URI).apply()
            }
            ""
        }
        appViewModel.initializeConfiguration(restoredUri)
        appViewModel.reportStartupPreparing()
        // The application bootstraps the existing SQLite/Fusion runtime on a
        // background thread. A premature first query previously failed once
        // and then left the opening gallery permanently blank.
        AppBootstrap.awaitInitialization()
        if (AppBootstrap.isRuntimeInitialized()) {
            appViewModel.refreshDashboard()
            appViewModel.refreshScanStatus()
        } else {
            appViewModel.reportStartupFailure(
                "Gallery initialization interrupted. Your existing artwork and " +
                    "Fusion database were not reset. " +
                    (AppBootstrap.initializationFailure() ?: "Check startup diagnostics."),
            )
        }
    }

    val chooseFolder: () -> Unit = { folderPickerLauncher.launch(null) }
    val browseCloudFiles: () -> Unit = { cloudFilePickerLauncher.launch(arrayOf("*/*")) }
    val addFolderToManager: () -> Unit = { folderManagerAddLauncher.launch(null) }
    val importCloudImages: () -> Unit = { cloudImagePickerLauncher.launch(arrayOf("image/*")) }
    val chooseModelDocument: () -> Unit = {
        modelDocumentPickerLauncher.launch(arrayOf("application/octet-stream", "*/*"))
    }
    val chooseFusionDocument: () -> Unit = {
        fusionDocumentPickerLauncher.launch(arrayOf("application/json", "text/*"))
    }
    val chooseKnowledgeDocument: () -> Unit = {
        knowledgeDocumentPickerLauncher.launch(arrayOf("application/json", "text/*"))
    }
    val chooseKnowledgePacks: () -> Unit = {
        knowledgePackDocumentPickerLauncher.launch(arrayOf("application/json", "application/zip", "application/x-zip-compressed", "text/*"))
    }
    val chooseKnowledgePackReplacement: (String) -> Unit = { filename ->
        replacingKnowledgePackName = filename
        knowledgePackReplacementPickerLauncher.launch(arrayOf("application/json", "text/*"))
    }

    when (destination) {
        AppDestination.Splash -> NativeSplashScreen()

        AppDestination.FirstLaunchWizard -> FirstLaunchScreen(
            state = state,
            onChooseFolder = chooseFolder,
            onStartScan = appViewModel::startScan,
            onPauseScan = appViewModel::pauseScan,
            onResumeScan = appViewModel::resumeScan,
            onCancelScan = appViewModel::cancelScan,
            onRefreshStatus = appViewModel::refreshScanStatus,
            onNavigate = onNavigate,
        )

        AppDestination.Dashboard -> DashboardScreen(
            state = state,
            // Refresh the bounded gallery page; directory discovery is a
            // separate explicit Library action, never a surprise 300K rescan.
            onRefresh = appViewModel::refreshDashboard,
            onStartScan = appViewModel::startScan,
            onPauseScan = appViewModel::pauseScan,
            onResumeScan = appViewModel::resumeScan,
            onCancelScan = appViewModel::cancelScan,
            onLoadMore = appViewModel::loadMoreGallery,
            onOpenRecentImage = { item ->
                appViewModel.setActiveViewerContext(state.images)
                appViewModel.selectImage(item)
                onNavigate(AppDestination.ImageViewer)
            },
            onNavigate = onNavigate,
        )

        AppDestination.LibraryBrowser -> LibraryBrowserScreen(
            state = state,
            onBrowseCloudFiles = browseCloudFiles,
            cloudOpenFeedback = cloudOpenFeedback,
            onSearchByFilename = appViewModel::searchByFilename,
            onSearchByImageId = appViewModel::searchByImageId,
            onAdvancedSearch = appViewModel::runAdvancedSearch,
            onClearResults = appViewModel::clearSearchResults,
            onExecuteFileOperations = appViewModel::executeFileOperations,
            onExecuteFileOperationSequence = appViewModel::executeFileOperationSequence,
            onUndoFileOperations = appViewModel::undoLastFileOperations,
            onOpenImage = { item, visibleList ->
                appViewModel.setActiveViewerContext(visibleList)
                appViewModel.selectImage(item)
                onNavigate(AppDestination.ImageViewer)
            },
            onNavigate = onNavigate,
        )

        AppDestination.FolderBrowser -> FolderBrowserScreen(
            state = state,
            onChooseFolder = chooseFolder,
            onAddFolder = addFolderToManager,
            onImportCloudImages = importCloudImages,
            onStartScan = appViewModel::startScan,
            onRescanFolder = appViewModel::rescanFolder,
            onRescanEnabledFolders = appViewModel::rescanEnabledFolders,
            onSetFolderEnabled = appViewModel::setLibraryFolderEnabled,
            onRemoveFolder = appViewModel::removeLibraryFolder,
            onRefreshStatus = appViewModel::refreshScanStatus,
            onNavigate = onNavigate,
        )

        AppDestination.ImageViewer -> ArtworkViewerDestination(
            state, appViewModel, onNavigate, false,
        )

        AppDestination.RecognitionResults -> RecognitionWorkbenchScreen(
            state = state,
            comparisonSource = { appViewModel.comparisonSource(state.selectedImage) },
            onRefreshAi = appViewModel::refreshLocalAiState,
            onDetectHardware = appViewModel::detectAiHardwareProfile,
            onValidateInfrastructure = appViewModel::validateLocalAiInfrastructure,
            onRunPipeline = appViewModel::runSelectedImageAiPipeline,
            onRunMultiStagePipeline = appViewModel::runSelectedImageMultiStagePipeline,
            onRunBatchPipeline = { taskType -> appViewModel.runBatchAiPipelineForVisibleImages(taskType) },
            onEnqueueTask = appViewModel::enqueueSelectedImageAiTask,
            onNavigate = onNavigate,
        )

        AppDestination.ReviewQueue -> ReviewQueueScreen(
            items = state.reviewQueue,
            queueLoaded = state.reviewQueueLoaded,
            queueLoading = state.reviewQueueLoading,
            queueError = state.reviewQueueError,
            onRefreshQueue = appViewModel::refreshReviewQueue,
            operationBusy = state.reviewActionBusy,
            familyOptions = state.reviewCanonicalOptions,
            pickerFamilies = state.canonicalTagPickerFamilies,
            onLoadPickerFamilies = appViewModel::loadCanonicalTagPickerFamilies,
            tagMatches = state.tagEditorMatches,
            onTagSuggest = appViewModel::suggestNativeTag,
            onFamilySelect = appViewModel::selectReviewCanonicalFamily,
            onApprove = appViewModel::approveReview,
            onNativeJunkDecision = appViewModel::decideNativeJunk,
            onCorrect = appViewModel::correctReview,
            onReject = appViewModel::rejectReview,
            onSaveNote = appViewModel::saveReviewNote,
            onDismissProcessing = appViewModel::dismissProcessing,
            onResolveMany = appViewModel::resolveReviews,
            onDiscardAll = appViewModel::discardAllReviews,
            onUndo = appViewModel::undoReview,
            onReviewTagChange = appViewModel::editImageTag,
            onOwnerReviewTagChange = appViewModel::editOwnerReviewTag,
            actionMessage = state.lastActionMessage,
            onOpenImageById = { referencedId ->
                appViewModel.openImageById(referencedId) {
                    onNavigate(AppDestination.ImageViewer)
                }
            },
            onNavigate = onNavigate,
        )

        AppDestination.Search,AppDestination.AdvancedSearch,AppDestination.SemanticSearch -> SearchScreen(
            state=state,vm=appViewModel,
            mode=when(destination){
                AppDestination.AdvancedSearch->"advanced"
                AppDestination.SemanticSearch->"semantic"
                else->"search"
            },
            onOpenImage={item->
                appViewModel.setActiveViewerContext(state.searchResults)
                appViewModel.selectImage(item)
                onNavigate(AppDestination.ImageViewer)
            },onNavigate=onNavigate
        )

        AppDestination.CharacterPage -> AiTaskFilterScreen(
            title = "Character Recognition",
            taskTypeFilter = "character_recognition",
            tasks = state.aiTasks,
            onNavigate = onNavigate,
        )

        AppDestination.SeriesPage -> AiTaskFilterScreen(
            title = "Series Recognition",
            taskTypeFilter = "series_recognition",
            tasks = state.aiTasks,
            onNavigate = onNavigate,
        )

        AppDestination.Collections -> CollectionsScreen(
            state = state,
            onOpenCollection = appViewModel::browseCollection,
            onOpenArtwork = { item ->
                appViewModel.setActiveViewerContext(state.collectionItems)
                appViewModel.selectImage(item)
                onNavigate(AppDestination.ImageViewer)
            },
            onNavigate = onNavigate,
        )

        AppDestination.Tags -> TagScreen(
            state = state,
            onSuggest = appViewModel::suggestNativeTag,
            onAdd = appViewModel::createNativeTag,
            onRename = appViewModel::renameNativeTag,
            onAlias = appViewModel::addNativeTagAlias,
            onNavigate = onNavigate,
        )

        AppDestination.BulkOperations -> FileManagerScreen(
            state = state,
            onPreview = appViewModel::previewFileOperations,
            onExecute = appViewModel::executeFileOperations,
            onUndo = appViewModel::undoLastFileOperations,
            onClear = appViewModel::clearFileOperationPreview,
            onNavigate = onNavigate,
        )

        // Legacy route remains valid, but JSON package management is now internal.
        AppDestination.KnowledgePacks -> TagScreen(
            state = state,
            onSuggest = appViewModel::suggestNativeTag,
            onAdd = appViewModel::createNativeTag,
            onRename = appViewModel::renameNativeTag,
            onAlias = appViewModel::addNativeTagAlias,
            onNavigate = onNavigate,
        )

        AppDestination.FusionDatabase -> FusionDatabaseScreen(
            state = state,
            onRefresh = appViewModel::refreshFusionManagement,
            onRebuild = appViewModel::rebuildFusionManagement,
            onNavigate = onNavigate,
        )

        AppDestination.Downloads -> MapListScreen(
            title = "Downloads",
            items = state.downloads,
            onNavigate = onNavigate,
        )

        AppDestination.Automation -> AiAutomationScreen(
            state = state,
            onBrowseCloudFiles = browseCloudFiles,
            onChooseCloudFolder = chooseFolder,
            onOpenRoundSync = openRoundSync,
            roundSyncPackage = roundSyncPackage,
            onRoundSyncPackageChanged = { roundSyncPackage = it },
            roundSyncFeedback = roundSyncFeedback,
            cloudOpenFeedback = cloudOpenFeedback,
            onRefreshAi = appViewModel::refreshLocalAiState,
            onPollAutomation = appViewModel::refreshAutomationHeartbeat,
            onRefreshQueue = appViewModel::refreshReviewQueue,
            onClearDiagnostics = appViewModel::clearFinishedAiDiagnostics,
            onStartAutomation = {
                appViewModel.startLibraryAutomation(context)
                requestAutomationNotifications()
            },
            onRetryFailed = {
                appViewModel.startLibraryAutomation(context, failedOnly = true)
                requestAutomationNotifications()
            },
            onReprocessAll = { expectedGeneration, expectedStatus ->
                appViewModel.restartDisplayedLibraryAutomation(context, expectedGeneration, expectedStatus)
                requestAutomationNotifications()
            },
            onPauseAutomation = { expected -> appViewModel.pauseLibraryAutomation(context, expected) },
            onResumeAutomation = { appViewModel.resumeLibraryAutomation(context) },
            onStopAutomation = { expected -> appViewModel.stopLibraryAutomation(context, expected) },
            onNavigate = onNavigate,
        )

        AppDestination.PluginManager -> AiModelManagerScreen(
            state = state,
            onRefreshAi = appViewModel::refreshModelChoices,
            onDetectHardware = appViewModel::detectAiHardwareProfile,
            onValidateInfrastructure = appViewModel::validateLocalAiInfrastructure,
            onDetectModelUpdates = appViewModel::detectAiModelUpdates,
            onPruneCache = appViewModel::pruneAiCache,
            onVerifyModel = appViewModel::verifyInstalledAiModel,
            onRemoveModel = appViewModel::removeInstalledAiModel,
            onUpdateAiSetting = appViewModel::updateAiSetting,
            onRegisterAvailableModel = appViewModel::registerAvailableAiModel,
            selectedModelSource = selectedModelDocument ?: selectedModelPackageTree,
            selectedModelFolder = selectedModelPackageTree != null,
            onChooseModelDocument = chooseModelDocument,
            onChooseModelPackageDirectory = { modelPackagePickerLauncher.launch(null) },
            onImportModelDocument = { form ->
                selectedModelDocument?.let { uri ->
                    appViewModel.importLocalAiModelDocument(context, uri, form)
                } ?: selectedModelPackageTree?.let { uri ->
                    appViewModel.importLocalAiModelPackageTree(context, uri, form)
                }
            },
            onRegisterModelDownload = appViewModel::registerAiModelDownload,
            onSetActiveModel = appViewModel::setActiveAiModel,
            onClearActiveModel = appViewModel::clearActiveAiModel,
            selectedKnowledgeDocumentName = selectedKnowledgeDocumentName,
            selectedKnowledgeDocumentAvailable = selectedKnowledgeDocument != null,
            selectedKnowledgeDocumentIsArchive = selectedKnowledgeDocumentIsArchive,
            onChooseKnowledgeDocument = chooseKnowledgeDocument,
            onPreviewKnowledgeDocument = { form ->
                selectedKnowledgeDocument?.let { uri ->
                    appViewModel.previewKnowledgePackDocument(context, uri, form)
                }
            },
            onValidateKnowledgeDocument = { form ->
                selectedKnowledgeDocument?.let { uri ->
                    appViewModel.validateKnowledgePackDocument(context, uri, form)
                }
            },
            onImportKnowledgeDocument = { form ->
                selectedKnowledgeDocument?.let { uri -> appViewModel.importKnowledgePackDocuments(listOf(uri)) }
            },
            selectedFusionDocumentName = selectedFusionDocument?.lastPathSegment.orEmpty(),
            onChooseFusionDocument = chooseFusionDocument,
            onPreviewFusionDocument = { format, replaceExisting ->
                selectedFusionDocument?.let { uri ->
                    appViewModel.previewExternalImportDocument(
                        context,
                        uri,
                        mapOf(
                            "source_type" to if (format == "workbook_compat") "workbook_compat" else "json",
                            "replace_existing" to replaceExisting.toString(),
                        ),
                    )
                }
            },
            onValidateFusionDocument = { format, replaceExisting ->
                selectedFusionDocument?.let { uri ->
                    appViewModel.validateExternalImportDocument(
                        context,
                        uri,
                        mapOf(
                            "source_type" to if (format == "workbook_compat") "workbook_compat" else "json",
                            "replace_existing" to replaceExisting.toString(),
                        ),
                    )
                }
            },
            onImportFusionDocument = { format, replaceExisting ->
                selectedFusionDocument?.let { uri ->
                    appViewModel.importFusionDatabaseDocument(context, uri, format, replaceExisting)
                }
            },
            onExportFusionSnapshot = appViewModel::exportFusionDatabaseSnapshot,
            onValidateFusionDatabase = appViewModel::validateFusionDatabase,
            onRebuildFusionDatabase = appViewModel::rebuildFusionManagement,
            onRemoveKnowledgePack = appViewModel::removeKnowledgePack,
            onRollbackImport = appViewModel::rollbackExternalImport,
            onCancelImport = appViewModel::cancelExternalImport,
            onNavigate = onNavigate,
        )

        AppDestination.Statistics -> StatisticsScreen(
            state = state,
            onRefresh = {
                appViewModel.refreshDashboard()
                appViewModel.refreshScanStatistics()
            },
            onNavigate = onNavigate,
        )

        AppDestination.Logs -> RuntimeLogsScreen(
            state = state,
            onRefresh = {
                appViewModel.refreshDashboard()
                appViewModel.refreshLocalAiState()
            },
            onNavigate = onNavigate,
        )

        AppDestination.Settings -> SettingsScreen(
            onExportFusion = { fusionExportLauncher.launch("Asterion-Fusion.sqlite") },
            state = state,
            onChooseFolder = chooseFolder,
            onAddFolder = addFolderToManager,
            onAddTeraBoxLibraryRoot = appViewModel::addTeraBoxLibraryRoot,
            onSetFolderEnabled = appViewModel::setLibraryFolderEnabled,
            onRemoveFolder = appViewModel::removeLibraryFolder,
            onRescanFolder = appViewModel::rescanFolder,
            onRescanEnabledFolders = appViewModel::rescanEnabledFolders,
            onRebuildSearchIndex = appViewModel::rebuildSearchIndex,
            onOptimizeDatabase = appViewModel::optimizeDatabase,
            onMaintainThumbnailCache = appViewModel::maintainThumbnailCache,
            onClearThumbnailCache = appViewModel::clearThumbnailCache,
            onUpdateSetting = appViewModel::updateLibrarySetting,
            onLoadSetting = appViewModel::loadLibrarySetting,
            onRefresh = {
                appViewModel.refreshDashboard()
                appViewModel.refreshScanStatus()
            },
            onNavigate = onNavigate,
        )

        AppDestination.About -> AsterionAboutScreen(onNavigate)
    }
}

private fun persistAndVerifyTreePermission(context: Context, uri: Uri): Boolean {
    val resolver = context.contentResolver
    // Rounder intentionally grants read-only access. Do not demand write
    // permissions to scan its files in Asterion Core.
    val isRounder = uri.authority in setOf("com.openlocal.office.terabox.documents","com.asterion.nexus.terabox.documents")
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
        (if(isRounder) 0 else Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    val granted = runCatching {
        resolver.takePersistableUriPermission(uri, flags)
        true
    }.getOrElse { error ->
        Log.e(SAF_PERMISSION_TAG, "takePersistableUriPermission failed for $uri", error)
        false
    }
    if (!granted) {
        return false
    }
    return hasPersistedTreePermission(context, uri.toString())
}

private fun hasPersistedTreePermission(context: Context, uriText: String): Boolean {
    val resolver = context.contentResolver
    val target = Uri.parse(uriText).normalizeScheme().toString()
    val match = resolver.persistedUriPermissions.firstOrNull {
        it.uri.normalizeScheme().toString() == target
    }
    if (match == null) {
        Log.w(SAF_PERMISSION_TAG, "No persisted URI permission found for $uriText")
        return false
    }
    val hasRead = match.isReadPermission
    val hasWrite = match.isWritePermission
    if (!hasRead || (!hasWrite && Uri.parse(uriText).authority !in setOf("com.openlocal.office.terabox.documents","com.asterion.nexus.terabox.documents"))) {
        Log.w(
            SAF_PERMISSION_TAG,
            "Persisted URI permission incomplete for $uriText (read=$hasRead, write=$hasWrite)",
        )
        return false
    }
    return true
}

@Composable
private fun FirstLaunchScreen(
    state: AppUiState,
    onChooseFolder: () -> Unit,
    onStartScan: () -> Unit,
    onPauseScan: () -> Unit,
    onResumeScan: () -> Unit,
    onCancelScan: () -> Unit,
    onRefreshStatus: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("First Launch Wizard", style = MaterialTheme.typography.headlineMedium)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = onRefreshStatus) {
                Text("Refresh Status")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Current library folder:")
                Text(
                    text = state.selectedLibraryUri.displayFolderLabel("No folder selected yet."),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(onClick = onChooseFolder) {
                    Text(if (state.selectedLibraryUri.isBlank()) "Choose Folder (SAF)" else "Change Folder")
                }
            }
        }

        ScanControlsCard(
            state = state,
            onStartScan = onStartScan,
            onPauseScan = onPauseScan,
            onResumeScan = onResumeScan,
            onCancelScan = onCancelScan,
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { onNavigate(AppDestination.Dashboard) }, enabled = state.firstLaunchCompleted) {
                Text("Finish Setup")
            }
            Button(onClick = { onNavigate(AppDestination.FolderBrowser) }) {
                Text("Open Folder Browser")
            }
        }
    }
}

/** All three Fusion artwork grids share the same bounded neighbour
 * policy. A pending prepend must not retrigger from the previous grid's
 * indices; compare actual keys and wait for the matching layout instead. */
@Composable
private fun ArtworkWindowGrid(
    rows:List<Map<String,Any>>,window:ArtworkWindow?,grid:LazyStaggeredGridState,
    columns:Int,modifier:Modifier,enabled:Boolean,refresh:()->Unit,
    load:(Int)->Unit,open:(Map<String,Any>)->Unit,
){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val stamp=window?.takeIf{it.extent-it.offset==rows.size.toLong()}?.stamp
    var verified by remember(stamp){mutableStateOf<Boolean?>(null)}
    val visibleRows by rememberUpdatedState(rows)
    val openNow by rememberUpdatedState(open)
    val loadNow by rememberUpdatedState(load)
    suspend fun current():Boolean=withContext(Dispatchers.IO){
        stamp!=null&&runCatching{StandaloneRuntime.artworkViewStamp()==stamp}.getOrDefault(false)
    }
    LaunchedEffect(lifecycle,stamp){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            try{
                verified=current()
                kotlinx.coroutines.awaitCancellation()
            }finally{verified=null}
        }
    }
    fun id(row:Map<String,Any>?)=(row?.get("image_id") as? Number)?.toLong()
    LaunchedEffect(window,grid,enabled,verified,rows.size){
        if(window==null||!enabled||verified!=true||rows.isEmpty())return@LaunchedEffect
        val page=snapshotFlow {
            val layout=grid.layoutInfo
            val head=layout.visibleItemsInfo.minByOrNull{it.index}
            val tail=layout.visibleItemsInfo.maxByOrNull{it.index}
            if(layout.totalItemsCount!=rows.size||head==null||tail==null||
                id(rows.getOrNull(head.index))!=head.key||id(rows.getOrNull(tail.index))!=tail.key)null
            else window.edge(head.index,tail.index)
        }.first{it!=null}
        if(page!=null)loadNow(page)
    }
    when(verified){
        null -> Box(modifier,contentAlignment=Alignment.Center){CircularProgressIndicator()}
        false -> Box(modifier,contentAlignment=Alignment.Center){
            Column(horizontalAlignment=Alignment.CenterHorizontally){
                Text("Artwork or access changed.")
                TextButton(onClick=refresh){Text("Refresh artwork")}
            }
        }
        true -> LazyVerticalStaggeredGrid(
            columns=StaggeredGridCells.Fixed(columns),state=grid,modifier=modifier,
            verticalItemSpacing=0.dp,horizontalArrangement=Arrangement.spacedBy(0.dp),
            contentPadding=PaddingValues(bottom=74.dp),
        ){
            staggeredItems(rows,key={requireNotNull(id(it))}){item->
                ArtworkAspectCard(item){
                    scope.launch{
                        if(!current()){verified=false;return@launch}
                        if(lifecycle.currentState==Lifecycle.State.RESUMED)
                            visibleRows.firstOrNull{id(it)==id(item)}?.let(openNow)
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardScreen(
    state: AppUiState,
    onRefresh: () -> Unit,
    onStartScan: () -> Unit,
    onPauseScan: () -> Unit,
    onResumeScan: () -> Unit,
    onCancelScan: () -> Unit,
    onLoadMore: (Int) -> Unit,
    onOpenRecentImage: (Map<String, Any>) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val galleryContext = LocalContext.current
    val galleryPrefs = remember(galleryContext) {
        galleryContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    var galleryColumns by rememberSaveable {
        mutableStateOf(galleryPrefs.getInt("gallery_grid_columns", 3).coerceIn(2, 5))
    }
    var showMenu by remember { mutableStateOf(false) }
    val galleryScrollState = rememberLazyStaggeredGridState()

    Box(modifier = Modifier.fillMaxSize()) {
        if (state.images.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.loading) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Text("Opening your gallery", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Your existing library and Fusion knowledge are being restored.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else if (!state.errorMessage.isNullOrBlank()) {
                        Text(
                            "Gallery could not finish opening",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            state.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(
                            if (state.selectedLibraryUri.isBlank()) "Add your artwork library"
                            else "No artwork indexed yet",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    if (!state.loading && state.errorMessage.isNullOrBlank()) {
                        Button(onClick = { onNavigate(AppDestination.FolderBrowser) }) {
                            Text("Choose library")
                        }
                    }
                }
            }
        } else {
            ArtworkWindowGrid(state.images,state.galleryWindow,galleryScrollState,galleryColumns,
                Modifier.fillMaxSize(),!state.galleryLoadingMore&&state.galleryPagingError==null,
                onRefresh,onLoadMore,onOpenRecentImage)
        }

        // Samsung Gallery-style control island. No permanent title,
        // Find-Artwork banner, toolbar or fixed search field above the grid.
        Surface(
            modifier = Modifier.align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 10.dp, end = 11.dp),
            color = Color(0xED28282D),
            shape = RoundedCornerShape(32.dp),
            shadowElevation = 9.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                IconButton(
                    // One catalog search implementation: the legacy Search
                    // route exposed a separate oversized developer-style UI.
                    onClick = { onNavigate(AppDestination.LibraryBrowser) },
                    modifier = Modifier.size(44.dp).semantics { contentDescription = "Search artwork" },
                ) { GalleryLineIcon(GalleryGlyph.Search) }
                IconButton(
                    onClick = { onNavigate(AppDestination.LibraryBrowser) },
                    modifier = Modifier.size(44.dp).semantics { contentDescription = "Filter and sort artwork" },
                ) { GalleryLineIcon(GalleryGlyph.Filter) }
                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(44.dp).semantics { contentDescription = "Gallery options" },
                    ) { GalleryLineIcon(GalleryGlyph.More) }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Choose artwork source") },
                            onClick = { showMenu = false; onNavigate(AppDestination.FolderBrowser) },
                        )
                        DropdownMenuItem(
                            text = { Text("Grid density: $galleryColumns columns") },
                            onClick = {
                                galleryColumns = if (galleryColumns >= 5) 2 else galleryColumns + 1
                                galleryPrefs.edit().putInt("gallery_grid_columns", galleryColumns).apply()
                                showMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Find and filter artwork") },
                            onClick = { showMenu = false; onNavigate(AppDestination.LibraryBrowser) },
                        )
                        DropdownMenuItem(
                            text = { Text("Tags") },
                            onClick = { showMenu = false; onNavigate(AppDestination.Tags) },
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = { showMenu = false; onNavigate(AppDestination.Settings) },
                        )
                    }
                }
            }
        }

        if (state.galleryLoadingMore) {
            LinearProgressIndicator(
                modifier = Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
        state.galleryPagingError?.let { pagingError ->
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 92.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        pagingError,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                    )
                    TextButton(onClick = onRefresh) { Text("Refresh") }
                }
            }
        }
        if (state.scanStatus in setOf("running", "paused", "queued", "in_progress")) {
            Surface(
                modifier = Modifier.align(Alignment.TopStart)
                    .padding(top = 10.dp, start = 8.dp),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xE328282D),
            ) {
                TextButton(onClick = {
                    if (state.scanStatus == "paused") onResumeScan() else onPauseScan()
                }) {
                    Text(if (state.scanStatus == "paused") "Resume scan" else "Pause scan")
                }
            }
        }
    }
}

@Composable
private fun NativeSplashScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Image(
            painter = painterResource(R.drawable.asterioncore_splash),
            contentDescription = null,
            modifier = Modifier.fillMaxWidth(),
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun FolderBrowserScreen(
    state: AppUiState,
    onChooseFolder: () -> Unit,
    onAddFolder: () -> Unit,
    onImportCloudImages: () -> Unit,
    onStartScan: () -> Unit,
    onRescanFolder: (String) -> Unit,
    onRescanEnabledFolders: () -> Unit,
    onSetFolderEnabled: (String, Boolean) -> Unit,
    onRemoveFolder: (String) -> Unit,
    onRefreshStatus: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("Folder Browser", style = MaterialTheme.typography.headlineMedium)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Selected folder")
                Text(
                    text = state.selectedLibraryUri.displayFolderLabel("No SAF folder selected."),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = onChooseFolder) {
                        Text(if (state.selectedLibraryUri.isBlank()) "Choose Folder" else "Change Folder")
                    }
                    Button(onClick = onAddFolder) {
                        Text("Add Folder")
                    }
                    Button(
                        onClick = onImportCloudImages,
                        enabled = state.selectedLibraryUri.isNotBlank(),
                    ) {
                        Text("Import from TeraBox / Cloud")
                    }
                    Button(onClick = onRefreshStatus) {
                        Text("Refresh Status")
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = onStartScan, enabled = state.selectedLibraryUri.isNotBlank()) {
                        Text("Scan Selected")
                    }
                    Button(onClick = onRescanEnabledFolders) {
                        Text("Rescan Enabled")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Folder Manager", style = MaterialTheme.typography.titleMedium)
                if (state.libraryFolders.isEmpty()) {
                    Text("No folders registered yet.")
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.libraryFolders) { folder ->
                            val folderUri = folder["folder_uri"]?.toString().orEmpty()
                            val enabled = folder["enabled"] as? Boolean ?: false
                            val lastStatus = folder["last_scan_status"]?.toString().orEmpty()
                            val lastCount = folder["last_scan_count"]?.toString().orEmpty()
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(folderUri.displayFolderLabel("(no folder)"), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("Enabled: $enabled | Last status: ${lastStatus.ifBlank { "n/a" }} | Last count: ${lastCount.ifBlank { "0" }}")
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { onSetFolderEnabled(folderUri, !enabled) }, enabled = folderUri.isNotBlank()) {
                                            Text(if (enabled) "Disable" else "Enable")
                                        }
                                        Button(onClick = { onRescanFolder(folderUri) }, enabled = folderUri.isNotBlank()) {
                                            Text("Rescan")
                                        }
                                        Button(onClick = { onRemoveFolder(folderUri) }, enabled = folderUri.isNotBlank()) {
                                            Text("Remove")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) {
                Text(if (LocalEmbeddedCore.current) "Library folders" else "Dashboard")
            }
            Button(onClick = { onNavigate(AppDestination.LibraryBrowser) }) {
                Text(if (LocalEmbeddedCore.current) "Indexed artwork" else "Library")
            }
        }
    }
}

@Composable
private fun LibraryBrowserScreen(
    state: AppUiState,
    onBrowseCloudFiles: () -> Unit,
    cloudOpenFeedback: String,
    onSearchByFilename: (String) -> Unit,
    onSearchByImageId: (String) -> Unit,
    onAdvancedSearch: (Map<String, Any>) -> Unit,
    onClearResults: () -> Unit,
    onExecuteFileOperations: (Map<String, Any>) -> Unit,
    onExecuteFileOperationSequence: (List<Map<String, Any>>) -> Unit,
    onUndoFileOperations: () -> Unit,
    onOpenImage: (Map<String, Any>, List<Map<String, Any>>) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val saved=state.filteredRequest
    var query by rememberSaveable { mutableStateOf(saved["image_id"]?.let{"#$it"}?:saved["query"]?.toString().orEmpty()) }
    var tagsQuery by rememberSaveable { mutableStateOf((saved["tags"] as? List<*>)?.joinToString(", ").orEmpty()) }
    var sort by rememberSaveable { mutableStateOf(saved["sort_by"]?.toString()?:"date_added") }
    var organizationStatus by rememberSaveable { mutableStateOf(saved["organization_status"]?.toString()?:"all") }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    val request=remember(query,tagsQuery,sort,organizationStatus){
        buildMap<String,Any>{
            put("library_stream",true)
            val (field,value)=artworkGridSearchTerm(query)
            put(field,value)
            put("sort_by",sort);put("sort_direction","desc")
            put("organization_status",organizationStatus);put("page_size",200)
            val tags=tagsQuery.split(',', '|').map(String::trim).filter(String::isNotBlank)
            if(tags.isNotEmpty())put("tags",tags)
        }
    }
    val matching=state.filteredRequest==request
    val images=if(matching&&state.filteredWindow!=null)state.searchResults else emptyList()
    val total=if(matching)state.totalResults else 0
    fun refresh()=onAdvancedSearch(request+("page" to 1))
    val galleryContext=LocalContext.current
    val libraryGalleryPrefs=remember(galleryContext){
        galleryContext.getSharedPreferences(PREFS_NAME,Context.MODE_PRIVATE)
    }
    var galleryColumns by rememberSaveable {
        mutableStateOf(libraryGalleryPrefs.getInt("library_gallery_grid_columns",
            libraryGalleryPrefs.getInt("gallery_grid_columns",2)).coerceIn(2,5))
    }
    val gridState = rememberLazyStaggeredGridState()
    LaunchedEffect(request){
        if(!matching){delay(220);refresh()}
    }
    // Keep the artwork full-bleed: search and filters are transient overlays,
    // never permanent rows that displace the first images.
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var moreExpanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
        if (images.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        when {
                            !matching||state.searchLoadingMore -> "Searching artwork…"
                            state.searchPagingError!=null -> "Artwork search unavailable"
                            organizationStatus == "organized" -> "No organized artwork found"
                            organizationStatus == "not_organized" -> "No unorganized artwork found"
                            query.isNotBlank() || tagsQuery.isNotBlank() -> "No matching artwork"
                            else -> "Your gallery is empty"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TextButton(onClick = { onNavigate(AppDestination.FolderBrowser) }) {
                        Text("Manage library folders")
                    }
                }
            }
        } else {
            ArtworkWindowGrid(images,state.filteredWindow,gridState,galleryColumns,Modifier.fillMaxSize(),
                !state.searchLoadingMore&&state.searchPagingError==null,::refresh,
                {page->onAdvancedSearch(request+mapOf("page" to page,"append" to true))},
                {row->onOpenImage(row,images)})
        }

        // Three compact actions; source is available in the options menu. No permanent search input, count
        // header, filters ribbon or developer-maintenance controls.
        Surface(
            modifier = Modifier.align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 8.dp, end = 8.dp),
            color = Color(0xD728282D),
            shape = RoundedCornerShape(26.dp),
            shadowElevation = 4.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        searchExpanded = !searchExpanded
                        if (searchExpanded) showFilters = false
                    },
                    modifier = Modifier.size(40.dp).semantics { contentDescription = "Search artwork" },
                ) {
                    GalleryLineIcon(
                        GalleryGlyph.Search,
                        tint = if (searchExpanded || query.isNotBlank()) MaterialTheme.colorScheme.primary else Color.White,
                    )
                }
                IconButton(
                    onClick = {
                        showFilters = !showFilters
                        if (showFilters) searchExpanded = false
                    },
                    modifier = Modifier.size(40.dp).semantics { contentDescription = "Filter and sort artwork" },
                ) {
                    GalleryLineIcon(
                        GalleryGlyph.Filter,
                        tint = if (showFilters || tagsQuery.isNotBlank() || organizationStatus != "all")
                            MaterialTheme.colorScheme.primary else Color.White,
                    )
                }
                Box {
                    IconButton(
                        onClick = { moreExpanded = true },
                        modifier = Modifier.size(40.dp).semantics { contentDescription = "Gallery options" },
                    ) { GalleryLineIcon(GalleryGlyph.More) }
                    DropdownMenu(
                        expanded = moreExpanded,
                        onDismissRequest = { moreExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Choose artwork source") },
                            onClick = { moreExpanded = false; onBrowseCloudFiles() },
                        )
                        DropdownMenuItem(
                            text = { Text("Grid density: $galleryColumns columns") },
                            onClick = {
                                galleryColumns = if (galleryColumns >= 5) 2 else galleryColumns + 1
                                libraryGalleryPrefs.edit().putInt("library_gallery_grid_columns",galleryColumns).apply()
                                moreExpanded = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Add Tag") },
                            onClick = { moreExpanded = false; onNavigate(AppDestination.Tags) },
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = { moreExpanded = false; onNavigate(AppDestination.Settings) },
                        )
                    }
                }
            }
        }
        if (searchExpanded) {
            Surface(
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = 56.dp, start = 8.dp, end = 8.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = Color(0xF528282D),
                shadowElevation = 6.dp,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(120) },
                    placeholder = { Text("Name, tags, or image ID (#932)…") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 2.dp),
                    singleLine = true,
                )
            }
        }
        if (showFilters) {
            Surface(
                modifier = Modifier.align(Alignment.TopEnd)
                    .padding(top = 56.dp, end = 8.dp, start = 8.dp)
                    .widthIn(max = 330.dp),
                color = Color(0xF528282D),
                shape = RoundedCornerShape(20.dp),
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("$total matching · ${images.size} loaded", style = MaterialTheme.typography.bodySmall)
                    Text("Organization status", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        AssistChip(
                            onClick = { organizationStatus = "all" },
                            label = { Text(if (organizationStatus == "all") "✓ All" else "All") },
                        )
                        AssistChip(
                            onClick = { organizationStatus = "organized" },
                            label = { Text(if (organizationStatus == "organized") "✓ Organized" else "Organized") },
                        )
                    }
                    Text(
                        "Organized means a completed, recorded Fusion file route — not merely an AI analysis.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = tagsQuery,
                        onValueChange = { tagsQuery = it },
                        placeholder = { Text("Filter by tags") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { sort = "date_added" },
                            label = { Text("Newest") },
                        )
                        AssistChip(
                            onClick = { sort = "filename" },
                            label = { Text("Name") },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            query = ""
                            tagsQuery = ""
                            sort = "date_added"
                            organizationStatus = "all"
                        }) { Text("Clear") }
                        TextButton(onClick = { showFilters = false }) { Text("Done") }
                    }
                }
            }
        }
        if (state.searchLoadingMore) {
            LinearProgressIndicator(
                modifier = Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
        state.searchPagingError?.takeIf{matching}?.let { rawError ->
            // A failed page stays failed until a deliberate retry. Do not normalize
            // this to null: the auto-pagination effect uses null as its start gate.
            val error = rawError.ifBlank { "Artwork search failed. Retry this page." }
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = 70.dp, start = 8.dp, end = 8.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        error, modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                    )
                    TextButton(onClick=::refresh) { Text("Retry") }
                }
            }
        }
        // Keep exceptional source failures visible without reserving permanent
        // gallery space. Routine scan/export notices are not gallery content.
        val activeError = state.errorMessage?.takeIf(String::isNotBlank)
            ?: cloudOpenFeedback.takeIf(String::isNotBlank)
        if (activeError != null && state.searchPagingError == null) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = 70.dp, start = 8.dp, end = 8.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Text(activeError, modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Suppress("EXPERIMENTAL_API_USAGE")
private fun LegacyLibraryBrowserScreen(
    state: AppUiState,
    onBrowseCloudFiles: () -> Unit,
    cloudOpenFeedback: String,
    onSearchByFilename: (String) -> Unit,
    onSearchByImageId: (String) -> Unit,
    onAdvancedSearch: (Map<String, Any>) -> Unit,
    onClearResults: () -> Unit,
    onExecuteFileOperations: (Map<String, Any>) -> Unit,
    onExecuteFileOperationSequence: (List<Map<String, Any>>) -> Unit,
    onUndoFileOperations: () -> Unit,
    onOpenImage: (Map<String, Any>, List<Map<String, Any>>) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var imageIdQuery by rememberSaveable { mutableStateOf("") }
    var fullTextQuery by rememberSaveable { mutableStateOf("") }
    var sortBy by rememberSaveable { mutableStateOf("date_added") }
    var shuffleSeed by rememberSaveable { mutableStateOf(kotlin.random.Random.nextInt()) }
    var sortDirection by rememberSaveable { mutableStateOf("desc") }
    var showSearch by rememberSaveable { mutableStateOf(true) }
    var showSort by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showFileTools by rememberSaveable { mutableStateOf(false) }
    var tagsQuery by rememberSaveable { mutableStateOf("") }
    var minWidthText by rememberSaveable { mutableStateOf("") }
    var minHeightText by rememberSaveable { mutableStateOf("") }
    var formatQuery by rememberSaveable { mutableStateOf("") }
    var orientationQuery by rememberSaveable { mutableStateOf("any") }
    var folderQuery by rememberSaveable { mutableStateOf("") }
    var includeHidden by rememberSaveable { mutableStateOf(false) }
    var missingOnly by rememberSaveable { mutableStateOf(false) }
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedImageIds by rememberSaveable { mutableStateOf(setOf<Int>()) }
    var selectedFolderUri by rememberSaveable { mutableStateOf("") }
    var selectedTargetFolderUri by rememberSaveable { mutableStateOf("") }
    var conflictMode by rememberSaveable { mutableStateOf("rename") }
    var targetMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var conflictMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var libraryPage by rememberSaveable { mutableStateOf(1) }
    val libraryPageSize = 200

    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var showRenameImageDialog by rememberSaveable { mutableStateOf(false) }
    var showBatchRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showRenameFolderDialog by rememberSaveable { mutableStateOf(false) }
    var showMoveDialog by rememberSaveable { mutableStateOf(false) }
    var showCopyDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    var renameImageName by rememberSaveable { mutableStateOf("") }
    var renamePattern by rememberSaveable { mutableStateOf("renamed_{n}") }
    var renameFolderName by rememberSaveable { mutableStateOf("") }
    var createFolderName by rememberSaveable { mutableStateOf("") }
    var moveDeleteSourceFolderAfterMove by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(
        searchQuery,
        imageIdQuery,
        fullTextQuery,
        sortBy,
        shuffleSeed,
        sortDirection,
        tagsQuery,
        minWidthText,
        minHeightText,
        formatQuery,
        orientationQuery,
        folderQuery,
        includeHidden,
        missingOnly,
    ) {
        libraryPage = 1
    }

    LaunchedEffect(
        searchQuery,
        imageIdQuery,
        fullTextQuery,
        sortBy,
        shuffleSeed,
        sortDirection,
        tagsQuery,
        minWidthText,
        minHeightText,
        formatQuery,
        orientationQuery,
        folderQuery,
        includeHidden,
        missingOnly,
        libraryPage,
    ) {
        delay(250)
        val imageId = imageIdQuery.trim()
        if (imageId.isNotBlank()) {
            onSearchByImageId(imageId)
            return@LaunchedEffect
        }

        val payload = mutableMapOf<String, Any>(
            "query" to searchQuery,
            "full_text" to fullTextQuery,
            "sort_by" to sortBy,
            "shuffle_seed" to shuffleSeed,
            "sort_direction" to sortDirection,
            "include_hidden" to includeHidden,
            "missing_only" to missingOnly,
            "include_inactive" to missingOnly,
            "page" to libraryPage,
            "page_size" to libraryPageSize,
        )
        minWidthText.toIntOrNull()?.let { payload["min_width"] = it }
        minHeightText.toIntOrNull()?.let { payload["min_height"] = it }
        if (formatQuery.isNotBlank()) payload["file_format"] = formatQuery
        if (orientationQuery != "any") payload["orientation"] = orientationQuery
        if (folderQuery.isNotBlank()) payload["folder_query"] = folderQuery
        val tags = tagsQuery.split(',', '|').map { it.trim() }.filter { it.isNotBlank() }
        if (tags.isNotEmpty()) payload["tags"] = tags
        onAdvancedSearch(payload)
    }

    val configuration = LocalConfiguration.current
    val screenWidthDp = configuration.screenWidthDp
    val adaptiveMinSize = if (screenWidthDp >= 900) 220.dp else 180.dp
    val images = state.searchResults
    val totalCount = state.totalResults
    val totalPages = maxOf(1, (totalCount + libraryPageSize - 1) / libraryPageSize)
    val safeLibraryPage = libraryPage.coerceIn(1, totalPages)
    val allFolders = state.libraryFolders.mapNotNull { it["folder_uri"]?.toString() }.distinct()
    val selectedFolderImages = if (selectedFolderUri.isBlank()) emptyList() else images.filter { it.folderUriValue() == selectedFolderUri }
    val visibleList = if (selectedFolderUri.isBlank()) images else selectedFolderImages
    val selectedFolderImageIds = selectedFolderImages.mapNotNull { it.imageId() }.toSet()
    val visibleImageIds = (if (selectedFolderUri.isBlank()) images else selectedFolderImages).mapNotNull { it.imageId() }.toSet()
    val selectedImageFromViewerId = state.selectedImage?.imageId()
    val selectedImageIdsForDirectOps = if (selectedImageIds.isNotEmpty()) {
        selectedImageIds
    } else {
        selectedImageFromViewerId?.let { setOf(it) } ?: emptySet()
    }
    val selectedIdsForMoveCopy = when {
        selectedImageIds.isNotEmpty() -> selectedImageIds
        selectedFolderUri.isNotBlank() -> selectedFolderImageIds
        else -> selectedImageIdsForDirectOps
    }

    val selectedOperationKind = when {
        selectedImageIdsForDirectOps.isNotEmpty() -> "images"
        selectedFolderUri.isNotBlank() -> "folder"
        else -> "none"
    }

    val canCreateFolder = allFolders.isNotEmpty()
    val canRename = selectedImageIdsForDirectOps.isNotEmpty() || selectedFolderUri.isNotBlank()
    val canMove = selectedIdsForMoveCopy.isNotEmpty()
    val canCopy = selectedIdsForMoveCopy.isNotEmpty()
    val canDelete = selectedImageIdsForDirectOps.isNotEmpty() || selectedFolderUri.isNotBlank()

    val activeFilterChips = buildList {
        if (tagsQuery.isNotBlank()) add("tags")
        if (minWidthText.isNotBlank() || minHeightText.isNotBlank()) add("resolution")
        if (formatQuery.isNotBlank()) add("format")
        if (orientationQuery != "any") add("orientation")
        if (folderQuery.isNotBlank()) add("folder")
        if (includeHidden) add("hidden")
        if (missingOnly) add("missing")
        if (fullTextQuery.isNotBlank()) add("full-text")
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = adaptiveMinSize),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentPadding = PaddingValues(bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
                if(!LocalEmbeddedCore.current)Text("Library", style = MaterialTheme.typography.headlineMedium)
                TextButton(onClick = onBrowseCloudFiles) { Text("Browse TeraBox / Round Sync files") }
                if (cloudOpenFeedback.isNotBlank()) {
                    AsterionStatusNotice(cloudOpenFeedback, isError = true)
                }
                Text(
                    if (totalCount == 0) "0 images" else "$totalCount images • page $safeLibraryPage / $totalPages",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            AssistChip(
                onClick = { showFileTools = !showFileTools },
                label = {
                    Text(if (showFileTools) "Hide file operations" else "File operations")
                },
            )
        }

        if (showFileTools) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("File Manager", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Selection: ${if (selectedOperationKind == "images") "${selectedImageIdsForDirectOps.size} image(s)" else if (selectedOperationKind == "folder") "folder selected" else "none"}",
                        style = MaterialTheme.typography.bodySmall,
                    )

                    if (allFolders.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            allFolders.forEach { folderUri ->
                                AssistChip(
                                    onClick = {
                                        selectedFolderUri = if (selectedFolderUri == folderUri) "" else folderUri
                                    },
                                    label = { Text(if (selectedFolderUri == folderUri) "[${folderLabelFromUri(folderUri)}]" else folderLabelFromUri(folderUri)) },
                                )
                            }
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showCreateFolderDialog = true }, enabled = canCreateFolder) { Text("Create Folder") }
                        Button(
                            onClick = {
                                when {
                                    selectedImageIdsForDirectOps.size > 1 -> showBatchRenameDialog = true
                                    selectedImageIdsForDirectOps.size == 1 -> {
                                        renameImageName = ""
                                        showRenameImageDialog = true
                                    }
                                    selectedFolderUri.isNotBlank() -> {
                                        renameFolderName = ""
                                        showRenameFolderDialog = true
                                    }
                                }
                            },
                            enabled = canRename,
                        ) { Text("Rename") }
                        Button(onClick = { showMoveDialog = true }, enabled = canMove) { Text("Move") }
                        Button(onClick = { showCopyDialog = true }, enabled = canCopy) { Text("Copy") }
                        Button(onClick = { showDeleteDialog = true }, enabled = canDelete) { Text("Delete") }
                        Button(
                            onClick = {
                                selectionMode = !selectionMode
                                if (!selectionMode) {
                                    selectedImageIds = emptySet()
                                }
                            },
                        ) { Text(if (selectionMode) "Batch Select: ON" else "Batch Select") }
                        AssistChip(
                            onClick = { selectedImageIds = visibleImageIds },
                            label = { Text("Select Visible") },
                        )
                        AssistChip(
                            onClick = { selectedImageIds = emptySet() },
                            label = { Text("Deselect All") },
                        )
                        AssistChip(
                            onClick = { selectedImageIds = visibleImageIds - selectedImageIds },
                            label = { Text("Invert Selection") },
                        )
                        Button(onClick = onUndoFileOperations, enabled = state.fileOperationUndoAvailable && !state.fileOperationRunning) { Text("Undo Last") }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Conflict")
                        Box {
                            Button(onClick = { conflictMenuExpanded = true }) {
                                Text(
                                    when (conflictMode) {
                                        "overwrite" -> "Overwrite"
                                        "skip" -> "Skip"
                                        else -> "Keep both"
                                    },
                                )
                            }
                            DropdownMenu(expanded = conflictMenuExpanded, onDismissRequest = { conflictMenuExpanded = false }) {
                                listOf(
                                    "rename" to "Keep both",
                                    "overwrite" to "Overwrite",
                                    "skip" to "Skip",
                                ).forEach { (mode, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            conflictMode = mode
                                            conflictMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { showSearch = !showSearch }, label = { Text(if (showSearch) "Hide search" else "Search") })
                AssistChip(onClick = { showSort = !showSort }, label = { Text(if (showSort) "Hide sort" else "Sort") })
                AssistChip(onClick = { showFilters = !showFilters }, label = { Text(if (showFilters) "Hide filters" else "Filters") })
                Button(onClick = {
                    searchQuery = ""
                    imageIdQuery = ""
                    fullTextQuery = ""
                    tagsQuery = ""
                    minWidthText = ""
                    minHeightText = ""
                    formatQuery = ""
                    folderQuery = ""
                    includeHidden = false
                    missingOnly = false
                    orientationQuery = "any"
                    sortBy = "date_added"
                    sortDirection = "desc"
                    onClearResults()
                }) { Text("Clear") }
            }
        }

        if (showSearch) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Card(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Filename search") })
                        OutlinedTextField(value = imageIdQuery, onValueChange = { imageIdQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Image ID search") })
                        OutlinedTextField(value = fullTextQuery, onValueChange = { fullTextQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Full-text search") })
                    }
                }
            }
        }

        if (showSort) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Card(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Sort", style = MaterialTheme.typography.titleSmall)
                        val options = listOf(
                            "filename_asc" to "Filename A→Z",
                            "filename_desc" to "Filename Z→A",
                            "date_added" to "Added order",
                            "source" to "Source folder",
                            "date_modified" to "Modified",
                            "date_captured" to "Captured (camera clock)",
                            "resolution" to "Resolution",
                            "size" to "File Size",
                            "random" to "Random",
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            options.forEach { (value, label) ->
                                AssistChip(onClick = {
                                    when (value) {
                                        "filename_asc" -> { sortBy = "filename"; sortDirection = "asc" }
                                        "filename_desc" -> { sortBy = "filename"; sortDirection = "desc" }
                                        "random" -> { shuffleSeed=kotlin.random.Random.nextInt();sortBy=value;sortDirection="asc" }
                                        else -> { sortBy = value; sortDirection = "desc" }
                                    }
                                }, label = {
                                    val selected =
                                        (value == "filename_asc" && sortBy == "filename" && sortDirection == "asc") ||
                                            (value == "filename_desc" && sortBy == "filename" && sortDirection == "desc") ||
                                            (value !in setOf("filename_asc", "filename_desc") && sortBy == value)
                                    Text(if (selected) "[$label]" else label)
                                })
                            }
                        }
                    }
                }
            }
        }

        if (showFilters) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Card(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Filters", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistChip(onClick = { includeHidden = !includeHidden }, label = { Text(if (includeHidden) "Hidden:on" else "Hidden") })
                            AssistChip(onClick = { missingOnly = !missingOnly }, label = { Text(if (missingOnly) "Missing:on" else "Missing") })
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = tagsQuery, onValueChange = { tagsQuery = it }, singleLine = true, label = { Text("Tags") })
                            OutlinedTextField(value = minWidthText, onValueChange = { minWidthText = it }, singleLine = true, label = { Text("Min width") })
                            OutlinedTextField(value = minHeightText, onValueChange = { minHeightText = it }, singleLine = true, label = { Text("Min height") })
                            OutlinedTextField(value = formatQuery, onValueChange = { formatQuery = it }, singleLine = true, label = { Text("Format") })
                            OutlinedTextField(value = folderQuery, onValueChange = { folderQuery = it }, singleLine = true, label = { Text("Folder") })
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("any", "portrait", "landscape", "square").forEach { ori ->
                                AssistChip(onClick = { orientationQuery = ori }, label = { Text(if (orientationQuery == ori) "[$ori]" else ori) })
                            }
                        }
                    }
                }
            }
        }

        if (activeFilterChips.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    activeFilterChips.forEach { chip -> AssistChip(onClick = {}, label = { Text(chip) }) }
                }
            }
        }

        if (state.loading) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator()
                    Text("Loading library...")
                }
            }
        }

        if (images.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                AsterionEmptyState(
                    title = "No matching images",
                    detail = "Adjust the active filters, clear the search, or scan a library folder to add images.",
                )
            }
        } else {
            items(items = visibleList, key = { item -> item.imageId() ?: item["uri"].toString() }) { item ->
                val title = artworkDisplayTitle(item)
                val imageId = item.imageId()
                val isSelected = imageId != null && selectedImageIds.contains(imageId)
                val thumbnailUrl = item["thumbnail_url"]?.toString()?.takeIf { it.isNotBlank() } ?: item["file_url"]?.toString()?.takeIf { it.isNotBlank() }
                val cardHeight = 252.dp
                val thumbHeight = 194.dp

                Card(
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                                onClick = {
                                if (selectionMode && imageId != null) {
                                    selectedImageIds = if (isSelected) selectedImageIds - imageId else selectedImageIds + imageId
                                } else {
                                    onOpenImage(item, visibleList)
                                }
                            },
                            onLongClick = {
                                if (imageId != null) {
                                    selectionMode = true
                                    selectedImageIds = if (isSelected) selectedImageIds - imageId else selectedImageIds + imageId
                                }
                            },
                        ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(cardHeight)
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!thumbnailUrl.isNullOrBlank()) {
                            ImageTile(
                                model = thumbnailUrl,
                                contentDescription = title,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(thumbHeight),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(thumbHeight),
                            )
                        }
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        val medium = item["visual_medium"]?.toString().orEmpty()
                        Text(if (isSelected) "Selected" else when (medium.lowercase()) {
                            "anime" -> "Illustration"
                            "cosplay" -> "Cosplay"
                            "realistic" -> "Realistic"
                            else -> " "
                        }, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (totalPages > 1) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = { libraryPage = (libraryPage - 1).coerceAtLeast(1) },
                        enabled = libraryPage > 1 && !state.loading,
                    ) { Text("Previous") }
                    Text("Page $safeLibraryPage / $totalPages")
                    Button(
                        onClick = { libraryPage = (libraryPage + 1).coerceAtMost(totalPages) },
                        enabled = libraryPage < totalPages && !state.loading,
                    ) { Text("Next") }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                TextButton(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Dashboard") }
                Button(onClick = { onNavigate(AppDestination.Search) }) { Text("Search") }
            }
        }
    }

    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("Create Folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = createFolderName,
                        onValueChange = { createFolderName = it },
                        singleLine = true,
                        label = { Text("Folder name") },
                    )
                    Box {
                        Button(onClick = { targetMenuExpanded = true }) {
                            Text(if (selectedTargetFolderUri.isBlank()) "Parent folder" else folderLabelFromUri(selectedTargetFolderUri))
                        }
                        DropdownMenu(expanded = targetMenuExpanded, onDismissRequest = { targetMenuExpanded = false }) {
                            allFolders.forEach { folderUri ->
                                DropdownMenuItem(
                                    text = { Text(folderLabelFromUri(folderUri)) },
                                    onClick = {
                                        selectedTargetFolderUri = folderUri
                                        targetMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onExecuteFileOperations(
                            mapOf(
                                "action" to "create_folder",
                                "target_folder_uri" to selectedTargetFolderUri,
                                "folder_name" to createFolderName.trim(),
                                "conflict_mode" to conflictMode,
                            ),
                        )
                        showCreateFolderDialog = false
                    },
                    enabled = createFolderName.isNotBlank() && selectedTargetFolderUri.isNotBlank(),
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateFolderDialog = false }) { Text("Cancel") } },
        )
    }

    if (showRenameImageDialog) {
        val imageId = selectedImageIdsForDirectOps.firstOrNull()
        val sourceFilename = state.images.firstOrNull { it.imageId() == imageId }
            ?.get("filename")
            ?.toString()
            .orEmpty()
        val sourceExtension = sourceFilename.substringAfterLast('.', "")
        AlertDialog(
            onDismissRequest = { showRenameImageDialog = false },
            title = { Text("Rename File") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Image ID: ${imageId ?: 0}")
                    if (sourceExtension.isNotBlank()) {
                        Text("The .$sourceExtension extension is preserved automatically.", style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(value = renameImageName, onValueChange = { renameImageName = it }, singleLine = true, label = { Text("New name") })
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onExecuteFileOperations(
                            mapOf(
                                "action" to "rename_image",
                                "image_ids" to (imageId?.toString().orEmpty()),
                                "name" to renameImageName.trim(),
                                "conflict_mode" to conflictMode,
                            ),
                        )
                        showRenameImageDialog = false
                    },
                    enabled = imageId != null && renameImageName.isNotBlank(),
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { showRenameImageDialog = false }) { Text("Cancel") } },
        )
    }

    if (showBatchRenameDialog) {
        AlertDialog(
            onDismissRequest = { showBatchRenameDialog = false },
            title = { Text("Batch Rename") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Selected images: ${selectedImageIdsForDirectOps.size}")
                    OutlinedTextField(value = renamePattern, onValueChange = { renamePattern = it }, singleLine = true, label = { Text("Pattern (use {n})") })
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onExecuteFileOperations(
                            mapOf(
                                "action" to "batch_rename_images",
                                "image_ids" to selectedImageIdsForDirectOps.joinToString(","),
                                "pattern" to renamePattern.trim(),
                                "conflict_mode" to conflictMode,
                            ),
                        )
                        showBatchRenameDialog = false
                    },
                    enabled = selectedImageIdsForDirectOps.isNotEmpty() && renamePattern.isNotBlank(),
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { showBatchRenameDialog = false }) { Text("Cancel") } },
        )
    }

    if (showRenameFolderDialog) {
        AlertDialog(
            onDismissRequest = { showRenameFolderDialog = false },
            title = { Text("Rename Folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(folderLabelFromUri(selectedFolderUri))
                    OutlinedTextField(value = renameFolderName, onValueChange = { renameFolderName = it }, singleLine = true, label = { Text("Folder new name") })
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onExecuteFileOperations(
                            mapOf(
                                "action" to "rename_folder",
                                "source_folder_uri" to selectedFolderUri,
                                "folder_name" to renameFolderName.trim(),
                                "conflict_mode" to conflictMode,
                            ),
                        )
                        showRenameFolderDialog = false
                    },
                    enabled = selectedFolderUri.isNotBlank() && renameFolderName.isNotBlank(),
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { showRenameFolderDialog = false }) { Text("Cancel") } },
        )
    }

    if (showMoveDialog) {
        val selectedIds = selectedIdsForMoveCopy
        AlertDialog(
            onDismissRequest = { showMoveDialog = false },
            title = { Text(if (selectedImageIds.isNotEmpty()) "Move Images" else "Move Folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Items: ${selectedIds.size}")
                    Box {
                        Button(onClick = { targetMenuExpanded = true }) {
                            Text(if (selectedTargetFolderUri.isBlank()) "Target folder" else folderLabelFromUri(selectedTargetFolderUri))
                        }
                        DropdownMenu(expanded = targetMenuExpanded, onDismissRequest = { targetMenuExpanded = false }) {
                            allFolders.forEach { folderUri ->
                                DropdownMenuItem(
                                    text = { Text(folderLabelFromUri(folderUri)) },
                                    onClick = {
                                        selectedTargetFolderUri = folderUri
                                        targetMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                    AssistChip(
                        onClick = { moveDeleteSourceFolderAfterMove = !moveDeleteSourceFolderAfterMove },
                        label = {
                            Text(
                                if (moveDeleteSourceFolderAfterMove) {
                                    "Delete source folder after move: on"
                                } else {
                                    "Delete source folder after move: off"
                                },
                            )
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val movePayload = mapOf(
                            "action" to if (selectedIds.size > 1) "batch_move" else "move_images",
                            "image_ids" to selectedIds.joinToString(","),
                            "target_folder_uri" to selectedTargetFolderUri,
                            "conflict_mode" to conflictMode,
                        )
                        if (selectedImageIds.isEmpty() && selectedFolderUri.isNotBlank() && moveDeleteSourceFolderAfterMove) {
                            onExecuteFileOperationSequence(
                                listOf(
                                    movePayload,
                                    mapOf(
                                        "action" to "delete_folder",
                                        "source_folder_uri" to selectedFolderUri,
                                        "conflict_mode" to conflictMode,
                                    ),
                                ),
                            )
                        } else {
                            onExecuteFileOperations(movePayload)
                        }
                        showMoveDialog = false
                    },
                    enabled = selectedIds.isNotEmpty() && selectedTargetFolderUri.isNotBlank(),
                ) { Text("Move") }
            },
            dismissButton = { TextButton(onClick = { showMoveDialog = false }) { Text("Cancel") } },
        )
    }

    if (showCopyDialog) {
        val selectedIds = selectedIdsForMoveCopy
        AlertDialog(
            onDismissRequest = { showCopyDialog = false },
            title = { Text(if (selectedImageIds.isNotEmpty()) "Copy Images" else "Copy Folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Items: ${selectedIds.size}")
                    Box {
                        Button(onClick = { targetMenuExpanded = true }) {
                            Text(if (selectedTargetFolderUri.isBlank()) "Target folder" else folderLabelFromUri(selectedTargetFolderUri))
                        }
                        DropdownMenu(expanded = targetMenuExpanded, onDismissRequest = { targetMenuExpanded = false }) {
                            allFolders.forEach { folderUri ->
                                DropdownMenuItem(
                                    text = { Text(folderLabelFromUri(folderUri)) },
                                    onClick = {
                                        selectedTargetFolderUri = folderUri
                                        targetMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onExecuteFileOperations(
                            mapOf(
                                "action" to if (selectedIds.size > 1) "batch_copy" else "copy_images",
                                "image_ids" to selectedIds.joinToString(","),
                                "target_folder_uri" to selectedTargetFolderUri,
                                "conflict_mode" to conflictMode,
                            ),
                        )
                        showCopyDialog = false
                    },
                    enabled = selectedIds.isNotEmpty() && selectedTargetFolderUri.isNotBlank(),
                ) { Text("Copy") }
            },
            dismissButton = { TextButton(onClick = { showCopyDialog = false }) { Text("Cancel") } },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete") },
            text = {
                Text(
                    if (selectedImageIdsForDirectOps.isNotEmpty()) {
                        "Delete ${selectedImageIdsForDirectOps.size} selected image(s)?"
                    } else {
                        "Delete selected folder?"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (selectedImageIdsForDirectOps.isNotEmpty()) {
                            onExecuteFileOperations(
                                mapOf(
                                    "action" to if (selectedImageIdsForDirectOps.size > 1) "batch_delete" else "delete_images",
                                    "image_ids" to selectedImageIdsForDirectOps.joinToString(","),
                                    "conflict_mode" to conflictMode,
                                ),
                            )
                        } else if (selectedFolderUri.isNotBlank()) {
                            onExecuteFileOperations(
                                mapOf(
                                    "action" to "delete_folder",
                                    "source_folder_uri" to selectedFolderUri,
                                    "conflict_mode" to conflictMode,
                                ),
                            )
                        }
                        showDeleteDialog = false
                    },
                    enabled = selectedImageIdsForDirectOps.isNotEmpty() || selectedFolderUri.isNotBlank(),
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") } },
        )
    }

    if (state.fileOperationRunning) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text("Progress") },
            text = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text("Executing file operation...")
                }
            },
        )
    }
}

@Composable
private fun ImageViewerScreen(
    state: AppUiState,
    imageUrl: String?,
    onSetTags: (Int, String) -> Unit,
    onRateArtwork: (Int, Int) -> Unit,
    onRateArtworkDimension: (Int, String, Int) -> Unit,
    onLoadTagFamilies: () -> Unit,
    onSelectTagFamily: (String) -> Unit,
    onEditCanonicalTag: (Int, String, Boolean, Int?) -> Unit,
    onFavorite: (Int, Boolean) -> Unit,
    onSelectImage: (Map<String, Any>) -> Unit,
    onNavigate: (AppDestination) -> Unit,
    metadataOnly:Boolean=false,
) {
    var tagsText by rememberSaveable { mutableStateOf("") }
    var showMetadata by rememberSaveable { mutableStateOf(metadataOnly) }
    var showPersonalLabels by rememberSaveable { mutableStateOf(false) }
    var imageScale by rememberSaveable { mutableStateOf(1f) }
    var imageOffset by remember { mutableStateOf(Offset.Zero) }
    var imageContentScale by rememberSaveable { mutableStateOf("fit") }
    var fullScreen by rememberSaveable { mutableStateOf(false) }
    var useOriginalResolution by rememberSaveable { mutableStateOf(false) }
    var swipeAccumLocal by remember { mutableStateOf(0f) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        imageScale = (imageScale * zoomChange).coerceIn(1f, 4f)
        imageOffset = if (imageScale > 1f) imageOffset + panChange else Offset.Zero
    }

    val selected = state.selectedImage
    val selectedId = selected?.imageId()

    LaunchedEffect(selectedId, selected?.get("metadata")) {
        val metadata = selected?.get("metadata") as? Map<*, *>
        val tags = when (val nested = metadata?.get("tags")) {
            is List<*> -> nested.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
            is String -> nested.split('|').map { it.trim() }.filter { it.isNotBlank() }
            else -> emptyList()
        }
        tagsText = tags.joinToString(", ")
    }
    LaunchedEffect(selectedId) {
        imageScale = 1f
        imageOffset = Offset.Zero
        useOriginalResolution = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (selected == null) {
            if(!LocalEmbeddedCore.current)Text("Viewer", style = MaterialTheme.typography.headlineMedium)
            AsterionEmptyState(
                title = "No image selected",
                detail = "Open an image from the library or search results.",
            )
            Button(onClick = { onNavigate(AppDestination.LibraryBrowser) }) { Text("Open Library") }
            return@Column
        }

        val title = artworkDisplayTitle(selected)
        val imageId = selected.imageId()
        val visualSources = ArtworkPreviewSources.fromImage(selected)
        val sharedRenderer=LocalNexusArtworkRenderer.current
        val sharedOpener=LocalNexusArtworkOpener.current
        val original=visualSources.original
        val nativeViewer=sharedRenderer!=null && !original.isNullOrBlank()
        val shownImage = if (useOriginalResolution) visualSources.original
            else visualSources.preferred
        val fallbackImage = if (useOriginalResolution) visualSources.preferred
            else visualSources.original
        val sourceRows = when {
            state.activeViewerContext.isNotEmpty() -> state.activeViewerContext
            state.searchResults.isNotEmpty() -> state.searchResults
            else -> state.images
        }
        val currentIndex = sourceRows.indexOfFirst { it.imageId() == imageId }
        val positionLabel = if (currentIndex >= 0) "${currentIndex + 1} / ${sourceRows.size}" else ""

        fun finishSwipe() {
            val threshold = 44f
            val idx = sourceRows.indexOfFirst { it.imageId() == imageId }
            when {
                // Conventional LTR gallery: swipe left = next, swipe right = previous.
                swipeAccumLocal < -threshold && idx >= 0 && idx < sourceRows.lastIndex -> onSelectImage(sourceRows[idx + 1])
                swipeAccumLocal > threshold && idx > 0 -> onSelectImage(sourceRows[idx - 1])
            }
            swipeAccumLocal = 0f
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
        ) {
            if(metadataOnly){
                // The original remains in Nexus's full-resolution viewer.
                // Keep the native Core controls without another image surface.
            }else if (!shownImage.isNullOrBlank() || !imageUrl.isNullOrBlank()) {
                val artwork: @Composable (Modifier) -> Unit = { viewport ->
                    if(nativeViewer && sharedRenderer!=null && original!=null){
                        Box(viewport.pointerInput(selectedId,imageScale){
                            if(imageScale<=1.05f)detectHorizontalDragGestures(
                                onHorizontalDrag={_,delta->swipeAccumLocal+=delta},
                                onDragEnd={finishSwipe()},onDragCancel={swipeAccumLocal=0f})
                        }){
                            sharedRenderer(original,title,Modifier.fillMaxSize(),
                                { if(!fullScreen && sharedOpener?.open(original,title)!=true)fullScreen=true },
                                {zoomed->imageScale=if(zoomed)2f else 1f})
                        }
                    }else Box(
                    modifier = viewport
                        .background(Color.Black)
                        .pointerInput(selectedId, imageScale) {
                            if (imageScale <= 1.05f) {
                                detectHorizontalDragGestures(
                                    onHorizontalDrag = { _, dragAmount ->
                                        swipeAccumLocal += dragAmount
                                    },
                                    onDragEnd = { finishSwipe() },
                                    onDragCancel = { swipeAccumLocal = 0f },
                                )
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    ImageTile(
                        model = shownImage ?: imageUrl,
                        fallbackModel = fallbackImage,
                        artworkSource = visualSources.original ?: imageUrl,
                        showRetry = true,
                        preferPreview = !useOriginalResolution,
                        contentDescription = title,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = imageScale,
                                scaleY = imageScale,
                                translationX = imageOffset.x,
                                translationY = imageOffset.y,
                            )
                            .pointerInput(selectedId) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        imageScale = if (imageScale > 1f) 1f else 2f
                                        imageOffset = Offset.Zero
                                    },
                                )
                            }
                            .transformable(transformState),
                        contentScale = if (imageContentScale == "fill") ContentScale.Crop else ContentScale.Fit,
                    )
                }
                }
                if (fullScreen) {
                    androidx.compose.ui.window.Dialog(
                        onDismissRequest = { fullScreen = false },
                        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            artwork(Modifier.fillMaxSize())
                            TextButton(onClick = { fullScreen = false },
                                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                                Text("Close", color = Color.White)
                            }
                        }
                    }
                } else {
                    artwork(Modifier.fillMaxWidth().height((LocalConfiguration.current.screenHeightDp * 0.62f)
                        .toInt().coerceIn(280, 620).dp))
                }
            } else {
                Text(
                    "Original image path is unavailable. The artwork remains in your library.",
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(selectedId) {
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { _, dragAmount ->
                                swipeAccumLocal += dragAmount
                            },
                            onDragEnd = { finishSwipe() },
                            onDragCancel = { swipeAccumLocal = 0f },
                        )
                    }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (positionLabel.isNotBlank()) {
                        Text(
                            positionLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (sourceRows.size > 1 && currentIndex >= 0) {
                    Text(
                        "Swipe the artwork to browse",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if(!metadataOnly){
                    if(nativeViewer && original!=null){
                        AssistChip(onClick={if(sharedOpener?.open(original,title)!=true)fullScreen=true},label={Text("Open original")})
                    }else{
                    AssistChip(
                        onClick = {
                            imageScale = 1f
                            imageOffset = Offset.Zero
                            imageContentScale = if (imageContentScale == "fit") "fill" else "fit"
                        },
                        label = { Text(if (imageContentScale == "fit") "Fill frame" else "Fit image") },
                    )
                    AssistChip(onClick = { fullScreen = true }, label = { Text("Full screen") })
                    AssistChip(
                        onClick = { useOriginalResolution = !useOriginalResolution },
                        label = { Text(if (useOriginalResolution) "Use preview" else "View original") },
                    )
                    }
                    }
                    AssistChip(
                        onClick = { showMetadata = !showMetadata },
                        label = { Text(if (showMetadata) "Hide info" else "Info") },
                    )
                    AssistChip(
                        onClick = { showPersonalLabels = !showPersonalLabels },
                        label = { Text(if (showPersonalLabels) "Hide labels" else "My labels") },
                    )
                }

                var subjectIndex by rememberSaveable(imageId) { mutableStateOf<Int?>(null) }
                val details = state.viewerDetails
                if (imageId != null && details != null) {
                    AssistChip(onClick = { onFavorite(imageId, !details.favorite) },
                        label = { Text(if (details.favorite) "Remove favorite" else "Add to favorites") })
                    if (details.subjects.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssistChip(onClick = { subjectIndex = null }, label = {
                                Text(if (subjectIndex == null) "✓ Image" else "Image")
                            })
                            details.subjects.forEach { subject ->
                                AssistChip(onClick = { subjectIndex = subject.index }, label = {
                                    val name = subject.identity ?: "Character ${subject.index + 1}"
                                    Text(if (subjectIndex == subject.index) "✓ $name" else name)
                                })
                            }
                        }
                        val subject = details.subjects.firstOrNull { it.index == subjectIndex }
                        if (subject != null) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                subject.tags.forEach { (id, name) ->
                                    AssistChip(onClick = { onEditCanonicalTag(imageId, id, false, subject.index) },
                                        label = { Text("Remove $name") })
                                }
                            }
                        }
                    }
                }
                var canonicalPickerOpen by rememberSaveable(imageId) { mutableStateOf(false) }
                TextButton(onClick = { canonicalPickerOpen = true }) {
                    Text("Add canonical tag")
                }
                if (canonicalPickerOpen && imageId != null) {
                    CanonicalTagPicker(
                        imageId = imageId,
                        families = state.canonicalTagPickerFamilies,
                        options = state.reviewCanonicalOptions,
                        onLoadFamilies = onLoadTagFamilies,
                        onSelectFamily = onSelectTagFamily,
                        onAddTag = { code -> onEditCanonicalTag(imageId, code, true, subjectIndex) },
                        onDismiss = { canonicalPickerOpen = false },
                    )
                }

                val manualScore = (state.artworkRating["manual_score"] as? Number)?.toInt() ?: PersonalRating.UNRATED
                val suggestedScore = (state.artworkRating["automatic_score"] as? Number)?.toInt() ?: PersonalRating.UNRATED
                val effectiveScore = (state.artworkRating["effective_score"] as? Number)?.toInt() ?: PersonalRating.UNRATED
                var overallDraft by rememberSaveable(imageId) {
                    mutableStateOf(0f)
                }
                var editing by remember(imageId){mutableStateOf(false)}
                val reading=state.artworkRating["read_state"]
                val writing=state.artworkRating["write_state"]
                val canRate=imageId!=null&&writing!="saving"&&state.artworkRating.containsKey("manual_score")
                val savingDimension=state.artworkRating["write_dimension"] as? String
                LaunchedEffect(imageId,manualScore,suggestedScore,editing,writing){
                    if(!editing&&writing!="saving"&&writing!="unconfirmed")
                        overallDraft=(manualScore.takeIf(PersonalRating::isScore)?:suggestedScore.takeIf(PersonalRating::isScore)?:0).toFloat()
                }
                val ratingLabel=when{
                    editing->"Draft: ${overallDraft.roundToInt()}/100"
                    writing=="saving"&&savingDimension==null->"Saving your rating…"
                    writing=="unconfirmed"&&savingDimension==null->"Save not confirmed"
                    PersonalRating.isScore(manualScore)->"Your rating: $manualScore/100"
                    state.artworkRating.containsKey("manual_score")->"Not rated"
                    reading=="unavailable"->"Saved rating unavailable"
                    else->"Reading your rating…"
                }
                Text("Personal appreciation · $ratingLabel",
                    style = MaterialTheme.typography.titleSmall)
                Text(
                    com.ailm.android.runtime.ArtworkPrecisionRatingPolicy.suggestionLabel(state.artworkRating),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if(savingDimension!=null)Text(
                    if(writing=="saving")"Saving quality rating…" else "Quality rating not confirmed. Retry to check.",
                    style=MaterialTheme.typography.bodySmall)
                if(reading=="unavailable")TextButton(enabled=writing!="saving",onClick={onSelectImage(selected)}){Text("Retry rating")}
                val automaticBase = (state.artworkRating["automatic_base_score"] as? Number)
                    ?.toInt() ?: -1
                val preferencePoints = (state.artworkRating["preference_adjustment_points"] as? Number)
                    ?.toDouble() ?: 0.0
                val learningCount = (state.artworkRating["preference_samples"] as? Number)
                    ?.toInt() ?: 0
                val matchingTags = (state.artworkRating["preference_matching_tags"] as? Number)
                    ?.toInt() ?: 0
                val modelSource = state.artworkRating["automatic_model"]?.toString().orEmpty()
                if (state.artworkRating["automatic_reviewed_original"] == true &&
                    automaticBase in 0..100 && PersonalRating.isScore(suggestedScore) && reading != "unavailable" && reading != "checking") {
                    val visualConfidence = (state.artworkRating["visual_model_confidence"] as? Number)?.toDouble() ?: 0.0
                    val pixelPoints = (state.artworkRating["visual_preference_points"] as? Number)?.toDouble() ?: 0.0
                    val visualExamples = (state.artworkRating["visual_training_examples"] as? Number)?.toInt() ?: 0
                    Text(
                        "Observed base quality $automaticBase/100 · personal prediction $suggestedScore/100 · " + modelSource,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        buildString {
                            append("$learningCount rated examples · $matchingTags matching tags")
                            if (matchingTags > 0) append(String.format(java.util.Locale.ROOT, " (%+.1f)", preferencePoints))
                            if (visualConfidence > 0.0)
                                append(String.format(java.util.Locale.ROOT, " · %d visual examples (%+.1f)", visualExamples, pixelPoints))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "−100     "+overallDraft.roundToInt().let{if(it>0)"+$it" else it.toString()}+"     +100",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleLarge,
                )
                Slider(
                    value = overallDraft,
                    enabled=canRate,
                    onValueChange = { editing=true;overallDraft=it },
                    onValueChangeFinished = {
                        if(canRate&&imageId!=null)onRateArtwork(imageId,overallDraft.roundToInt())
                        editing=false
                    },
                    valueRange = PersonalRating.MIN.toFloat()..PersonalRating.MAX.toFloat(),
                    steps = 199,
                )
                TextButton(enabled=canRate,onClick={if(imageId!=null)onRateArtwork(imageId,0)}){Text("Neutral 0")}
                if (PersonalRating.isScore(manualScore)) {
                    TextButton(enabled=canRate,onClick = { if (imageId != null) onRateArtwork(imageId, PersonalRating.UNRATED) }) {
                        Text("Clear my overall rating")
                    }
                }
                var showQualityDimensions by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { showQualityDimensions = !showQualityDimensions }) {
                    Text(if (showQualityDimensions) "Hide quality dimensions"
                        else "Rate art style, anatomy, impact and details")
                }
                AnimatedVisibility(visible = showQualityDimensions) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val dimensionScores = (state.artworkRating["dimension_scores"] as? Map<*, *>)
                            .orEmpty()
                        listOf(
                            "artstyle" to "Art style",
                            "anatomy" to "Anatomical correctness",
                            "impact" to "Visual impact",
                            "detail" to "Detail & technique",
                            "composition" to "Composition",
                        ).forEach { (dimension, title) ->
                            QualityDimensionSlider(
                                imageId = imageId, dimension = dimension,
                                title = title,
                                currentScore = (dimensionScores[dimension] as? Number)?.toInt(),
                                enabled = canRate,
                                onChange = onRateArtworkDimension,
                            )
                        }
                    }
                }
                AnimatedVisibility(visible = showPersonalLabels) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Personal notes and labels",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        OutlinedTextField(
                            value = tagsText,
                            onValueChange = { tagsText = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Add labels") },
                            placeholder = { Text("Separate labels with commas") },
                        )
                        Button(
                            onClick = { if (imageId != null) onSetTags(imageId, tagsText) },
                            enabled = imageId != null,
                        ) { Text("Save labels") }
                    }
                }

                state.lastActionMessage?.let { AsterionStatusNotice(it) }
                state.errorMessage?.let { AsterionStatusNotice(it, isError = true) }

                AnimatedVisibility(visible = showMetadata) {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("File details", style = MaterialTheme.typography.titleSmall)
                        val retained=state.viewerDetails?.evidence
                        Text("Characters: "+retained?.identities.orEmpty().joinToString().ifBlank{"Unconfirmed"})
                        if(retained?.series.orEmpty().isNotEmpty())Text("Series: "+retained?.series.orEmpty().joinToString())
                        Text("Character attributes: "+retained?.characterAttributes.orEmpty().joinToString().ifBlank{"Not recorded"})
                        Text("Illustration tags: "+retained?.illustrationTags.orEmpty().joinToString().ifBlank{"Not recorded"})
                        if(retained?.contentClassification.orEmpty().isNotEmpty())
                            Text("Content classification: "+retained?.contentClassification.orEmpty().joinToString())
                        if(retained?.otherObservations.orEmpty().isNotEmpty())
                            Text("Other observations: "+retained?.otherObservations.orEmpty().joinToString())
                        if(retained?.analysisSuggestions.orEmpty().isNotEmpty())
                            Text("Unconfirmed suggestions: "+retained?.analysisSuggestions.orEmpty().joinToString())
                        Text("Recognition: "+(retained?.provenance?:"Awaiting analysis"))
                        metadataRows(selected).forEach { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        TextButton(onClick = { onNavigate(AppDestination.Dashboard) }) {
            Text(if(metadataOnly)"Back to artwork" else if(LocalEmbeddedCore.current)"Back" else "Back to gallery")
        }
    }
}

private data class FamilyCoverageRow(
    val family: String,
    val status: String,
    val accepted: Int,
    val trained: Int,
    val candidates: Int,
)

/** Render only the private, digest-checked original for this receipt. The
 * original is never re-resolved by row or provider URI after verification. */
@Composable
private fun ExactOwnerReviewOriginal(ticket: StandaloneRuntime.OwnerReviewTicket, title: String,
                                     onVerified: (Boolean) -> Unit, onClose: () -> Unit) {
    var staged by remember(ticket) { mutableStateOf<java.io.File?>(null) }
    var failed by remember(ticket) { mutableStateOf(false) }
    val renderer = LocalNexusArtworkRenderer.current
    LaunchedEffect(ticket) {
        var owned: java.io.File? = null
        try {
            staged = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                StandaloneRuntime.stageOwnerReviewOriginal(ticket).also { owned = it }
            }
            if (staged == null) {
                failed = true
                onVerified(false)
            } else {
                onVerified(true)
                kotlinx.coroutines.awaitCancellation()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            onVerified(false)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { owned?.delete() }
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title.ifBlank { "Exact original" }, modifier = Modifier.weight(1f), maxLines = 1)
                    TextButton(onClick = onClose) { Text("Back to Review") }
                }
                val panel = Modifier.weight(1f).fillMaxWidth()
                val file = staged
                if (file != null && renderer != null) {
                    renderer(Uri.fromFile(file).toString(), title, panel, {}, {})
                } else if (file != null) {
                    AsyncImage(model = file, contentDescription = title, modifier = panel,
                        contentScale = ContentScale.Fit, onError = { onVerified(false) })
                } else Box(panel, contentAlignment = Alignment.Center) {
                    if (failed) Text("This exact original is unavailable, or its analysis approval changed.")
                    else CircularProgressIndicator()
                }
            }
        }
    }
}

/** Current source-bound native mask view. Failure leaves the full exact
 * original available but cannot manufacture a selected subject preview. */
@Composable
private fun ExactOwnerReviewSubject(ticket:StandaloneRuntime.OwnerReviewTicket,index:Int){
    var bitmap by remember(ticket,index){mutableStateOf<android.graphics.Bitmap?>(null)}
    var unavailable by remember(ticket,index){mutableStateOf(false)}
    LaunchedEffect(ticket,index){
        val signal=android.os.CancellationSignal()
        try{
            val pixels=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                StandaloneRuntime.ownerReviewSubjectFrame(ticket,index,signal)
            }
            if(pixels==null)unavailable=true
            else{
                bitmap=android.graphics.Bitmap.createBitmap(pixels,640,420,android.graphics.Bitmap.Config.ARGB_8888)
                kotlinx.coroutines.awaitCancellation()
            }
        }catch(e:kotlinx.coroutines.CancellationException){signal.cancel();throw e}
        catch(_:Exception){unavailable=true}
        finally{bitmap=null}
    }
    Text("Recorded subject "+(index+1),style=MaterialTheme.typography.titleSmall)
    val selected=bitmap
    if(selected!=null)androidx.compose.foundation.Image(selected.asImageBitmap(),contentDescription="Exact native retained subject mask",
        modifier=Modifier.fillMaxWidth().height(220.dp),contentScale=ContentScale.Fit)
    else if(unavailable)Text("This exact subject view could not be recovered. The full original is still available.",style=MaterialTheme.typography.bodySmall)
    else CircularProgressIndicator(modifier=Modifier.size(24.dp))
}

@Composable
private fun ReviewSourcePreview(
    item: Map<String, Any>,
    onOpenOriginal: (String) -> Unit,
) {
    val visual=ArtworkPreviewSources.fromImage(item)
    val uri=visual.original.orEmpty()
    val opener=LocalNexusArtworkOpener.current
    val name = artworkDisplayTitle(item)
    val tagged = (item["canonical_tag_count"] as? Number)?.toInt() ?: 0
    val tagNames = item["canonical_tags"]?.toString().orEmpty()
    val organized = item["organization_complete"] == true
    Text(
        if (name.isNotBlank()) name else "Image under review",
        style = MaterialTheme.typography.titleMedium,
    )
    if (uri.isNotBlank()) {
        // Reuse durable thumbnail/cache; never load full cloud resolution first.
        ImageTile(
            model = visual.preferred ?: uri,
            fallbackModel = uri,
            artworkSource = uri,
            showRetry = true,
            contentDescription = "Artwork under review",
            modifier = Modifier.fillMaxWidth().height(320.dp).clickable { if(opener?.open(uri,name)!=true)onOpenOriginal(uri) },
            contentScale = ContentScale.Fit,
            preferPreview = true,
        )
        if(opener!=null){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(onClick={if(!opener.open(uri,name))onOpenOriginal(uri)}){Text("Open original")}
                TextButton(onClick={onOpenOriginal(uri)}){Text("Recognition details")}
            }
        }
    } else {
        Text("Original location unavailable. Refresh Review before correcting visual observations.",color=MaterialTheme.colorScheme.error)
    }
    Text(
        if (organized) "File organization recorded" else "Original file retained; not renamed or moved while awaiting review",
        style = MaterialTheme.typography.bodySmall,
    )
    val medium = item["visual_medium"]?.toString().orEmpty()
        .takeIf { it in setOf("anime", "cosplay", "realistic") }
    val detectionStatus = item["subject_detection_status"]?.toString().orEmpty()
    val cropPasses = (item["subject_crop_inference_count"] as? Number)?.toInt() ?: 0
    val canonicalItems = tagNames.split('|')
        .map(String::trim).filter(String::isNotBlank)
    val familyLabels = mapOf(
        "HC" to "Hair", "HL" to "Hair", "HS" to "Hair",
        "EC" to "Eyes", "ET" to "Eyes", "SC" to "Skin",
        "BH" to "Height", "BT" to "Body Type", "BS" to "Breast Size",
        "BY" to "Body", "SX" to "Sex", "AG" to "Age",
        "SP" to "Species", "SA" to "Traits", "EY" to "Eyes",
        "MO" to "Expression", "EX" to "Expression", "GE" to "Gesture",
        "PO" to "Pose", "EN" to "Scene", "WE" to "Weather",
        "FR" to "Composition", "OR" to "Composition", "CA" to "Camera",
        "LI" to "Lighting", "OF" to "Clothing", "WP" to "Item",
        "AC" to "Activity", "RT" to "Content",
    )
    var showTechnical by rememberSaveable(item["image_id"]?.toString().orEmpty()) {
        mutableStateOf(false)
    }
    if(showTechnical){
    Text(
        if (tagged > 0) tagged.toString() + " visual tags saved" else "No reliable visual tags yet",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    if (canonicalItems.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            canonicalItems.take(20).forEach { raw ->
                val code = raw.takeWhile(Char::isLetter).uppercase().take(2)
                val readable = raw.substringAfter(':', raw).trim()
                    .substringAfter('—', raw.substringAfter(':', raw)).trim()
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        (familyLabels[code]?.let { it + " · " } ?: "") + readable,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
            if (canonicalItems.size > 20) {
                Text(
                    "+" + (canonicalItems.size - 20).toString() + " more",
                    modifier = Modifier.padding(8.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
    }
    // Known tags and technical evidence are accessible, not mandatory review fields.
    TextButton(onClick = { showTechnical = !showTechnical }) {
        Text(if (showTechnical) "Hide analysis details" else "Analysis details")
    }
    AnimatedVisibility(visible = showTechnical) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Visual medium: " +
                    (medium?.replaceFirstChar(Char::uppercaseChar) ?: "Not determined"),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Classification state: " +
                    (item["automation_state"]?.toString()?.replace('_', ' ') ?: "Pending"),
                style = MaterialTheme.typography.bodySmall,
            )
            if (detectionStatus.isNotBlank()) {
                Text(
                    "Subject detection: " + detectionStatus.replace('_', ' ') +
                        " · verified crop passes: " + cropPasses,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val coverage = runCatching {
                org.json.JSONArray(item["family_coverage"]?.toString().orEmpty())
            }.getOrNull()
            if (coverage != null && coverage.length() > 0) {
                Text(
                    "Taxonomy coverage · " + coverage.length().toString() + " families",
                    style = MaterialTheme.typography.titleSmall,
                )
                for (index in 0 until coverage.length()) {
                    val row = coverage.optJSONObject(index) ?: continue
                    val family = row.optString("family")
                    val status = when (row.optString("status")) {
                        "accepted" -> row.optInt("accepted_count").toString() + " accepted"
                        "deferred_review" -> "needs stronger evidence"
                        "unsupported_model" -> "no trained matches"
                        "missing_catalog" -> "catalog unavailable"
                        "independent_rating_stage" -> "separately evaluated"
                        "evaluated_no_confident_match" -> "no confident match"
                        else -> "not classified"
                    }
                    Text(
                        family + " · " + (familyLabels[family] ?: "Visual attributes") +
                            " — " + status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (canonicalItems.isNotEmpty()) {
                Text("Canonical identifiers", style = MaterialTheme.typography.titleSmall)
                canonicalItems.forEach { id ->
                    Text(id, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun QualityDimensionSlider(
    imageId: Int?,
    dimension: String,
    title: String,
    currentScore: Int?,
    enabled: Boolean,
    onChange: (Int, String, Int) -> Unit,
) {
    var draft by rememberSaveable(imageId, dimension) { mutableStateOf(50f) }
    var editing by remember(imageId, dimension) { mutableStateOf(false) }
    LaunchedEffect(imageId, currentScore, enabled, editing) {
        if (!editing && enabled) draft = (currentScore ?: 50).toFloat()
    }
    Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()) {
        Text("$title · ${if(editing)"Draft: ${draft.roundToInt()}/100" else currentScore?.toString() ?: "unrated"}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f))
        if (currentScore != null) TextButton(
            enabled = enabled,
            onClick = { if (imageId != null) onChange(imageId, dimension, -1) }
        ) { Text("Clear") }
    }
    Slider(
        value = draft,
        enabled = enabled,
        onValueChange = { editing = true; draft = it },
        onValueChangeFinished = {
            if (enabled && imageId != null) onChange(imageId, dimension, draft.roundToInt())
            editing = false
        },
        valueRange = 0f..100f,
        steps = 99,
    )
}

/** Clear, stable labels derived from canonical families, not arbitrary tag size. */
private fun fusionFamilyDisplayName(code: String, fallback: String = code): String = when (code) {
    "SP" -> "Species"
    "SA" -> "Species traits"
    "SX" -> "Sex"
    "AG" -> "Age"
    "SC" -> "Skin Color"
    "BH" -> "Height"
    "BT" -> "Body Type"
    "BS" -> "Breast Size"
    "BY" -> "Body"
    "HC" -> "Hair Color"
    "HL" -> "Hair Length"
    "HS" -> "Hair Style"
    "EC" -> "Eye Color"
    "ET" -> "Eye Type"
    "EY" -> "Eye Details"
    "MO" -> "Mouth"
    "EX" -> "Expression"
    "GE" -> "Gesture"
    "PO" -> "Pose"
    "AC" -> "Activity"
    "OF" -> "Outfit"
    "WP" -> "Items"
    "EN" -> "Environment"
    "WE" -> "Weather"
    "LI" -> "Lighting"
    "FR" -> "Framing"
    "OR" -> "Orientation"
    "CA" -> "Camera"
    "RT" -> "Content Rating"
    else -> fallback.ifBlank { code }
}

/**
 * Two-stage native Fusion picker: family first, then a searchable canonical
 * value. Never requires the user to remember the family code or tag ID.
 */
@Composable
private fun CanonicalTagPicker(
    imageId: Int,
    families: List<Map<String, Any>>,
    options: List<Map<String, String>>,
    onLoadFamilies: () -> Unit,
    onSelectFamily: (String) -> Unit,
    onAddTag: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedFamily by rememberSaveable(imageId) { mutableStateOf("") }
    var familySearch by rememberSaveable(imageId) { mutableStateOf("") }
    var valueSearch by rememberSaveable(imageId) { mutableStateOf("") }
    LaunchedEffect(imageId) { onLoadFamilies() }

    val currentFamilies = remember(families, familySearch) {
        val query = familySearch.trim()
        families.filter { family ->
            val code = family["code"]?.toString().orEmpty()
            val label = fusionFamilyDisplayName(code, family["name"]?.toString().orEmpty())
            query.isEmpty() || code.contains(query, ignoreCase = true) ||
                label.contains(query, ignoreCase = true)
        }
    }
    val candidateValues = remember(options, selectedFamily, valueSearch) {
        val query = valueSearch.trim()
        options.filter { tag ->
            tag["id"]?.startsWith(selectedFamily) == true &&
                (query.isEmpty() ||
                    tag["name"].orEmpty().contains(query, ignoreCase = true) ||
                    tag["id"].orEmpty().contains(query, ignoreCase = true))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (selectedFamily.isBlank()) "Choose tag family"
                      else "Choose " + selectedFamily + " tag") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (selectedFamily.isBlank()) {
                    OutlinedTextField(
                        value = familySearch,
                        onValueChange = { familySearch = it.take(80) },
                        label = { Text("Find a family") },
                        placeholder = { Text("Hair, breasts, sex, clothing…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (currentFamilies.isEmpty()) Text(
                        "Loading Fusion taxonomy families…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 350.dp)) {
                        items(currentFamilies, key = { it["code"]?.toString() ?: it.hashCode().toString() }) { family ->
                            val code = family["code"]?.toString().orEmpty()
                            val label = fusionFamilyDisplayName(
                                code, family["name"]?.toString().orEmpty())
                            TextButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    selectedFamily = code
                                    valueSearch = ""
                                    onSelectFamily(code)
                                },
                            ) {
                                Text(label + " · " + code,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                            }
                        }
                    }
                } else {
                    TextButton(onClick = {
                        selectedFamily = ""
                        valueSearch = ""
                    }) { Text("Change family") }
                    OutlinedTextField(
                        value = valueSearch,
                        onValueChange = { valueSearch = it.take(100) },
                        label = { Text("Search values in " + selectedFamily) },
                        placeholder = { Text("Type a name or ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (candidateValues.isEmpty()) Text(
                        "No matching value yet. Try another term or wait for Fusion options.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                        items(candidateValues, key = { it["id"].orEmpty() }) { tag ->
                            val code = tag["id"].orEmpty()
                            TextButton(
                                onClick = {
                                    if (code.isNotBlank()) {
                                        onAddTag(code)
                                        onDismiss()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(tag["name"].orEmpty() + " · " + code,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun ArtworkPreferenceSuggestions(
    lowRatingSuggestions: List<Map<String, Any>>,
    lowRatingLoading: Boolean,
    lowRatingScanning: Boolean,
    lowRatingKept: Boolean,
    lowRatingHasMore: Boolean,
    lowRatingStatus: String,
    lowRatingExamples: Pair<Int, Int>?,
    lowRatingAppliedThreshold: Int,
    onKeepLowRated: (Map<String,Any>) -> Unit,
    onFindLowRated: (Int, Boolean, Boolean) -> Unit,
    onStop: () -> Unit,
    onOpenSuggestion:(Map<String,Any>)->Unit
) {
    val thresholdContext=androidx.compose.ui.platform.LocalContext.current
    val thresholdStore=com.ailm.android.runtime.PersonalRatingReviewThreshold
    var threshold by rememberSaveable { mutableStateOf(thresholdStore.read(thresholdContext).toFloat()) }
    val scroll=rememberScrollState()
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){
        val saved=thresholdStore.read(thresholdContext)
        if(!lowRatingLoading&&(lowRatingStatus.isBlank()||lowRatingAppliedThreshold!=saved)){
            threshold=saved.toFloat()
            onFindLowRated(saved,true,false)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Preference suggestions",style=MaterialTheme.typography.titleLarge)
        Text("Your rating takes precedence. While Automation runs, verified originals below the saved threshold can be deleted using your rating or a current qualified suggestion. Keep preserves an exception.",
            style=MaterialTheme.typography.bodyMedium)
        Text("Show ratings below ${threshold.toInt()}/100")
        Slider(value=threshold,onValueChange={threshold=it},valueRange=PersonalRating.MIN.toFloat()..PersonalRating.MAX.toFloat(),steps=199,
            enabled=!lowRatingLoading)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick={thresholdStore.write(thresholdContext,threshold.toInt());onFindLowRated(threshold.toInt(),true,false)},enabled=!lowRatingLoading) {
                Text("Find suggestions")
            }
            TextButton(onClick={onFindLowRated(threshold.toInt(),true,true)},enabled=!lowRatingLoading) {
                Text("Kept artwork")
            }
            if(lowRatingScanning)TextButton(onClick=onStop){Text("Stop")}
        }
        if(lowRatingStatus.isNotBlank()) {
            Text(if(lowRatingKept)"Kept artwork" else "Below $lowRatingAppliedThreshold/100",
                style=MaterialTheme.typography.titleMedium)
            Text(lowRatingStatus,style=MaterialTheme.typography.bodySmall)
            lowRatingExamples?.let { (available,minimum) ->
                if(available<minimum)Text("$available of $minimum examples for older preference predictions. Current suggestions and your ratings can still appear.",
                    style=MaterialTheme.typography.bodySmall)
            }
        }
        lowRatingSuggestions.forEach { suggestion ->
            androidx.compose.runtime.key(suggestion["choice"]) {
                PreferenceReviewCard(suggestion,lowRatingKept,lowRatingLoading,
                    {onOpenSuggestion(suggestion)},{onKeepLowRated(suggestion)},
                    {onFindLowRated(lowRatingAppliedThreshold,true,lowRatingKept)})
            }
        }
        if(lowRatingHasMore && (lowRatingKept || lowRatingAppliedThreshold==threshold.toInt())) {
            TextButton(onClick={
                onFindLowRated(lowRatingAppliedThreshold,false,lowRatingKept)
                scope.launch { scroll.scrollTo(0) }
            },enabled=!lowRatingLoading) { Text(if(lowRatingKept)"Next kept artwork" else "Next candidates") }
        }
        Spacer(Modifier.height(112.dp))
    }
}

@Composable
private fun PreferenceReviewCard(item:Map<String,Any>,kept:Boolean,busy:Boolean,
                                 onInspect:()->Unit,onDecide:()->Unit,onChanged:()->Unit) {
    val context=LocalContext.current
    var deleteError by remember(item){mutableStateOf(false)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var verified by remember(item) { mutableStateOf<Boolean?>(null) }
    var preview by remember(item) { mutableStateOf<String?>(null) }
    // Returning from Inspect, backgrounding and revoking a folder can all
    // change the row. Never fetch an original as fallback for a stale tile.
    LaunchedEffect(item,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                preview=withContext(Dispatchers.IO){StandaloneRuntime.reviewRatingPreview(item)}
                verified=true
                kotlinx.coroutines.awaitCancellation()
            } catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
              catch(_:Exception) { verified=false }
            finally {
                if(verified==true)verified=null
                preview=null
            }
        }
    }
    Card(modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(verified!=true) {
                Text(if(verified==false)"Artwork or rating changed. Refresh the list." else "Checking saved artwork…")
                return@Column
            }
            val score=(item["effective_score"] as Number).toInt()
            val manual=item["rating_source"]=="manual"
            Text(item["filename"].toString(),style=MaterialTheme.typography.titleSmall)
            preview?.let { path ->
                ImageTile(model=java.io.File(path),contentDescription="Saved artwork preview",
                    modifier=Modifier.fillMaxWidth().height(180.dp),contentScale=ContentScale.Fit,preferPreview=false)
            }
            Text(when {
                kept -> if(manual)"Kept at your rating of $score/100" else "Kept at a prediction of $score/100"
                manual -> "Your rating · $score/100"
                else -> item["suggestion_label"] as? String ?: "Personal prediction · $score/100"
            },style=MaterialTheme.typography.bodyMedium)
            if(!manual && !kept && item["suggestion_label"]==null) {
                val base=(item["automatic_base_score"] as Number).toInt()
                val tags=(item["established_features"] as Number).toInt()
                val visual=(item["visual_model_confidence"] as Number).toDouble()>0
                val delta=score-base
                Text("Base $base/100 · Combined preference ${if(delta>0)"+" else ""}$delta points",
                    style=MaterialTheme.typography.bodySmall)
                Text("$tags established tags"+if(visual)" · ${item["visual_training_examples"]} visual examples" else "",
                    style=MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                TextButton(onClick=onInspect,enabled=!busy){Text("Inspect image")}
                TextButton(onClick=onDecide,enabled=!busy){
                    Text(if(kept)"Undo Keep" else if(item["supersedes"]==true)"Replace previous Keep" else "Keep artwork")
                }
                if(!kept&&item["can_delete"]==true)TextButton(onClick={
                    val activity=context as? android.app.Activity
                    deleteError=activity==null||!StandaloneRuntime.requestLowRatingDeletion(activity,item,onChanged)
                },enabled=!busy){Text("Delete original…")}
            }
            if(deleteError)Text("The exact original or rating changed. Refresh Review.",style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ReviewQueueScreen(
    items: List<Map<String, Any>>,
    queueLoaded: Boolean,
    queueLoading: Boolean,
    queueError: String?,
    onRefreshQueue: () -> Unit,
    operationBusy: Boolean,
    familyOptions: List<Map<String, String>>,
    pickerFamilies: List<Map<String, Any>>,
    onLoadPickerFamilies: () -> Unit,
    tagMatches: List<Map<String, Any>>,
    onTagSuggest: (String) -> Unit,
    onFamilySelect: (String) -> Unit,
    onApprove: (String, String) -> Unit,
    onNativeJunkDecision: (String,String,String) -> Unit,
    onCorrect: (String, String, Boolean, Int?, String?) -> Unit,
    onReject: (String, String) -> Unit,
    onSaveNote: (String, String) -> Unit,
    onDismissProcessing: (String,String,Long) -> Unit,
    onResolveMany: (List<String>, String) -> Unit,
    onDiscardAll: () -> Unit,
    onUndo: (String) -> Unit,
    onReviewTagChange: (Int, String, Boolean, Int?) -> Unit,
    onOwnerReviewTagChange: (StandaloneRuntime.OwnerReviewTicket, String, Boolean, Int?) -> Unit,
    actionMessage: String?,
    onOpenImageById: (Int) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    var currentIndex by rememberSaveable { mutableStateOf(0) }
    var pageStarts by rememberSaveable { mutableStateOf(longArrayOf()) }
    var olderItems by remember { mutableStateOf<List<Map<String, Any>>>(emptyList()) }
    var pageLoading by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf("") }
    var pageRetry by remember { mutableStateOf(0) }
    val requiredScope=LocalNexusReviewScope.current
    var freeFilter by rememberSaveable { mutableStateOf("all") }
    val filter=requiredScope?:freeFilter
    val retryScope=rememberCoroutineScope()
    var retryJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var retryStatus by remember { mutableStateOf("") }
    val busy=operationBusy||retryJob!=null
    val queryPage=pageStarts.isNotEmpty()||filter!="all"
    LaunchedEffect(pageStarts, items, pageRetry,filter,busy,queueLoading) {
        if(!queryPage){pageLoading=false;pageError=""}
        else if(!busy&&!queueLoading) {
            pageLoading = true
            pageError = ""
            try {
                val beforeTime=pageStarts.getOrNull(pageStarts.size-2)?:Long.MAX_VALUE
                val beforeId=pageStarts.lastOrNull()?:Long.MAX_VALUE
                val requested=filter
                olderItems = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    StandaloneRuntime.getOlderReviewPage(beforeTime,beforeId,requested)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                pageError = failure.message ?: "Could not load older reviews."
            } finally {
                pageLoading = false
            }
        }
    }
    val visibleItems = if(queryPage)olderItems else items
    var confirmDiscardAll by rememberSaveable { mutableStateOf(false) }
    var batchOptions by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        onRefreshQueue()
    }
    val context = LocalContext.current
    var openImageError by rememberSaveable { mutableStateOf("") }
    val boundedIndex = currentIndex.coerceIn(0, (visibleItems.size - 1).coerceAtLeast(0))
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal=8.dp,vertical=6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if(queueError!=null){
            Text(queueError,color=MaterialTheme.colorScheme.error)
            TextButton(onClick=onRefreshQueue,enabled=!queueLoading){Text("Retry")}
        }

        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for((value,label) in if(requiredScope==null)listOf("all" to "All","decisions" to "Decisions","processing" to "Processing") else emptyList()){
                androidx.compose.material3.FilterChip(selected=value==filter,enabled=!busy,
                    onClick={
                        if(filter!=value&&requiredScope==null){
                            currentIndex=0;pageStarts=longArrayOf();olderItems=emptyList()
                            pageLoading=value!="all";pageError="";freeFilter=value
                        }
                    },label={Text(label)})
            }
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onUndo("last") }, enabled = !busy) { Text("Undo last Review decision") }
            ExactDuplicatePicker(busy,onOpenImageById){pageRetry++;onRefreshQueue()}
            DuplicateHistory(busy){pageRetry++;onRefreshQueue()}
        }
        if(retryJob!=null){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Retrying selected analysis…",modifier=Modifier.weight(1f))
                TextButton(onClick={retryJob?.cancel()}){Text("Stop retry")}
            }
        }else if(retryStatus.isNotBlank())Text(retryStatus,style=MaterialTheme.typography.bodyMedium)
        if (pageStarts.isNotEmpty()) TextButton(onClick = {
            olderItems = emptyList()
            currentIndex = 0
            pageStarts = pageStarts.copyOf(pageStarts.size - 2)
        }) { Text("Newer reviews") }
        if (pageLoading) {
            Text("Loading reviews…")
        } else if (pageError.isNotBlank() && queryPage) {
            Text(pageError)
            TextButton(onClick = { pageRetry++ }) { Text("Retry") }
        } else if (visibleItems.isEmpty() && (!queueLoaded || queueLoading || queueError!=null)) {
            if(queueLoading||queueError==null)Text("Reading saved Review notices…")
        } else if (visibleItems.isEmpty()) {
            AsterionEmptyState(
                title = when{
                    pageStarts.isNotEmpty()->"No older pending reviews"
                    filter=="decisions"->"No decisions waiting"
                    filter=="processing"->"No processing notices"
                    else->"Review queue is clear"
                },
                detail = if(requiredScope=="processing")"Technical failures are retained for independent recovery, not owner recognition decisions."
                    else "Only decisions that require your judgement appear here.",
            )
        } else {
            val item = visibleItems[boundedIndex]
            val id = item["id"]?.toString()
                ?: item["item_id"]?.toString()
                ?: item["path"]?.toString()
                ?: item.hashCode().toString()
            val reviewType = item["review_type"]?.toString().orEmpty()
            val referencedId = if (reviewType in setOf("duplicate_candidate", "visual_variant")) runCatching {
                org.json.JSONObject(item["payload_json"]?.toString().orEmpty())
                    .optInt("duplicate_of_image_id", 0)
            }.getOrDefault(0) else 0
            val processing=ReviewProcessing.processing(reviewType)
            val ownerAnalysis = reviewType == "owner_analysis_review"
            val nativeJunk = reviewType == CoreE08Junk.REVIEW
            val exactAnalysis = ownerAnalysis || nativeJunk
            val analysisPayload = if (exactAnalysis) runCatching {
                org.json.JSONObject(item["payload_json"]?.toString().orEmpty())
            }.getOrNull() else null
            val analysisKey = analysisPayload?.optString("analysis_key")?.takeIf(String::isNotBlank)
            val ownerTicket = id.toLongOrNull()?.let { notice ->
                val image = (item["image_id"] as? Number)?.toInt() ?: 0
                analysisKey?.takeIf { exactAnalysis && notice > 0 && image > 0 }
                    ?.let { StandaloneRuntime.OwnerReviewTicket(notice, image, it) }
            }
            var ownerOriginalOpen by remember(ownerTicket) { mutableStateOf(false) }
            var ownerOriginalVerified by remember(ownerTicket) { mutableStateOf(false) }
            if (ownerOriginalOpen && ownerTicket != null) {
                ExactOwnerReviewOriginal(ownerTicket, artworkDisplayTitle(item),
                    onVerified = { ownerOriginalVerified = it },
                    onClose = { ownerOriginalOpen = false })
            }
            val isCharacterReview = reviewType == "character_resolution" || ownerAnalysis
            val isJunkReview = reviewType == "junk_candidate" || nativeJunk
            val isQwenVisualReview = reviewType == "visual_observation_review"
            var correctedCharacters by rememberSaveable(id,analysisKey) { mutableStateOf("") }
            var markOriginalCharacter by rememberSaveable(id,analysisKey) { mutableStateOf(false) }
            var manualTagQuery by rememberSaveable(id) { mutableStateOf("") }
            var reviewNote by rememberSaveable(id) {
                mutableStateOf(item["user_note"]?.toString().orEmpty())
            }
            val canonicalMissing = runCatching {
                org.json.JSONArray(item["canonical_missing_families"]?.toString() ?: "[]")
            }.getOrNull()?.let { values ->
                (0 until values.length()).map { index -> values.optString(index) }
                    .filter(String::isNotBlank)
            }.orEmpty()
            val firstRequiredFamily = canonicalMissing.firstOrNull().orEmpty()
            var showFamilyCorrection by rememberSaveable(id) { mutableStateOf(false) }
            var showIdentityCorrection by rememberSaveable(id) { mutableStateOf(false) }
            var showAllFamilyOptions by rememberSaveable(id, firstRequiredFamily) { mutableStateOf(false) }
            var manualPickerOpen by rememberSaveable(id) { mutableStateOf(false) }
            var showTagEditing by rememberSaveable(id){mutableStateOf(false)}
            var showNote by rememberSaveable(id){mutableStateOf(reviewNote.isNotBlank())}
            LaunchedEffect(id, firstRequiredFamily, showFamilyCorrection) {
                if (showFamilyCorrection && firstRequiredFamily.isNotBlank()) onFamilySelect(firstRequiredFamily)
            }
            LaunchedEffect(id, manualTagQuery,showTagEditing) {
                if(showTagEditing&&manualTagQuery.isNotBlank()){
                    delay(180)
                    onTagSuggest(manualTagQuery)
                }
            }

            val reason = item["reason"]?.toString().orEmpty()
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(when(reviewType){
                    "character_resolution"->"Confirm character identity"
                    "owner_analysis_review"->"Review Analysis before filing"
                    "duplicate_candidate"->"Possible duplicate"
                    "visual_variant"->"Related artwork"
                    "junk_candidate"->"Confirm routing"
                    CoreE08Junk.REVIEW->"Possible Junk"
                    "visual_observation_review","visual_tag_role"->"Confirm visual details"
                    "source_unavailable"->"Original unavailable"
                    "unreadable_image"->"Image could not be decoded"
                    "runtime_failure"->"Analysis incomplete"
                    "organization_failure","organization_unresolved"->"Filing incomplete"
                    "relocation_interrupted","source_cleanup_pending"->"Check both file locations"
                    "visual_abstention"->"No supported visual match"
                    else->"Review decision"
                },modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                Text((boundedIndex+1).toString()+" / "+visibleItems.size,style=MaterialTheme.typography.labelMedium)
            }
            if(reason.isNotBlank())Text(reason,style=MaterialTheme.typography.bodyMedium)
            analysisPayload?.optJSONArray("suggestions")?.let { tags ->
                if (tags.length() > 0) Text("Suggested tags · " +
                    (0 until tags.length()).joinToString(", ") { tags.optString(it) },
                    style = MaterialTheme.typography.bodySmall)
            }
            if(processing)Text(ReviewProcessing.guidance(reviewType),style=MaterialTheme.typography.bodySmall)
            if (isJunkReview) {
                val kind = runCatching {
                    org.json.JSONObject(item["payload_json"]?.toString().orEmpty())
                        .optString("junk_kind", "junk")
                }.getOrDefault("junk")
                Text(
                    if(nativeJunk) "Possible Junk ($kind). Confirm to exclude it from character filing, or keep it as normal media. Originals are not deleted."
                    else "Proposed Junk category: $kind. Confirm the move or keep the original in place.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if(nativeJunk&&analysisPayload?.optString("delete_state")?.let{it.isNotBlank()&&it!="DELETED"}==true)
                    Text("Previous deletion is unverified. Recheck the cloud operation; a new deletion requires a fresh confirmation.",
                        style=MaterialTheme.typography.bodySmall)
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val currentImageId = (item["image_id"] as? Number)?.toInt() ?: 0
                    val sourceAvailable = currentImageId > 0 && item["uri"]?.toString().orEmpty().isNotBlank()
                    val canCorrect = !busy && sourceAvailable && (!exactAnalysis || ownerOriginalVerified)
                    fun changeTag(imageId: Int, tag: String, include: Boolean, subject: Int?) {
                        if (ownerAnalysis) {
                            ownerTicket?.let { onOwnerReviewTagChange(it, tag, include, subject) }
                        } else onReviewTagChange(imageId, tag, include, subject)
                    }
                    if(reviewType in ReviewProcessing.analysis){
                        val payload=remember(item["payload_json"]){
                            runCatching{org.json.JSONObject(item["payload_json"]?.toString().orEmpty())}
                                .getOrDefault(org.json.JSONObject())
                        }
                        val required=ReviewProcessing.stages(payload)
                        val revision=payload.optString("processing_revision")
                        val changed=(item["updated_at_ms"] as? Number)?.toLong()?:0L
                        val notice=id.toLongOrNull()?:0L
                        required.forEach{(name,code)->
                            Text(ReviewProcessing.title(name)+" · "+code.replace('_',' '),
                                style=MaterialTheme.typography.bodyMedium)
                        }
                        if(required.isEmpty()||revision.isBlank()||changed<=0||notice<=0){
                            Text("This notice has no exact retry evidence. Reopen the original to start a new analysis.",
                                style=MaterialTheme.typography.bodySmall)
                        }else if(sourceAvailable){
                            Text("Retries this original only. It will not be moved or renamed.",
                                style=MaterialTheme.typography.bodySmall)
                            Button(enabled=canCorrect,onClick={
                                if(retryJob==null)retryJob=retryScope.launch{
                                    retryStatus=""
                                    try{
                                        retryStatus=kotlinx.coroutines.runInterruptible(Dispatchers.IO){
                                            StandaloneRuntime.retryAnalysisNotice(notice,currentImageId,reviewType,changed,revision)
                                        }
                                    }catch(cancelled:kotlinx.coroutines.CancellationException){
                                        retryStatus="Analysis stopped. Review saved progress before retrying."
                                        throw cancelled
                                    }catch(_:Exception){
                                        retryStatus="Retry unavailable. Check the original and the current processing notice."
                                    }finally{
                                        retryJob=null
                                        pageRetry++
                                        onRefreshQueue()
                                    }
                                }
                            }){Text("Retry analysis")}
                        }
                        if(reviewType=="runtime_failure")TextButton(enabled=!busy,
                            onClick={onNavigate(AppDestination.PluginManager)}){Text("Check models")}
                    }
                    if (exactAnalysis) {
                        Text(artworkDisplayTitle(item).ifBlank { "Original under Review" },
                            style = MaterialTheme.typography.titleMedium)
                        Text("Open the exact original before making corrections. A replacement will not be displayed.")
                        if (!actionMessage.isNullOrBlank()) Text(actionMessage, style = MaterialTheme.typography.bodySmall)
                        Button(enabled = !busy && ownerTicket != null, onClick = {
                            ownerOriginalVerified = false
                            ownerOriginalOpen = true
                        }) { Text("Open exact original") }
                        if(nativeJunk){
                            TextButton(enabled=canCorrect&&ownerTicket!=null,onClick={
                                val activity=context as? android.app.Activity
                                val ticket=ownerTicket
                                if(activity==null||ticket==null||
                                    !StandaloneRuntime.requestNativeJunkDeletion(activity,ticket){onRefreshQueue()})
                                    openImageError="The exact cloud original or deletion action is unavailable. Reopen Review."
                            }){Text("Delete original…")}
                        }
                        if(ownerAnalysis)TextButton(enabled = !busy && ownerTicket != null, onClick = {
                            val ticket = ownerTicket ?: return@TextButton
                            if (retryJob == null) retryJob = retryScope.launch {
                                retryStatus = ""
                                try {
                                    retryStatus = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                                        StandaloneRuntime.retryOwnerAnalysisReview(ticket)
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    retryStatus = "Analysis stopped. The original was not moved."
                                    throw cancelled
                                } catch (_: Exception) {
                                    retryStatus = "Retry unavailable. The original was not moved."
                                } finally {
                                    retryJob = null
                                    pageRetry++
                                    onRefreshQueue()
                                }
                            }
                        }) { Text("Refresh with approved Analysis") }
                    } else ReviewSourcePreview(item = item, onOpenOriginal = {
                        openImageError = ""
                        if(sourceAvailable)onOpenImageById(currentImageId)
                        else openImageError="Original is unavailable in the current library scope. Recorded evidence retained."
                    })
                    if (openImageError.isNotBlank()) Text(openImageError, color = MaterialTheme.colorScheme.error)
                    if (referencedId > 0) TextButton(onClick = {
                        onOpenImageById(referencedId)
                    }) { Text("View referenced image #$referencedId") }
                    if (reviewType=="duplicate_candidate" && sourceAvailable && referencedId>0) {
                        id.toLongOrNull()?.let { reviewId ->
                            DuplicateComparison(reviewId,busy,onOpenImageById){
                                pageRetry++
                                onRefreshQueue()
                            }
                        }
                    }
                    if (reviewType == "visual_tag_role" && currentImageId > 0) {
                        val roles = remember(item["payload_json"]) {
                            runCatching { org.json.JSONObject(item["payload_json"].toString())
                                .optJSONArray("role_choices") }.getOrNull()
                        }
                        for (index in 0 until (roles?.length() ?: 0)) {
                            val group = roles?.optJSONObject(index) ?: continue
                            val subject = group.optInt("subject_index", -1).takeIf { it >= 0 }
                            Text((subject?.let { "Character " + (it + 1) } ?: "Image") +
                                " · " + group.optString("channel"))
                            val choices = group.optJSONArray("choices") ?: continue
                            for (choice in 0 until choices.length()) {
                                val tag = choices.optJSONObject(choice) ?: continue
                                val code = tag.optString("id")
                                Text(tag.optString("name") + " · " + tag.optString("parent") + " · " + code)
                                Row {
                                    TextButton(enabled=canCorrect,onClick = { changeTag(currentImageId,code,true,subject) }) { Text("Confirm tag") }
                                    TextButton(enabled=canCorrect,onClick = { changeTag(currentImageId,code,false,subject) }) { Text("Reject tag") }
                                }
                            }
                        }
                    }
                    val currentSubjects = remember(id,item["live_subjects_json"]) {
                        runCatching { org.json.JSONArray(item["live_subjects_json"]?.toString()?:"[]") }
                            .getOrDefault(org.json.JSONArray())
                    }
                    val currentEvidence = remember(id,item["live_canonical_tags_json"]) {
                        runCatching { org.json.JSONArray(item["live_canonical_tags_json"]?.toString()?:"[]") }
                            .getOrDefault(org.json.JSONArray())
                    }
                    val subjectIndices = remember(currentSubjects) {
                        (0 until currentSubjects.length()).mapNotNull { index ->
                            currentSubjects.optJSONObject(index)?.optInt("subject_index",-1)?.takeIf{it>=0}
                        }.distinct().sorted()
                    }
                    var showCanonicalEvidence by rememberSaveable(id){mutableStateOf(false)}
                    TextButton(onClick={showCanonicalEvidence=!showCanonicalEvidence}){
                        Text(if(showCanonicalEvidence)"Hide current canonical recognition" else "View current canonical recognition")
                    }
                    if(showCanonicalEvidence){
                        val names=(0 until currentEvidence.length()).mapNotNull{currentEvidence.optJSONObject(it)}
                            .associate{it.optString("id") to it.optString("name")}
                        if(currentSubjects.length()==0&&currentEvidence.length()==0)
                            Text("No persisted canonical evidence yet.",style=MaterialTheme.typography.bodySmall)
                        for(index in 0 until currentSubjects.length()){
                            val subject=currentSubjects.optJSONObject(index)?:continue
                            val number=subject.optInt("subject_index",index)
                            Text("Character "+(number+1)+" · "+subject.optString("character_id").ifBlank{"Identity unresolved"}+
                                " · "+subject.optString("status"),style=MaterialTheme.typography.titleSmall)
                            val observed=subject.optJSONObject("observations")?:org.json.JSONObject()
                            for(code in observed.keys().asSequence().sorted().toList()){
                                Text(code+" · "+(names[code]?:code),style=MaterialTheme.typography.bodySmall)
                            }
                        }
                        val scene=(0 until currentEvidence.length()).mapNotNull{currentEvidence.optJSONObject(it)}
                        for((scope,observations) in scene.groupBy{it.optString("scope")}){
                            Text(when(scope){
                                "character_reference"->"Character reference knowledge"
                                "character_observed"->"Observed character tag index"
                                "illustration"->"Image-wide observations"
                                "content_rating"->"Recorded image classification"
                                else->scope
                            },style=MaterialTheme.typography.titleSmall)
                            for(tag in observations){
                                Text(tag.optString("id")+" · "+tag.optString("name")+" · "+tag.optString("source"),
                                    style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    var selectedSubjectIndex by rememberSaveable(id) {
                        mutableStateOf<Int?>(null)
                    }
                    LaunchedEffect(id, subjectIndices) {
                        if (selectedSubjectIndex !in subjectIndices) {
                            selectedSubjectIndex = subjectIndices.singleOrNull()
                        }
                    }
                    if (subjectIndices.isNotEmpty()) {
                        Text("Select the affected character",
                            style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if(ownerAnalysis)AssistChip(onClick={selectedSubjectIndex=null},
                                label={Text((if(selectedSubjectIndex==null)"✓ "else "")+"Illustration")})
                            subjectIndices.forEach { subjectIndex ->
                                AssistChip(onClick = { selectedSubjectIndex = subjectIndex },
                                    label = { Text(
                                        (if (selectedSubjectIndex == subjectIndex) "✓ " else "") +
                                            "Character " + (subjectIndex + 1)
                                    ) })
                            }
                        }
                    }
                    if(ownerAnalysis&&ownerTicket!=null&&selectedSubjectIndex!=null){
                        ExactOwnerReviewSubject(ownerTicket,selectedSubjectIndex!!)
                    }
                    if(ownerAnalysis&&analysisPayload!=null){
                        val fields=remember(analysisPayload,selectedSubjectIndex){
                            nativeOwnerReviewFields(analysisPayload.optString("native_recognition"),selectedSubjectIndex)
                        }
                        if(fields.isNotEmpty()){
                            var acceptedFields by rememberSaveable(id,selectedSubjectIndex){mutableStateOf(false)}
                            Text("Recorded fields and uncertainty",style=MaterialTheme.typography.titleMedium)
                            Text("Make a decision only on the visible field. Other fields and other subjects remain unchanged.",style=MaterialTheme.typography.bodySmall)
                            if(fields.any{!it.uncertain})TextButton(onClick={acceptedFields=!acceptedFields}){
                                Text(if(acceptedFields)"Hide already accepted fields" else "Inspect already accepted fields")
                            }
                            if(!acceptedFields&&fields.none{it.uncertain})Text("No additional uncertain attribute is reported for this scope.",style=MaterialTheme.typography.bodySmall)
                            for(field in fields.filter{it.uncertain||acceptedFields}){
                                Text(field.family+" · "+field.detail,style=MaterialTheme.typography.bodySmall)
                                for((term,label) in field.terms){
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Text(label,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                                        TextButton(enabled=canCorrect,onClick={changeTag(currentImageId,term,true,field.index)}){Text("Accept")}
                                        TextButton(enabled=canCorrect,onClick={changeTag(currentImageId,term,false,field.index)}){Text("Reject")}
                                    }
                                }
                            }
                        }
                    }
                    if (isQwenVisualReview) {
                        val payloadJson = item["payload_json"]?.toString().orEmpty()
                        val candidateTags = remember(payloadJson) {
                            reviewQwenVisualSuggestions(payloadJson)
                        }
                        Text(
                            "Suggestions from on-device visual description — not verified tags. " +
                                "Accept only details you can see in this image.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (candidateTags.isEmpty()) {
                            Text("No matching canonical visual labels. Keep the original unchanged.")
                        } else {
                            candidateTags.forEach { candidate ->
                                val tagId = candidate["tag_id"].orEmpty()
                                val name = candidate["tag_name"].orEmpty()
                                val scope = candidate["scope"].orEmpty()
                                val index = candidate["subject_index"].orEmpty().toIntOrNull() ?: -1
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        name + " · " + if (scope == "subject" && index >= 0) {
                                            "Subject " + (index + 1)
                                        } else "Image",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    TextButton(
                                        enabled = canCorrect && tagId.isNotBlank() &&
                                            (scope == "image" || (scope == "subject" && index in subjectIndices)),
                                        onClick = { changeTag(currentImageId, tagId, true,
                                            if (scope == "subject") index else null) },
                                    ) { Text("Confirm") }
                                }
                            }
                        }
                    }
                    if (isCharacterReview) {
                        val payloadJson = item["payload_json"]?.toString().orEmpty()
                        val candidates = remember(payloadJson, selectedSubjectIndex) {
                            reviewIdentityCandidates(payloadJson, selectedSubjectIndex)
                        }
                        Text("Recognition candidates", style = MaterialTheme.typography.titleMedium)
                        when {
                            subjectIndices.size > 1 && selectedSubjectIndex == null ->
                                Text("Select a character to inspect its recorded candidates.", style = MaterialTheme.typography.bodySmall)
                            candidates.isEmpty() ->
                                Text("No supported identity candidate recorded for this character. Leave it unresolved if the original does not establish an identity.",
                                    style = MaterialTheme.typography.bodySmall)
                            else -> candidates.forEach { candidate ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(candidate.name, style = MaterialTheme.typography.bodyMedium)
                                        Text(listOf(candidate.id, candidate.series).filter(String::isNotBlank).joinToString(" · "),
                                            style = MaterialTheme.typography.labelMedium)
                                        val evidence = listOfNotNull(
                                            candidate.confidence?.let { (if(ownerAnalysis)"Recorded comparison " else "Ranking score ") + "%.0f%%".format(it * 100.0) },
                                            candidate.attributeScore?.let { "Attributes " + "%.0f%%".format(it * 100.0) },
                                            candidate.visualScore?.let { "Visual " + "%.0f%%".format(it * 100.0) }
                                        )
                                        if (evidence.isNotEmpty()) Text(evidence.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                        if (candidate.visualScore == null) Text("No recorded visual comparison", style = MaterialTheme.typography.bodySmall)
                                        if (candidate.requiresReview) Text("Canonical identity requires review", style = MaterialTheme.typography.bodySmall)
                                    }
                                    TextButton(enabled = canCorrect, onClick = {
                                        onCorrect(id, candidate.id, false, candidate.subjectIndex, analysisKey)
                                    }) { Text("Confirm") }
                                    val rejected=if(ownerAnalysis)runCatching{
                                        val retained=org.json.JSONObject(analysisPayload?.optString("native_recognition").orEmpty())
                                        val group=retained.getJSONArray("nativeSubjectSlots").getJSONObject(candidate.subjectIndex).getString("group")
                                        val prior=org.json.JSONObject(item["correction_json"]?.toString().orEmpty())
                                            .optJSONObject("rejected_native_identities")?.optJSONArray(group)
                                        (0 until (prior?.length()?:0)).any{prior!!.getString(it)==candidate.id}
                                    }.getOrDefault(false)else false
                                    if(ownerAnalysis&&ownerTicket!=null)TextButton(enabled=canCorrect&&!rejected,onClick={
                                        val ticket=ownerTicket
                                        retryJob=retryScope.launch{
                                            try{
                                                val ok=withContext(Dispatchers.IO){
                                                    StandaloneRuntime.rejectOwnerReviewIdentity(ticket,candidate.subjectIndex,candidate.id)
                                                }
                                                retryStatus=if(ok)"Rejected this proposed identity; other subjects retained." else "This exact retained candidate is no longer available."
                                                if(ok){pageRetry++;onRefreshQueue()}
                                            }catch(e:kotlinx.coroutines.CancellationException){throw e}
                                            catch(_:Exception){retryStatus="Identity rejection could not be saved."}
                                            finally{retryJob=null}
                                        }
                                    }){Text(if(rejected)"Rejected"else "Reject")}

                                }
                            }
                        }
                        val speciesOptions = remember(payloadJson, selectedSubjectIndex) {
                            reviewSpeciesCandidates(payloadJson, selectedSubjectIndex)
                        }
                        if (speciesOptions.isNotEmpty() && sourceAvailable && selectedSubjectIndex != null) {
                            Text("Species candidates based on observed SA traits — confirm the correct species",
                                style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                speciesOptions.forEach { candidate ->
                                    val sp = candidate["species_id"].orEmpty()
                                    AssistChip(enabled=canCorrect,onClick = {
                                        changeTag(currentImageId, sp, true, selectedSubjectIndex)
                                    }, label = { Text(sp + " · SA " +
                                        candidate["trait_ids"].orEmpty()) })
                                }
                            }
                        }
                        TextButton(onClick = { showIdentityCorrection = !showIdentityCorrection }, enabled = canCorrect) {
                            Text(if (showIdentityCorrection) "Hide manual identity correction" else "Correct identity manually")
                        }
                        if (sourceAvailable && showIdentityCorrection) {
                        Text(
                            "Correct character identities using canonical Character Knowledge names or IDs, separated by | in subject order. Series is derived automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = correctedCharacters,
                            onValueChange = { correctedCharacters = it },
                            label = { Text("Canonical character name(s) or ID(s)") },
                            placeholder = { Text("Separate multiple characters with |") },
                            enabled = !markOriginalCharacter && canCorrect,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(enabled=canCorrect && (subjectIndices.size <= 1 || selectedSubjectIndex != null), onClick = { markOriginalCharacter = !markOriginalCharacter }) {
                            Text(if (markOriginalCharacter) "Original Character selected" else "Mark as Original Character")
                        }
                        Button(
                            onClick = {
                                onCorrect(id, correctedCharacters, markOriginalCharacter, selectedSubjectIndex, analysisKey)
                            },
                            enabled = canCorrect && (markOriginalCharacter || correctedCharacters.isNotBlank()) &&
                                (subjectIndices.size <= 1 || selectedSubjectIndex != null || (!markOriginalCharacter && correctedCharacters.split('|').count { it.isNotBlank() } == subjectIndices.size)),
                        ) {
                            Text(if (ownerAnalysis) "Apply correction and file when complete" else "Apply correction")
                        }
                        }
                    } else if(showTagEditing) {
                        // Metadata remains contextual, not a required confirmation.
                        item.entries
                            .filter { it.key in setOf(
                                "image_id", "review_type", "automation_state",
                                "pipeline_complete", "organization_complete",
                                "canonical_tag_count", "last_updated_ms",
                            ) }
                            .forEach { entry ->
                                Text(entry.key.toString() + ": " +
                                    entry.value.toString().take(140),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                    }

                    val deferredTags = remember(item["deferred_scored_tags"]) {
                        reviewDeferredImageTags(item["deferred_scored_tags"]?.toString().orEmpty())
                    }
                    if (deferredTags.isNotEmpty()) {
                        Text("Withheld image observations", style = MaterialTheme.typography.titleMedium)
                        Text("These recorded observations were withheld. Confirm only what is visible.",
                            style = MaterialTheme.typography.bodySmall)
                        deferredTags.forEach { tag ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(tag.name.ifBlank { tag.id }, style = MaterialTheme.typography.bodyMedium)
                                    Text(listOfNotNull(tag.score?.let { "Model score " + "%.0f%%".format(it * 100.0) },
                                        tag.reason.takeIf(String::isNotBlank)).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(enabled=canCorrect, onClick={
                                    changeTag(currentImageId, tag.id, true, null)
                                }) { Text("Confirm") }
                            }
                        }
                    }
                    if (sourceAvailable && firstRequiredFamily.isNotBlank()) {
                        TextButton(onClick = { showFamilyCorrection = !showFamilyCorrection }, enabled = !busy) {
                            Text(if (showFamilyCorrection) "Hide missing observations" else "Correct a missing observation")
                        }
                    }
                    if (sourceAvailable && showFamilyCorrection && firstRequiredFamily.isNotBlank()) {
                        Text("Required family: $firstRequiredFamily",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary)
                        Text("Choose only a value visible in the original. Missing model evidence must not be replaced with an assumed tag.",style=MaterialTheme.typography.bodySmall)
                        val candidateOptions = familyOptions
                            .filter { option ->
                                option["id"]?.startsWith(firstRequiredFamily) == true &&
                                    (manualTagQuery.isBlank() ||
                                        option["name"].orEmpty().contains(
                                            manualTagQuery, ignoreCase = true
                                        ) || option["id"].orEmpty().contains(
                                            manualTagQuery, ignoreCase = true
                                        ))
                            }
                        val shownOptions = if (showAllFamilyOptions) candidateOptions
                            else candidateOptions.take(12)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            shownOptions.forEach { option ->
                                val code = option["id"].orEmpty()
                                val label = option["name"].orEmpty()
                                AssistChip(
                                    enabled = canCorrect && (firstRequiredFamily == "RT" || subjectIndices.size <= 1 || selectedSubjectIndex != null),
                                    onClick = {
                                        changeTag(currentImageId, code, true,
                                            if (firstRequiredFamily == "RT") null else selectedSubjectIndex)
                                    }, label = { Text(label.ifBlank{code}) })
                            }
                            if (!showAllFamilyOptions && candidateOptions.size > 12) {
                                TextButton(onClick = { showAllFamilyOptions = true }) {
                                    Text("All " + candidateOptions.size + " values")
                                }
                            }
                        }
                        if (candidateOptions.isEmpty()) Text(
                            "No signed K07 values loaded. Search by canonical name below.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if(sourceAvailable)TextButton(onClick={showTagEditing=!showTagEditing},enabled=!busy){
                        Text(if(showTagEditing)"Hide other tags" else "Correct other tags")
                    }
                    if (sourceAvailable && showTagEditing) {
                        TextButton(onClick = { manualPickerOpen = true }, enabled = canCorrect && (ownerAnalysis || subjectIndices.size <= 1 || selectedSubjectIndex != null)) {
                            Text("Add a canonical tag")
                        }
                        if (manualPickerOpen) {
                            CanonicalTagPicker(
                                imageId = currentImageId,
                                families = pickerFamilies,
                                options = familyOptions,
                                onLoadFamilies = onLoadPickerFamilies,
                                onSelectFamily = onFamilySelect,
                                onAddTag = { code ->
                                    changeTag(currentImageId, code, true, selectedSubjectIndex)
                                },
                                onDismiss = { manualPickerOpen = false },
                            )
                        }
                        val currentTags = item["canonical_tags"]?.toString().orEmpty()
                            .split('|').map(String::trim).filter(String::isNotBlank)
                            .distinctBy { it.substringBefore(':').trim().uppercase() }
                        val selectedObservations=(0 until currentSubjects.length())
                            .mapNotNull{currentSubjects.optJSONObject(it)}
                            .firstOrNull{it.optInt("subject_index",-1)==selectedSubjectIndex}
                            ?.optJSONObject("observations")
                        val selectedTagIds=selectedObservations?.keys()?.asSequence()?.map{it.uppercase()}?.toSet().orEmpty()
                        val sceneTags=(0 until currentEvidence.length()).mapNotNull{currentEvidence.optJSONObject(it)}
                            .filter{it.optString("scope") in setOf("illustration","content_rating")}
                            .map{it.optString("id").uppercase()}.toSet()
                        val displayedTags=if(subjectIndices.isEmpty())currentTags else if(selectedSubjectIndex!=null)
                            currentTags.filter{it.substringBefore(':').trim().uppercase() in selectedTagIds}
                        else emptyList()
                        Text(if(selectedSubjectIndex!=null)"Current character tags" else "Current tags",style=MaterialTheme.typography.titleSmall)
                        if(subjectIndices.isNotEmpty()&&selectedSubjectIndex==null)
                            Text("Select a character to edit its observations.",style=MaterialTheme.typography.bodySmall)
                        displayedTags.forEach { record ->
                            val tagId = record.substringBefore(':').trim().uppercase()
                            if (Regex("[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*").matches(tagId)) {
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(record, modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall)
                                    TextButton(enabled=canCorrect && (subjectIndices.size <= 1 || selectedSubjectIndex != null), onClick = {
                                        changeTag(currentImageId, tagId, false, selectedSubjectIndex)
                                    }) { Text("Reject") }
                                }
                            }
                        }
                        if(subjectIndices.isNotEmpty()&&sceneTags.isNotEmpty()){
                            Text("Image-wide tags",style=MaterialTheme.typography.titleSmall)
                            currentTags.filter{it.substringBefore(':').trim().uppercase() in sceneTags}.forEach{record->
                                val tagId=record.substringBefore(':').trim().uppercase()
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                    Text(record,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                                    TextButton(enabled=canCorrect,onClick={changeTag(currentImageId,tagId,false,null)}){
                                        Text("Reject")
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = manualTagQuery,
                            onValueChange = { manualTagQuery = it.take(100) },
                            label = { Text("Find a tag by name") },
                            placeholder = { Text("e.g. Pink Hair") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        if (manualTagQuery.isNotBlank()) {
                            val suggestions = tagMatches.take(8)
                            if (suggestions.isNotEmpty()) {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        suggestions.forEach { match ->
                                            val code = match["id"]?.toString().orEmpty()
                                            val label = match["name"]?.toString().orEmpty()
                                            val family = match["category"]?.toString().orEmpty()
                                            TextButton(
                                                enabled = canCorrect && (subjectIndices.size <= 1 || selectedSubjectIndex != null),
                                                onClick = {
                                                    if (code.isNotBlank()) {
                                                        changeTag(currentImageId, code, true, selectedSubjectIndex)
                                                        manualTagQuery = ""
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text("$label · $family")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val explicitId = manualTagQuery.trim().uppercase()
                        if (Regex("[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*").matches(explicitId)) {
                            TextButton(enabled=canCorrect && (subjectIndices.size <= 1 || selectedSubjectIndex != null), onClick = {
                                changeTag(currentImageId, explicitId, true, selectedSubjectIndex)
                                manualTagQuery = ""
                            }) { Text("Use canonical ID $explicitId") }
                        }
                        TextButton(onClick = { onNavigate(AppDestination.Tags) }) {
                            Text("Create a new tag")
                        }
                    }
                    if (canonicalMissing.isNotEmpty()) {
                        Text("Remaining required families: " +
                            canonicalMissing.joinToString(" · "),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium)
                    }

                    TextButton(onClick={showNote=!showNote}){
                        Text(if(showNote)"Hide correction note" else "Add correction note")
                    }
                    if(showNote)OutlinedTextField(
                        value = reviewNote,
                        onValueChange = { reviewNote = it.take(1000) },
                        label = { Text("Your correction or explanation") },
                        placeholder = { Text(if (reviewType == "visual_variant")
                            "Different skin tone, variant, detail, composition…"
                            else "Describe what the automation got wrong") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if(showNote)TextButton(onClick = { onSaveNote(id, reviewNote) },
                            enabled = !busy && reviewNote.isNotBlank()) {
                            Text("Save explanation")
                        }
                        if(processing){
                            val updated=(item["updated_at_ms"] as? Number)?.toLong()?:0L
                            TextButton(enabled=!busy&&updated>0,onClick={onDismissProcessing(id,reviewType,updated)}){
                                Text("Dismiss notice only")
                            }
                        }else if(nativeJunk){
                            Button(enabled=canCorrect&&analysisKey!=null,onClick={
                                analysisKey?.let{onNativeJunkDecision(id,it,"approve")}
                            }){Text("Confirm Junk")}
                            Button(enabled=canCorrect&&analysisKey!=null,onClick={
                                analysisKey?.let{onNativeJunkDecision(id,it,"reject")}
                            }){Text("Keep original")}
                        }else if (!isCharacterReview) {
                            Button(onClick = { onApprove(id, reviewNote) },
                                enabled = canCorrect||(!busy&&ReviewProcessing.bulkAllowed(reviewType))) {
                                Text(when (reviewType) {
                                    "junk_candidate" -> "Confirm Junk and move"
                                    "visual_variant" -> "Confirm related variant"
                                    "duplicate_candidate" -> "Keep both originals"
                                    "visual_observation_review" -> "Finish review"
                                    else -> "Accept"
                                })
                            }
                        }
                        val canonicalDecisionPending = reviewType in setOf(
                            "character_resolution", "runtime_failure",
                            "visual_observation_review", "organization_unresolved",
                            "organization_failure",
                        ) && canonicalMissing.isNotEmpty()
                        if(ownerAnalysis&&analysisPayload?.optString("native_recognition")?.isNotBlank()==true)
                            TextButton(enabled=canCorrect&&analysisKey!=null,onClick={
                                analysisKey?.let{onNativeJunkDecision(id,it,"mark_native_junk")}
                            }){Text("Mark as Junk")}
                        if(!processing && !ownerAnalysis && !nativeJunk)Button(
                            onClick = { onReject(id, reviewNote) },
                            enabled = !busy && !canonicalDecisionPending,
                        ) {
                            Text(when {
                                reviewType == "junk_candidate" -> "Keep original (not Junk)"
                                reviewType == "visual_variant" -> "Keep as distinct"
                                reviewType == "duplicate_candidate" -> "Not a duplicate"
                                canonicalDecisionPending -> "Complete required tags first"
                                else -> "Reject"
                            })
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { currentIndex = (boundedIndex - 1).coerceAtLeast(0) },
                    enabled = boundedIndex > 0, label = { Text("Previous") })
                if (boundedIndex == visibleItems.lastIndex && visibleItems.size == 250) {
                    val time = (item["updated_at_ms"] as? Number)?.toLong()
                    val reviewId = item["id"]?.toString()?.toLongOrNull()
                    AssistChip(onClick = {
                        if (time != null && reviewId != null) {
                            pageLoading = true
                            olderItems = emptyList()
                            currentIndex = 0
                            pageStarts = pageStarts + longArrayOf(time, reviewId)
                        }
                    }, enabled = time != null && reviewId != null, label = { Text("Older reviews") })
                } else {
                    AssistChip(onClick = { currentIndex = (boundedIndex + 1).coerceAtMost(visibleItems.lastIndex) },
                        enabled = boundedIndex < visibleItems.lastIndex, label = { Text("Next unresolved") })
                }
                if(requiredScope!="processing")Box{
                    TextButton(onClick={batchOptions=true}){Text("More")}
                    DropdownMenu(expanded=batchOptions,onDismissRequest={batchOptions=false}){
                        val remaining = visibleItems.drop(boundedIndex)
                        val optional=remaining.filter{ReviewProcessing.bulkAllowed(it["review_type"]?.toString().orEmpty())}
                            .map{it.reviewItemId()}.filter(String::isNotBlank)
                        if(optional.isNotEmpty()){
                            DropdownMenuItem(text={Text("Accept ${optional.size} optional notices on this page")},enabled=!busy,onClick={
                                batchOptions=false;onResolveMany(optional,"approve")
                            })
                            DropdownMenuItem(text={Text("Reject ${optional.size} optional notices on this page")},enabled=!busy,onClick={
                                batchOptions=false;onResolveMany(optional,"reject")
                            })
                        }
                        if(requiredScope==null)DropdownMenuItem(text={Text("Discard all Review notices")},enabled=!busy,onClick={
                            batchOptions=false;confirmDiscardAll=true
                        })
                    }
                }
            }
        }


        if (confirmDiscardAll) {
            AlertDialog(
                onDismissRequest = { confirmDiscardAll = false },
                title = { Text("Discard all Review notices?") },
                text = {
                    Text("This clears every pending Review entry, including incomplete-tagging alerts. " +
                        "Original images, canonical tags, manual corrections and model data remain unchanged. " +
                        "Incomplete tagging is not marked complete.")
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDiscardAll = false
                        onDiscardAll()
                    }, enabled = !busy) { Text("Discard all Review notices") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDiscardAll = false }) { Text("Cancel") }
                },
            )
        }

        val embeddedCore = LocalEmbeddedCore.current
        TextButton(onClick = { onNavigate(AppDestination.LibraryBrowser) }) {
            Text(if (embeddedCore) "Open Library folders" else "Gallery")
        }
    }
}

@Composable
private fun RecognitionWorkbenchScreen(
    state: AppUiState,
    comparisonSource: () -> StandaloneRuntime.NexusRatingSource?,
    onRefreshAi: () -> Unit,
    onDetectHardware: () -> Unit,
    onValidateInfrastructure: () -> Unit,
    onRunPipeline: (String, String) -> Unit,
    onRunMultiStagePipeline: (String) -> Unit,
    onRunBatchPipeline: (String) -> Unit,
    onEnqueueTask: (String) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    var promptHint by rememberSaveable { mutableStateOf("") }
    var selectedTaskType by rememberSaveable { mutableStateOf("ocr") }
    var showBackendDetails by rememberSaveable { mutableStateOf(false) }
    var showLatestResult by rememberSaveable { mutableStateOf(false) }

    val selected = state.selectedImage
    val selectedId = selected?.imageId()
    val selectedName = selected?.get("filename")?.toString().orEmpty().ifBlank { "No image selected" }
    val selectedThumb = selected?.get("thumbnail_url")?.toString()?.takeIf { it.isNotBlank() }
        ?: selected?.get("file_url")?.toString()?.takeIf { it.isNotBlank() }

    val queuePending = state.aiOverview["queue_pending"]?.toString().orEmpty().ifBlank { "0" }
    val queueRunning = state.aiOverview["queue_running"]?.toString().orEmpty().ifBlank { "0" }
    val queueFailed = state.aiOverview["queue_failed"]?.toString().orEmpty().ifBlank { "0" }
    val activeModelId = state.aiSettings["active_model_id"]?.toString().orEmpty()
    val activeModelVersion = state.aiSettings["active_model_version"]?.toString().orEmpty()
    val activeModel = state.aiInstalledModels.firstOrNull { model ->
        model["model_id"]?.toString() == activeModelId &&
            (activeModelVersion.isBlank() || model["version"]?.toString() == activeModelVersion)
    }

    val pipelineTasks = listOf(
        "ocr" to "OCR",
        "captioning" to "Caption",
        "character_recognition" to "Character",
        "series_recognition" to "Series",
        "artist_recognition" to "Artist",
        "tag_prediction" to "Tag Prediction",
        "metadata_extraction" to "Metadata",
        "prompt_generation" to "Prompt",
        "embedding_generation" to "Embedding",
        "classification" to "Classification",
        "detection" to "Detection",
        "face_feature_extraction" to "Face Features",
        "knowledge_pack_execution" to "Knowledge Pack",
    )
    val backendTasks = state.aiBackends
        .flatMap { backend -> (backend["supported_tasks"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList() }
        .map { it.trim().lowercase() }
        .toSet()
    val activeModelTasks = (activeModel?.get("supported_tasks") as? List<*>)
        ?.mapNotNull { it?.toString()?.trim()?.lowercase() }
        ?.toSet()
        ?: emptySet()
    val availableTasks = pipelineTasks.filter { (taskType, _) ->
        (backendTasks.isEmpty() || taskType in backendTasks) &&
            (activeModelTasks.isEmpty() || taskType in activeModelTasks)
    }
    val selectedTaskAvailable = availableTasks.any { it.first == selectedTaskType }
    val activeModelLabel = when {
        activeModel != null -> "${activeModel["display_name"] ?: activeModelId}@${activeModel["version"] ?: activeModelVersion}"
        activeModelId.isNotBlank() -> "$activeModelId${if (activeModelVersion.isBlank()) "" else "@$activeModelVersion"}"
        else -> "No compatible native model selected"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("AI Workbench", style = MaterialTheme.typography.headlineMedium)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Artwork", style = MaterialTheme.typography.titleMedium)
                if (selected == null || selectedId == null) {
                    Text("Choose an image in the Library to compare copies or run a task.")
                } else {
                    if (!selectedThumb.isNullOrBlank()) {
                        ImageTile(
                            model = selectedThumb,
                            contentDescription = selectedName,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    Text(selectedName)
                    val compare=LocalNexusArtworkComparison.current
                    val source=comparisonSource()
                    when{
                        compare==null->TextButton(onClick={onNavigate(AppDestination.ReviewQueue)}){
                            Text("Exact matches in Review")
                        }
                        source==null->Text(if(state.artworkRating["read_state"]=="checking")
                            "Checking this original…" else "Reopen this image in the Library to check its location.",
                            style=MaterialTheme.typography.bodySmall)
                        source.sha256==null->Text("Open the original and choose Analyse artwork before comparing it.",
                            style=MaterialTheme.typography.bodySmall)
                        else->{
                            var stale by remember(selectedId,source){mutableStateOf(false)}
                            fun open(exact:Boolean){
                                if(comparisonSource()!=source){stale=true;return}
                                compare.open(selectedId,source,exact)
                            }
                            if(stale)Text("This selection changed. Reopen it in the Library.",
                                style=MaterialTheme.typography.bodySmall)
                            else{
                                Text("Exact copies use saved fingerprints. Similar artwork compares visual features.",
                                    style=MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    TextButton(onClick={open(true)}){Text("Find exact copies")}
                                    TextButton(onClick={open(false)}){Text("Find similar artwork")}
                                }
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onNavigate(AppDestination.LibraryBrowser) }) { Text("Open Library") }
                    if (selectedId != null) TextButton(onClick = { onNavigate(AppDestination.ImageViewer) }) { Text("Open viewer") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Runtime", style = MaterialTheme.typography.titleMedium)
                Text("Active model: $activeModelLabel")
                Text("Pending $queuePending   Running $queueRunning   Failed $queueFailed")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onRefreshAi) { Text("Refresh") }
                    TextButton(onClick = onDetectHardware) { Text("Hardware") }
                    TextButton(onClick = onValidateInfrastructure) { Text("Validate") }
                    Button(onClick = { onNavigate(AppDestination.PluginManager) }) { Text("Models") }
                }
            }
        }

        AssistChip(
            onClick = { showBackendDetails = !showBackendDetails },
            label = { Text(if (showBackendDetails) "Hide runtime details" else "Runtime details") },
        )
        AnimatedVisibility(visible = showBackendDetails) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Backend Status", style = MaterialTheme.typography.titleMedium)
                if (state.aiBackends.isEmpty()) {
                    Text("No Local AI backend is registered. Install or activate a compatible runtime before running tasks.")
                } else {
                    state.aiBackends.forEach { backend ->
                        val taskList = (backend["supported_tasks"] as? List<*>)?.joinToString() ?: "none"
                        Text("${backend["runtime_id"] ?: "runtime"}: $taskList", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Run task", style = MaterialTheme.typography.titleMedium)
                Text("Choose a task compatible with the selected model.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = promptHint,
                    onValueChange = { promptHint = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Prompt/Context hint (optional)") },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    availableTasks.forEach { (taskType, label) ->
                        AssistChip(
                            onClick = { selectedTaskType = taskType },
                            label = { Text(if (selectedTaskType == taskType) "Selected: $label" else label) },
                        )
                    }
                }
                if (availableTasks.isEmpty()) {
                    Text("No task is compatible with the active model and registered backends.", style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = { onRunPipeline(selectedTaskType, promptHint) },
                    enabled = selectedId != null && selectedTaskAvailable,
                ) {
                    Text("Run")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Queue", style = MaterialTheme.typography.titleMedium)
                Text("Queue the selected task for the selected image; progress appears in Automation.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { onEnqueueTask(selectedTaskType) }, enabled = selectedId != null && selectedTaskAvailable) {
                    Text("Queue")
                }
            }
        }

        AssistChip(
            onClick = { showLatestResult = !showLatestResult },
            label = { Text(if (showLatestResult) "Hide latest result" else "Latest result") },
        )
        AnimatedVisibility(visible = showLatestResult) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Latest AI Result", style = MaterialTheme.typography.titleMedium)
                if (state.aiLastPipelineResult.isEmpty()) {
                    Text("No pipeline result yet.")
                } else {
                    Text(if (state.aiLastPipelineResult["ok"] == true) "Analysis completed."
                        else "Analysis requires attention. Review the saved image results.",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        }

        if (state.lastActionMessage != null) {
            Text(state.lastActionMessage)
        }
        if (state.errorMessage != null) {
            Text("Error: ${state.errorMessage}")
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onNavigate(AppDestination.Automation) }) { Text("Automation") }
            Button(onClick = { onNavigate(AppDestination.PluginManager) }) { Text("Models") }
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Dashboard") }
        }
    }
}

@Composable
private fun AiTaskFilterScreen(
    title: String,
    taskTypeFilter: String,
    tasks: List<Map<String, Any>>,
    onNavigate: (AppDestination) -> Unit,
) {
    val normalized = taskTypeFilter.trim().lowercase()
    val filtered = tasks.filter {
        it["task_type"]?.toString()?.trim()?.lowercase() == normalized
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text(title, style = MaterialTheme.typography.headlineMedium)
        Text("Matching tasks: ${filtered.size}")

        if (filtered.isEmpty()) {
            AsterionEmptyState(
                title = "No matching tasks",
                detail = "Tasks for $taskTypeFilter will appear here when they are available.",
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 4.dp),
            ) {
                items(filtered) { task ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Task: ${task["task_id"] ?: "n/a"}")
                            Text("Status: ${task["status"] ?: "unknown"} | Progress: ${task["progress"] ?: 0.0}")
                            Text("Model: ${task["model_id"] ?: "(auto)"} ${task["version"] ?: ""}")
                            val error = task["error_message"]?.toString().orEmpty()
                            if (error.isNotBlank()) {
                                Text("Error: $error", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onNavigate(AppDestination.RecognitionResults) }) { Text("Recognition") }
            Button(onClick = { onNavigate(AppDestination.Automation) }) { Text("Automation") }
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Dashboard") }
        }
    }
}

@Composable
private fun AiAutomationScreen(
    state: AppUiState,
    onBrowseCloudFiles: () -> Unit,
    onChooseCloudFolder: () -> Unit,
    onOpenRoundSync: () -> Unit,
    roundSyncPackage: String,
    onRoundSyncPackageChanged: (String) -> Unit,
    roundSyncFeedback: String,
    cloudOpenFeedback: String,
    onRefreshAi: () -> Unit,
    onPollAutomation: () -> Unit,
    onRefreshQueue: () -> Unit,
    onClearDiagnostics: () -> Unit,
    onStartAutomation: () -> Unit,
    onRetryFailed: () -> Unit,
    onReprocessAll: (Long, String) -> Unit,
    onPauseAutomation: (Long) -> Unit,
    onResumeAutomation: () -> Unit,
    onStopAutomation: (Long) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val status = state.aiOverview["automation_status"]?.toString().orEmpty().ifBlank { "idle" }
    val generation = state.aiOverview["automation_generation"] as? Long
    val total = (state.aiOverview["automation_total"] as? Number)?.toInt() ?: 0
    val processed = (state.aiOverview["automation_processed"] as? Number)?.toInt() ?: 0
    val failed = (state.aiOverview["automation_failed"] as? Number)?.toInt() ?: 0
    val review = (state.aiOverview["automation_review"] as? Number)?.toInt() ?: 0
    val skipped = (state.aiOverview["automation_skipped"] as? Number)?.toInt() ?: 0
    val currentImage = (state.aiOverview["automation_current_image_id"] as? Number)?.toInt() ?: 0
    val lastTaggedImage = (state.aiOverview["automation_last_timed_image_id"] as? Number)?.toInt() ?: 0
    val lastVisualTags = (state.aiOverview["automation_last_visual_tags"] as? Number)?.toInt() ?: 0
    val lastContentRatings = (state.aiOverview["automation_last_content_ratings"] as? Number)?.toInt() ?: 0
    val message = state.aiOverview["automation_message"]?.toString().orEmpty()
    val active = status in setOf("queued", "running", "pausing", "stopping")
    val paused = status == "paused"
    val ready = state.aiOverview["automation_readiness_ready"] == true
    val preparing = state.aiOverview["automation_readiness_state"] == "initializing" ||
        state.aiOverview["automation_readiness_deferred_knowledge_reconciliation"] == true
    val pendingReviewCount = (state.aiOverview["automation_pending_review_count"] as? Number)?.toInt()?.takeIf { it>=0 }
    val completedCount=AutomationStartPolicy.completed(processed,failed,skipped,review)
    val lastTaggingState = state.aiOverview["automation_last_tagging_state"]?.toString().orEmpty()
    val readinessMessage = state.aiOverview["automation_readiness_message"]?.toString().orEmpty()
    val progress = if (total > 0) (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    var confirmRestartGeneration by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmRestartStatus by rememberSaveable { mutableStateOf<String?>(null) }
    fun closeRestart() {
        confirmRestartGeneration = null
        confirmRestartStatus = null
    }
    val observedRestartGeneration = confirmRestartGeneration
    val observedRestartStatus = confirmRestartStatus
    if (observedRestartGeneration != null && observedRestartStatus != null) {
        val stillShown = generation == observedRestartGeneration && status == observedRestartStatus
        AlertDialog(
            onDismissRequest = ::closeRestart,
            title = { Text("Restart all artwork analysis?") },
            text = { Text(if (!stillShown) "Core’s run changed. Close this dialog and review the current run."
            else "Reanalyze all active artwork from the first image, even if previously completed. " +
                "Manual tag corrections and original files are preserved. Eligible files may be organized again.") },
            confirmButton = {
                TextButton(enabled = stillShown, onClick = {
                    closeRestart()
                    onReprocessAll(observedRestartGeneration, observedRestartStatus)
                }) { Text("Restart all") }
            },
            dismissButton = {
                TextButton(onClick = ::closeRestart) { Text("Cancel") }
            },
        )
    }

    // Full model/task history only once on entry; cheap live progress afterward.
    LaunchedEffect(Unit) {
        // The ViewModel already owns the last known snapshot. Keep it visible
        // when returning to Organize; only request an expensive full snapshot
        // on the first visit, then use a lightweight live-status heartbeat.
        if (state.aiOverview.isEmpty()) onRefreshAi() else onPollAutomation()
        onRefreshQueue()
        var polls = 0
        while (true) {
            delay(3000)
            onPollAutomation()
            // Queue entries are persisted separately from per-run counters.
            // Refresh the bounded queue occasionally without reloading models.
            if (++polls % 5 == 0) onRefreshQueue()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Organize", style = MaterialTheme.typography.titleLarge)
        Text(
            "Sort and understand your artwork while keeping originals safe.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    AutomationStartPolicy.terminalTitle(state.aiOverview) ?: when {
                        !ready && preparing && !active && !paused -> "Preparing analysis"
                        !ready && !active && !paused -> "Needs attention"
                        status == "running" -> "Analyzing artwork"
                        status == "queued" -> "Preparing your library"
                        status == "pausing" -> "Finishing current image"
                        status == "paused" -> "Paused"
                        status == "stopping" -> "Stopping"
                        status == "interrupted" -> "Processing needs reconciliation"
                        status == "failed" -> "Needs attention"
                        status == "stopped" -> "Stopped"
                        else -> "Ready when you are"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (total > 0) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "$processed attempted · ${(total - processed).coerceAtLeast(0)} remaining · $total total",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        "Only new or changed artwork will be processed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if(completedCount!=null && total>0)AsterionMetric(
                        value=completedCount.toString(), label="Completed",
                    )
                    if (review > 0) Text(
                        "Sent to Review in this pass: $review",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (failed > 0) Text("$failed failed", color = MaterialTheme.colorScheme.error)
                    if (skipped > 0) Text("$skipped deferred")
                }
                if (processed > 0 && lastTaggedImage > 0) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "Latest tagging result for image #" + lastTaggedImage,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(
                                if (lastVisualTags > 0) {
                                    lastVisualTags.toString() + " visual tags" +
                                        if (lastContentRatings > 0) " · Content Rating saved"
                                        else " · Content Rating not recorded"
                                } else if (lastContentRatings > 0) {
                                    "Content Rating only · visual tags need attention"
                                } else "No confirmed visual tags · check analysis",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (lastVisualTags > 0)
                                    MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.error,
                            )
                            if (lastTaggingState in setOf("review_pending", "retry_required")) {
                                Text("Image still requires review or retry ($lastTaggingState).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                if (active && currentImage > 0) {
                    Text("Analyzing image #" + currentImage, style = MaterialTheme.typography.bodySmall)
                }
                if (message.isNotBlank() && (active || failed > 0)) {
                    Text(message, style = MaterialTheme.typography.bodySmall,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                // One inline actionable error, not two permanently mounted
                // warning cards or a stale "Review updated" notification.
                state.errorMessage?.takeIf { status == "failed" && it.isNotBlank() }?.let { error ->
                    if (error != message) {
                        Text(error, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!ready && readinessMessage.isNotBlank()) {
                    Text(
                        readinessMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (preparing) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "Gallery and manual corrections remain available. No files will be moved or removed.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (readinessMessage.contains("native_visual_tagger", ignoreCase = true)) {
                        TextButton(onClick = { onNavigate(AppDestination.PluginManager) }) {
                            Text("Set up visual recognition model")
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = if (paused) onResumeAutomation else onStartAutomation,
                        enabled = !active,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(when {
                            paused -> "Resume"
                            !ready -> if (preparing) "Queue analysis" else "Check library"
                            else -> "Start analysis"
                        })
                    }
                    if (AutomationStartPolicy.allowsDisplayedPause(status) && generation != null) {
                        TextButton(onClick = { onPauseAutomation(generation) }) { Text("Pause") }
                    }
                    if (AutomationStartPolicy.allowsDisplayedStop(status) && generation != null) {
                        TextButton(onClick = { onStopAutomation(generation) }) { Text("Stop") }
                    }
                }
                if (!active && !paused && (failed > 0 || skipped > 0)) {
                    TextButton(onClick = onRetryFailed, enabled = ready) { Text("Retry failed and deferred images") }
                }
                TextButton(
                    onClick = {
                        generation?.let {
                            confirmRestartGeneration = it
                            confirmRestartStatus = status
                        }
                    },
                    enabled = ready && generation != null && AutomationStartPolicy.allowsDisplayedRestart(status),
                ) { Text("Restart from beginning — all artwork") }
                if (active || paused) {
                    Text(
                        "Stop the current run to enable a full restart. Saved corrections remain intact.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (pendingReviewCount == null || pendingReviewCount > 0) {
                TextButton(onClick = { onNavigate(AppDestination.ReviewQueue) }) {
                    Text(if(pendingReviewCount==null)"Open Review" else "Review · $pendingReviewCount pending")
                }
            }
            TextButton(onClick = { onNavigate(AppDestination.FolderBrowser) }) {
                Text("Artwork sources")
            }
            TextButton(onClick = { onNavigate(AppDestination.Settings) }) {
                Text("Settings")
            }
        }
    }
}

@Composable
private fun AiModelManagerScreen(
    state: AppUiState,
    onRefreshAi: () -> Unit,
    onDetectHardware: () -> Unit,
    onValidateInfrastructure: () -> Unit,
    onDetectModelUpdates: () -> Unit,
    onPruneCache: () -> Unit,
    onVerifyModel: (String, String) -> Unit,
    onRemoveModel: (String, String) -> Unit,
    onUpdateAiSetting: (String, String) -> Unit,
    onRegisterAvailableModel: (Map<String, String>) -> Unit,
    selectedModelSource: Uri?,
    selectedModelFolder: Boolean,
    onChooseModelDocument: () -> Unit,
    onChooseModelPackageDirectory: () -> Unit,
    onImportModelDocument: (Map<String, String>) -> Unit,
    onRegisterModelDownload: (Map<String, String>) -> Unit,
    onSetActiveModel: (String, String, String) -> Unit,
    onClearActiveModel: (String) -> Unit,
    selectedKnowledgeDocumentName: String,
    selectedKnowledgeDocumentAvailable: Boolean,
    selectedKnowledgeDocumentIsArchive: Boolean,
    onChooseKnowledgeDocument: () -> Unit,
    onPreviewKnowledgeDocument: (Map<String, String>) -> Unit,
    onValidateKnowledgeDocument: (Map<String, String>) -> Unit,
    onImportKnowledgeDocument: (Map<String, String>) -> Unit,
    selectedFusionDocumentName: String,
    onChooseFusionDocument: () -> Unit,
    onPreviewFusionDocument: (String, Boolean) -> Unit,
    onValidateFusionDocument: (String, Boolean) -> Unit,
    onImportFusionDocument: (String, Boolean) -> Unit,
    onExportFusionSnapshot: (String, Boolean) -> Unit,
    onValidateFusionDatabase: () -> Unit,
    onRebuildFusionDatabase: () -> Unit,
    onRemoveKnowledgePack: (String) -> Unit,
    onRollbackImport: (String) -> Unit,
    onCancelImport: (String) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val context = LocalContext.current
    val embedded = LocalEmbeddedCore.current
    var setup by remember { mutableStateOf("idle") }
    var setupProblem by remember { mutableStateOf("") }
    var setupRequestPending by remember { mutableStateOf(false) }
    var setupRequestNotice by remember { mutableStateOf("") }
    val setupScope = rememberCoroutineScope()
    fun requestBundledSetup() {
        if (setupRequestPending || !AppBootstrap.isRuntimeInitialized()) return
        setupRequestPending = true
        setupRequestNotice = ""
        setupScope.launch {
            try {
                val started = withContext(Dispatchers.IO) { StandaloneRuntime.requestBundledArtworkClassifierSetup() }
                if (!started) setupRequestNotice = when (StandaloneRuntime.localModelSetup.value) {
                    "installing" -> "Bundled classifier preparation is already running."
                    "ready" -> "Bundled classifier files are prepared. Check the package below."
                    "failed" -> "Preparation is waiting to retry. Wait a minute, then try again."
                    "unavailable" -> "This installation cannot prepare the bundled classifier."
                    else -> "Local model setup is not ready to start."
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                setupRequestNotice = "Could not start local classifier preparation."
            } catch (_: LinkageError) {
                setupRequestNotice = "The local classifier runtime is unavailable."
            } finally {
                setupRequestPending = false
            }
        }
    }
    var selectedModelDocumentName by remember(selectedModelSource) { mutableStateOf("") }
    var selectionProblem by remember(selectedModelSource) { mutableStateOf("") }
    var filesProblem by remember { mutableStateOf("") }
    var importVersion by remember(selectedModelSource) { mutableStateOf("1.0.0") }
    LaunchedEffect(Unit) {
        AppBootstrap.awaitInitialization()
        if (AppBootstrap.isRuntimeInitialized()) {
            StandaloneRuntime.localModelSetup.collect { stage ->
                setup = stage
                setupRequestNotice = ""
                setupProblem = if (stage in setOf("failed", "unavailable"))
                    StandaloneRuntime.localModelSetupProblem() else ""
                onRefreshAi()
            }
        } else onRefreshAi()
    }
    LaunchedEffect(selectedModelSource, selectedModelFolder) {
        val uri = selectedModelSource ?: return@LaunchedEffect
        try {
            selectedModelDocumentName = withContext(Dispatchers.IO) {
                val document = if (selectedModelFolder) DocumentFile.fromTreeUri(context, uri)
                    else DocumentFile.fromSingleUri(context, uri)
                check(document != null && document.canRead()) { "Read access is unavailable. Choose the package again." }
                document.name?.trim().orEmpty().ifBlank {
                    uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
                }.also { check(it.isNotBlank()) { "The provider did not supply a package name." } }
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            selectionProblem = error.message.orEmpty().ifBlank { "Unable to read this selection. Choose it again." }
        }
    }
    val isFilesDocument = !selectedModelFolder &&
        selectedModelDocumentName.substringAfterLast('.', "").lowercase() in setOf("asterion", "astk", "asta", "astmodel")
    fun openFiles(uri: Uri? = null) {
        filesProblem = ""
        try {
            val target = if (uri == null) "NexusAsterionWorkspaceActivity" else "NexusAsterionPackageActivity"
            val launch = Intent().setClassName(context.packageName, "com.asterion.nexus.$target")
            if (uri != null) launch.setData(uri).putExtra("title", selectedModelDocumentName)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            check(embedded && context.packageManager.resolveActivity(launch, 0) != null) {
                "The native Files workspace is unavailable in this host."
            }
            context.startActivity(launch)
        } catch (error: Exception) {
            filesProblem = error.message.orEmpty().ifBlank { "Unable to open the native Files workspace." }
        }
    }
    val loaded = state.modelRegistryStatus == "loaded"
    val models = if (loaded) state.modelChoices else emptyList()
    fun usable(model: Map<String, Any>) = (model["ready_tasks"] as? List<*>)?.isNotEmpty() == true
    var previewedModelKey by rememberSaveable { mutableStateOf("") }

    var taskPickerKey by rememberSaveable { mutableStateOf("") }
    var showImportTools by rememberSaveable { mutableStateOf(false) }
    var modelSection by rememberSaveable { mutableStateOf("Packages") }
    var visibleModelCount by rememberSaveable { mutableStateOf(12) }
    var modelSearchQuery by rememberSaveable { mutableStateOf("") }
    var modelStatusFilter by rememberSaveable { mutableStateOf("all") }
    var pendingModelRemoval by rememberSaveable { mutableStateOf("") }


    val hasSelectedModelDocument = selectedModelDocumentName.isNotBlank()
    val importControlId = state.modelInstallId
    val importRun = state.aiInstallRuns.firstOrNull { run ->
        importControlId.isNotBlank() && run["install_id"] == importControlId && run["action"] == "local_import"
    }
    val sourceStem = if (selectedModelFolder) selectedModelDocumentName else selectedModelDocumentName.substringBeforeLast('.')
    val selectedModelId = sourceStem
        .lowercase()
        .replace(Regex("[^a-z0-9._-]+"), "_")
        .trim('_', '-', '.')
        .ifBlank { "local_model" }
    val selectedModelDisplayName = sourceStem.ifBlank { selectedModelId }

    val activeGlobalModelId = state.aiSettings["active_model_id"]?.toString().orEmpty()
    val activeGlobalModelVersion = state.aiSettings["active_model_version"]?.toString().orEmpty()
    val executionReadyModels = models.filter { usable(it) }
    val filteredModels = models.filter { model ->
        val ready = usable(model)
        val identity = listOf(
            model["display_name"]?.toString().orEmpty(),
            model["model_id"]?.toString().orEmpty(),
            (model["supported_tasks"] as? List<*>)?.joinToString(" ").orEmpty(),
        ).joinToString(" ").lowercase()
        (modelSearchQuery.isBlank() || modelSearchQuery.trim().lowercase() in identity) &&
            (modelStatusFilter == "all" ||
                (modelStatusFilter == "ready" && ready) ||
                (modelStatusFilter == "attention" && !ready))
    }
    val taskCapabilities = executionReadyModels
        .flatMap { model -> (model["ready_tasks"] as? List<*>)?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) } ?: emptyList() }
        .distinct()
        .sorted()
    val modelTransferBusy = state.modelTransferStatus in setOf("transferring", "installing")
    val selectedModelAlreadyInstalled = models.any { model ->
        model["model_id"]?.toString() == selectedModelId &&
            model["version"]?.toString() == importVersion.trim()
    }
    val modelImportForm = mapOf(
        "model_id" to selectedModelId,
        "version" to importVersion.trim(),
        "display_name" to selectedModelDisplayName,
        "required_runtime" to "",
        "supported_tasks" to "",
        "supported_runtimes" to "",
        "dependencies" to "",
        "source" to "local_import",
    )


    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (embedded) {
            Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Asterion Files", style = MaterialTheme.typography.titleLarge)
                    Text("Open an intelligence or Methodology and review its revisions and permissions.",
                        style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { openFiles() }) { Text("Open Files workspace") }
                    if (filesProblem.isNotBlank()) Text(filesProblem, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Local packages", style = MaterialTheme.typography.titleMedium)
                if (loaded && models.isNotEmpty()) Text(
                    "${executionReadyModels.size} of ${models.size} verified with compatible tasks",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onRefreshAi, enabled = !state.modelActionPending && !modelTransferBusy &&
                state.modelRegistryStatus != "loading") {
                Text(if (state.modelRegistryStatus == "failed") "Retry" else "Refresh")
            }
        }
        if (state.modelRegistryStatus == "loading" || state.modelActionPending || setup == "installing" || setupRequestPending) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (state.modelRegistryProblem.isNotBlank()) Text(state.modelRegistryProblem, color = MaterialTheme.colorScheme.error)
        if (setup == "installing") Text("Preparing the bundled classifier.", style = MaterialTheme.typography.bodySmall)
        if (setup in setOf("idle", "failed") && AppBootstrap.isRuntimeInitialized()) {
            OutlinedButton(onClick = ::requestBundledSetup,
                enabled = !setupRequestPending && !state.modelActionPending && !modelTransferBusy) {
                Text(if (setup == "failed") "Retry bundled classifier" else "Prepare bundled classifier")
            }
        }
        if (setupRequestNotice.isNotBlank()) Text(setupRequestNotice, style = MaterialTheme.typography.bodySmall)
        if (setupProblem.isNotBlank()) Text(setupProblem, style = MaterialTheme.typography.bodySmall,
            color = if (setup == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.modelActionNotice.isNotBlank()) Text(state.modelActionNotice, style = MaterialTheme.typography.bodyMedium)
        Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceVariant) {
            Row(Modifier.padding(4.dp)) {
                listOf("Packages", "Tasks", "History").forEach { label ->
                    val selected = label == modelSection
                    Surface(
                        modifier = Modifier.weight(1f).clickable { modelSection = label },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                    ) {
                        Box(Modifier.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            Text(label, style = MaterialTheme.typography.labelLarge,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (modelSection == "Packages") {
        if (loaded && models.isEmpty() && !showImportTools && setup != "installing" && !setupRequestPending) {
            Text(
                if (setup in setOf("idle", "failed"))
                    "No local package is registered yet. Prepare the bundled classifier or import a readable package."
                else "No local package is registered. Import a readable package, then verify it before selecting tasks.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Button(onClick = { showImportTools = !showImportTools }, enabled = !modelTransferBusy) {
            Text(if (showImportTools) "Close import" else "Import local model")
        }
        AnimatedVisibility(visible = showImportTools) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Import model", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (hasSelectedModelDocument) "Selected package: $selectedModelDocumentName" else "Choose a model package, archive, or model file.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onChooseModelDocument, enabled = !modelTransferBusy) { Text("Choose package") }
                    Button(onClick = onChooseModelPackageDirectory, enabled = !modelTransferBusy) { Text("Choose folder") }
                }
                if (selectionProblem.isNotBlank()) AsterionStatusNotice(selectionProblem, isError = true)
                if (isFilesDocument) {
                    Text("This is an Asterion document, not a local model package.")
                    if (embedded) Button(onClick = { selectedModelSource?.let { openFiles(it) } }) {
                        Text("Open selected file in Asterion Files")
                    }
                } else if (hasSelectedModelDocument) {
                    OutlinedTextField(value = importVersion, onValueChange = { importVersion = it.trim().take(80) },
                        label = { Text("Package version") }, singleLine = true, enabled = !modelTransferBusy)
                    if (selectedModelAlreadyInstalled) Text("That version is registered. Choose a different version or remove the registration first.")
                    Button(onClick = { onImportModelDocument(modelImportForm) },
                        enabled = loaded && !state.modelActionPending && !modelTransferBusy &&
                            !selectedModelAlreadyInstalled && importVersion.isNotBlank()) { Text("Import") }
                }

                if (state.modelTransferStatus != "idle") {
                    val transferred = state.modelTransferBytes
                    val expected = state.modelTransferTotalBytes
                    val stage = when (state.modelTransferStatus) {
                        "transferring" -> "Copying the selected package"
                        "installing" -> "Installing and validating local model"
                        "completed" -> "Model import completed"
                        "failed" -> "Model import failed"
                        else -> state.modelTransferStatus
                    }
                    Text(stage, style = MaterialTheme.typography.titleSmall)
                    if (state.modelTransferStatus == "transferring") {
                        if (expected > 0L) {
                            LinearProgressIndicator(
                                progress = { (transferred.toDouble() / expected.toDouble()).toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            "${humanBytes(transferred)} transferred" +
                                (if (expected > 0) " / ${humanBytes(expected)}" else " (size unknown)") +
                                " · ${state.modelTransferFilesCompleted} file(s) completed",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(state.modelTransferFileName, style = MaterialTheme.typography.bodySmall)
                    } else if (state.modelTransferStatus == "installing") {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                if (importRun != null && importRun["status"] == "failed") {
                    val reason = importRun["error_message"]?.toString().orEmpty()
                    if (reason.isNotBlank() && reason != state.modelActionNotice) AsterionStatusNotice(reason, isError = true)
                }
            }
        }
        }

        if (models.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = modelSearchQuery,
                onValueChange = { modelSearchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Find model or capability") },
                singleLine = true,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    "all" to "All",
                    "ready" to "Ready",
                    "attention" to "Needs attention",
                ).forEach { (value, label) ->
                    AssistChip(
                        onClick = { modelStatusFilter = value },
                        label = { Text(if (modelStatusFilter == value) "• $label" else label) },
                    )
                }
            }
        }
        if (!loaded || models.isEmpty()) {
            // Registry and import states are shown above. A failed read is never an empty registry.
        } else if (filteredModels.isEmpty()) {
            Text("No matching models. Change the filter or search.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            filteredModels.take(visibleModelCount).forEach { model ->
                val listedId = model["model_id"]?.toString().orEmpty()
                val listedVersion = model["version"]?.toString().orEmpty()
                val modelKey = "$listedId@$listedVersion"
                val verificationLabel = if (model["verified"] == true) "Verified" else "Not verified"
                val executionReady = usable(model)
                val isActive = executionReady && listedId == activeGlobalModelId && listedVersion == activeGlobalModelVersion
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    model["display_name"]?.toString().orEmpty().ifBlank { listedId },
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "$listedId · v$listedVersion",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                if (isActive) "Active" else if (executionReady) "Ready" else "Review",
                                color = if (executionReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        Text(
                            "$verificationLabel · ${humanBytes(model["size_bytes"].asLongNullable() ?: 0L)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val reason = model["readiness_message"]?.toString().orEmpty()
                        if (reason.isNotBlank()) Text(reason, style = MaterialTheme.typography.bodySmall)
                        val capabilities = (model["ready_tasks"] as? List<*>)
                            ?.mapNotNull { it?.toString() }?.distinct().orEmpty()
                        if (capabilities.isNotEmpty()) {
                            val summary = capabilities.take(4).joinToString(", ") { it.replace('_', ' ') }
                            Text(
                                if (capabilities.size > 4) "$summary +${capabilities.size - 4}" else summary,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (executionReady) {
                                TextButton(
                                    enabled = !state.modelActionPending && !modelTransferBusy,
                                    onClick = {
                                        if (isActive) onClearActiveModel("") else onSetActiveModel(listedId, listedVersion, "")
                                    },
                                ) { Text(if (isActive) "Clear default" else "Use for compatible tasks") }
                            }
                            if (model["can_verify"] == true) {
                                TextButton(
                                    onClick = { onVerifyModel(listedId, listedVersion) },
                                    enabled = !state.modelActionPending && !modelTransferBusy,
                                ) { Text(if (model["verified"] == true) "Verify again" else "Verify") }
                            }
                            TextButton(onClick = { previewedModelKey = if (previewedModelKey == modelKey) "" else modelKey }) {
                                Text(if (previewedModelKey == modelKey) "Less" else "Details")
                            }
                        }
                        AnimatedVisibility(visible = previewedModelKey == modelKey) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Runtime: " + model["required_runtime"]?.toString().orEmpty().ifBlank { "not declared" } +
                                        ". Declared tasks: " + (model["supported_tasks"] as? List<*>).orEmpty().joinToString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = { pendingModelRemoval = modelKey },
                                    enabled = !state.modelActionPending && !modelTransferBusy && listedId.isNotBlank(),
                                ) {
                                    Text("Remove…")
                                }
                            }
                        }
                    }
                }
            }
            if (filteredModels.size > visibleModelCount) TextButton(onClick = { visibleModelCount += 12 }) {
                Text("Show more packages")
            }
        }

        if (pendingModelRemoval.isNotBlank()) {
            val selected = pendingModelRemoval
            AlertDialog(
                onDismissRequest = { pendingModelRemoval = "" },
                title = { Text("Remove installed model?") },
                text = { Text("This removes the registration and session selections. The local package files will remain.") },
                confirmButton = {
                    TextButton(onClick = {
                        pendingModelRemoval = ""
                        onRemoveModel(selected.substringBeforeLast('@'), selected.substringAfterLast('@'))
                    }) { Text("Remove model") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingModelRemoval = "" }) { Text("Cancel") }
                },
            )
        }

        }
        if (modelSection == "Tasks") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Task assignments", style = MaterialTheme.typography.titleMedium)
        if (taskCapabilities.isEmpty()) {
            Text("Verify a model with compatible runtime support to assign a task.")
        } else {
            taskCapabilities.forEach { taskType ->
                val candidates = executionReadyModels.filter { model ->
                    taskType in (model["ready_tasks"] as? List<*>).orEmpty()
                }
                val selectedId = state.aiSettings["active_model_id.$taskType"]?.toString().orEmpty()
                val selectedVersion = state.aiSettings["active_model_version.$taskType"]?.toString().orEmpty()
                val selected = candidates.firstOrNull { model ->
                    model["model_id"]?.toString() == selectedId &&
                        model["version"]?.toString() == selectedVersion
                }
                val assigned = selected ?: candidates.firstOrNull {
                    it["model_id"] == activeGlobalModelId && it["version"] == activeGlobalModelVersion
                }
                val assignedName = if (assigned == null) "Not assigned" else
                    assigned["display_name"]?.toString().orEmpty().ifBlank { assigned["model_id"].toString() } +
                        " · " + assigned["version"] + if (selected == null) " (default)" else ""
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(taskType.replace('_', ' ').replaceFirstChar { it.uppercase() })
                            Text(assignedName, style = MaterialTheme.typography.bodySmall)
                            if (selected != null) {
                                TextButton(onClick = { onClearActiveModel(taskType) }, enabled = !state.modelActionPending) {
                                    Text("Clear task selection")
                                }
                            }
                        }
                        if (candidates.isNotEmpty()) {
                            Box {
                                Button(onClick = { taskPickerKey = taskType }, enabled = !state.modelActionPending && !modelTransferBusy) {
                                    Text(if (selected == null) "Assign" else "Change")
                                }
                                DropdownMenu(
                                    expanded = taskPickerKey == taskType,
                                    onDismissRequest = { taskPickerKey = "" },
                                ) {
                                    candidates.forEach { candidate ->
                                        val candidateId = candidate["model_id"]?.toString().orEmpty()
                                        val candidateVersion = candidate["version"]?.toString().orEmpty()
                                        val candidateName = candidate["display_name"]?.toString().orEmpty().ifBlank { candidateId }
                                        DropdownMenuItem(
                                            text = { Text("$candidateName · $candidateVersion") },
                                            onClick = {
                                                taskPickerKey = ""
                                                onSetActiveModel(candidateId, candidateVersion, taskType)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Text("Choices apply to this session only. Selecting a package does not start inference.",
            style = MaterialTheme.typography.bodySmall)

            }
        }

        // Legacy Knowledge JSON controls and duplicate Fusion export/previews
        // are internal migration/diagnostic machinery, never user-facing UI.
        // Data recovery is available through the single verified SQLite export
        // in Settings, and native tags through the contextual tag editor.
        if (modelSection == "History") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Recent package activity", style = MaterialTheme.typography.titleMedium)
        if (state.aiInstallRuns.isEmpty()) {
            Text("No install runs recorded yet.")
        } else {
            state.aiInstallRuns.take(20).forEach { run ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val action = run["action"]?.toString().orEmpty()
                        val modelId = run["model_id"]?.toString().orEmpty()
                        val version = run["version"]?.toString().orEmpty()
                        val status = run["status"]?.toString().orEmpty().replace('_', ' ').replaceFirstChar { it.uppercase() }
                        val timestamp = run["created_at_ms"].asLongNullable() ?: 0L
                        Text(if (modelId.isNotBlank()) "$modelId · $version" else "Local package",
                            style = MaterialTheme.typography.titleSmall)
                        Text(action.replace('_', ' ').replaceFirstChar { it.uppercase() } + " · " + status,
                            style = MaterialTheme.typography.bodyMedium)
                        if (timestamp > 0) Text(java.text.DateFormat.getDateTimeInstance(
                            java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(timestamp)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val error = run["error_message"]?.toString().orEmpty()
                        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

            }
        }

        if (modelSection == "Tasks") {
            TextButton(onClick = { onNavigate(AppDestination.Automation) }) { Text("Open organising controls") }
        }
    }
}

@Composable
private fun KnowledgePackManagerScreen(
    state: AppUiState,
    selectedPackNames: List<String>,
    onChoosePacks: () -> Unit,
    onImportPacks: () -> Unit,
    onPreviewPack: (String) -> Unit,
    onReplacePack: (String) -> Unit,
    onRemovePack: (String) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val preview = state.aiLastPipelineResult.takeIf {
        it["kind"]?.toString() == "knowledge_pack_preview"
    }?.get("pack") as? Map<*, *>
    val previewedPackName = preview?.get("name")?.toString().orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("Knowledge Management", style = MaterialTheme.typography.headlineMedium)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Knowledge Pack Actions", style = MaterialTheme.typography.titleMedium)
                Text(
                    when (selectedPackNames.size) {
                        0 -> "Choose one or more pack files to import."
                        1 -> "Selected: ${selectedPackNames.first()}"
                        else -> "Selected: ${selectedPackNames.size} packs"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onChoosePacks) { Text("Browse Packs") }
                    Button(onClick = onImportPacks, enabled = selectedPackNames.isNotEmpty()) { Text("Import Selected") }
                }
                Text(
                    "Import JSON documents or a taxonomy ZIP. Existing series, taxonomy and character data are preserved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // If a recent knowledge-pack import was performed, surface failures/summaries inline here
                val kpImport = state.aiLastPipelineResult.takeIf { it["kind"]?.toString() == "knowledge_pack_import" }
                kpImport?.let { result ->
                    val results = (result["results"] as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
                    val failed = results.filter { row -> (row["ok"] as? Boolean) != true }
                    val succeeded = results.count { row -> (row["ok"] as? Boolean) == true }
                    if (results.isNotEmpty()) {
                        Text("Import summary: $succeeded succeeded, ${failed.size} failed", style = MaterialTheme.typography.bodySmall)
                        failed.forEach { row ->
                            val name = row["filename"]?.toString() ?: row["name"]?.toString() ?: "(unknown)"
                            val message = row["message"]?.toString().orEmpty()
                            AsterionStatusNotice("$name: ${if (message.isNotBlank()) message else "Import failed."}", isError = true)
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Canonical Knowledge Database", style = MaterialTheme.typography.titleMedium)
                val seriesCount = (state.knowledgeSummary["series"] as? Number)?.toInt() ?: 0
                val tagCount = (state.knowledgeSummary["tags"] as? Number)?.toInt() ?: 0
                val characterCount = (state.knowledgeSummary["characters"] as? Number)?.toInt() ?: 0
                val sheetCount = (state.knowledgeSummary["character_sheets"] as? Number)?.toInt() ?: 0
                Text(
                    "$seriesCount series • $tagCount taxonomy entries • $characterCount characters • $sheetCount character sheets",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "JSON imports merge into these totals; importing another taxonomy JSON no longer erases previously imported Knowledge.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Installed Knowledge Packs", style = MaterialTheme.typography.titleMedium)
                if (state.knowledgePacks.isEmpty()) {
                    Text("Imported Knowledge Packs will appear here.")
                } else {
                    state.knowledgePacks.forEach { pack ->
                        val name = pack["name"]?.toString().orEmpty()
                        val version = pack["version"]?.toString().orEmpty().ifBlank { "Unversioned" }
                        val status = pack["status"]?.toString().orEmpty().ifBlank { "Installed" }
                        val previewVisible = previewedPackName == name
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(name.ifBlank { "Unnamed Knowledge Pack" })
                                Text("Version: $version | Status: $status")
                                Text("Size: ${humanBytes(pack["size_bytes"].asLongNullable() ?: 0L)}", style = MaterialTheme.typography.bodySmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { onPreviewPack(name) }, enabled = name.isNotBlank()) { Text("Preview") }
                                    Button(onClick = { onReplacePack(name) }, enabled = name.isNotBlank()) { Text("Replace") }
                                    Button(onClick = { onRemovePack(name) }, enabled = name.isNotBlank()) { Text("Remove") }
                                }
                                AnimatedVisibility(visible = previewVisible) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("Read-only Summary", style = MaterialTheme.typography.titleSmall)
                                        val metadata = preview?.get("metadata") as? Map<*, *>
                                        Text("Pack Name: ${preview?.get("pack_name") ?: name}", style = MaterialTheme.typography.bodySmall)
                                        Text("Version: ${preview?.get("version") ?: version}", style = MaterialTheme.typography.bodySmall)
                                        Text("Author: ${metadata?.get("author") ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                                        Text("Creation Date: ${metadata?.get("creation_date") ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                                        Text("Knowledge Type: ${metadata?.get("knowledge_type") ?: "Unknown"}", style = MaterialTheme.typography.bodySmall)
                                        Text("Entries: ${metadata?.get("entries") ?: 0}", style = MaterialTheme.typography.bodySmall)
                                        Text("Supported Categories: ${(metadata?.get("supported_categories") as? List<*>)?.joinToString().orEmpty().ifBlank { "None" }}", style = MaterialTheme.typography.bodySmall)
                                        Text("Dependencies: ${(metadata?.get("dependencies") as? List<*>)?.joinToString().orEmpty().ifBlank { "None" }}", style = MaterialTheme.typography.bodySmall)
                                        Text("Description: ${metadata?.get("description")?.toString().orEmpty().ifBlank { "None" }}", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        state.lastActionMessage?.let { message ->
            AsterionStatusNotice(message)
        }
        state.errorMessage?.let { message ->
            AsterionStatusNotice(message, isError = true)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Dashboard") }
        }
    }
}

@Composable
private fun FusionDatabaseScreen(
    state: AppUiState,
    onRefresh: () -> Unit,
    onRebuild: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    LaunchedEffect(Unit) { onRefresh() }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }

    val status = state.lastMaintenanceResult.takeIf {
        it["kind"]?.toString() == "fusion_management"
    } ?: emptyMap()
    val automationTasks = state.aiTasks
    val runningTasks = automationTasks.count { it["status"]?.toString() == "running" }
    val pendingTasks = automationTasks.count { it["status"]?.toString() in setOf("pending", "paused") }
    val failedTasks = automationTasks.filter { it["status"]?.toString() == "failed" }
    val knowledgeChanged = state.knowledgeAutomationStatus?.contains("Knowledge changed", ignoreCase = true) == true
    val fusionNeedsRebuild = status["rebuild_required"] == true || knowledgeChanged
    val automationStatus = when {
        runningTasks > 0 -> "Running"
        failedTasks.isNotEmpty() -> "Needs attention"
        pendingTasks > 0 -> "Queued"
        else -> "Idle"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if(!LocalEmbeddedCore.current)Text("Fusion", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Library health and maintenance",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Overview", style = MaterialTheme.typography.titleMedium)
                Text("Database · ${status["database_health"] ?: status["database_status"] ?: "Loading"}")
                Text("Automation · $automationStatus")
                Text("Knowledge packs · ${state.knowledgePacks.size}")
                Text("Search index · ${status["search_index_status"] ?: "Loading"}")
                if (fusionNeedsRebuild) {
                    AsterionStatusNotice("Fusion rebuild recommended.")
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onRebuild) { Text("Rebuild") }
            Button(onClick = onRefresh) { Text("Refresh") }
            TextButton(onClick = { onNavigate(AppDestination.Settings) }) { Text("Data & recovery") }
        }

        AssistChip(
            onClick = { showDiagnostics = !showDiagnostics },
            label = { Text(if (showDiagnostics) "Hide diagnostics" else "Diagnostics") },
        )

        AnimatedVisibility(visible = showDiagnostics) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("Database", style = MaterialTheme.typography.titleSmall)
                        Text("Version: ${status["fusion_version"] ?: "Loading"}")
                        Text("SQLite: ${status["sqlite_health"] ?: "Loading"}")
                        Text("Integrity: ${status["database_integrity"] ?: "Loading"}")
                        Text("Index integrity: ${status["index_integrity"] ?: "Loading"}")
                        Text("FTS integrity: ${status["fts_integrity"] ?: "Loading"}")
                        Text("Missing references: ${status["missing_references"] ?: "Loading"}")
                        Text("Orphans: ${status["orphan_entries"] ?: "Loading"}")
                        Text("Corrupted records: ${status["corrupted_records"] ?: "Loading"}")
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("Maintenance", style = MaterialTheme.typography.titleSmall)
                        Text("Last build: ${formatFusionTimestamp(status["last_build_ms"].asLongNullable() ?: 0L)}")
                        Text("Last optimization: ${formatFusionTimestamp(status["last_optimization_ms"].asLongNullable() ?: 0L)}")
                        Text("Last export: ${formatFusionTimestamp(status["exported_at_ms"].asLongNullable() ?: 0L)}")
                        Text("Pending tasks: $pendingTasks")
                        Text("Failed tasks: ${failedTasks.size}")
                        failedTasks.firstOrNull()?.get("error_message")?.toString()?.takeIf { it.isNotBlank() }?.let {
                            AsterionStatusNotice(it, isError = true)
                        }
                    }
                }
            }
        }

        if (status["logical_content_preserved"] == false) {
            AsterionStatusNotice(
                "Rebuild was aborted because logical Fusion row counts changed.",
                isError = true,
            )
        }
        state.lastActionMessage?.let { AsterionStatusNotice(it) }
        state.errorMessage?.let { AsterionStatusNotice(it, isError = true) }

        TextButton(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Dashboard") }
    }
}

private fun formatFusionTimestamp(value: Long): String {
    return if (value <= 0L) "Never" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(value))
}

@Composable
private fun RuntimeLogsScreen(
    state: AppUiState,
    onRefresh: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("Logs", style = MaterialTheme.typography.headlineMedium)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRefresh) { Text("Refresh") }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.errorMessage != null) {
                    AsterionStatusNotice(state.errorMessage, isError = true)
                } else {
                    Text("Current error: none")
                }
                if (state.lastActionMessage != null) {
                    AsterionStatusNotice(state.lastActionMessage)
                } else {
                    Text("Last action: n/a")
                }
                Text("Scan status: ${state.scanStatus} (${state.scanProgress.toInt()}%)")
            }
        }

        Text("Recent Scan Runs", style = MaterialTheme.typography.titleMedium)
        if (state.scanRuns.isEmpty()) {
            Text("No scan runs recorded.")
        } else {
            state.scanRuns.take(30).forEach { run ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("scan_id=${run["scan_id"]} status=${run["status"]}")
                        Text("folder=${run["folder_uri"]?.toString().orEmpty().displayFolderLabel("(no folder)")}")
                        Text("discovered=${run["discovered_count"]} skipped=${run["skipped_count"]}")
                        val error = run["error_message"]?.toString().orEmpty()
                        if (error.isNotBlank()) {
                            Text("error=$error", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        Text("AI Install Runs", style = MaterialTheme.typography.titleMedium)
        if (state.aiInstallRuns.isEmpty()) {
            Text("No AI install runs recorded.")
        } else {
            state.aiInstallRuns.take(30).forEach { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val action = row["action"]?.toString().orEmpty()
                        val modelId = row["model_id"]?.toString().orEmpty()
                        val version = row["version"]?.toString().orEmpty()
                        val status = row["status"]?.toString().orEmpty().replaceFirstChar { it.uppercase() }
                        val retry = row["retry_count"] ?: 0
                        Text(if (modelId.isNotBlank()) "$action $modelId@$version" else action)
                        Text("Status: $status • Retries: $retry")
                        val error = row["error_message"]?.toString().orEmpty()
                        if (error.isNotBlank()) {
                            AsterionStatusNotice(error, isError = true)
                        }
                    }
                }
            }
        }

        Text("AI Execution Sessions", style = MaterialTheme.typography.titleMedium)
        if (state.aiExecutionSessions.isEmpty()) {
            Text("No AI sessions recorded.")
        } else {
            state.aiExecutionSessions.take(40).forEach { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("session=${row["session_id"]}")
                        Text("task=${row["task_type"]} status=${row["status"]} progress=${row["progress"]}")
                        Text("backend=${row["backend_id"]} runtime=${row["runtime_id"]}")
                        val error = row["error_message"]?.toString().orEmpty()
                        if (error.isNotBlank()) {
                            Text("error=$error", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        Text("Runtime Health", style = MaterialTheme.typography.titleMedium)
        if (state.aiRuntimeHealthSnapshots.isEmpty()) {
            Text("No runtime health snapshots recorded.")
        } else {
            state.aiRuntimeHealthSnapshots.take(40).forEach { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("runtime=${row["runtime_id"]} backend=${row["backend_id"]}")
                        Text("status=${row["status"]} healthy=${row["healthy"]} latency_ms=${row["latency_ms"]}")
                        Text("captured_at=${row["captured_at_ms"]}")
                    }
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onNavigate(AppDestination.Automation) }) { Text("Automation") }
            Button(onClick = { onNavigate(AppDestination.PluginManager) }) { Text("Plugin Manager") }
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Dashboard") }
        }
    }
}

@Composable
private fun SearchScreen(
    state:AppUiState,mode:String,vm:AppViewModel,
    onOpenImage:(Map<String,Any>)->Unit,onNavigate:(AppDestination)->Unit
){
    val applied=state.appliedArtworkSearch.takeIf{it["artwork_route"]==mode}.orEmpty()
    val semantic=mode=="semantic"
    var optionalPairModel by rememberSaveable(mode){mutableStateOf(applied["optional_pair_model"]==true)}
    val submitted=applied.isNotEmpty()
    val stamp=state.artworkViewStamp.takeIf{submitted}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val clickScope=rememberCoroutineScope()
    var verified by remember(mode,stamp,state.artworkPage){mutableStateOf(false)}
    LaunchedEffect(lifecycle,mode,stamp,state.artworkPage,state.searchLoadingMore){
        if(stamp!=null&&!state.searchLoadingMore)lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            try{
                verified=vm.confirmArtworkView(stamp)
                if(verified)kotlinx.coroutines.awaitCancellation()
            }finally{verified=false}
        }
    }
    // Reopen the exact first visible image, not the old offset in an
    // unrelated result set. A new submission resets both page and anchor.
    val listState=rememberSaveable(mode,applied,state.artworkPage,stamp,saver=LazyListState.Saver){
        val anchor=state.artworkAnchorId?.let{id->state.searchResults.indexOfFirst{
            (it["image_id"] as? Number)?.toInt()==id
        }}?:-1
        LazyListState(maxOf(anchor,0),if(anchor>=0)state.artworkAnchorOffset else 0)
    }
    val results=if(verified&&stamp!=null)state.searchResults else emptyList()
    val busy=submitted&&(state.searchLoadingMore||stamp!=null&&!verified)
    val error=state.searchPagingError?.takeIf{submitted&&it.isNotBlank()}
    val feedback=ArtworkSearchFeedback.from(state.artworkCoverage,semantic,busy,results.isNotEmpty())
    val savedTags=applied["tags"] as? List<*>
    val savedFilter=applied["taxonomy_filters"] as? Map<*,*>
    var query by rememberSaveable(mode){mutableStateOf(applied["query"]?.toString().orEmpty())}
    var imageId by rememberSaveable(mode){mutableStateOf(applied["image_id"]?.toString().orEmpty())}
    var fullText by rememberSaveable(mode){mutableStateOf(applied["full_text"]?.toString().orEmpty())}
    var collection by rememberSaveable(mode){mutableStateOf(applied["collection"]?.toString().orEmpty())}
    var tags by rememberSaveable(mode){mutableStateOf(savedTags.orEmpty().joinToString(", "))}
    var anyTags by rememberSaveable(mode){mutableStateOf((applied["any_tags"] as? List<*>).orEmpty().joinToString(", "))}
    var excludedTags by rememberSaveable(mode){mutableStateOf((applied["excluded_tags"] as? List<*>).orEmpty().joinToString(", "))}
    var sameSubject by rememberSaveable(mode){mutableStateOf(applied["same_subject"]==true)}
    var code by rememberSaveable(mode){mutableStateOf(savedFilter?.values?.firstOrNull()?.toString().orEmpty())}
    var tagName by rememberSaveable(mode){mutableStateOf(applied["tag_label"]?.toString().orEmpty())}
    var inactive by rememberSaveable(mode){mutableStateOf(applied["include_inactive"]==true)}
    var sort by rememberSaveable(mode){mutableStateOf(applied["sort_by"]?.toString()?:"import_order")}
    var shuffleSeed by rememberSaveable(mode){mutableStateOf((applied["shuffle_seed"] as? Int)?:kotlin.random.Random.nextInt())}
    var descending by rememberSaveable(mode){mutableStateOf(applied["sort_direction"]!="asc")}
    var filters by rememberSaveable(mode){mutableStateOf(false)}
    var chooseTag by rememberSaveable(mode){mutableStateOf(false)}
    var chooseFolder by rememberSaveable(mode){mutableStateOf(false)}
    var more by rememberSaveable(mode){mutableStateOf(false)}
    var recent by rememberSaveable(mode){mutableStateOf(emptyList<String>())}
    val parsed=imageId.toIntOrNull()
    val validId=imageId.isBlank()||(parsed!=null&&parsed>0)
    fun terms(value:String)=value.split(',', '|').map{it.trim()}.filter{it.isNotBlank()}.distinctBy{it.lowercase()}
    val labels=terms(tags)
    val any=terms(anyTags)
    val excluded=terms(excludedTags)
    val anchored=labels.isNotEmpty() || any.isNotEmpty() || code.isNotBlank()
    val missingSubject=sameSubject && !anchored && excluded.isNotEmpty()
    val forbidden=excluded.map{it.lowercase()}.toSet()
    val conflict=(labels+code).any{it.isNotBlank() && it.lowercase() in forbidden} ||
        any.isNotEmpty() && any.all{it.lowercase() in forbidden}
    val valid=validId && !missingSubject && !conflict && (!semantic||query.isNotBlank())
    val draft=buildMap<String,Any>{
        put("artwork_route",mode);put("query",query.trim());put("page_size",100)
        if(semantic&&optionalPairModel)put("optional_pair_model",true)
        put("sort_by",sort);put("sort_direction",if(descending)"desc" else "asc")
        if(sort=="random")put("shuffle_seed",shuffleSeed)
        put("include_inactive",inactive)
        if(parsed!=null)put("image_id",parsed)
        if(fullText.isNotBlank())put("full_text",fullText.trim())
        if(collection.isNotBlank())put("collection",collection)
        if(labels.isNotEmpty())put("tags",labels)
        if(any.isNotEmpty())put("any_tags",any)
        if(excluded.isNotEmpty())put("excluded_tags",excluded)
        if(sameSubject&&anchored)put("same_subject",true)
        if(code.isNotBlank()){
            put("taxonomy_filters",mapOf(code.take(2) to code))
            put("tag_label",tagName)
        }
    }
    fun submit(){
        if(!valid)return
        val term=query.trim()
        if(term.isNotBlank())recent=(listOf(term)+recent.filterNot{it.equals(term,true)}).take(6)
        filters=false
        vm.runAdvancedSearch(draft+("page" to 1))
    }
    fun reset(){
        query="";imageId="";fullText="";collection="";tags="";anyTags="";excludedTags="";tagName="";code=""
        sort="import_order";descending=true;inactive=false;more=false;sameSubject=false;optionalPairModel=false
        vm.clearSearchResults()
    }
    val dirty=submitted&&draft!=applied
    val scope=if(semantic)"Semantic ranking" else "Artwork index"
    val count=listOf(code,collection,imageId,fullText,tags,anyTags,excludedTags).count{it.isNotBlank()}+
        (if(inactive)1 else 0)+(if(sort!="import_order"||!descending)1 else 0)
    if(chooseTag)CanonicalTagPicker(
        imageId=-1,families=state.canonicalTagPickerFamilies,options=state.reviewCanonicalOptions,
        onLoadFamilies=vm::loadCanonicalTagPickerFamilies,onSelectFamily=vm::selectReviewCanonicalFamily,
        onAddTag={selected->
            code=selected
            tagName=state.reviewCanonicalOptions.firstOrNull{it["id"]==selected}?.get("name")?:selected
        },onDismiss={chooseTag=false})
    else if(chooseFolder)AlertDialog(
        onDismissRequest={chooseFolder=false},title={Text("Artwork folder")},
        text={ArtworkFolderList(Modifier.fillMaxWidth().heightIn(max=420.dp),false){uri->
            collection=uri;chooseFolder=false
        }},
        confirmButton={TextButton(onClick={collection="";chooseFolder=false}){Text("All folders")}},
        dismissButton={TextButton(onClick={chooseFolder=false}){Text("Back")}}
    )
    else if(filters)AlertDialog(
        onDismissRequest={filters=false},
        title={Text("Artwork filters")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Taxonomy",style=MaterialTheme.typography.titleSmall)
                Row(verticalAlignment=Alignment.CenterVertically){
                    AssistChip(onClick={chooseTag=true},label={Text(tagName.ifBlank{"Choose a family and tag"})})
                    if(code.isNotBlank())TextButton(onClick={code="";tagName=""}){Text("Clear")}
                }
                if(code.isNotBlank()){
                    fun withCode(values:List<String>)=(values+code).distinctBy{it.lowercase()}.joinToString(", ")
                    fun clearPick(){code="";tagName=""}
                    Text("This pick is required unless you move it to a group.",style=MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        TextButton(onClick={tags=withCode(labels);clearPick();chooseTag=true},
                            enabled=withCode(labels).length<=240){Text("Require and pick another")}
                        TextButton(onClick={anyTags=withCode(any);clearPick()},
                            enabled=withCode(any).length<=240){Text("Add as alternative")}
                        TextButton(onClick={excludedTags=withCode(excluded);clearPick()},
                            enabled=withCode(excluded).length<=240){Text("Exclude")}
                    }
                }
                OutlinedTextField(tags,{if(it.length<=240)tags=it},label={Text("Require all")},singleLine=true)
                OutlinedTextField(anyTags,{if(it.length<=240)anyTags=it},label={Text("Require at least one")},singleLine=true)
                OutlinedTextField(excludedTags,{if(it.length<=240)excludedTags=it},label={Text("Exclude recorded matches")},singleLine=true)
                Text("Separate exact names, aliases or tag IDs with commas. Blank groups have no effect.",
                    style=MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    AssistChip(onClick={sameSubject=false},label={Text(if(!sameSubject)"Across artwork ✓" else "Across artwork")})
                    AssistChip(onClick={sameSubject=true},label={Text(if(sameSubject)"One subject ✓" else "One subject")})
                }
                Text(if(sameSubject)"All groups apply to one person. Excluded tags on other people, unassigned labels and character references don’t count."
                    else "All groups apply across the artwork. Character references don’t count.",
                    style=MaterialTheme.typography.bodySmall)
                if(excluded.isNotEmpty())Text("An unrecorded trait may still be visible.",style=MaterialTheme.typography.bodySmall)
                if(missingSubject)Text("Require a tag to identify the subject first.",color=MaterialTheme.colorScheme.error)
                if(conflict)Text("A required label is also excluded.",color=MaterialTheme.colorScheme.error)
                Text("Source",style=MaterialTheme.typography.titleSmall)
                AssistChip(onClick={chooseFolder=true},label={Text(if(collection.isBlank())"All indexed folders"
                    else FolderUriUtils.registeredName(collection),maxLines=2,overflow=TextOverflow.Ellipsis)})
                if(!semantic){
                    Text("Order",style=MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        listOf("import_order" to "Added order","source" to "Source folder",
                            "filename" to "Filename","date" to "Modified","date_captured" to "Captured",
                            "size" to "Size","resolution" to "Resolution","random" to "Shuffle").forEach{(key,title)->
                            AssistChip(onClick={
                                if(key=="random")shuffleSeed=kotlin.random.Random.nextInt()
                                sort=key
                            },label={Text((if(key==sort)"✓ " else "")+title)})
                        }
                        if(sort!="random")AssistChip(onClick={descending=!descending},label={Text(if(descending)"Descending" else "Ascending")})
                    }
                    if(sort=="date_captured")Text("EXIF camera clock from inspected originals, without a time zone conversion. Unknown dates come last.",
                        style=MaterialTheme.typography.bodySmall)
                    else if(sort in setOf("source","date","size","resolution"))
                        Text("Unknown values come last.",style=MaterialTheme.typography.bodySmall)
                }
                AssistChip(onClick={inactive=!inactive},label={Text(if(inactive)"Include inactive records ✓" else "Active artwork only")})
                TextButton(onClick={more=!more}){Text(if(more)"Hide exact filters" else "Full text and image ID")}
                if(more){
                    OutlinedTextField(fullText,{fullText=it.take(240)},label={Text("Full-text expression")},singleLine=true)
                    OutlinedTextField(imageId,{imageId=it.trim().take(12)},label={Text("Image ID")},singleLine=true,isError=!validId)
                }
                if(!validId)Text("Choose a positive image ID.")
                if(semantic&&query.isBlank())Text("Enter a description before ranking.")
                if(dirty)Text("Changes not yet applied",style=MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton={Button(onClick={submit()},enabled=valid&&!busy){Text("Apply")}},
        dismissButton={TextButton(onClick={reset()}){Text("Reset all")}}
    )
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(query,{query=it.take(256)},modifier=Modifier.fillMaxWidth(),singleLine=true,
            label={Text(if(semantic)"Describe the artwork" else "Name, character, tag or keyword")})
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            Button(onClick={submit()},enabled=valid&&!busy){Text(if(semantic)"Rank" else "Search")}
            AssistChip(onClick={filters=true},label={Text(if(count==0)"Filters" else "Filters · $count")})
            TextButton(onClick={reset()}){Text("Reset")}
            if(!semantic)TextButton(onClick={onNavigate(AppDestination.SemanticSearch)}){Text("Semantic")}
        }
        if(semantic){
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                AssistChip(onClick={optionalPairModel=false},enabled=!busy,
                    label={Text(if(optionalPairModel)"E07 Writing" else "E07 Writing ✓")})
                AssistChip(onClick={optionalPairModel=true},enabled=!busy,
                    label={Text(if(optionalPairModel)"Optional local model ✓" else "Optional local model")})
            }
            Text(if(optionalPairModel)"Uses an installed text-pair reranker, not E07. No automatic download."
                else "Requires active qualified E07 entailment. Rank includes one independent replay.",
                style=MaterialTheme.typography.bodySmall)
        }
        if(!submitted){
            Text(if(semantic)"Compare indexed descriptions and observed labels. Use Find similar from an image to compare pixels."
                else "Search indexed artwork or apply filters to browse.",style=MaterialTheme.typography.bodyMedium)
            if(recent.isNotEmpty())LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                items(recent){term->AssistChip(onClick={query=term},label={Text(term,maxLines=1)})}
            }
        }else{
            if(applied["same_subject"]==true)Text("All tags on one observed subject",style=MaterialTheme.typography.bodySmall)
            if(dirty)Text("Unapplied changes · showing the previous search",style=MaterialTheme.typography.bodySmall)
            if(busy){
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if(!semantic&&state.searchLoadingMore)TextButton(onClick={vm.clearSearchResults()}){Text("Cancel")}
                if (semantic) Row(verticalAlignment=Alignment.CenterVertically) {
                    val compared = state.artworkCoverage["compared"]
                    val candidates = state.artworkCoverage["candidates"]
                    Text(if(compared!=null && candidates!=null)"Compared $compared of $candidates" else "Checking artwork…",
                        Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={vm.clearSearchResults()}){Text("Cancel")}
                }
            }
            if(error!=null){
                AsterionStatusNotice(error,isError=true)
                TextButton(onClick={vm.runAdvancedSearch(applied+("page" to 1))}){Text("Retry $scope")}
            }else if(feedback!=null){
                Text(feedback.label,style=MaterialTheme.typography.bodySmall)
                if(feedback.offerRecovery){
                    // These controls navigate or repeat the exact submitted
                    // query. They never start intake or submit a changed draft.
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())){
                        TextButton(onClick={vm.runAdvancedSearch(applied+("page" to 1))}){Text("Refresh results")}
                        if(LocalEmbeddedCore.current){
                            TextButton(onClick={onNavigate(AppDestination.Dashboard)}){Text("Library folders")}
                            TextButton(onClick={onNavigate(AppDestination.Automation)}){Text("Automation")}
                        }else TextButton(onClick={onNavigate(AppDestination.FolderBrowser)}){Text("Manage artwork folders")}
                    }
                }
                if(semantic&&!feedback.offerRecovery){
                    results.firstOrNull()?.get("semantic_route")?.let{Text(it.toString(),style=MaterialTheme.typography.bodySmall)}
                    state.artworkCoverage["candidates"]?.let{candidates->
                        Text("Ranked $candidates descriptions · showing ${results.size} best matches",
                            style=MaterialTheme.typography.bodySmall)
                    }
                }
                if(results.isNotEmpty()&&!semantic){
                    val perPage=(applied["page_size"] as? Number)?.toInt()?:100
                    val first=(state.artworkPage-1L)*perPage+1L
                    val last=first+results.size-1L
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("$first–$last of ${state.totalResults}",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                        if(state.totalResults>perPage){
                            fun go(delta:Int)=vm.runAdvancedSearch(applied+mapOf(
                                "page" to state.artworkPage+delta,"artwork_navigate" to true))
                            TextButton(enabled=!busy&&first>1L,onClick={go(-1)}){Text("Previous")}
                            TextButton(enabled=!busy&&last<state.totalResults,onClick={go(1)}){Text("Next")}
                        }
                    }
                }
            }
        }
        if(results.isNotEmpty()){
            LazyColumn(
                state=listState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(results,key={it.getValue("image_id")}) { item ->
                    val caption = artworkDisplayTitle(item)
                    val visual=ArtworkPreviewSources.fromImage(item)
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled=!busy&&stamp!=null) {
                                if(stamp!=null)clickScope.launch{
                                    if(vm.confirmArtworkView(stamp,listState.firstVisibleItemIndex,listState.firstVisibleItemScrollOffset)
                                        && lifecycle.currentState==Lifecycle.State.RESUMED)onOpenImage(item)
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (visual.preferred!=null) {
                                ImageTile(
                                    model = visual.preferred,
                                    fallbackModel = visual.original,
                                    artworkSource = visual.original,
                                    showRetry = true,
                                    contentDescription = caption,
                                    modifier = Modifier
                                        .width(92.dp)
                                        .height(72.dp),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if(!semantic)artworkOrderDetail(applied["sort_by"]?.toString(),item)?.let{fact->
                                    Text(fact,maxLines=2,overflow=TextOverflow.Ellipsis,
                                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                val medium = item["visual_medium"]?.toString().orEmpty()
                                if (medium.isNotBlank() && medium != "unknown") {
                                    Text(medium.replaceFirstChar(Char::uppercaseChar),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
        if(!LocalEmbeddedCore.current)Row{
            TextButton(onClick={onNavigate(AppDestination.Dashboard)}){Text("Dashboard")}
            TextButton(onClick={onNavigate(AppDestination.LibraryBrowser)}){Text("Library")}
        }
    }
}

@Composable
private fun SettingsScreen(
    state: AppUiState,
    onChooseFolder: () -> Unit,
    onAddFolder: () -> Unit,
    onAddTeraBoxLibraryRoot: (String) -> Unit,
    onSetFolderEnabled: (String, Boolean) -> Unit,
    onRemoveFolder: (String) -> Unit,
    onRescanFolder: (String) -> Unit,
    onRescanEnabledFolders: () -> Unit,
    onRebuildSearchIndex: () -> Unit,
    onOptimizeDatabase: () -> Unit,
    onMaintainThumbnailCache: (Int) -> Unit,
    onClearThumbnailCache: () -> Unit,
    onUpdateSetting: (String, String) -> Unit,
    onLoadSetting: (String, String) -> Unit,
    onRefresh: () -> Unit,
    onExportFusion: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    var showMaintenance by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("Settings", style = MaterialTheme.typography.headlineMedium)
        if(LocalEmbeddedCore.current){
            Text("Nexus settings",style=MaterialTheme.typography.titleMedium)
            Text("Gallery and Automation use the permanent indexed Library. E08 and its signed Knowledge are selected automatically.",
                style=MaterialTheme.typography.bodyMedium)
            TextButton(onClick=onRefresh){Text("Refresh application status")}
            state.lastActionMessage?.let { AsterionStatusNotice(it) }
            state.errorMessage?.let { AsterionStatusNotice(it,isError=true) }
            TextButton(onClick={onNavigate(AppDestination.Dashboard)}){Text("Back to Gallery")}
            return@Column
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Artwork library", style = MaterialTheme.typography.titleMedium)
                Text(
                    state.selectedLibraryUri.displayFolderLabel("No library selected"),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onChooseFolder) { Text("Choose library") }
                    TextButton(onClick = onAddFolder) { Text("Add folder") }
                    TextButton(onClick = onRescanEnabledFolders) { Text("Refresh artwork") }
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tags", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Create tags, find existing categories and organize your collection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { onNavigate(AppDestination.Tags) }) {
                    Text("Manage tags")
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Data & recovery", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Save a verified backup of your native Fusion library and taxonomy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onExportFusion) { Text("Export Fusion database") }
                state.errorMessage?.takeIf(String::isNotBlank)?.let {
                    AsterionStatusNotice(it, isError = true)
                }
                val export = state.lastMaintenanceResult.takeIf {
                    it["format"] == "sqlite" && it["exported"] == true
                }
                if (export != null) {
                    Text("Last backup verified", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        TextButton(onClick = { showMaintenance = !showMaintenance }) {
            Text(if (showMaintenance) "Hide maintenance" else "Advanced maintenance")
        }
        AnimatedVisibility(showMaintenance) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Library maintenance", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "These operations are normally handled automatically.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onRefresh) { Text("Refresh library status") }
                    TextButton(onClick = onRebuildSearchIndex) { Text("Repair search index") }
                    TextButton(onClick = onOptimizeDatabase) { Text("Optimize library") }
                    TextButton(onClick = { onNavigate(AppDestination.BulkOperations) }) { Text("Advanced file actions") }
                }
            }
        }
        state.lastActionMessage?.let { AsterionStatusNotice(it) }
        state.errorMessage?.let { AsterionStatusNotice(it, isError = true) }
        Button(onClick = { onNavigate(AppDestination.Dashboard) }) { Text("Back to gallery") }
    }
}

@Composable
private fun StatisticsScreen(
    state: AppUiState,
    onRefresh: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val imageStats = remember(state.images) { computeImageStats(state.images) }
    val scanStats = remember(state.scanRuns) { computeScanStats(state.scanRuns) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("Statistics", style = MaterialTheme.typography.headlineMedium)

        Button(onClick = onRefresh) {
            Text("Refresh Statistics")
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Health: ${state.health["status"] ?: state.health["healthy"] ?: "unknown"}")
                Text("Indexed images: ${state.stats["total_images"] ?: "unknown"}")
                Text("Folders: ${state.stats["total_folders"] ?: "unknown"}")
                Text("Loaded images: ${state.images.size} · tagged: ${imageStats.taggedImages}")
                Text("Average resolution: ${imageStats.avgResolution}")
                Text("Known original sizes: ${imageStats.storageUsedMb}")
                Text("Largest image: ${imageStats.largestImage}")
                Text("Smallest image: ${imageStats.smallestImage}")
                Text("Scan duration: ${scanStats.lastDuration}")
                Text("Last scan: ${scanStats.lastScan}")
                Text("Permanent previews: ${state.stats["thumbnail_committed"] ?: "unknown"}")
                Text("Previews remaining: ${state.stats["thumbnail_pending"] ?: "unknown"}")
                Text("Current scan status: ${state.scanStatus}")
                Text("Current scan discovered images: ${state.scanDiscoveredImages}")
            }
        }

        Text("Scan Statistics", style = MaterialTheme.typography.titleMedium)
        if (state.scanRuns.isEmpty()) {
            Text("No scan runs yet.")
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 4.dp),
            ) {
                items(state.scanRuns) { run ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("scan_id: ${run["scan_id"]}")
                            Text("folder: ${run["folder_uri"]?.toString().orEmpty().displayFolderLabel("(no folder)")}")
                            Text("status: ${run["status"]}")
                            Text("discovered_count: ${run["discovered_count"]} | skipped_count: ${run["skipped_count"]}")
                            Text("started_at_ms: ${run["started_at_ms"]}")
                            Text("completed_at_ms: ${run["completed_at_ms"]}")
                            val error = run["error_message"]?.toString().orEmpty()
                            if (error.isNotBlank()) {
                                Text("error_message: $error")
                            }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Library statistics", style = MaterialTheme.typography.titleMedium)
                state.stats.entries.take(10).forEach { entry ->
                    Text("${entry.key}: ${entry.value}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private data class ImageAggregateStats(
    val taggedImages: Int,
    val avgResolution: String,
    val storageUsedMb: String,
    val largestImage: String,
    val smallestImage: String,
)

private data class ScanAggregateStats(
    val lastDuration: String,
    val lastScan: String,
)

private fun computeImageStats(images: List<Map<String, Any>>): ImageAggregateStats {
    if (images.isEmpty()) {
        return ImageAggregateStats(0, "n/a", "n/a", "n/a", "n/a")
    }

    var tagged = 0
    var totalArea = 0.0
    var areaCount = 0
    var knownSizes = 0
    var totalSize = 0.0
    var largest: Pair<String, Long>? = null
    var smallest: Pair<String, Long>? = null

    for (image in images) {
        val metadata = image["metadata"] as? Map<*, *> ?: emptyMap<String, Any>()
        val tags = (metadata["tags"] as? List<*>) ?: emptyList<Any>()
        if (tags.isNotEmpty()) {
            tagged += 1
        }

        val width = metadata["width"].asIntNullable()
        val height = metadata["height"].asIntNullable()
        if (width != null && height != null && width > 0 && height > 0) {
            totalArea += width.toLong() * height.toLong()
            areaCount += 1
        }

        val size = (metadata["observed_bytes"]?:metadata["size_bytes"]).asLongNullable()?.takeIf{it>0} ?: continue
        totalSize += size
        knownSizes++
        val name = image["filename"]?.toString().orEmpty().ifBlank { "Unnamed artwork" }
        if (largest == null || size > largest!!.second) {
            largest = name to size
        }
        if (smallest == null || size < smallest!!.second) {
            smallest = name to size
        }
    }

    val avgResolution = if (areaCount == 0) {
        "n/a"
    } else {
        "%.2f MP · %d measured".format(totalArea / areaCount / 1_000_000.0,areaCount)
    }

    return ImageAggregateStats(
        taggedImages = tagged,
        avgResolution = avgResolution,
        storageUsedMb = if(knownSizes==0)"unknown" else "%.2f MiB · %d measured".format(totalSize / (1024.0 * 1024.0),knownSizes),
        largestImage = largest?.let { "${it.first} (${humanBytes(it.second)})" } ?: "n/a",
        smallestImage = smallest?.let { "${it.first} (${humanBytes(it.second)})" } ?: "n/a",
    )
}

private fun computeScanStats(scanRuns: List<Map<String, Any>>): ScanAggregateStats {
    val latest = scanRuns.firstOrNull()
    if (latest == null) {
        return ScanAggregateStats("n/a", "n/a")
    }

    val started = latest["started_at_ms"].asLongNullable() ?: 0L
    val completed = latest["completed_at_ms"].asLongNullable() ?: 0L
    val durationMs = if (completed > started && started > 0L) completed - started else 0L
    val durationSec = durationMs.toDouble() / 1000.0

    return ScanAggregateStats(
        lastDuration = if (durationMs > 0L) "${durationSec.roundToInt()} sec" else "n/a",
        lastScan = latest["started_at_ms"]?.toString() ?: "n/a",
    )
}

private fun artworkOrderDetail(sort:String?,item:Map<String,Any>):String?{
    val metadata=item["metadata"] as? Map<*,*>
    return when(sort){
        "date","date_modified"->(metadata?.get("modified_at_ms")?:metadata?.get("last_modified_ms"))
            .asLongNullable()?.takeIf{it>0}?.let{"Modified "+formatTimestamp(it)}?:"Modified date unknown"
        "date_captured"->metadata?.get("captured_local")?.let{"Camera clock $it"}?:"Capture date unknown"
        "resolution"->metadata?.get("resolution")?.let{"$it px"}?:"Dimensions unknown"
        "size"->(metadata?.get("observed_bytes")?:metadata?.get("size_bytes")).asLongNullable()
            ?.takeIf{it>0}?.let(::humanBytes)?:"Size unknown"
        "source"->metadata?.get("folder_name")?.toString()?.trim()?.takeIf{it.isNotEmpty()}?:"Folder unknown"
        else->null
    }
}

private fun Any?.asIntNullable(): Int? = when (this) {
    is Number -> this.toInt()
    is String -> this.toIntOrNull() ?: this.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toInt()
    else -> null
}

private fun Any?.asLongNullable(): Long? = when (this) {
    is Number -> this.toLong()
    is String -> this.toLongOrNull()
    else -> null
}

private fun humanBytes(value: Long): String {
    if (value <= 0L) {
        return "0 B"
    }
    val kb = 1024.0
    val mb = kb * 1024.0
    return when {
        value >= mb -> "%.2f MB".format(value / mb)
        value >= kb -> "%.1f KB".format(value / kb)
        else -> "$value B"
    }
}

@Composable
private fun ScanControlsCard(
    state: AppUiState,
    onStartScan: () -> Unit,
    onPauseScan: () -> Unit,
    onResumeScan: () -> Unit,
    onCancelScan: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AsterionProgressCard(
            title = "Library scan",
            progress = (state.scanProgress / 100.0).toFloat(),
            detail = "Stage: ${state.scanStatus.replace('_', ' ')} | Processed: ${state.scanDiscoveredImages} images | ${state.scanProgress.toInt()}% complete",
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStartScan, enabled = state.selectedLibraryUri.isNotBlank()) {
                    Text("Start")
                }
                Button(onClick = onPauseScan, enabled = state.scanStatus == "running") {
                    Text("Pause")
                }
                Button(onClick = onResumeScan, enabled = state.scanStatus == "paused") {
                    Text("Resume")
                }
                Button(
                    onClick = onCancelScan,
                    enabled = state.scanStatus in setOf("running", "paused", "queued", "in_progress"),
                ) {
                    Text("Cancel")
                }
            }
            }
        }
    }
}

@Composable
private fun MapListScreen(
    title: String,
    items: List<Map<String, Any>>,
    subtitle: String? = null,
    onNavigate: (AppDestination) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text(title, style = MaterialTheme.typography.headlineMedium)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle)
        }

        if (items.isEmpty()) {
            AsterionEmptyState(
                title = "Nothing to show yet",
                detail = "Add a library folder or run a scan to begin.",
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 4.dp),
            ) {
                items(items) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            item.entries.take(10).forEach { entry ->
                                Text("${entry.key}: ${entry.value}")
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) {
                Text("Dashboard")
            }
            Button(onClick = { onNavigate(AppDestination.Settings) }) {
                Text("Settings")
            }
        }
    }
}

/** Bounded folder selection and real covers from the active index.
 * Neither a current gallery window nor the dashboard's first fifty
 * folders are a membership/coverage inventory. */
@Composable
private fun ArtworkFolderList(modifier:Modifier,covers:Boolean,choose:(String)->Unit){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var query by rememberSaveable{mutableStateOf("")}
    var page by rememberSaveable{mutableStateOf(1)}
    var expected by rememberSaveable{mutableStateOf<String?>(null)}
    var reload by remember{mutableStateOf(0)}
    var current by remember(query,page,reload){mutableStateOf<ArtworkFolderPage?>(null)}
    var error by remember(query,page,reload){mutableStateOf<String?>(null)}
    val signal=remember(query,page,reload){android.os.CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    val scope=rememberCoroutineScope()
    val list=rememberSaveable(query,page,saver=LazyListState.Saver){LazyListState()}
    LaunchedEffect(lifecycle,query,page,reload){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            try{
                error=null
                if(query.isNotBlank())delay(180)
                val result=withContext(Dispatchers.IO){
                    StandaloneRuntime.artworkFolders(query,page,expected,covers,signal)
                }
                current=result
                expected=result.stamp
                kotlinx.coroutines.awaitCancellation()
            }catch(cancelled:kotlinx.coroutines.CancellationException){
                throw cancelled
            }catch(_:Exception){
                current=null
                error="Folders changed or could not be read."
            }finally{current=null}
        }
    }
    fun refresh(){expected=null;page=1;reload++}
    fun move(delta:Int){page+=delta}
    Column(modifier,verticalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(query,{value->
            if(value.length<=180&&value!=query){query=value;expected=null;page=1}
        },label={Text("Find a folder")},singleLine=true,modifier=Modifier.fillMaxWidth())
        val view=current
        when{
            error!=null->{
                Text(error.orEmpty(),style=MaterialTheme.typography.bodyMedium)
                TextButton(onClick=::refresh){Text("Refresh folders")}
            }
            view==null->LinearProgressIndicator(Modifier.fillMaxWidth())
            view.rows.isEmpty()->Text(if(query.isBlank())"No connected artwork folders." else "No matching folders.")
            else->{
                if(page>1||view.hasNext)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(enabled=page>1,onClick={move(-1)}){Text("Previous")}
                    Text("Page $page",style=MaterialTheme.typography.bodySmall)
                    TextButton(enabled=view.hasNext,onClick={move(1)}){Text("Next")}
                }
                LazyColumn(Modifier.weight(1f),state=list,verticalArrangement=Arrangement.spacedBy(5.dp)){
                    items(view.rows,key={it.uri}){row->
                        Card(Modifier.fillMaxWidth().clickable{
                            scope.launch{
                                val valid=withContext(Dispatchers.IO){
                                    runCatching{StandaloneRuntime.artworkViewStamp()==view.stamp}.getOrDefault(false)
                                }
                                if(signal.isCanceled||current!==view||lifecycle.currentState!=Lifecycle.State.RESUMED)return@launch
                                if(valid)choose(row.uri)
                                else{current=null;error="Folders changed. Refresh before choosing."}
                            }
                        }){
                            Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                if(covers&&row.original!=null)ImageTile(
                                    model=row.preview?:row.original,fallbackModel=row.original,artworkSource=row.original,
                                    contentDescription=row.label,modifier=Modifier.size(76.dp),contentScale=ContentScale.Fit,
                                    preferPreview=true,showRetry=true)
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                    Text(row.label,style=MaterialTheme.typography.titleMedium,
                                        maxLines=2,overflow=TextOverflow.Ellipsis)
                                    Text(if(row.count==1)"1 indexed image" else "${row.count} indexed images",
                                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionsScreen(
    state: AppUiState,
    onOpenCollection: (String, Int) -> Unit,
    onOpenArtwork: (Map<String, Any>) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    val picker=rememberSaveableStateHolder()
    var selectedFolderUri by rememberSaveable { mutableStateOf("") }
    val selectedName = FolderUriUtils.registeredName(selectedFolderUri)
    val collectionGridState = rememberLazyStaggeredGridState()
    LaunchedEffect(selectedFolderUri){
        if(selectedFolderUri.isNotBlank()&&selectedFolderUri!=state.collectionUri)
            onOpenCollection(selectedFolderUri,0)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (selectedFolderUri.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = { selectedFolderUri = "" }) { Text("Collections") }
                Text(
                    selectedName,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                if(state.collectionUri!=selectedFolderUri||state.collectionLoading&&state.collectionItems.isEmpty())"Opening collection"
                else if(state.collectionItems.isNotEmpty()&&state.folderWindow!=null)
                    "${state.folderWindow.offset+1}–${state.folderWindow.extent} of ${state.folderWindow.total} images"
                else if(state.collectionError!=null)"Collection unavailable" else "${state.collectionTotal} images",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if ((state.collectionLoading && state.collectionItems.isEmpty()) ||
                state.collectionUri != selectedFolderUri) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (state.collectionError != null && state.collectionItems.isEmpty()) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.collectionError, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { onOpenCollection(selectedFolderUri,0) }) {
                            Text("Retry")
                        }
                    }
                }
            } else if (state.collectionItems.isEmpty()) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text("This collection has no visible artwork.")
                }
            } else {
                ArtworkWindowGrid(state.collectionItems,state.folderWindow,collectionGridState,2,
                    Modifier.weight(1f).fillMaxWidth(),!state.collectionLoading&&state.collectionError==null,
                    {onOpenCollection(selectedFolderUri,0)},{page->onOpenCollection(selectedFolderUri,page)},onOpenArtwork)
            }
            if (state.collectionLoading && state.collectionItems.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
            if (state.collectionError != null && state.collectionItems.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("More artwork could not be loaded.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onOpenCollection(selectedFolderUri,0) }) {
                        Text("Retry")
                    }
                }
            }
        } else {
            Text("Collections", style = MaterialTheme.typography.titleLarge)
            Text(
                "Browse your connected folders as collections. Originals remain in place.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            picker.SaveableStateProvider("connected-folders"){
                ArtworkFolderList(Modifier.weight(1f).fillMaxWidth(),true){uri->
                    selectedFolderUri=uri
                    onOpenCollection(uri,0)
                }
            }
            TextButton(onClick = { onNavigate(AppDestination.Settings) }) {
                Text("Manage artwork folders")
            }
        }
    }
}

@Composable
private fun TagScreen(
    state: AppUiState,
    onSuggest: (String) -> Unit,
    onAdd: (String, String) -> Unit,
    onRename: (String, String) -> Unit,
    onAlias: (String, String) -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var selectedFamily by rememberSaveable { mutableStateOf("") }
    var editingTagId by rememberSaveable { mutableStateOf("") }
    var editingLabel by rememberSaveable { mutableStateOf("") }
    var editedName by rememberSaveable { mutableStateOf("") }
    val preparation by StandaloneRuntime.tagPreparation.collectAsState()
    LaunchedEffect(name, preparation) {
        if (!preparation.ready) {
            selectedFamily = ""
            editingTagId = ""
        } else {
            if (name.isNotEmpty()) delay(180)
            onSuggest(name)
        }
    }
    val current = preparation.ready && state.tagEditorGeneration == preparation.generation &&
        state.tagEditorQuery == name
    val families = if (current) state.tagEditorFamilies else emptyList()
    val matches = if (current) state.tagEditorMatches else emptyList()
    val selected = families.firstOrNull { it["code"] == selectedFamily }
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("Tags", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Create and organize tags directly in your library.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it.take(100)
                selectedFamily = ""
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("New tag name") },
            placeholder = { Text("e.g. Wavy hair") },
        )
        if (!preparation.ready) {
            AsterionStatusNotice(preparation.message, isError = preparation.blocked)
            if (preparation.blocked) {
                Button(onClick = { StandaloneRuntime.retryTagPreparation() }) {
                    Text("Retry category preparation")
                }
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        } else if (state.tagEditorFailure != null && state.tagEditorQuery == name) {
            AsterionStatusNotice(state.tagEditorFailure, isError = true)
            Button(onClick = { onSuggest(name) }) { Text("Read categories again") }
        } else if (!current) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                item {
                    if (matches.isNotEmpty() && name.isNotBlank()) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("Existing matches", style = MaterialTheme.typography.titleSmall)
                                matches.forEach { tag ->
                                    Text(
                                        tag["name"].toString() + " · " + tag["category"].toString() + " · Edit",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            editingTagId = tag["id"]?.toString().orEmpty()
                                            editingLabel = tag["name"]?.toString().orEmpty()
                                            editedName = editingLabel
                                        }.padding(vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        if (name.isBlank()) "Available categories" else "Suggested categories",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                items(families, key = { it["code"].toString() }) { family ->
                    val code = family["code"]?.toString().orEmpty()
                    val display = family["name"]?.toString().orEmpty().ifBlank { code }
                    val count = (family["count"] as? Number)?.toInt() ?: 0
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { selectedFamily = code },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(display, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    count.toString() + " available tags",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (selectedFamily == code) {
                                Text("Selected", color = MaterialTheme.colorScheme.primary)
                            } else {
                                Text("Choose", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        if (selected != null) {
            Text(
                "Category: " + selected["name"].toString(),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        state.tagEditorMessage?.takeIf(String::isNotBlank)?.let {
            AsterionStatusNotice(it)
        }
        Button(
            onClick = { onAdd(name.trim(), selectedFamily) },
            enabled = current && name.trim().length >= 2 && selected != null &&
                matches.none {
                    it["family"] == selectedFamily &&
                        it["name"]?.toString()?.equals(name.trim(), ignoreCase = true) == true
                },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Add tag")
        }
        TextButton(onClick = { onNavigate(AppDestination.LibraryBrowser) }) {
            Text("Back to gallery")
        }
    }
    if (editingTagId.isNotBlank() && matches.any { it["id"] == editingTagId }) {
        AlertDialog(
            onDismissRequest = { editingTagId = "" },
            title = { Text("Edit " + editingLabel) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Rename or add an alias. The original tag ID and every existing image assignment remain unchanged.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = editedName,
                        onValueChange = { editedName = it.take(100) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Name or alias") },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = editedName.trim().length >= 2,
                    onClick = {
                        onRename(editingTagId, editedName.trim())
                        editingTagId = ""
                    },
                ) { Text("Rename") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        enabled = editedName.trim().length >= 2,
                        onClick = {
                            onAlias(editingTagId, editedName.trim())
                            editingTagId = ""
                        },
                    ) { Text("Add alias") }
                    TextButton(onClick = { editingTagId = "" }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun AsterionAboutScreen(onNavigate: (AppDestination) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        Image(
            painter = painterResource(R.drawable.asterioncore_logo),
            contentDescription = "AsterionCore logo",
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp),
            contentScale = ContentScale.Fit,
        )
        if(!LocalEmbeddedCore.current)Text("AsterionCore", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Illustration intelligence, organized.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Android standalone edition", style = MaterialTheme.typography.titleMedium)
                Text("Version 2.0.0", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Button(onClick = { onNavigate(AppDestination.Dashboard) }) {
            Text("Open Dashboard")
        }
    }
}

@Composable
private fun FileManagerScreen(
    state: AppUiState,
    onPreview: (Map<String, Any>) -> Unit,
    onExecute: (Map<String, Any>) -> Unit,
    onUndo: () -> Unit,
    onClear: () -> Unit,
    onNavigate: (AppDestination) -> Unit,
) {
    var action by rememberSaveable { mutableStateOf("batch_move") }
    var selectedImageIds by rememberSaveable { mutableStateOf(setOf<Int>()) }
    var selectedFolderUri by rememberSaveable { mutableStateOf("") }
    var targetFolderUri by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var pattern by rememberSaveable { mutableStateOf("renamed_{n}") }
    var folderName by rememberSaveable { mutableStateOf("") }
    var conflictMode by rememberSaveable { mutableStateOf("rename") }
    var actionMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var targetFolderMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var conflictMenuExpanded by rememberSaveable { mutableStateOf(false) }

    val actionOptions = listOf(
        "rename_image" to "Rename Image",
        "batch_rename_images" to "Batch Rename Images",
        "rename_folder" to "Rename Folder",
        "create_folder" to "Create Folder",
        "delete_folder" to "Delete Folder",
        "delete_images" to "Delete Images",
        "move_images" to "Move Images",
        "copy_images" to "Copy Images",
        "batch_move" to "Batch Move",
        "batch_copy" to "Batch Copy",
        "batch_delete" to "Batch Delete",
    )

    val folderRows = state.libraryFolders
        .sortedBy { it["folder_uri"]?.toString().orEmpty() }
    val imageRows = state.images
    val selectedFolder = selectedFolderUri.ifBlank { null }
    val shownImages = if (selectedFolder == null) {
        imageRows
    } else {
        imageRows.filter { it.folderUriValue() == selectedFolder }
    }

    val selectedIdsCsv = selectedImageIds.joinToString(",")
    val targetFolder = when {
        targetFolderUri.isNotBlank() -> targetFolderUri
        selectedFolder != null -> selectedFolder
        else -> ""
    }

    val needsImageSelection = action in setOf(
        "rename_image",
        "batch_rename_images",
        "delete_images",
        "batch_delete",
        "move_images",
        "copy_images",
        "batch_move",
        "batch_copy",
    )
    val needsSingleImage = action == "rename_image"
    val needsFolderSelection = action in setOf("rename_folder", "delete_folder")
    val needsTargetFolder = action in setOf("create_folder", "move_images", "copy_images", "batch_move", "batch_copy")
    val needsFolderName = action in setOf("create_folder", "rename_folder")
    val needsImageName = action == "rename_image"
    val needsPattern = action == "batch_rename_images"

    val validationMessage = when {
        needsSingleImage && selectedImageIds.size != 1 -> "Select exactly one image for Rename Image."
        needsImageSelection && selectedImageIds.isEmpty() -> "Select one or more images."
        needsFolderSelection && selectedFolder == null -> "Select a folder in the left panel."
        needsTargetFolder && targetFolder.isBlank() -> "Select a target folder."
        needsImageName && name.isBlank() -> "Image new name is required."
        needsPattern && pattern.isBlank() -> "Batch rename pattern is required."
        needsFolderName && folderName.isBlank() -> "Folder name is required."
        else -> null
    }

    val isCompactLayout = LocalConfiguration.current.screenWidthDp < 840
    val panelRowModifier = if (isCompactLayout) {
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    } else {
        Modifier.fillMaxWidth()
    }

    fun buildPayload(): Map<String, Any> {
        val payload = mutableMapOf<String, Any>(
            "action" to action,
            "conflict_mode" to conflictMode,
        )
        if (needsImageSelection && selectedIdsCsv.isNotBlank()) payload["image_ids"] = selectedIdsCsv
        if (action in setOf("rename_folder", "delete_folder") && selectedFolder != null) payload["source_folder_uri"] = selectedFolder
        if (needsTargetFolder && targetFolder.isNotBlank()) payload["target_folder_uri"] = targetFolder
        if (needsImageName && name.isNotBlank()) payload["name"] = name.trim()
        if (needsPattern && pattern.isNotBlank()) payload["pattern"] = pattern.trim()
        if (needsFolderName && folderName.isNotBlank()) payload["folder_name"] = folderName.trim()
        return payload
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if(!LocalEmbeddedCore.current)Text("File Manager", style = MaterialTheme.typography.headlineMedium)
        Text("Select folders and images, then run SAF file operations from the right panel.")

        Row(
            modifier = Modifier
                .weight(1f)
                .then(panelRowModifier),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(
                modifier = if (isCompactLayout) {
                    Modifier.width(280.dp).fillMaxHeight()
                } else {
                    Modifier.weight(0.26f).fillMaxHeight()
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Folders", style = MaterialTheme.typography.titleMedium)
                    Button(
                        onClick = { selectedFolderUri = "" },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (selectedFolder == null) "All Folders Selected" else "Clear Folder Selection")
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(folderRows) { folder ->
                            val folderUri = folder["folder_uri"]?.toString().orEmpty()
                            val selected = folderUri == selectedFolder
                            val depth = folderUri.split('/').count { it.isNotBlank() }.coerceAtMost(5)
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = ((depth - 1).coerceAtLeast(0) * 6).dp)
                                    .clickable {
                                        selectedFolderUri = if (selected) "" else folderUri
                                        if (targetFolderUri.isBlank()) {
                                            targetFolderUri = folderUri
                                        }
                                    },
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text(
                                        if (selected) "[Selected] ${folderLabelFromUri(folderUri)}" else folderLabelFromUri(folderUri),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(folderUri, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            Card(
                modifier = if (isCompactLayout) {
                    Modifier.width(420.dp).fillMaxHeight()
                } else {
                    Modifier.weight(0.44f).fillMaxHeight()
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Images", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Selected ${selectedImageIds.size} image(s)${if (selectedFolder != null) " in ${folderLabelFromUri(selectedFolder)}" else ""}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = {
                                selectedImageIds = shownImages.mapNotNull { it.imageId() }.toSet()
                            },
                            label = { Text("Select Visible") },
                        )
                        AssistChip(
                            onClick = { selectedImageIds = emptySet() },
                            label = { Text("Clear Selection") },
                        )
                    }

                    if (shownImages.isEmpty()) {
                        Text("No images for current folder selection.")
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 132.dp),
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 8.dp),
                        ) {
                            items(items = shownImages, key = { item -> item.imageId() ?: item["uri"].toString() }) { item ->
                                val id = item.imageId()
                                val selected = id != null && selectedImageIds.contains(id)
                                val title = artworkDisplayTitle(item)
                                val thumbnailUrl = item["thumbnail_url"]?.toString()?.takeIf { it.isNotBlank() }
                                    ?: item["file_url"]?.toString()?.takeIf { it.isNotBlank() }
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (id != null) {
                                                selectedImageIds = if (selected) {
                                                    selectedImageIds - id
                                                } else {
                                                    selectedImageIds + id
                                                }
                                            }
                                        },
                                ) {
                                    Column(
                                        modifier = Modifier.padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (!thumbnailUrl.isNullOrBlank()) {
                                            ImageTile(
                                                model = thumbnailUrl,
                                                contentDescription = title,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(96.dp),
                                                contentScale = ContentScale.Crop,
                                            )
                                        }
                                        Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("ID ${id ?: 0}", style = MaterialTheme.typography.bodySmall)
                                        if (selected) {
                                            Text("Selected", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Card(
                modifier = if (isCompactLayout) {
                    Modifier.width(300.dp).fillMaxHeight()
                } else {
                    Modifier.weight(0.30f).fillMaxHeight()
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Operations", style = MaterialTheme.typography.titleMedium)
                    Box {
                        Button(onClick = { actionMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(actionOptions.firstOrNull { it.first == action }?.second ?: action)
                        }
                        DropdownMenu(expanded = actionMenuExpanded, onDismissRequest = { actionMenuExpanded = false }) {
                            actionOptions.forEach { (value, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        action = value
                                        actionMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }

                    if (needsTargetFolder) {
                        Box {
                            Button(onClick = { targetFolderMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    if (targetFolder.isBlank()) {
                                        "Select Target Folder"
                                    } else {
                                        "Target: ${folderLabelFromUri(targetFolder)}"
                                    },
                                )
                            }
                            DropdownMenu(expanded = targetFolderMenuExpanded, onDismissRequest = { targetFolderMenuExpanded = false }) {
                                folderRows.forEach { folder ->
                                    val folderUri = folder["folder_uri"]?.toString().orEmpty()
                                    DropdownMenuItem(
                                        text = { Text(folderLabelFromUri(folderUri)) },
                                        onClick = {
                                            targetFolderUri = folderUri
                                            targetFolderMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (needsImageName) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Image new name") },
                        )
                    }
                    if (needsPattern) {
                        OutlinedTextField(
                            value = pattern,
                            onValueChange = { pattern = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Batch rename pattern") },
                        )
                    }
                    if (needsFolderName) {
                        OutlinedTextField(
                            value = folderName,
                            onValueChange = { folderName = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = {
                                Text(
                                    if (action == "rename_folder") "Folder new name" else "Folder name",
                                )
                            },
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Conflict")
                        Box {
                            Button(onClick = { conflictMenuExpanded = true }) {
                                Text(
                                    when (conflictMode) {
                                        "overwrite" -> "Overwrite"
                                        "skip" -> "Skip"
                                        else -> "Keep both"
                                    },
                                )
                            }
                            DropdownMenu(expanded = conflictMenuExpanded, onDismissRequest = { conflictMenuExpanded = false }) {
                                listOf(
                                    "rename" to "Keep both",
                                    "overwrite" to "Overwrite",
                                    "skip" to "Skip",
                                ).forEach { (mode, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            conflictMode = mode
                                            conflictMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (validationMessage != null) {
                        Text(validationMessage, style = MaterialTheme.typography.bodySmall)
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Button(
                            onClick = { onPreview(buildPayload()) },
                            enabled = validationMessage == null && !state.fileOperationRunning,
                        ) { Text("Preview") }
                        Button(
                            onClick = { onExecute(buildPayload()) },
                            enabled = validationMessage == null && !state.fileOperationRunning,
                        ) { Text("Execute") }
                        Button(onClick = onUndo, enabled = state.fileOperationUndoAvailable && !state.fileOperationRunning) { Text("Undo") }
                        Button(onClick = onClear) { Text("Clear") }
                    }

                    LinearProgressIndicator(
                        progress = { state.fileOperationProgress.toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("${(state.fileOperationProgress * 100.0).toInt()}%")

                    if (state.fileOperationPreview.isNotEmpty()) {
                        Text("Pending", style = MaterialTheme.typography.titleMedium)
                        LazyColumn(modifier = Modifier.heightIn(max = 140.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(state.fileOperationPreview) { row ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("#${row["index"]} ${row["action"]}")
                                        Text("id=${row["image_id"]} conflict=${row["conflict"]}")
                                    }
                                }
                            }
                        }
                    }

                    if (state.fileOperationResults.isNotEmpty()) {
                        Text("Results", style = MaterialTheme.typography.titleMedium)
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(state.fileOperationResults) { row ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("${if (row["ok"] == true) "PASS" else "FAIL"} ${row["action"]}")
                                        row.entries.take(5).forEach { (k, v) ->
                                            Text("$k=$v", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.lastActionMessage != null) {
            Text(state.lastActionMessage)
        }
        if (state.errorMessage != null) {
            Text("Error: ${state.errorMessage}")
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { onNavigate(AppDestination.LibraryBrowser) }) { Text(if (LocalEmbeddedCore.current) "Indexed artwork" else "Library") }
            Button(onClick = { onNavigate(AppDestination.FolderBrowser) }) { Text(if (LocalEmbeddedCore.current) "Manage artwork folders" else "Folder Browser") }
            Button(onClick = { onNavigate(AppDestination.Dashboard) }) { Text(if (LocalEmbeddedCore.current) "Library folders" else "Dashboard") }
        }
    }
}

private fun Map<String, Any>.imageId(): Int? {
    val primary = this["image_id"].asIntNullable() ?: this["id"].asIntNullable()
    if (primary != null && primary > 0) {
        return primary
    }
    val metadata = this["metadata"] as? Map<*, *> ?: return null
    val nested = metadata["image_id"].asIntNullable() ?: metadata["id"].asIntNullable()
    return nested?.takeIf { it > 0 }
}

/**
 * Qwen candidates are suggestions only. This parser NEVER allocates a new ID
 * or implies a classifier confidence; accepted changes go through the normal
 * explicit manual correction path.
 */
private fun reviewSubjectTagIds(payloadJson: String, subjectIndex: Int?): Set<String>? {
    if (subjectIndex == null) return null
    return runCatching {
        val subjects = org.json.JSONObject(payloadJson).optJSONArray("subjects")
            ?: return@runCatching emptySet<String>()
        for (index in 0 until subjects.length()) {
            val row = subjects.optJSONObject(index) ?: continue
            if (row.optInt("subject_index", index) != subjectIndex) continue
            val observations = row.optJSONObject("observations")
                ?: return@runCatching emptySet<String>()
            return@runCatching observations.keys().asSequence().toSet()
        }
        emptySet<String>()
    }.getOrDefault(emptySet())
}

/** Canonical SA→SP suggestions for the selected subject in Review. */
private fun reviewSpeciesCandidates(
    payloadJson: String, subjectIndex: Int?,
): List<Map<String, String>> {
    if (subjectIndex == null) return emptyList()
    return runCatching {
        val subjects = org.json.JSONObject(payloadJson)
            .optJSONArray("species_candidates_by_subject")
            ?: return@runCatching emptyList()
        for (index in 0 until subjects.length()) {
            val subject = subjects.optJSONObject(index) ?: continue
            if (subject.optInt("subject_index", -1) != subjectIndex) continue
            val candidates = subject.optJSONArray("candidates")
                ?: return@runCatching emptyList()
            return@runCatching buildList {
                for (i in 0 until minOf(6, candidates.length())) {
                    val candidate = candidates.optJSONObject(i) ?: continue
                    val id = candidate.optString("species_id").trim()
                    if (!Regex("^SP[0-9]{2,}(?:-[0-9]+)*$").matches(id)) continue
                    val linked = candidate.optJSONArray("supporting_sa_ids")
                        ?: org.json.JSONArray()
                    add(mapOf("species_id" to id,
                        "trait_ids" to (0 until linked.length())
                            .map { linked.optString(it) }.joinToString(",")))
                }
            }
        }
        emptyList<Map<String, String>>()
    }.getOrDefault(emptyList())
}

private fun reviewQwenVisualSuggestions(payloadJson: String): List<Map<String, String>> {
    return runCatching {
        val values = org.json.JSONObject(payloadJson).optJSONArray("candidate_tags")
            ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until minOf(values.length(), 40)) {
                val row = values.optJSONObject(i) ?: continue
                if (row.optString("source") != "qwen_unverified") continue
                val id = row.optString("tag_id").trim().uppercase()
                if (!Regex("^[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*$").matches(id)) continue
                val scope = row.optString("scope")
                if (scope != "image" && (scope != "subject" || row.optInt("subject_index", -1) < 0)) continue
                add(mapOf(
                    "tag_id" to id,
                    "tag_name" to row.optString("tag_name").take(100),
                    "scope" to row.optString("scope"),
                    "subject_index" to row.optInt("subject_index", -1).toString(),
                ))
            }
        }.distinctBy { Triple(it["tag_id"], it["scope"], it["subject_index"]) }
    }.getOrDefault(emptyList())
}

private data class ReviewIdentityCandidate(
    val subjectIndex: Int, val id: String, val name: String, val series: String,
    val confidence: Double?, val attributeScore: Double?, val visualScore: Double?, val requiresReview: Boolean,
)

private fun org.json.JSONObject.reviewRecordedScore(key: String): Double? =
    optDouble(key, Double.NaN).takeIf { it.isFinite() && it in 0.0..1.0 }

private fun reviewIdentityCandidates(payloadJson: String, selectedSubjectIndex: Int?): List<ReviewIdentityCandidate> =
    runCatching {
        val payload=org.json.JSONObject(payloadJson)
        val native=payload.optString("native_recognition").takeIf{it.isNotBlank()}?.let{org.json.JSONObject(it)}
        if(native!=null){
            if(native.optJSONObject("invariantPartitionGroups")!=null&&!native.has("nativeSubjectSlots"))
                return@runCatching emptyList()
            val subjects=native.optJSONArray("subjects")?:return@runCatching emptyList()
            return@runCatching buildList {
                for(i in 0 until subjects.length()){
                    if(selectedSubjectIndex!=null&&i!=selectedSubjectIndex||selectedSubjectIndex==null&&subjects.length()!=1)continue
                    val members=subjects.optJSONObject(i)?.optJSONArray("members")?:continue
                    for(j in 0 until members.length()){
                        val member=members.getJSONObject(j)
                        val best=member.optJSONObject("rankSummary")?.optJSONObject("best")
                        val witness=member.optJSONObject("alternateViewReview")
                        for(candidate in listOfNotNull(best,member.optJSONObject("rankSummary")?.optJSONObject("runner"),witness)){
                            val id=candidate.optString("identity").takeIf{it.matches(Regex("CH[0-9]+"))}?:continue
                            add(ReviewIdentityCandidate(i,id,candidate.optString("canonicalName").ifBlank{id},
                                candidate.optString("seriesCode"),candidate.reviewRecordedScore("probability"),null,null,true))
                        }
                    }
                }
            }.distinctBy{it.subjectIndex to it.id}
        }
        val subjects = payload.optJSONArray("subjects") ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until subjects.length()) {
                val subject = subjects.optJSONObject(i) ?: continue
                val subjectIndex = subject.optInt("subject_index", -1)
                if (subjectIndex < 0 || (selectedSubjectIndex != null && subjectIndex != selectedSubjectIndex)) continue
                if (selectedSubjectIndex == null && subjects.length() != 1) continue
                val candidates = subject.optJSONArray("candidates") ?: continue
                for (j in 0 until minOf(candidates.length(), 12)) {
                    val candidate = candidates.optJSONObject(j) ?: continue
                    val id = candidate.optString("character_id").trim()
                    if (id.isBlank()) continue
                    add(ReviewIdentityCandidate(subjectIndex, id, candidate.optString("canonical_name").ifBlank { id },
                        candidate.optString("series_code"), candidate.reviewRecordedScore("confidence"),
                        candidate.reviewRecordedScore("attribute_score"), candidate.reviewRecordedScore("visual_score"),
                        candidate.optBoolean("canonical_review_required", false)))
                }
            }
        }.distinctBy { it.subjectIndex to it.id }
    }.getOrDefault(emptyList())

private data class NativeOwnerReviewField(val index:Int?,val family:String,val detail:String,
                                         val terms:List<Pair<String,String>>,val uncertain:Boolean)
/** Read actual native characterization records. Scores remain labelled as
 * recorded support, not inferred personal or identity confidence. */
private fun nativeOwnerReviewFields(raw:String,index:Int?):List<NativeOwnerReviewField> = runCatching{
    val body=org.json.JSONObject(raw)
    if(body.optString("schema")!="nexus.core-native-recognition/1")return@runCatching emptyList()
    val accepted=body.optJSONArray("acceptedTags")
    val names=(0 until (accepted?.length()?:0)).mapNotNull{accepted!!.optJSONObject(it)}
        .associate{it.optString("term") to it.optString("name")}
    buildList{
        fun fields(traversal:org.json.JSONObject?,subject:Int?){
            val rows=traversal?.optJSONArray("rows")?:return
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val family=row.getString("family")
                if(family in setOf("CH","SE"))continue
                val observation=row.optJSONObject("observation")?:continue
                val values=observation.optJSONArray("values")
                val terms=buildList{
                    for(j in 0 until (values?.length()?:0)){
                        val term=values!!.optString(j)
                        if(term.startsWith(family)&&term.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*")))add(term)
                    }
                }.distinct()
                val labels=listOf(observation.optString("status"),observation.optString("visibility"),observation.optString("applicability"))
                    .filter(String::isNotBlank).map{it.replace('-',' ')}
                val reason=observation.optString("reason").takeIf{it.isNotBlank()}
                val support=observation.optJSONObject("support")?.reviewRecordedScore("probability")
                val detail=(labels+listOfNotNull(reason,support?.let{"recorded support "+String.format(java.util.Locale.ROOT,"%.1f%%",it*100)}))
                    .distinct().joinToString(" · ")
                val uncertain=observation.optString("status")!="accepted"||
                    observation.optString("visibility")!="visible"||observation.optString("applicability")!="applicable"
                add(NativeOwnerReviewField(subject,family,detail,terms.map{it to names[it].orEmpty().ifBlank{it}},uncertain))
            }
        }
        fields(body.optJSONObject("scene"),null)
        val slots=body.optJSONArray("nativeSubjectSlots")
        if(index!=null&&slots?.optJSONObject(index)?.optInt("subjectIndex",-1)==index){
            val members=body.optJSONArray("subjects")?.optJSONObject(index)?.optJSONArray("members")
            for(i in 0 until (members?.length()?:0))fields(members!!.getJSONObject(i).optJSONObject("characterization"),index)
        }
    }.distinct()
}.getOrDefault(emptyList())

private data class ReviewDeferredImageTag(val id: String, val name: String, val score: Double?, val reason: String)
private fun reviewDeferredImageTags(raw: String): List<ReviewDeferredImageTag> =
    runCatching {
        val tags = org.json.JSONArray(raw)
        buildList {
            for (i in 0 until minOf(tags.length(), 20)) {
                val tag = tags.optJSONObject(i) ?: continue
                val id = tag.optString("tag").trim().uppercase()
                if (!Regex("[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*").matches(id)) continue
                add(ReviewDeferredImageTag(id, tag.optString("name"), tag.reviewRecordedScore("score"), tag.optString("reason")))
            }
        }.distinctBy { it.id }
    }.getOrDefault(emptyList())

private fun reviewCandidateSummary(payloadJson: String): String {
    if (payloadJson.isBlank()) return ""
    return runCatching {
        val root = org.json.JSONObject(payloadJson)
        val subjects = root.optJSONArray("subjects") ?: return@runCatching ""
        buildList {
            for (subjectIndex in 0 until subjects.length()) {
                val subject = subjects.optJSONObject(subjectIndex) ?: continue
                val candidates = subject.optJSONArray("candidates") ?: continue
                val top = buildList {
                    for (candidateIndex in 0 until minOf(candidates.length(), 3)) {
                        val candidate = candidates.optJSONObject(candidateIndex) ?: continue
                        val name = candidate.optString("canonical_name").ifBlank { candidate.optString("character_id") }
                        val confidence = candidate.optDouble("confidence", 0.0)
                        if (name.isNotBlank()) add(name + " " + "%.0f%%".format(confidence * 100.0))
                    }
                }
                if (top.isNotEmpty()) add("Subject " + (subjectIndex + 1) + ": " + top.joinToString(", "))
            }
        }.joinToString(" • ")
    }.getOrDefault("")
}

private fun Map<String, Any>.reviewItemId(): String = this["id"]?.toString()
    ?: this["item_id"]?.toString()
    ?: this["path"]?.toString()
    ?: hashCode().toString()

private fun Map<String, Any>.folderUriValue(): String {
    val raw = this["folder_uri"]?.toString().orEmpty()
    if (raw.isNotBlank()) {
        return raw
    }
    return this["parent_uri"]?.toString().orEmpty()
}

private fun folderLabelFromUri(uri: String): String {
    return uri.displayFolderLabel("(none)")
}

private fun String.displayFolderLabel(emptyLabel: String): String = FolderUriUtils.displayName(this).ifBlank { emptyLabel }

private fun metadataRows(selected: Map<String, Any>): List<String> {
    val lines = mutableListOf<String>()
    val metadata = selected["metadata"] as? Map<*, *> ?: emptyMap<String, Any>()
    val tags = when (val nested = metadata["tags"]) {
        is List<*> -> nested.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
        is String -> nested.split('|').map { it.trim() }.filter { it.isNotBlank() }
        else -> emptyList()
    }
    lines += "Filename: ${selected["filename"]?.toString().orEmpty().ifBlank { "n/a" }}"
    lines += "Image ID: ${selected["image_id"] ?: "n/a"}"
    lines += "Width: ${metadata["width"] ?: "n/a"}"
    lines += "Height: ${metadata["height"] ?: "n/a"}"
    lines += "Resolution: ${metadata["resolution"] ?: "n/a"}"
    lines += "Aspect ratio: ${metadata["aspect_ratio"] ?: "n/a"}"
    lines += "Orientation: ${metadata["orientation"] ?: "n/a"}"
    lines += "Extension: ${selected["format"] ?: metadata["format"] ?: "n/a"}"
    lines += "File size: "+artworkOrderDetail("size",selected)
    lines += "Captured (camera clock): ${metadata["captured_local"]?:"unknown"}"
    lines += "Modified date: ${formatTimestamp(metadata["modified_at_ms"] ?: metadata["last_modified_ms"])}"
    lines += "Indexed date: ${formatTimestamp(metadata["date_indexed_ms"])}"
    lines += "Folder: " + FolderUriUtils.artworkFolder(selected["uri"]?.toString().orEmpty(),
        metadata["relative_path"]?.toString().orEmpty(), metadata["folder_uri"]?.toString()
            ?: metadata["scan_source"]?.toString() ?: metadata["folder_name"]?.toString().orEmpty())
    lines += "Personal labels: " + tags.joinToString(", ").ifBlank { "No personal labels recorded" }
    return lines
}

private fun formatTimestamp(value: Any?): String {
    val raw = value.asLongNullable()?.takeIf{it>0} ?: return "unknown"
    return try {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        sdf.format(Date(raw))
    } catch (_: Exception) {
        "n/a"
    }
}

private object SharedArtworkImageLoader {
    @Volatile private var instance: ImageLoader? = null

    fun get(context: Context): ImageLoader =
        instance ?: synchronized(this) {
            instance ?: ImageLoader.Builder(context.applicationContext)
                .components { add(GifDecoder.Factory()) }
                .build().also { instance = it }
        }
}

@Composable
private fun ImageTile(
    model: Any?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    preferPreview: Boolean = contentScale == ContentScale.Crop,
    fallbackModel: String? = null,
    artworkSource: String? = null,
    showRetry: Boolean = false,
    onDecodedAspectRatio: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val source = model as? String
    val originalSource = artworkSource ?: fallbackModel?.takeIf(String::isNotBlank) ?: source
    val alternate = fallbackModel?.takeIf(String::isNotBlank) ?: originalSource
    val sharedPreview = LocalNexusArtworkPreviewRenderer.current
    if (preferPreview && !originalSource.isNullOrBlank() && sharedPreview != null &&
        sharedPreview(originalSource, contentDescription, modifier, contentScale, showRetry, onDecodedAspectRatio)) return
    var attempt by remember(model, fallbackModel, preferPreview) { mutableStateOf(0) }
    val preferStoredPreview = preferPreview
    // A content:// gallery tile must not start a full-resolution remote
    // download before the small cached/provider preview lookup completes.
    val providerTile = preferStoredPreview && source?.startsWith("content://") == true
    var resolvedModel by remember(model, alternate, preferStoredPreview, attempt) {
        mutableStateOf<Any?>(if (providerTile) null else model)
    }
    var triedOriginal by remember(model, alternate, preferStoredPreview, attempt) { mutableStateOf(false) }
    var imageFailed by remember(model, alternate, preferStoredPreview, attempt) { mutableStateOf(false) }
    var captureStarted by remember(model, alternate, preferStoredPreview, attempt) { mutableStateOf(false) }
    // One shared Coil loader (memory + disk cache), rather than a new loader
    // for every tile on each paging/rescan navigation.
    val imageLoader = remember(context.applicationContext) {
        SharedArtworkImageLoader.get(context)
    }
    LaunchedEffect(source, alternate, preferStoredPreview, attempt) {
        if (!source.isNullOrBlank() && preferStoredPreview) {
            val durable = try {
                withContext(Dispatchers.IO) {
                    StandaloneRuntime.resolveOrFetchArtworkThumbnail(source)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("AsterionArtworkPreview",
                    "Provider thumbnail lookup deferred; gallery continues", error)
                source
            }
            if (!triedOriginal) resolvedModel = durable
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
    if (resolvedModel == null && !imageFailed) CircularProgressIndicator(modifier=Modifier.size(24.dp),strokeWidth=2.dp)
    if (resolvedModel != null) androidx.compose.runtime.key(attempt) { AsyncImage(
        model = resolvedModel,
        contentDescription = contentDescription,
        imageLoader = imageLoader,
        modifier = Modifier.fillMaxSize(),
        contentScale = contentScale,
        onSuccess = { success ->
            imageFailed = false
            val shown = success.result.drawable
            if (shown.intrinsicWidth > 0 && shown.intrinsicHeight > 0) {
                onDecodedAspectRatio?.invoke(
                    shown.intrinsicWidth.toFloat() / shown.intrinsicHeight.toFloat(),
                )
            }
            if (!captureStarted && !originalSource.isNullOrBlank() &&
                resolvedModel == originalSource &&
                !originalSource.startsWith(context.applicationContext.filesDir.absolutePath)) {
                captureStarted = true
                val decoded = success.result.drawable
                runCatching {
                    StandaloneRuntime.enqueueArtworkThumbnail(originalSource, decoded)
                }.onFailure { error ->
                    android.util.Log.w("AsterionArtworkPreview",
                        "Thumbnail enqueue deferred; gallery continues", error)
                }
            }
        },
        onError = {
            val next = ArtworkPreviewSources.fallbackFor(
                failed = resolvedModel?.toString(),
                original = alternate,
                originalAttempted = triedOriginal,
            )
            if (next != null) {
                triedOriginal = true
                imageFailed = false
                resolvedModel = next
            } else {
                imageFailed = true
            }
        },
    )
    }
    if (imageFailed && showRetry) TextButton(onClick = { attempt++ }) { Text("Retry image") }
    else if (imageFailed) Text(
        "Preview unavailable",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(6.dp),
    )
    }
}
