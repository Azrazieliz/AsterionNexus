package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.asterion.nexus.NexusPremiumHomeActivity
import com.asterion.nexus.NexusRegistry
import java.io.File

internal object NexusWorkspaceSimulation {
    fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        val context = instrumentation.targetContext
        com.asterion.nexus.NexusOrganizationReviewMigrationFixture.verify(context)
        val registry = NexusRegistry(context)
        registry.noteOrganizationReview("ci-review-one", "/item.png", 1, 200, "Folder conflict", "/Artwork")
        registry.noteOrganizationReview("ci-review-two", "/item.png", 2, 400, "Name conflict", "/Inbox")
        try {
            check(registry.organizationReviews(setOf("ci-review-one"), 10, 0).single().fsId() == 1L)
            check(registry.organizationReviews(emptySet(), 10, 0).isEmpty())
        } finally {
            registry.resolveOrganizationReview("ci-review-one", "/item.png", 1)
            registry.resolveOrganizationReview("ci-review-two", "/item.png", 2)
        }
        context.getSharedPreferences("nexus_library_navigation", 0).edit()
            .putString("section", "Home").putBoolean("search", false).apply()
        val activity = instrumentation.startActivitySync(Intent(context, NexusPremiumHomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val automation = instrumentation.uiAutomation
        val folder = File(context.filesDir, "nexus-workspace-evidence").apply { mkdirs() }

        fun find(node: AccessibilityNodeInfo, label: String, descriptionOnly: Boolean): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && ((!descriptionOnly && node.text?.toString() == label) || node.contentDescription?.toString() == label))
                return node
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                find(child, label, descriptionOnly)?.let { return it }
            }
            return null
        }

        fun await(label: String, descriptionOnly: Boolean = false): AccessibilityNodeInfo {
            val deadline = SystemClock.elapsedRealtime() + 15_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                val root = automation.rootInActiveWindow
                if (root != null) find(root, label, descriptionOnly)?.let { return it }
                SystemClock.sleep(120)
            }
            error("Workspace did not expose $label")
        }

        fun tap(label: String) {
            var node: AccessibilityNodeInfo? = await(label)
            repeat(8) {
                val target = node ?: error("No clickable ancestor for $label")
                if (target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                node = target.parent
            }
            error("Workspace action failed for $label")
        }

        fun capture(name: String) {
            val frame = checkNotNull(automation.takeScreenshot())
            try {
                File(folder, "$name.png").outputStream().use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { frame.recycle() }
        }

        try {
            await("Continue")
            await("Original image fixture.png", descriptionOnly = true)
            capture("home")
            tap("Switch workspace")
            tap("Automation")
            await("Processing options")
            capture("automation")
            tap("Switch workspace")
            tap("Review")
            tap("Cloud files")
            await("Connect TeraBox to review cloud files")
            capture("review")
            status("WORKSPACE_HOME_AUTOMATION_AND_REVIEW_OK")
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
