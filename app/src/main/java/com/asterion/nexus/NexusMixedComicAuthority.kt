package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** Clean scoped illustrated reading admission must not bypass an earlier
 * exact owner correction, unresolved wording, dialogue order or withdrawal.
 * Fence the complete historical source authority, including later changes,
 * rather than inventing acceptance by a different private draft route. */
internal object NexusMixedComicAuthority {
    data class Snapshot(val digest:String,val clear:Boolean)
    fun install(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_review_source_epoch ON comic_review_events(source_sha,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_review_source_region ON comic_review_events(source_sha,draft_sha,page,region_key,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_order_source_page ON comic_dialogue_events(source_sha,language,page,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_acceptance_source_epoch ON comic_acceptance(source_sha,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS comic_acceptance_source_page ON comic_acceptance(source_sha,draft_sha,page,id)")
    }
    fun snapshot(db:SQLiteDatabase,source:String):Snapshot {
        fun exists(sql:String)=db.rawQuery(sql,arrayOf(source)).use{it.moveToFirst()}
        fun epoch(table:String)=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM $table WHERE source_sha=?",arrayOf(source)).use{check(it.moveToFirst());it.getLong(0)}
        val review=epoch("comic_review_events");val order=epoch("comic_dialogue_events");val acceptance=epoch("comic_acceptance")
        val clear=!exists("SELECT 1 FROM comic_wording WHERE source_sha=? LIMIT 1")&&
            !exists("""SELECT 1 FROM comic_review_events e WHERE e.source_sha=? AND e.decision IN ('needs_revision','correct','abstain')
                AND e.id=(SELECT MAX(x.id) FROM comic_review_events x WHERE x.source_sha=e.source_sha AND x.draft_sha=e.draft_sha
                    AND x.page=e.page AND x.region_key=e.region_key) LIMIT 1""")&&
            !exists("""SELECT 1 FROM comic_dialogue_events e WHERE e.source_sha=? AND e.ordered_keys IS NOT NULL
                AND e.id=(SELECT MAX(x.id) FROM comic_dialogue_events x WHERE x.source_sha=e.source_sha AND x.language=e.language AND x.page=e.page) LIMIT 1""")&&
            !exists("""SELECT 1 FROM comic_acceptance e WHERE e.source_sha=? AND e.kind='reopened'
                AND e.id=(SELECT MAX(x.id) FROM comic_acceptance x WHERE x.source_sha=e.source_sha AND x.draft_sha=e.draft_sha AND x.page=e.page) LIMIT 1""")
        return Snapshot(NexusLorePolicy.digest("mixed-comic-authority/1:$source:$review:$order:$acceptance:$clear"),clear)
    }
}
