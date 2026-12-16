package com.asterion.nexus

import java.util.concurrent.CancellationException

/** Home is a projection, never a new Library index. A broken optional source
 * or category cannot turn independent, local shelves into a failed lookup. */
internal object NexusHomeShelves {
    private val categories=listOf("Images","Videos","Books")
    data class Read<T>(val shelves:Map<String,List<T>>,val failed:Boolean)
    fun <T> read(load:(String)->List<T>):Read<T>{
        var failed=false
        val shelves=categories.associateWith{category->
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            try{load(category)}
            catch(cancel:CancellationException){throw cancel}
            catch(interrupted:InterruptedException){throw interrupted}
            catch(_:Exception){failed=true;emptyList()}
        }
        return Read(shelves,failed)
    }

    /** Successful, empty bounded lookups also count as attempts. Otherwise
     * returning from each picture can trigger another dozen folder reads.
     * Each shelf keeps its own clock. A rollback must not suppress a retry. */
    fun due(now:Long,lastChecked:Long):Boolean=
        lastChecked<=0L||now<lastChecked||now-lastChecked>=10*60_000L

    /** Local admission time and provider modification time aren't the same
     * clock. Preserve each order, alternating while both have content, then
     * let the remaining source use every free place. */
    fun <T> mix(device:List<T>,cloud:List<T>,places:Int):List<T>{
        require(places>=0)
        return buildList {
            var slot=0
            while(size<places&&(slot<device.size||slot<cloud.size)){
                if(slot<device.size)add(device[slot])
                if(size<places&&slot<cloud.size)add(cloud[slot])
                slot++
            }
        }
    }

    /** Resolve just the original, ordered strip against newly checked rows.
     * An incoming page, same-name replacement or ambiguous row can't occupy
     * the old slot. The viewer handles a missing selected key explicitly. */
    fun <T> resolve(keys:List<String>,current:List<T>,keyOf:(T)->String):List<T>{
        val indexed=current.groupBy(keyOf)
        return keys.distinct().mapNotNull{indexed[it]?.singleOrNull()}
    }

    data class MediaRevision(val scope:String,val path:String,val id:Long,val size:Long,val at:Long,
                             val checksum:String?=null)

    /** A recent directory and the retained account catalogue may disagree.
     * Choose the latest observed version, never whichever query returned
     * first. A tied clock with incompatible IDs / lengths needs a refresh. */
    fun <T> recent(entries:List<T>,onConflict:(String)->Unit={},observe:(T)->MediaRevision?):List<T>{
        val newest=linkedMapOf<Pair<String,String>,Pair<MediaRevision,T>>()
        val conflicts=mutableSetOf<Pair<String,String>>()
        for(entry in entries){
            val revision=observe(entry)?:continue
            val key=revision.scope to revision.path
            val prior=newest[key]?.first
            if(prior==null||revision.at>prior.at){
                newest[key]=revision to entry
                conflicts.remove(key)
            }else if(revision.at==prior.at){
                when{
                    revision.id!=prior.id||revision.size!=prior.size->conflicts.add(key)
                    prior.checksum.isNullOrBlank()&&!revision.checksum.isNullOrBlank()->newest[key]=revision to entry
                    !revision.checksum.isNullOrBlank()&&revision.checksum!=prior.checksum->conflicts.add(key)
                }
            }
        }
        conflicts.map{it.first}.distinct().forEach(onConflict)
        return newest.filterKeys{it !in conflicts}.values.sortedByDescending{it.first.at}.map{it.second}
    }
}
