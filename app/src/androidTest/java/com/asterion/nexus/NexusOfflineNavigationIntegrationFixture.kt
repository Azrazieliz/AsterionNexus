package com.asterion.nexus

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.azrael.pixivdumpsync.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Selected by the isolated phonepilot instrumentation dispatcher. Requires
 * a newly provisioned offline AVD. Never point it at the owner's app.
 *
 * Accessibility locates visible rectangles; every activation and scroll is
 * an injected finger event. No ACTION_CLICK / ACTION_SCROLL action can make
 * an intercepted physical control pass. These observations establish UI
 * reachability only, never training, output quality or whole-app acceptance.
 */
internal object NexusOfflineNavigationIntegrationFixture {
    private const val TARGET = "com.asterion.nexus.testphone1111"
    private const val ART = "Neutral navigation original.png"
    private const val WAIT = 15_000L

    private class Offline(private val context: Context) : AutoCloseable {
        private val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        private val changed = AtomicBoolean()
        private val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { changed.set(true) }
        }
        init {
            check()
            manager.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watcher)
            check()
        }
        @Suppress("DEPRECATION")
        fun check() {
            check(Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 &&
                manager.activeNetwork == null && !changed.get() && manager.allNetworks.none {
                    manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != false
                }) { "Offline AVD isolation unavailable or changed" }
        }
        override fun close() { manager.unregisterNetworkCallback(watcher) }
    }

    fun run(i: Instrumentation, args: Bundle, status: (String) -> Unit) {
        val context = i.targetContext
        val keys = args.keySet().filter { it.startsWith("nexus_") }.toSet()
        check(keys == setOf("nexus_offline_navigation", "nexus_expected_revision", "nexus_expected_font_scale") &&
            args.getString("nexus_offline_navigation") == "true") { "Coordinate fixture selector is exclusive" }
        val expected = args.getString("nexus_expected_revision").orEmpty()
        val font = checkNotNull(args.getString("nexus_expected_font_scale")?.toFloatOrNull())
        check(context.packageName == TARGET && i.context.packageName == "$TARGET.test" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            Build.HARDWARE in setOf("ranchu", "goldfish") && Build.PRODUCT.startsWith("sdk") &&
            Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") { "Requires a disposable x86_64 phonepilot AVD" }
        check(expected.matches(Regex("[0-9a-f]{40}")) && context.getString(R.string.nexus_source_revision) == expected)
        check(context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
            font in 1.0f..2.0f && kotlin.math.abs(context.resources.configuration.fontScale - font) < .02f) {
            "Prepare the requested portrait / font-scale AVD before calling the fixture"
        }
        Offline(context).use { guard ->
            guard.check()
            val marker = File(context.noBackupFilesDir, "neutral-physical-navigation.once")
            check(!marker.exists() && context.getSharedPreferences("nexus_library_navigation", 0).all.isEmpty() &&
                NexusRegistry(context).searchDevicePage("", 0, 1, "All").isEmpty()) {
                "Run once in a new disposable phonepilot sandbox"
            }
            check(marker.createNewFile())
            val item = original(context)
            val surface = Surface(i, guard)
            val home = i.startActivitySync(Intent(context, NexusPremiumHomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NexusPremiumHomeActivity
            try {
                surface.await("Search Library")
                surface.await("Downloads")
                surface.await("Automation")
                surface.await("Astra")
                surface.tap("Library")
                surface.await("Home")
                surface.awaitSection(context, "Home")
                surface.tap("Library")
                surface.awaitSection(context, "Library")
                surface.back()
                surface.awaitSection(context, "Home")
                surface.await("Search Library")
                status("COORDINATE_HOME_LIBRARY_AND_BACK_OBSERVED")

                // Use the ordinary Home route, not a deep link or a direct
                // launch of a specialist Activity. Opening the contextual menu
                // must not add an extra section for Back to traverse.
                surface.tap("Astra")
                surface.awaitSection(context, "Home")
                surface.await("Art", scroll = true)
                surface.back()
                surface.await("Search Library")
                for ((choice, heading) in listOf(
                    "Art" to "Artwork",
                    "Sound" to "Music and sound effects",
                    "Writer" to "Writing",
                    "Foundry" to "3D construction",
                    "Executables" to "Choose an integrated intelligence to use or train."
                )) {
                    surface.tap("Astra")
                    surface.awaitSection(context, "Home")
                    surface.tap(choice, scroll = true)
                    surface.awaitSection(context, "Astra:$choice")
                    surface.await(heading)
                    surface.back()
                    surface.awaitSection(context, "Home")
                    surface.await("Search Library")
                }
                status("COORDINATE_ASTRA_SPECIALISTS_EXECUTABLES_AND_BACK_OBSERVED")

                // A local original opens without a cloud connection. Closing
                // the real sheet must not mutate bytes or choose another row.
                surface.tap("File actions for $ART", scroll = true)
                surface.await(ART)
                surface.await("Add to collection", scroll = true)
                surface.back()
                check(NexusRegistry(context).findLocation(item.locationId, item.sha256)?.displayName == ART)
                check(context.contentResolver.openInputStream(NexusLibraryProvider.uriForItem(context, item))
                    ?.use { it.readBytes().let(NexusVisualRights::hash) } == item.sha256)
                status("COORDINATE_LOCAL_ORIGINAL_ACTIONS_OPEN_CLOSE_OBSERVED")

                // Home's long contextual menu keeps its last real row
                // reachable at the requested font scale, without changing
                // the two-entry destination popup.
                surface.tap("More", scroll = true)
                surface.tap("Library tools", scroll = true)
                surface.tap("Artwork tools", scroll = true)
                surface.tap("Series recognition history", scroll = true)
                surface.awaitSection(context, "Core:SeriesPage")
                surface.back()
                surface.await("Search Library")
                status("COORDINATE_LAST_CONTEXT_MENU_ROW_OBSERVED")

                unapprovedLearningEntry(i, surface, guard, status)

                // Separate component scope: the actual production popup is
                // hosted over a real IME and receives real pointer input.
                // This is not a substitute for the Activity checks above.
                i.runOnMainSync {
                    home.setContent {
                        NexusSkin {
                            var text by remember { mutableStateOf("") }
                            var expanded by remember { mutableStateOf(false) }
                            var chosen by remember { mutableIntStateOf(0) }
                            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                                OutlinedTextField(text, { text = it }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Neutral keyboard field" })
                                Box {
                                    Button(onClick = { expanded = true }) { Text("Open neutral long menu") }
                                    NexusAnchoredMenu(expanded, { expanded = false }, "Neutral keyboard menu") {
                                        repeat(32) { index ->
                                            DropdownMenuItem(text = { Text("Neutral option ${index + 1}") }, onClick = {
                                                chosen = index + 1
                                                expanded = false
                                            })
                                        }
                                    }
                                }
                                Text("Neutral menu selection: $chosen")
                            }
                        }
                    }
                }
                surface.tap("Neutral keyboard field")
                surface.awaitIme(home)
                surface.tap("Open neutral long menu")
                surface.awaitIme(home)
                surface.tap("Neutral option 32", scroll = true)
                surface.await("Neutral menu selection: 32")
                status("COORDINATE_POPUP_WITH_IME_LAST_ROW_OBSERVED")
                guard.check()
            } finally { i.runOnMainSync { home.finish() } }
        }
    }

    private fun original(context: Context): NexusRegistry.Item {
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        try {
            image.eraseColor(0xff195946.toInt())
            image.setPixel(4, 5, 0xfff0f2d5.toInt())
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
        } finally { image.recycle() }
        val raw = out.toByteArray()
        return raw.inputStream().use { NexusRegistry(context).ingest(it, ART, "image/png", "document", "device",
            "neutral:physical-navigation-original", raw.size.toLong(), NexusVisualRights.hash(raw)) }
    }

    private fun unapprovedLearningEntry(i: Instrumentation, ui: Surface, guard: Offline, status: (String) -> Unit) {
        val context = i.targetContext
        fun unchanged() {
            guard.check()
            check(NexusIntegratedExecutables.acquisition(context, "E01") == null)
            for (name in listOf("nexus-creator-components", "nexus-creator-drafts")) {
                check(File(context.noBackupFilesDir, name).walkTopDown().none { it.isFile && it.name.endsWith(".signed") }) {
                    "Entering an unapproved lesson created a signed learning record"
                }
            }
            check(!java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .containsAlias("nexus.owner.visual-construction.v1")) { "Opening Learning enrolled the owner's approval key" }
        }
        unchanged()
        repeat(2) {
            val learning = i.startActivitySync(NexusExecutableLearningActivity.intent(context, "E01")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                // Fail unavailable rather than turn lack of runtime into a
                // claimed successful test of learning or source selection.
                ui.await("Choose a picture", scroll = true)
                check(!ui.visible("Approve and learn") && !ui.visible("Resume approved lesson"))
                unchanged()
                ui.back()
                ui.await("Search Library")
                unchanged()
            } finally { if (!learning.isFinishing) i.runOnMainSync { learning.finish() } }
        }
        status("COORDINATE_UNAPPROVED_LEARNING_ENTRY_REOPEN_BOUNDARY_OBSERVED")
    }

    private class Surface(private val i: Instrumentation, private val guard: Offline) {
        private val automation = i.uiAutomation
        private val density get() = i.targetContext.resources.displayMetrics.density
        private fun root(): AccessibilityNodeInfo? {
            guard.check()
            return automation.rootInActiveWindow?.takeIf { it.packageName?.toString() == TARGET }
        }
        private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) return node
            for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
            return null
        }
        private fun scroller(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && node.isScrollable && bounds(node).height() > 72 * density) return node
            for (index in 0 until node.childCount) scroller(node.getChild(index))?.let { return it }
            return null
        }
        fun visible(label: String) = find(root(), label) != null
        fun await(label: String, scroll: Boolean = false): AccessibilityNodeInfo {
            val begin = SystemClock.elapsedRealtime()
            var nextScroll = begin + 400L
            while (SystemClock.elapsedRealtime() - begin < WAIT) {
                val current = root()
                find(current, label)?.let { return it }
                if (scroll && current != null && SystemClock.elapsedRealtime() >= nextScroll) {
                    scroller(current)?.let { swipe(bounds(it)) }
                    nextScroll = SystemClock.elapsedRealtime() + 180L
                }
                SystemClock.sleep(60L)
            }
            error("Physical fixture could not reach $label")
        }
        private fun bounds(node: AccessibilityNodeInfo): Rect = Rect().also { node.getBoundsInScreen(it) }
        fun tap(label: String, scroll: Boolean = false) {
            val target = bounds(await(label, scroll))
            check(target.width() > 0 && target.height() > 0)
            val time = SystemClock.uptimeMillis()
            inject(time, MotionEvent.ACTION_DOWN, target.exactCenterX(), target.exactCenterY())
            SystemClock.sleep(60L)
            inject(time, MotionEvent.ACTION_UP, target.exactCenterX(), target.exactCenterY())
            SystemClock.sleep(100L)
        }
        private fun inject(down: Long, action: Int, x: Float, y: Float) {
            guard.check()
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try { check(automation.injectInputEvent(event, true)) { "Finger event was not injected" } }
            finally { event.recycle() }
        }
        private fun swipe(area: Rect) {
            check(area.width() > 0 && area.height() > 72 * density)
            val inset = minOf(48 * density, area.height() / 4f)
            val x = area.exactCenterX()
            val start = area.bottom - inset
            val end = area.top + inset
            val down = SystemClock.uptimeMillis()
            inject(down, MotionEvent.ACTION_DOWN, x, start)
            repeat(12) { index ->
                SystemClock.sleep(24L)
                inject(down, MotionEvent.ACTION_MOVE, x, start + (end - start) * (index + 1) / 12f)
            }
            inject(down, MotionEvent.ACTION_UP, x, end)
        }
        fun back() {
            checkNotNull(root())
            i.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            SystemClock.sleep(100L)
        }
        fun awaitSection(context: Context, section: String) {
            val begin = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - begin < WAIT) {
                guard.check()
                if (context.getSharedPreferences("nexus_library_navigation", 0).getString("section", null) == section && root() != null) return
                SystemClock.sleep(60L)
            }
            error("A coordinate tap did not navigate to $section")
        }
        fun awaitIme(activity: NexusPremiumHomeActivity) {
            val begin = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - begin < WAIT) {
                guard.check()
                var open = false
                i.runOnMainSync { open = activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
                if (open) return
                SystemClock.sleep(60L)
            }
            error("IME clipping was not exercised; no keyboard remained visible")
        }
    }
}
