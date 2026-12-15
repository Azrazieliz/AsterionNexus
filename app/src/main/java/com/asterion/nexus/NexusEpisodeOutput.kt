package com.asterion.nexus

import androidx.work.WorkInfo
import java.util.UUID

/** Resolve the MP4 through the Library row that the renderer issued, not
 * the first row with matching bytes. The exact-packet project's digest
 * includes source locations and revision pins. Rebuilding the old digest
 * from title and SHA list silently selected the wrong (or no) journal. */
internal object NexusEpisodeOutput {
    private fun kind(encoded:Boolean)=if(encoded)"nexus-video-edit" else "nexus-assembly"

    private fun origin(journal:String,encoded:Boolean):String {
        require(NexusAssemblyRequest.HEX.matches(journal))
        return if(encoded)NexusOriginalStore.sourceKey("video-edl-v2:"+journal) else journal
    }

    private fun registered(registry:NexusRegistry,sha:String,encoded:Boolean,location:Long,
                           origin:String?):Pair<Long,String> {
        require(NexusAssemblyRequest.HEX.matches(sha) && (location>0L || origin!=null))
        val where=if(location>0L)"id=?" else "origin_key=?"
        val selector=if(location>0L)location.toString() else requireNotNull(origin)
        return registry.retainedResultIndex().use{library->
            library.readableDatabase.rawQuery("""SELECT id,origin_key FROM locations
                WHERE $where AND sha256=? AND source_kind=? AND account_key='device' LIMIT 2""",
                arrayOf(selector,sha,kind(encoded))).use{cursor->
                check(cursor.moveToFirst()){"The assembled MP4 location is no longer available."}
                val row=cursor.getLong(0) to cursor.getString(1)
                check(!cursor.moveToNext() && row.first>0 && NexusAssemblyRequest.HEX.matches(row.second)
                    && (origin==null || row.second==origin)){"The saved MP4 no longer matches this project."}
                row
            }
        }
    }

    fun journal(registry:NexusRegistry,item:NexusRegistry.Item,transcoded:String?):String {
        val expected=transcoded?.let{origin(it,true)}
        require(item.locationId>0 && item.length>0 && item.sourceKind==kind(transcoded!=null)
            && item.accountKey=="device")
        val row=registered(registry,item.sha256,transcoded!=null,item.locationId,expected)
        return transcoded?:row.second
    }

    /** WorkManager is private to Nexus. This commitment is a consistency
     * check on the receipt, not a substitute for re-opening the Registry. */
    fun binding(id:UUID,pin:String?,join:String?,sha:String,location:Long,journal:String,
                encoded:Boolean):String{
        require(location>0 && NexusAssemblyRequest.HEX.matches(sha) && (pin==null)==(join==null))
        require(listOfNotNull(pin,join).all{NexusAssemblyRequest.HEX.matches(it)})
        return NexusOriginalStore.sourceKey(
            "nexus-episode-output/1:$id:$pin:$join:$sha:$location:"+kind(encoded)+":"+origin(journal,encoded))
    }

    fun resolve(registry:NexusRegistry,job:WorkInfo):NexusRegistry.Item {
        val pin=NexusEpisodeAssemblyWorker.requestPin(job.tags)
        val data=job.outputData
        val sha=requireNotNull(NexusAssemblyAdmission.output(job.state==WorkInfo.State.SUCCEEDED,pin,
            data.getString("order"),data.getString("original")))
        val journal=requireNotNull(data.getString("assembly_journal"))
        val encoded=data.getBoolean("transcoded",false)
        val location=data.getLong("output_location",0L)
        val proof=data.getString("output_binding")
        if(location!=0L || proof!=null){
            require(proof==binding(job.id,pin,data.getString("join_binding"),sha,location,journal,encoded))
        }else{
            // Earlier location-aware remux jobs guessed an unpinned project
            // digest. Even if it exists it may refer to another selection.
            require(encoded || data.getLongArray("source_locations").isNullOrEmptyArray())
        }
        val row=registered(registry,sha,encoded,location,origin(journal,encoded))
        val item=requireNotNull(registry.findLocation(row.first,sha))
        require(item.sourceKind==kind(encoded) && item.accountKey=="device" && item.length>0)
        return item
    }

    private fun LongArray?.isNullOrEmptyArray() = this==null || isEmpty()
}
