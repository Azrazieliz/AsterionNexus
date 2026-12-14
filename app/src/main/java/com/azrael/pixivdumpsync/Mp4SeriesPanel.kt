package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.text.InputFilter
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import com.azrael.galleryflow.SiteLoginActivity
import kotlin.concurrent.thread

/** Page the saved series directory, then materialize editing controls for just
 * the open work. Search and navigation are local; neither triggers a scan. */
internal object Mp4SeriesPanel {
    private val ui = NocturneDesign
    private data class Card(val work: Mp4Follow, val grants: Boolean, val scan: Mp4CatalogLedger.Summary?,
                            val latest: Int, val links: List<Mp4Candidate>)
    private data class Page(val rows: List<Card>, val previous: Long?, val next: Long?)

    fun render(a: Activity, parent: LinearLayout, state: AsterionAcquisitionPanels.State, reviewVolume: ((Long) -> Unit)?) {
        Directory(a, parent, state, reviewVolume).attach()
    }

    private class Directory(
        private val a: Activity,
        private val parent: LinearLayout,
        private val state: AsterionAcquisitionPanels.State,
        private val reviewVolume: ((Long) -> Unit)?
    ) : View.OnAttachStateChangeListener {
        private val app = a.applicationContext
        private val results = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        private var loader: LatestSuggestionWork? = null
        private var changing = false
        private val search = entry("Find a series, family or alternate title").apply { setText(state.seriesQuery) }
        private val newTitle = entry("Main series name")
        private val notice = ui.text(a, "", 13f, ui.secondary).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }

