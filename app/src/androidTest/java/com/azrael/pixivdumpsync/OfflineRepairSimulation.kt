package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.ailm.android.runtime.StandaloneRuntime
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusNavigationFrame
import com.asterion.nexus.NexusPremiumHomeActivity
import com.asterion.nexus.NexusRegistry
import com.asterion.videoflow.NetworkRoute
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Explicit opt-in; never part of a production build. Use a newly provisioned
 * disposable x86_64 AOSP emulator with external connectivity disabled before
 * installation. The entire app and its private sandbox are discarded together.
 * No general-purpose instrumentation discovery, ADB device selection, live
 * diagnostics, provider access, imported documents or learning in this branch.
 */
internal object OfflineRepairSimulation {
    const val PASS = "NEXUS_OFFLINE_REPAIRS_PASS"
    private const val TARGET = "com.asterion.nexus.testphone1111"
    private const val ART = "Paper leaf.png"
    private const val COLLECTION = "Offline leaves"
    private const val STORY = "Offline chapter"
    // The production parser requires a known hostname. The only use is local
    // parsing and route admission. Never call open(), enqueue a service, check
    // an exit or select Retry. PENDING is never visible to another connection.
    private const val SERIES = "https://freewebnovel.com/novel/neutral"
    private const val WAIT_MS = 18_000L

    private class Offline(private val context: Context) : AutoCloseable {
        private val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        private val lostIsolation = AtomicBoolean()
        private val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { lostIsolation.set(true) }
        }

