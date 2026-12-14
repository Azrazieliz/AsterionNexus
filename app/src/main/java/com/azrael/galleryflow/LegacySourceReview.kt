package com.azrael.galleryflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.CursorAdapter
import android.widget.ListView
import android.widget.Toast
import com.azrael.pixivdumpsync.NocturneDesign
import kotlin.concurrent.thread

internal object LegacySourceReview {
    fun start(host: Activity, result: Intent?, refresh: () -> Unit) {
        val uri = runCatching {
            val data = requireNotNull(result)
            val item = requireNotNull(data.data)
            val clip = data.clipData
            require(clip == null || (clip.itemCount == 1 && clip.getItemAt(0).uri == item))
            require(!data.hasExtra(Intent.EXTRA_STREAM))
            item
        }.getOrNull()
        if (uri == null) { notify(host, "Choose a single Kyora catalog."); return }
        val app = host.applicationContext
        notify(host, "Checking source entries. No websites will be opened.")
        thread(name = "nexus-source-review") {
            val review = try { LegacySourceImporter(app).prepare(uri) } catch (_: Exception) { null }
            host.runOnUiThread {
                if (host.isFinishing || host.isDestroyed) { review?.close(); return@runOnUiThread }
                if (review == null) {
                    notify(host, "Couldn’t review the entire catalog. No sites changed.")
                    return@runOnUiThread
                }
                if (review.eligible == 0) {
                    review.close()
                    notify(host, "No matching active source identities among " + review.seen + " records. Nothing imported.")
                    return@runOnUiThread
                }
                try { show(host, review, refresh) }
                catch (_: Exception) {
                    review.close()
                    notify(host, "Couldn’t open the review. No sites changed.")
                }
            }
        }
    }

    private fun notify(host: Activity, message: String) = Toast.makeText(host, message, Toast.LENGTH_LONG).show()

    private fun show(host: Activity, review: LegacySourceImporter.Review, refresh: () -> Unit) {
        val omitted = hashSetOf<Long>()
        val ui = NocturneDesign
        val inset = ui.px(host, 12)
        val choices = object : CursorAdapter(host, review.rows(), 0) {
            override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View = CheckBox(context).apply {
                minHeight = ui.px(context, 56)
                textSize = 14f
                setTextColor(ui.white)
                setPadding(inset, inset, inset, inset)
                isSaveEnabled = false
            }
            override fun bindView(view: View, context: Context, cursor: Cursor) {
                val id = cursor.getLong(0)
                (view as CheckBox).apply {
                    setOnCheckedChangeListener(null)
                    text = cursor.getString(1) + "\n" + cursor.getString(2)
                    isChecked = id !in omitted
                    setOnCheckedChangeListener { _, checked -> if (checked) omitted.remove(id) else omitted.add(id) }
                }
            }
        }
        val list = ListView(host).apply {
            setBackgroundColor(ui.background)
            isSaveEnabled = false
            addHeaderView(ui.text(host, review.eligible.toString() + " matching entries · " +
                (review.seen - review.eligible) + " duplicate, archived or unsupported records. " +
                "Uncheck any you don’t want. New sites stay paused; existing settings and media won’t change.",
                14f, ui.secondary).apply { setPadding(inset, inset, inset, inset) }, null, false)
            adapter = choices
        }
        var saving = false
        val dialog = AlertDialog.Builder(host).setTitle("Review previous websites")
            .setView(list).setNegativeButton("Cancel", null)
            .setPositiveButton("Save paused") { _, _ ->
                saving = true
                choices.changeCursor(null)
                val excluded = omitted.toSet()
                val app = host.applicationContext
                thread(name = "nexus-save-paused-sites") {
                    val added = try { review.save(app, excluded) } catch (_: Exception) { null }
                    finally { review.close() }
                    host.runOnUiThread {
                        if (host.isFinishing || host.isDestroyed) return@runOnUiThread
                        if (added != null) {
                            val kept = review.eligible - excluded.size - added
                            notify(host, "Saved $added paused · $kept already registered or archived · " + excluded.size + " unchecked.")
                            refresh()
                        } else notify(host, "The selected sites couldn’t be saved together. No registrations changed.")
                    }
                }
            }.create()
        val lifecycle = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { if (dialog.isShowing) dialog.dismiss() }
        }
        host.window.decorView.addOnAttachStateChangeListener(lifecycle)
        dialog.setOnDismissListener {
            host.window.decorView.removeOnAttachStateChangeListener(lifecycle)
            if (!saving) {
                choices.changeCursor(null)
                review.close()
            }
        }
        dialog.show()
    }
}