        private fun entry(label: String, max: Int = 180) = EditText(a).apply {
            hint = label; setTextColor(ui.white); setHintTextColor(ui.secondary); setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(max))
            minHeight = ui.px(a, 48)
        }

        private fun alive() = results.isAttachedToWindow && !a.isFinishing && !a.isDestroyed
        private fun toast(message: String) = Toast.makeText(a, message, Toast.LENGTH_LONG).show()
        private fun valid(title: String) = title.length in 3..180 && title.none(Char::isISOControl)

        fun attach() {
            parent.addView(ui.eyebrow(a, "MP4DIRECTS"), ui.lp(a, 14))
            parent.addView(ui.text(a, "Series library", 22f, ui.white, true), ui.lp(a, 2))
            val form = ui.card(a)
            val site = "https://mp4directs.com/"
            form.addView(ui.text(a, bookSession(a, site), 13f, ui.secondary))
            form.addView(ui.action(a, "Manage MP4Directs sign-in") {
                a.startActivity(Intent(a, SiteLoginActivity::class.java).putExtra(SiteLoginActivity.EXTRA_URL, site))
            })
            form.addView(ui.text(a, "Novels use EPUB originals. Related comics use ZIP. Each work has its own release order.", 13f, ui.secondary))
            form.addView(newTitle, ui.lp(a, 6))
            form.addView(ui.action(a, "Follow a series", true) {
                val name = newTitle.text.toString().trim()
                if (!valid(name)) { toast("Enter a series name with at least three characters."); return@action }
                follow(name, name, "EPUB")
            }, ui.lp(a, 6))
            form.addView(ui.action(a, "Review Rounder inventory hints") { RounderInventoryReviewActivity.open(a) })
            parent.addView(form, ui.lp(a, 8))
            parent.addView(search, ui.lp(a, 12))
            parent.addView(ui.weighted(a, ui.action(a, "Find saved") {
                state.seriesQuery = search.text.toString().trim(); changePage(0L)
            }, ui.action(a, "Show all") {
                search.setText(""); state.seriesQuery = ""; changePage(0L)
            }))
            parent.addView(notice, ui.lp(a, 4))
            results.addOnAttachStateChangeListener(this)
            parent.addView(results, ui.lp(a, 4))
        }

        override fun onViewAttachedToWindow(v: View) {
            loader = LatestSuggestionWork()
            load()
        }

        override fun onViewDetachedFromWindow(v: View) {
            loader?.close(); loader = null
        }

        private fun changePage(cursor: Long) {
            state.seriesBoundary = cursor
            state.expandedSeries = 0L
            load()
        }

        private fun load() {
            val worker = loader ?: return
            val boundary = state.seriesBoundary
            val term = state.seriesQuery
            val expanded = state.expandedSeries
            notice.text = "Reading saved series…"
            worker.submit({
                Mp4SeriesStore(app).use { db ->
                    val page = db.seriesPage(term, boundary)
                    Page(page.rows.map { work ->
                        Card(work, db.scanAllowed(work.id), Mp4CatalogLedger(db).summary(work.id),
                            db.lastNumber(work), if (expanded == work.id) db.recentLinks(work) else emptyList())
                    }, page.previous, page.next)
                }
            }) { token, outcome ->
                a.runOnUiThread {
                    if (!alive() || !worker.isCurrent(token)) return@runOnUiThread
                    results.removeAllViews()
                    outcome.onSuccess { page ->
                        notice.text = when {
                            page.rows.isNotEmpty() -> if (term.isBlank()) "Saved series · newest first" else "Matches for “$term”"
                            term.isNotBlank() -> "No saved series match “$term”."
                            else -> "No saved series here yet."
                        }
                        for (item in page.rows) results.addView(card(item), ui.lp(a, 10))
                        if (page.previous != null || page.next != null) {
                            results.addView(ui.weighted(a,
                                ui.action(a, "Newer") { page.previous?.let(::changePage) }.apply { isEnabled = page.previous != null },
                                ui.action(a, "Older") { page.next?.let(::changePage) }.apply { isEnabled = page.next != null }))
                        }
                    }.onFailure { notice.text = "Couldn’t read saved series. Try again." }
                    results.addView(ui.action(a, "Refresh series") { load() })
                }
            }
        }

        /** Mutations survive a view recreation; their callbacks never repaint
         * an activity that has already left this page. */
        private fun change(action: (Context, Mp4SeriesStore) -> String) {
            if (changing || !alive()) return
            changing = true
            notice.text = "Updating this series…"
            thread(name = "nexus-series-selection") {
                val result = runCatching { Mp4SeriesStore(app).use { action(app, it) } }
                a.runOnUiThread {
                    changing = false
                    if (!alive()) return@runOnUiThread
                    toast(result.getOrDefault("This series changed or couldn’t be updated. Check its current settings."))
                    load()
                }
            }
        }

        private fun follow(family: String, name: String, kind: String) {
            AlertDialog.Builder(a).setTitle("Follow $name?")
                .setMessage("Check MP4Directs for existing and new $kind releases. Request missing originals in order. A series already saved will keep its settings.")
                .setNegativeButton("Cancel", null).setPositiveButton("Follow") { _, _ ->
                    state.seriesQuery = name; state.seriesBoundary = 0L; state.expandedSeries = 0L
                    search.setText(name); newTitle.setText("")
                    change { c, db ->
                        val id = db.add(family, name, 1, kind)
                        val saved = checkNotNull(db.find(id))
                        if (!saved.sync) "Already saved and paused. Choose Sync to follow new volumes."
                        else {
                            Mp4SeriesSync.ensure(c)
                            if (Mp4SeriesSync.startBackfill(c, id, saved)) "Series saved. Looking for releases."
                            else "Series saved. Check transfer power and the current scan."
                        }
                    }
                }.show()
        }

        private fun card(item: Card): View {
            val work = item.work
            val card = ui.card(a)
            card.addView(ui.eyebrow(a, work.type + "    /    " + if (work.sync) "SYNC ON" else "SYNC OFF"))
            card.addView(ui.text(a, work.name, 18f, ui.white, true), ui.lp(a, 5))
            if (work.name != work.family) card.addView(ui.text(a, work.family, 13f, ui.secondary), ui.lp(a, 3))
            card.addView(ui.text(a, if (item.latest > 0) "Starts at ${work.firstVolume} · latest found ${item.latest}"
                else "No numbered releases yet", 13f, ui.secondary), ui.lp(a, 4))
            val scan = item.scan
            if (scan != null) {
                val label = when (scan.run.status) {
                    Mp4CatalogLedger.READY -> "Catalog saved · checking release order"
                    Mp4CatalogLedger.BLOCKED -> "Needs attention"
                    else -> if (scan.run.manual) "Backfill" else "New release check"
                }
                card.addView(ui.text(a, label + if (scan.run.status == Mp4CatalogLedger.READY) "" else
                    " · " + scan.done + " pages checked · " + scan.pending + " pending", 13f, ui.secondary), ui.lp(a, 4))
            } else if (work.cursor != null) {
                card.addView(ui.text(a, "Earlier check was incomplete. Backfill to rebuild its page list.", 13f, ui.secondary), ui.lp(a, 4))
            } else if (!work.sync && !work.backfill && work.lastScan == 0L) {
                card.addView(ui.text(a, "Related title · paused until you choose Sync or Backfill", 13f, ui.secondary), ui.lp(a, 4))
            }
            work.error?.let { card.addView(ui.text(a, it.take(180), 13f, ui.danger), ui.lp(a, 4)) }
            card.addView(ui.action(a, "All volumes · Match Library copies") {
                reviewVolume?.invoke(work.id) ?: RounderInventoryReviewActivity.volumes(a, work.id)
            }, ui.lp(a, 4))
            val open = state.expandedSeries == work.id
            card.addView(ui.action(a, if (open) "Hide settings" else "Manage this series") {
                state.expandedSeries = if (open) 0L else work.id
                load()
            })
            if (!open) return card
            card.addView(Switch(a).apply {
                text = "Sync new volumes"; setTextColor(ui.white); minHeight = ui.px(a, 48); isChecked = work.sync
                setOnCheckedChangeListener { _, enabled ->
                    change { c, db ->
                        db.updateSelection(work) { toggle(work.id, work.backfill, enabled) }
                        if (enabled) { Mp4SeriesSync.ensure(c); Mp4SeriesSync.scanNow(c); "Sync enabled." }
                        else "Sync off. Check Downloads for existing requests."
                    }
                }
            }, ui.lp(a, 8))
            if (scan?.run?.status == Mp4CatalogLedger.BLOCKED || (scan == null && !item.grants)) {
                val resume = scan?.run?.manual == true
                card.addView(ui.action(a, if (resume) "Resume backfill" else "Backfill existing volumes") {
                    change { c, db ->
                        check(Mp4CatalogLedger(db).run(work.id) == scan?.run)
                        if (Mp4SeriesSync.startBackfill(c, work.id, work)) "Looking for existing volumes."
                        else "Check transfer power or refresh the scan status."
                    }
                }, ui.lp(a, 6))
            }
            if (scan != null || item.grants) {
                card.addView(ui.action(a, if (scan?.run?.manual == false) "Stop this check" else "Stop backfill") {
                    change { _, db ->
                        db.updateSelection(work) {
                            val ledger = Mp4CatalogLedger(this)
                            check(ledger.run(work.id) == scan?.run)
                            ledger.invalidate(work.id)
                            clearScan(work.id)
                            notice(work.id, null)
                        }
                        "Stopped. Already queued items stay in Downloads. Sync settings are unchanged."
                    }
                }, ui.lp(a, 6))
            }
            val aliases = entry("Alternate titles, separated by commas", 600).apply { setText(work.aliases) }
            card.addView(aliases, ui.lp(a, 6))
            card.addView(ui.action(a, "Save alternate titles") {
                val value = aliases.text.toString().trim()
                change { c, db ->
                    db.updateSelection(work) { setAliases(work.id, value) }
                    if (work.sync) Mp4SeriesSync.scanNow(c)
                    "Titles updated."
                }
            })
            val title = entry("Related work, side story or spin-off")
            card.addView(title, ui.lp(a, 6))
            card.addView(ui.action(a, "Add related work") {
                val value = title.text.toString().trim()
                if (!valid(value)) { toast("Enter a title with at least three characters."); return@action }
                AlertDialog.Builder(a).setTitle("Related work format")
                    .setItems(arrayOf("Text novel · EPUB", "Image-based comic · ZIP")) { _, index ->
                        follow(work.family, value, if (index == 0) "EPUB" else "ZIP")
                    }.setNegativeButton("Cancel", null).show()
            })
            if (item.links.isNotEmpty()) {
                card.addView(ui.eyebrow(a, "RECENT SOURCE LINKS"), ui.lp(a, 10))
                for (hit in item.links) {
                    val status = when (hit.state) {
                        "PRESENT" -> "Recorded · verified again before advancing"
                        "FAILED" -> "Needs review"
                        "QUEUED" -> "In Downloads"
                        else -> "Waiting"
                    }
                    card.addView(ui.text(a, "Vol. " + hit.volume + " · " + hit.title.take(90) + "\n" + status,
                        13f, if (hit.state == "FAILED") ui.danger else ui.secondary), ui.lp(a, 10))
                    if (hit.state == "FAILED") card.addView(ui.action(a, "Retry volume " + hit.volume) {
                        AlertDialog.Builder(a).setTitle("Retry volume " + hit.volume + "?")
                            .setMessage("Check the exact Library receipt first. If missing, request this original again. No book is deleted.")
                            .setNegativeButton("Cancel", null).setPositiveButton("Retry") { _, _ ->
                                change { c, _ ->
                                    if (Mp4VolumeDispatcher.retry(c, work, hit)) "Retry reviewed. Check Downloads."
                                    else "Review the current volume and its existing copy first."
                                }
                            }.show()
                    })
                }
            }
            return card
        }
    }
}