        init {
            requireOffline()
            manager.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watcher)
        }

        @Suppress("DEPRECATION")
        fun requireOffline() {
            check(Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 &&
                manager.activeNetwork == null && manager.allNetworks.none {
                    manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != false
                } && !lostIsolation.get()) { "Offline AVD isolation unavailable or changed" }
        }

        override fun close() { manager.unregisterNetworkCallback(watcher) }
    }

    fun run(i: Instrumentation, args: Bundle, status: (String) -> Unit) {
        check(args.getString("nexus_offline_repairs") == "true" &&
            args.keySet().filter { it.startsWith("nexus_") }.toSet() ==
            setOf("nexus_offline_repairs", "nexus_expected_revision")) { "Offline selector is exclusive" }
        val revision = args.getString("nexus_expected_revision").orEmpty()
        val context = i.targetContext
        check(context.packageName == TARGET && i.context.packageName == "$TARGET.test" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") { "Requires the isolated x86_64 phonepilot AVD" }
        check(revision.matches(Regex("[0-9a-f]{40}")) &&
            context.getString(R.string.nexus_source_revision) == revision) { "Unexpected phonepilot revision" }
        Offline(context).use { guard ->
            guard.requireOffline()
            val evidence = File(context.filesDir, "nexus-offline-repairs")
            check(evidence.mkdir() && context.getSharedPreferences("nexus_library_navigation", 0).all.isEmpty() &&
                NexusRegistry(context).searchDevicePage("", 0, 1, "All").isEmpty()) {
                "Run once in a new disposable phonepilot sandbox"
            }
            status("NEXUS_OFFLINE_REPAIRS_BEGIN")
            status("NEXUS_OFFLINE_REVISION $revision")
            val art = registerOriginal(context)
            val ui = Surface(i, guard, evidence)
            val home = i.startActivitySync(Intent(context, NexusPremiumHomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                ui.home()
                ui.capture("home")
                ui.openLibrarySectionsWithAccessibility()
                status("NEXUS_HOME_OK")
                ui.fileActions(context, art)
                status("NEXUS_FILE_ACTIONS_OK")
                ui.privateSearch()
                status("NEXUS_PRIVATE_SEARCH_OK")
                ui.blockedRoute(context)
                status("NEXUS_BLOCKED_ROUTE_OK")
                guard.requireOffline()
                AcquisitionRecoverySimulation.offlineRepairs(i)
                guard.requireOffline()
                status("NEXUS_RECOVERY_AND_MODULES_OK")
                ui.tools(status)
            } finally {
                i.runOnMainSync { home.finish() }
            }
            val deadline = SystemClock.elapsedRealtime() + WAIT_MS
            while (!home.isDestroyed && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(120)
            check(home.isDestroyed) { "Previous Home did not close" }
            guard.requireOffline()
            // Simulate only the two stale destination records from a prior
            // session. The fresh pass above never preselects a workspace.
            val writer = NexusNavigationFrame("Astra:Writer", "All", "", true, "", false)
            check(context.getSharedPreferences("nexus_library_navigation", 0).edit()
                .putString("section", "Home").putString("astra_context", "Writer").commit())
            check(context.getSharedPreferences("nexus_destination_context", 0).edit()
                .putString("Astra", writer.encode()).commit())
            val upgraded = i.startActivitySync(Intent(context, NexusPremiumHomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                ui.home()
                ui.openTools()
                ui.capture("executables-after-writer")
                status("NEXUS_ASTRA_UPGRADE_OK")
            } finally {
                i.runOnMainSync { upgraded.finish() }
            }
            guard.requireOffline()
        }
    }

    private fun registerOriginal(context: Context): NexusRegistry.Item {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        try {
            image.eraseColor(0xff195946.toInt())
            image.setPixel(4, 5, 0xfff0f2d5.toInt())
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
        } finally { image.recycle() }
        val bytes = out.toByteArray()
        val item = bytes.inputStream().use {
            NexusRegistry(context).ingest(it, ART, "image/png", "document", "device",
                "fixture:paper-leaf", bytes.size.toLong(), null)
        }
        val uri = NexusLibraryProvider.uriForItem(context, item)
        check(context.contentResolver.openInputStream(uri)?.use { it.readBytes().contentEquals(bytes) } == true)
        return item
    }

    /** Exercise the running Activity, not a reconstruction of its composables.
     * Fail on inaccessible controls and on a foreground package switch.
     * The exact stable strings are independent of the production label map. */
    private class Surface(val i: Instrumentation, val guard: Offline, val evidence: File) {
        private val automation = i.uiAutomation
        private val whitespace = Regex("\\s+")

        private fun root(): AccessibilityNodeInfo? {
            guard.requireOffline()
            return automation.rootInActiveWindow?.takeIf { it.packageName?.toString() == TARGET }
        }

        private fun find(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && predicate(node)) return node
            for (index in 0 until node.childCount) {
                val hit = find(node.getChild(index), predicate)
                if (hit != null) return hit
            }
            return null
        }

        private fun matches(node: AccessibilityNodeInfo, label: String, prefix: Boolean): Boolean {
            val expected = label.trim().replace(whitespace, " ")
            return listOfNotNull(node.text, node.contentDescription).any { value ->
                value.toString().lineSequence().any { row ->
                    val text = row.trim().replace(whitespace, " ")
                    if (prefix) text.startsWith(expected, true) else text.equals(expected, true)
                }
            }
        }

        private fun action(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            var current = node
            repeat(10) {
                val item = current ?: return null
                if (item.isEnabled && item.isClickable) return item
                current = item.parent
            }
            return null
        }

        private fun await(label: String, prefix: Boolean = false, button: Boolean = false,
                          scroll: Boolean = false): AccessibilityNodeInfo {
            val begin = SystemClock.elapsedRealtime()
            var nextScroll = begin + 1100L
            while (SystemClock.elapsedRealtime() - begin < WAIT_MS) {
                val tree = root()
                val hit = find(tree) { matches(it, label, prefix) && (!button || action(it) != null) }
                if (hit != null) return hit
                if (scroll && SystemClock.elapsedRealtime() >= nextScroll) {
                    val list = find(tree) { node -> node.isScrollable && node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    } }
                    list?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    nextScroll = SystemClock.elapsedRealtime() + 750L
                }
                SystemClock.sleep(120)
            }
            error("Offline surface did not expose $label")
        }

        private fun tap(label: String, prefix: Boolean = false, scroll: Boolean = false) {
            val node = await(label, prefix, button = true, scroll = scroll)
            val target = checkNotNull(action(node)) { "No action for $label" }
            guard.requireOffline()
            check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not invoke $label" }
        }

        private fun enter(value: String) {
            val deadline = SystemClock.elapsedRealtime() + WAIT_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                val field = find(root()) { it.isEditable && it.isEnabled }
                if (field != null) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                    }
                    check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                    await(value)
                    return
                }
                SystemClock.sleep(120)
            }
            error("No editable field in the current screen")
        }

        private fun back() {
            checkNotNull(root()) { "Not returning from a phonepilot screen" }
            i.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }

        fun capture(name: String) {
            checkNotNull(root())
            val screen = checkNotNull(automation.takeScreenshot())
            try {
                checkNotNull(root())
                File(evidence, "$name.png").outputStream().use {
                    check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { screen.recycle() }
        }

        fun home() {
            // The selected Library tab is visible but Android omits its default
            // accessibility click. Signed release smoke verifies actual touch separately.
            await("Library")
            listOf("Search Library", "Add a link", "TeraBox", "On this phone",
                "Organising", "Downloads", "Astra", "File actions for $ART").forEach {
                await(it, button = true)
            }
            // All primary actions must coexist without scrolling the dashboard.
            val shown = root()
            for (label in listOf("Library", "Search Library", "On this phone", "Downloads", "Astra", "File actions for $ART"))
                check(find(shown) { matches(it, label, false) } != null) { "Cut off Home action: $label" }
        }

        fun openLibrarySectionsWithAccessibility() {
            var node: AccessibilityNodeInfo? = await("Library")
            val label = "Open Library sections"
            repeat(10) {
                val control = node ?: error("No Home Library accessibility action")
                val available = control.actionList.filter { it.label?.toString() == label }
                check(available.size <= 1)
                if (control.isEnabled && available.size == 1) {
                    checkNotNull(root())
                    check(control.performAction(available.single().id)) { "Could not invoke Library sections" }
                    await("Home", button = true)
                    await("Library", button = true)
                    val popup = checkNotNull(root())
                    check(popup.windowId != control.windowId) { "Library did not open a separate popup" }
                    val entries = mutableListOf<AccessibilityNodeInfo>()
                    fun menuActions(n: AccessibilityNodeInfo?) {
                        if (n == null) return
                        if (n.isVisibleToUser && n.isClickable) entries.add(n)
                        for (index in 0 until n.childCount) menuActions(n.getChild(index))
                    }
                    menuActions(popup)
                    check(entries.size == 2) { "Library must expose exactly two actions" }
                    val area = android.graphics.Rect().also { popup.getBoundsInScreen(it) }
                    val minHeight = (46 * i.targetContext.resources.displayMetrics.density).toInt()
                    val rows = listOf("Home", "Library").map { entry ->
                        val hit = find(popup) { matches(it, entry, false) }
                        val target = checkNotNull(action(hit)) { "No menu action: $entry" }
                        check(target in entries)
                        val button = android.graphics.Rect().also { target.getBoundsInScreen(it) }
                        check(area.contains(button) && button.height() >= minHeight && button.width() > 0) {
                            "Clipped menu action: $entry"
                        }
                        button
                    }
                    check(rows.first().bottom <= rows.last().top) { "Overlapping Library actions" }
                    for (removed in listOf("TeraBox folders", "On this phone", "Collections",
                        "Assemble episodes", "Search Library", "TeraBox account")) {
                        check(find(popup) { matches(it, removed, false) } == null) {
                            "Unexpected Library menu entry: $removed"
                        }
                    }
                    capture("library-sections")
                    back()
                    home()
                    return
                }
                node = control.parent
            }
            error("No Home Library accessibility action")
        }

        fun fileActions(context: Context, art: NexusRegistry.Item) {
            tap("File actions for $ART")
            await("Add to collection", button = true)
            capture("file-actions")
            tap("Add to collection")
            tap("New collection")
            await("New manual collection")
            enter(COLLECTION)
            tap("Create and use")
            await("Add selected file?")
            tap("Add")
            await("1 added to $COLLECTION", prefix = true)
            val created = StandaloneRuntime.nexusSmartCollections(context)
                .definitionPage(COLLECTION, manualOnly = true).rows.single { it.name == COLLECTION }
            val member = NexusRegistry(context).collectionPage("manual", created.id, 0L, 2).single()
            check(member.locationId == art.locationId && member.sha256 == art.sha256 &&
                member.displayName == ART) { "Collection did not retain the selected original" }
            tap("Close")
            await("Add to collection")
            tap("Close")
            home()
        }

        fun privateSearch() {
            tap("Search Library")
            tap("Search in · All sources")
            tap("Registered originals")
            await("Search in · Registered originals")
            enter("Paper leaf")
            tap("Search Library")
            await(ART)
            await("Registered originals", prefix = true)
            capture("private-search")
            back()
            home()
        }

        fun blockedRoute(context: Context) {
            guard.requireOffline()
            val blocked = runCatching { NetworkRoute.bindAcquisition(context, SERIES) }.exceptionOrNull()
            check(blocked is NexusDownloadBlocked &&
                NexusDownloadRecovery.requirement(blocked) == NexusDownloadRequirement.ROUTE)
            NovelEpubQueue(context).use { queue ->
                // Commit only WAIT_ROUTE: even an observer never encounters a
                // runnable request. Do not start the service or resolve DNS.
                val db = queue.writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    check(queue.list().isEmpty() && queue.enqueue(SERIES, STORY))
                    val job = checkNotNull(queue.claimNext())
                    check(job.url == SERIES)
                    queue.waitForRoute(job)
                    check(queue.list().single().state == "WAIT_ROUTE")
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            tap("Downloads")
            tap("Needs action · 1", scroll = true)
            await("$STORY.epub", scroll = true)
            tap("Network route", scroll = true)
            await("Source network route")
            await("freewebnovel.com")
            await("Stored route loaded")
            capture("blocked-route")
            tap("Close")
            await("$STORY.epub", scroll = true)
            NovelEpubQueue(context).use { queue ->
                check(queue.list().single().let { it.state == "WAIT_ROUTE" && it.url == SERIES })
            }
            back()
            await("By source", scroll = true)
            back()
            home()
        }

        fun openTools() {
            tap("Astra")
            await("Choose an integrated intelligence to use or train.")
            await("E01", button = true)
        }

        fun tools(status: (String) -> Unit) {
            openTools()
            capture("executables")
            for (entry in entries) {
                tap(entry.code, scroll = true)
                await(entry.title)
                await(entry.action, button = true, scroll = true)
                val page = root()
                for (other in listOf("Open .asterion file", "Set up Writing for this tool"))
                    check(find(page) { matches(it, other, false) } == null) { "Wrong first-use route for ${entry.code}" }
                if (entry.code == "E09") {
                    tap("Browse Knowledge types")
                    await("New Knowledge")
                    tap("K03", scroll = true)
                    await("Create Theme")
                    await("Three distinct compositions")
                    await("This study does not need a Motion test.")
                    val study = root()
                    check(find(study) { matches(it, "Try a digital motion lesson", false) } == null)
                    capture("E09-theme-entry")
                    tap("‹  Workspace")
                    await(entry.title)
                }
                tap(entry.action)
                // Fresh Writing intentionally opens its real editor first.
                // It must not be enough to find a generic resume shortcut.
                if (entry.code == "E07") {
                    await("E07 / WRITING")
                    await("Full writing acquisition")
                } else await("Learn · ${entry.title}")
                await(entry.input, button = true, scroll = true)
                capture(entry.code)
                // Never activate an input control, open a picker or approve anything.
                if (entry.code == "E07") {
                    tap("Learning")
                    await("Learn · Writing")
                    await("Writing originals and resume", button = true)
                }
                tap("‹  Workspace")
                tap("‹  All Executables")
                await("Choose an integrated intelligence to use or train.")
                status("NEXUS_ASTRA_${entry.code}_OK")
            }
        }
    }

    private data class Entry(val code: String, val title: String, val action: String, val input: String)
    private val entries = listOf(
        Entry("E01", "Anime Image Generation", "Choose a picture and draw a lesson", "Choose a picture"),
        Entry("E02", "Realistic Image Generation", "Try a virtual-light lesson", "Choose a palette picture"),
        Entry("E03", "3D Generation", "Choose a geometry study", "Choose the 7 study files"),
        Entry("E04", "Animation", "Choose an animation study", "Choose the 5 study files"),
        Entry("E05", "Sound", "Learn Sound from recordings", "Choose signed study sheet"),
        Entry("E06", "Voice", "Learn Voice from recordings", "Choose signed study sheet"),
        Entry("E07", "Writing", "Write or choose learning examples", "Write examples here"),
        Entry("E08", "Identification", "Choose an image and mark observations", "Choose a picture"),
        Entry("E09", "File Creator", "Learn File Creator", "Try a digital motion lesson")
    )
}
