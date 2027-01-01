package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Preserve prior per-occurrence owner wording when entering the scoped
 * multilingual EPUB path. A correction is never made into a glossary term.
 * It must resolve through its old immutable address to one actual source
 * member, and the complete original phrase must occur exactly once as a
 * readable node in that member before it is eligible for the new route. */
internal object NexusEpubOccurrenceCorrections {
    data class Edit(val id:Long,val member:String,val original:String,val english:String,val oldAddress:String)
    data class Projection(val source:String,val epoch:Long,val digest:String,val edits:List<Edit>) {
        private val byMember=edits.groupBy{it.member}
        fun member(path:String):List<Edit> = byMember[path].orEmpty()
        fun proof()=JSONObject().put("epoch",epoch).put("digest",digest).put("count",edits.size)
    }
    fun epoch(db:SQLiteDatabase,source:String):Long=db.rawQuery(
        "SELECT COALESCE(MAX(id),0) FROM prose_edits WHERE source_sha=?",arrayOf(source)).use{check(it.moveToFirst());it.getLong(0)}

    fun load(db:SQLiteDatabase,source:String,terms:Map<String,String>,stop:()->Boolean={false}):Projection {
        val epoch=epoch(db,source)
        val edits=ArrayList<Edit>()
        db.rawQuery("""SELECT e.id,e.language,e.revision,e.address,e.original,e.english FROM prose_edits e
            WHERE e.source_sha=? AND e.id<=? AND e.english<>'' AND e.id=(SELECT MAX(x.id) FROM prose_edits x
                WHERE x.source_sha=e.source_sha AND x.language=e.language AND x.address=e.address AND x.id<=?)
            ORDER BY e.id""",arrayOf(source,epoch.toString(),epoch.toString())).use{rows->
            while(rows.moveToNext()){
                if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Occurrence correction projection paused")
                val id=rows.getLong(0);val language=rows.getString(1);val revision=rows.getString(2);val address=rows.getString(3)
                val original=rows.getString(4);val english=rows.getString(5)
                if(language !in setOf("ja","ko","zh","mul")||original.isBlank()||!NexusTranslationQueue.hasCjk(original))
                    throw NexusBookEnglishStaging.Incomplete("An existing correction lacks exact readable original wording")
                val run=NexusProseReview.run(source,revision)
                val member=db.rawQuery("SELECT part,member,sequence,original FROM prose_segments WHERE run=? AND address=?",arrayOf(run,address)).use{r->
                    if(!r.moveToFirst()||r.getString(3)!=original||NexusProseReview.address(source,language,r.getInt(0),r.getString(1),r.getInt(2),original)!=address)
                        throw NexusBookEnglishStaging.Incomplete("An existing correction has no exact prior EPUB passage address")
                    r.getString(1).also{if(r.moveToNext())throw NexusBookEnglishStaging.Incomplete("The prior EPUB passage address is ambiguous")}
                }
                val target=NexusBookEnglishStaging.visibleTarget(original,english,terms)
                edits.add(Edit(id,member,original,target,address))
            }
        }
        if(edits.groupingBy{it.member to it.original.trim()}.eachCount().any{it.value!=1})
            throw NexusBookEnglishStaging.Incomplete("Multiple prior corrections address indistinguishable EPUB occurrences")
        val proof=JSONObject().put("source",source).put("epoch",epoch).put("edits",JSONArray(edits.map{
            JSONObject().put("id",it.id).put("member",it.member).put("priorAddress",it.oldAddress)
                .put("original",NexusLorePolicy.digest(it.original)).put("english",NexusLorePolicy.digest(it.english))
        }))
        return Projection(source,epoch,NexusCorpusProtocol.digest(proof),edits)
    }

    /** Exact whole-node admission. Prefix/substring matches and repetitions
     * cannot authorize the target. Leave historical originals intact. */
    fun validateMember(edits:List<Edit>,visit:((String)->Unit)->Unit){
        val counts=edits.associate{it.original.trim() to 0}.toMutableMap()
        visit{literal->
            val key=literal.trim()
            if(key in counts)counts[key]=minOf(2,counts.getValue(key)+1)
        }
        if(counts.values.any{it!=1})throw NexusBookEnglishStaging.Incomplete(
            "A prior occurrence correction cannot be mapped uniquely to a complete readable source node")
    }
}
