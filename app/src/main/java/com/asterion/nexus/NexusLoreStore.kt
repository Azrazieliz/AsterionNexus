package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Owner-approved terminology and immutable, series-scoped translation memory.
 * No inferred series membership, remote text transmission or cross-series leakage. */
internal object NexusLorePolicy {
    fun digest(value:String):String=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun seriesKey(label:String):String{
        val value=Normalizer.normalize(label.trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        require(value.isNotBlank()&&value.length<=160){"Series name must contain 1–160 characters"}
        return "series:"+digest(value)
    }
    fun parse(input:String):Map<String,String>{
        require(input.length<=65536){"Glossary is too large"}
        val result=linkedMapOf<String,String>()
        input.lineSequence().filter{it.isNotBlank()}.forEach{line->
            val source=line.substringBefore("=>").trim()
            val target=line.substringAfter("=>","").trim()
            require(source.isNotBlank()&&target.isNotBlank()&&source.length<=512&&target.length<=512){"Use one source => English entry per line"}
            require(NexusTranslationQueue.hasCjk(source)){"Each source entry must contain original-language text"}
            require(!NexusTranslationQueue.hasCjk(target)){"Use English for the approved translation"}
            require(!result.containsKey(source)){"Duplicate source entry: "+source}
            result[source]=target
        }
        require(result.size<=1000){"Glossary exceeds 1000 entries"}
        return result
    }
    fun fingerprint(scope:String,terms:Map<String,String>):String=digest(scope+"\u0000"+terms.toSortedMap().entries.joinToString("\u0000"){it.key+"\u0001"+it.value})
    fun required(source:String,terms:Map<String,String>):List<String>{
        val targets=linkedSetOf<String>()
        occurrences(source,terms){_,_,target->targets.add(target)}
        return targets.toList()
    }
    fun occurrences(source:String,terms:Map<String,String>,accept:(Int,Int,String)->Unit){
        val occupied=java.util.BitSet()
        for((term,target) in terms.entries.sortedByDescending{it.key.length}){
            require(term.isNotEmpty())
            var from=0
            while(from<source.length){
                val i=source.indexOf(term,from)
                if(i<0)break
                val end=i+term.length
                val next=occupied.nextSetBit(i)
                if(next<0 || next>=end){
                    occupied.set(i,end)
                    accept(i,end,target)
                }
                from=end
            }
        }
    }
    fun checked(source:String,output:String,terms:Map<String,String>):String{
        require(output.isNotBlank()&&!NexusTranslationQueue.hasCjk(output)){"Translation incomplete; original-language text remains"}
        for(target in required(source,terms)){
            val left = if (target.first().isLetterOrDigit()) "(?<![\\p{L}\\p{M}\\p{N}])" else ""
            val right = if (target.last().isLetterOrDigit()) "(?![\\p{L}\\p{M}\\p{N}])" else ""
            require(Regex(left + Regex.escape(target) + right).containsMatchIn(output)) {
                "Lore review required: missing approved wording '" + target.take(100) + "'"
            }
        }
        return output
    }
}

internal class NexusLoreStore(context:Context){
    private val app=context.applicationContext
    private class DB(c:Context):SQLiteOpenHelper(c,"nexus_lore_v1.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE bindings(sha TEXT PRIMARY KEY,scope TEXT NOT NULL,label TEXT NOT NULL)")
            db.execSQL("CREATE TABLE terms(scope TEXT NOT NULL,source TEXT NOT NULL,target TEXT NOT NULL,PRIMARY KEY(scope,source))")
            db.execSQL("CREATE TABLE memory(scope TEXT NOT NULL,policy TEXT NOT NULL,engine TEXT NOT NULL,source_hash TEXT NOT NULL,source TEXT NOT NULL,target TEXT NOT NULL,PRIMARY KEY(scope,policy,engine,source_hash))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){error("No destructive lore migration")}
    }
    data class Snapshot(val scope:String,val label:String,val terms:Map<String,String>){
        val policy=NexusLorePolicy.fingerprint(scope,terms)
    }
    fun snapshot(sha:String):Snapshot{
        require(sha.matches(Regex("[a-f0-9]{64}")))
        val h=DB(app)
        try{
            val db=h.readableDatabase
            db.beginTransactionNonExclusive()
            try{
                var scope="book:"+sha
                var label=""
                db.rawQuery("SELECT scope,label FROM bindings WHERE sha=?",arrayOf(sha)).use{c->if(c.moveToFirst()){scope=c.getString(0);label=c.getString(1)}}
                val terms=linkedMapOf<String,String>()
                db.rawQuery("SELECT source,target FROM terms WHERE scope=? ORDER BY source",arrayOf(scope)).use{c->while(c.moveToNext())terms[c.getString(0)]=c.getString(1)}
                db.setTransactionSuccessful()
                return Snapshot(scope,label,terms)
            }finally{db.endTransaction()}
        }finally{h.close()}
    }
    fun save(sha:String,label:String,input:String){
        require(sha.matches(Regex("[a-f0-9]{64}")))
        val name=label.trim()
        val scope=if(name.isBlank())"book:"+sha else NexusLorePolicy.seriesKey(name)
        val terms=NexusLorePolicy.parse(input)
        val h=DB(app)
        try{
            val db=h.writableDatabase
            db.beginTransaction()
            try{
                db.insertWithOnConflict("bindings",null,ContentValues().apply{put("sha",sha);put("scope",scope);put("label",name)},SQLiteDatabase.CONFLICT_REPLACE)
                // Merge approved additions/corrections, never erase other books' terms.
                for((source,target) in terms)db.insertWithOnConflict("terms",null,ContentValues().apply{put("scope",scope);put("source",source);put("target",target)},SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{h.close()}
    }
    fun translate(snapshot:Snapshot,engine:String,source:String,infer:()->String):String{
        snapshot.terms[source]?.let{return NexusLorePolicy.checked(source,it,snapshot.terms)}
        val hash=NexusLorePolicy.digest(source)
        val args=arrayOf(snapshot.scope,snapshot.policy,engine,hash)
        val h=DB(app)
        try{
            val db=h.writableDatabase
            db.rawQuery("SELECT source,target FROM memory WHERE scope=? AND policy=? AND engine=? AND source_hash=?",args).use{c->
                if(c.moveToFirst()&&c.getString(0)==source)return NexusLorePolicy.checked(source,c.getString(1),snapshot.terms)
            }
            val result=NexusLorePolicy.checked(source,infer(),snapshot.terms)
            db.insertWithOnConflict("memory",null,ContentValues().apply{
                put("scope",snapshot.scope);put("policy",snapshot.policy);put("engine",engine);put("source_hash",hash);put("source",source);put("target",result)
            },SQLiteDatabase.CONFLICT_IGNORE)
            return result
        }finally{h.close()}
    }
}
