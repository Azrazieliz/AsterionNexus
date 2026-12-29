package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import java.nio.FloatBuffer

/** Re-rank the existing translator's own completed alternatives. Never cut a
 * guessed English suffix out of a joint translation, feed OCR back as approved
 * wording, or borrow a neighbour from a different book, edition or chapter. */
internal object NexusProseContext {
    const val MARKER = ":passage-pair-v1"
    data class Prior(val key:String,val original:String,val english:String) {
        val fingerprint get()=NexusLorePolicy.digest(key+":"+NexusLorePolicy.digest(original)+":"+NexusLorePolicy.digest(english))
    }
    data class Candidate(val english:String,val tokens:List<Long>,val rank:Double)
    data class Pick(val english:String,val compared:Int=0)
    data class Evidence(val prior:Prior,val compared:Int)

    fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE prose_context(run TEXT NOT NULL,address TEXT NOT NULL,
            preceding TEXT NOT NULL,fingerprint TEXT NOT NULL,compared INTEGER NOT NULL,
            PRIMARY KEY(run,address))""")
    }

    /** The immediately preceding translated occurrence only. Plain-text parts
     * correspond to line ranges; a blank or untranslated line is a hard break.
     * Other formats may not cross an archive member or extracted page. */
    fun prior(db:SQLiteDatabase, run:String, source:String, language:String, revision:String,
              part:Int, member:String, sequence:Int):Prior? {
        if(!revision.contains("$MARKER:"))return null
        if(revision.contains(":epub-reading-order-")&&
            member.substringAfterLast('.').lowercase() !in setOf("xhtml","html","htm"))return null
        val beforePart=if(sequence>0)part else {
            if(part==0 || !revision.contains(":utf8-ranges-v5:"))return null
            part-1
        }
        val beforeSequence=if(sequence>0)sequence-1 else db.rawQuery(
            "SELECT count FROM prose_parts WHERE run=? AND part=?",arrayOf(run,beforePart.toString())
        ).use { c->
            check(c.moveToFirst()){"Previous paragraph evidence unavailable."}
            c.getInt(0)-1
        }
        if(beforeSequence<0)return null
        return db.rawQuery("""SELECT member,address,original,english FROM prose_segments
            WHERE run=? AND part=? AND sequence=?""",arrayOf(run,beforePart.toString(),beforeSequence.toString())).use { c->
            check(c.moveToFirst()){"Previous passage unavailable."}
            val previous=Prior(c.getString(1),c.getString(2),c.getString(3))
            check((beforePart!=part || c.getString(0)==member) && previous.english.isNotBlank() &&
                NexusProseReview.address(source,language,beforePart,c.getString(0),beforeSequence,previous.original)==previous.key)
            previous
        }
    }

    fun evidence(db:SQLiteDatabase, run:String, address:String, prior:Prior?):Evidence? =
        db.rawQuery("SELECT preceding,fingerprint,compared FROM prose_context WHERE run=? AND address=?",
            arrayOf(run,address)).use { row->
            if(!row.moveToFirst())return@use null
            check(prior!=null && row.getString(0)==prior.key && row.getString(1)==prior.fingerprint &&
                row.getInt(2) in 2..4){"The surrounding passage changed. Reopen this draft."}
            Evidence(prior,row.getInt(2))
        }

    /** Log P(current wording and its EOS | exact source pair, known English
     * prefix). Decoder row i predicts token i+1. Do not score the supplied
     * prefix, the decoder start marker, or a stale padded tail. */
    fun score(logits:FloatBuffer, vocabulary:Int, prefixLength:Int, next:List<Long>,
              stop:()->Boolean):Double? {
        if(prefixLength<1 || next.size<2 || vocabulary !in 1..500_000)return null
        val rows=prefixLength.toLong()+next.size-1
        if(rows*vocabulary!=logits.limit().toLong())return null
        var sum=0.0
        for((index,id) in next.withIndex()){
            if(Thread.currentThread().isInterrupted || (index%16==0 && stop()))throw InterruptedException()
            if(id<0 || id>=vocabulary.toLong())return null
            val first=(prefixLength-1+index)*vocabulary
            val chosen=logits.get(first+id.toInt()).toDouble()
            if(!chosen.isFinite())return null
            var peak=chosen
            for(i in 0 until vocabulary)peak=maxOf(peak,logits.get(first+i).toDouble())
            if(!peak.isFinite())return null
            var partition=0.0
            for(i in 0 until vocabulary)partition+=kotlin.math.exp(logits.get(first+i).toDouble()-peak)
            if(!partition.isFinite() || partition<1.0)return null
            sum+=chosen-peak-kotlin.math.ln(partition)
        }
        return sum/next.size
    }

    /** All surviving alternatives must share the same comparison. A missing
     * row or a decoder exporting last-step logits only retains standalone order. */
    fun select(original:String,terms:Map<String,String>,ordered:List<Candidate>,
               admissible:(String)->Boolean={true},compare:(List<Candidate>)->List<Double>?):Pick {
        require(ordered.size in 1..4 && ordered.all{it.rank.isFinite()})
        val eligible=ordered.filter { choice->
            choice.english.isNotBlank() && choice.english!=original.trim() &&
                choice.english.none { it.isISOControl() } && admissible(choice.english) &&
                try { NexusLorePolicy.checked(original,choice.english,terms);true }
                catch(_:IllegalArgumentException){false}
        }.distinctBy{it.english}
        if(eligible.isEmpty())throw NexusProseWording.Missing(ordered.first().english)
        if(eligible.size==1)return Pick(eligible.first().english)
        val scores=compare(eligible)
        if(scores==null || scores.size!=eligible.size || !scores.all(Double::isFinite))
            return Pick(eligible.first().english)
        // Equal evidence from standalone and contextual sequence likelihood;
        // preserve the original deterministic beam order for ties.
        val best=eligible.indices.maxBy { eligible[it].rank+scores[it] }
        return Pick(eligible[best].english,eligible.size)
    }
}
