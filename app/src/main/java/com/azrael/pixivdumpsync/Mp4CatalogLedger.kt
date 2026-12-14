package com.azrael.pixivdumpsync

import android.database.sqlite.SQLiteDatabase
import com.azrael.pixivdumpsync.Mp4CatalogScope.Role
import com.azrael.pixivdumpsync.Mp4CatalogScope.Step
import java.util.UUID

/** One frontier per exact subscription. No queued URL is a download grant.
 * A page and every successor it exposes commit together, or neither does.
 * New discoveries become dispatchable only after this frontier is drained. */
internal class Mp4CatalogLedger(private val store: Mp4SeriesStore) {
    private val db get() = store.writableDatabase
    data class Run(val token: String, val manual: Boolean, val status: String)
    data class Summary(val run: Run, val done: Long, val pending: Long)
    data class Page(val step: Step, val next: Step?, val children: List<Step>,
                    val releases: List<Mp4SeriesLink>, val related: List<String>)

    companion object {
        const val RUNNING = "SCANNING"
        const val BLOCKED = "BLOCKED"
        const val READY = "DISPATCH"
        fun install(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_run(
                work_id INTEGER PRIMARY KEY, token TEXT NOT NULL, manual INTEGER NOT NULL, status TEXT NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_frontier(
                sequence INTEGER PRIMARY KEY AUTOINCREMENT, work_id INTEGER NOT NULL, address TEXT NOT NULL,
                role TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0, UNIQUE(work_id,address))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS catalog_next ON catalog_frontier(work_id,done,sequence)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_observation(
                work_id INTEGER NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, volume INTEGER, type TEXT NOT NULL,
                page TEXT NOT NULL, conflict INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(work_id,url))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_related(
                work_id INTEGER NOT NULL, title TEXT NOT NULL, PRIMARY KEY(work_id,title))""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS catalog_source(
                work_id INTEGER NOT NULL, url TEXT NOT NULL, volume INTEGER NOT NULL, type TEXT NOT NULL,
                page TEXT NOT NULL, PRIMARY KEY(work_id,url))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS catalog_intents ON volume_intent(work_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS catalog_recent ON candidates(work_id,type,updated)")
        }
    }

    fun run(id: Long): Run? = db.rawQuery("SELECT token,manual,status FROM catalog_run WHERE work_id=?",
        arrayOf(id.toString())).use { if (it.moveToFirst()) Run(it.getString(0), it.getInt(1) == 1, it.getString(2)) else null }

    fun summary(id: Long): Summary? = db.rawQuery("""SELECT r.token,r.manual,r.status,
        (SELECT COUNT(*) FROM catalog_frontier f WHERE f.work_id=r.work_id AND f.done=1),
        (SELECT COUNT(*) FROM catalog_frontier f WHERE f.work_id=r.work_id AND f.done=0)
        FROM catalog_run r WHERE work_id=?""", arrayOf(id.toString())).use {
        if (!it.moveToFirst()) null else Summary(Run(it.getString(0), it.getInt(1) == 1, it.getString(2)), it.getLong(3), it.getLong(4))
    }

    fun unfinished(): Boolean = db.rawQuery(
        "SELECT 1 FROM catalog_run WHERE status IN ('SCANNING','DISPATCH') LIMIT 1", null).use { it.moveToFirst() }

    fun step(id: Long): Step? = db.rawQuery("""SELECT address,role FROM catalog_frontier
        WHERE work_id=? AND done=0 ORDER BY sequence LIMIT 1""", arrayOf(id.toString())).use {
        if (it.moveToFirst()) Step(it.getString(0), Role.valueOf(it.getString(1))) else null
    }

    /** Must be called in the same transaction as the settings change. */
    fun invalidate(id: Long) {
        check(db.inTransaction())
        clearPages(id)
        db.delete("catalog_run", "work_id=?", arrayOf(id.toString()))
        db.execSQL("UPDATE subscriptions SET cursor=NULL WHERE id=?", arrayOf(id))
    }

    private fun clearPages(id: Long) {
        for (table in listOf("catalog_frontier", "catalog_observation", "catalog_related"))
            db.delete(table, "work_id=?", arrayOf(id.toString()))
    }

    private fun queue(id: Long, page: Step) {
        db.execSQL("INSERT OR IGNORE INTO catalog_frontier(work_id,address,role) VALUES(?,?,?)",
            arrayOf(id, page.address, page.role.name))
    }

    fun start(work: Mp4Follow, manual: Boolean): Run? {
        var captured: Run? = null
        store.updateSelection(work) {
            val old = this@Mp4CatalogLedger.run(work.id)
            if (old != null && (!manual || old.manual)) {
                if (old.status == BLOCKED) {
                    // A failed one-shot may be resumed only by another owner action.
                    if (!old.manual || manual) {
                        db.execSQL("UPDATE catalog_run SET status=? WHERE work_id=?", arrayOf(RUNNING, work.id))
                        captured = old.copy(status = RUNNING)
                    }
                } else captured = old
            } else if (manual || work.sync) {
                invalidate(work.id)
                if (manual) clearScan(work.id)
                val current = Run(UUID.randomUUID().toString(), manual, RUNNING)
                db.execSQL("INSERT INTO catalog_run VALUES(?,?,?,?)",
                    arrayOf(work.id, current.token, if (manual) 1 else 0, RUNNING))
                Mp4CatalogScope.seeds(work).forEach { queue(work.id, it) }
                db.execSQL("UPDATE subscriptions SET cursor=?,error=NULL WHERE id=?", arrayOf(checkNotNull(step(work.id)).address, work.id))
                captured = current
            }
        }
        return captured
    }

    fun block(work: Mp4Follow, expected: Run, message: String) {
        store.updateSelection(work) {
            if (this@Mp4CatalogLedger.run(work.id) != expected) return@updateSelection
            db.execSQL("UPDATE catalog_run SET status=? WHERE work_id=?", arrayOf(BLOCKED, work.id))
            notice(work.id, message)
        }
    }

    fun append(work: Mp4Follow, expected: Run, page: Page, active: () -> Boolean) {
        store.updateSelection(work) {
            check(expected.status == RUNNING && this@Mp4CatalogLedger.run(work.id) == expected && step(work.id) == page.step)
            check(active())
            for (child in page.children) {
                check(active())
                queue(work.id, child)
            }
            page.next?.let { next ->
                // A nominal Next that returns to a processed page is not an end marker.
                val seen = db.rawQuery("SELECT done FROM catalog_frontier WHERE work_id=? AND address=?",
                    arrayOf(work.id.toString(), next.address)).use { it.moveToFirst() && it.getInt(0) == 1 }
                check(!seen && next.address != page.step.address)
                queue(work.id, next)
            }
            for (link in page.releases) {
                check(active())
                db.execSQL("""INSERT OR IGNORE INTO catalog_observation(work_id,url,title,volume,type,page)
                    VALUES(?,?,?,?,?,?)""", arrayOf(work.id, link.url, link.title, link.volume, work.type, page.step.address))
                db.execSQL("""UPDATE catalog_observation SET conflict=1
                    WHERE work_id=? AND url=? AND (volume IS NOT ? OR type<>?)""",
                    arrayOf(work.id, link.url, link.volume, work.type))
            }
            for (title in page.related) {
                check(active())
                db.execSQL("INSERT OR IGNORE INTO catalog_related(work_id,title) VALUES(?,?)", arrayOf(work.id, title))
            }
            db.execSQL("UPDATE catalog_frontier SET done=1 WHERE work_id=? AND address=?", arrayOf(work.id, page.step.address))
            val pending = step(work.id)
            if (pending == null) commit(work, expected) else checked(work.id, pending.address, null)
            check(active())
        }
    }

    private fun commit(work: Mp4Follow, expected: Run) {
        check(db.inTransaction())
        // A filename or a URL seen under another subscription cannot transfer
        // its volume assignment. Retain old delivery facts, never overwrite.
        db.execSQL("""INSERT OR IGNORE INTO candidates(url,work_id,title,volume,type,state,updated)
            SELECT url,work_id,title,volume,type,
                CASE WHEN conflict=0 AND volume BETWEEN 1 AND 999 THEN 'READY' ELSE 'REVIEW' END,?
            FROM catalog_observation WHERE work_id=?""", arrayOf(System.currentTimeMillis(), work.id))
        db.execSQL("""DELETE FROM catalog_source WHERE work_id=? AND url IN
            (SELECT url FROM catalog_observation WHERE work_id=?)""", arrayOf(work.id, work.id))
        db.execSQL("""INSERT OR REPLACE INTO catalog_source(work_id,url,volume,type,page)
            SELECT o.work_id,o.url,o.volume,o.type,o.page FROM catalog_observation o
            JOIN candidates c ON c.work_id=o.work_id AND c.url=o.url AND c.type=o.type AND c.volume=o.volume
            WHERE o.work_id=? AND o.volume BETWEEN 1 AND 999 AND o.conflict=0""", arrayOf(work.id))
        // An observed related title is a local, paused suggestion, not new
        // standing permission. Existing explicit per-work settings win.
        db.execSQL("""INSERT OR IGNORE INTO subscriptions(family,name,type,first_volume,backfill,sync)
            SELECT ?,title,'ZIP',1,0,0 FROM catalog_related WHERE work_id=?""", arrayOf(work.family, work.id))
        if (expected.manual) {
            db.execSQL("""INSERT OR IGNORE INTO volume_intent(work_id,url)
                SELECT o.work_id,o.url FROM catalog_observation o
                JOIN candidates c ON c.work_id=o.work_id AND c.url=o.url AND c.type=o.type AND c.volume=o.volume
                WHERE o.work_id=? AND o.type=? AND o.volume>=? AND o.conflict=0
                    AND c.state IN ('READY','PRESENT','QUEUED','FAILED')""", arrayOf(work.id, work.type, work.firstVolume))
        }
        store.checked(work.id, null, null)
        clearPages(work.id)
        db.execSQL("UPDATE catalog_run SET status=? WHERE work_id=?", arrayOf(READY, work.id))
    }

    fun source(work: Mp4Follow, release: Mp4OrderedCandidate): String? = db.rawQuery(
        "SELECT page FROM catalog_source WHERE work_id=? AND url=? AND type=? AND volume=?",
        arrayOf(work.id.toString(), release.url, work.type, release.volume.toString())).use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    fun acknowledge(id: Long, expected: Run) {
        require(expected.status == READY)
        db.delete("catalog_run", "work_id=? AND token=? AND status=?", arrayOf(id.toString(), expected.token, READY))
    }
}
