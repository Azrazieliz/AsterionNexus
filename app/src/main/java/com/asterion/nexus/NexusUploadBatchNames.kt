package com.asterion.nexus

/** Local suggestions only. The ordinary upload review and publisher still
 * check the reviewed destination, exact sources, and no-overwrite policy. */
internal object NexusUploadBatchNames{
    data class Plan(val issue:Int,val changes:Map<Int,String> = emptyMap(),val held:Boolean=false)

    fun propose(names:List<String>,stopped:()->Boolean={false}):Plan{
        val reserved=hashSetOf<String>()
        fun active(){
            if(stopped()||Thread.currentThread().isInterrupted)
                throw java.io.InterruptedIOException("Name review stopped")
        }
        // Reserve names that occur *later* first. Otherwise an earlier copy
        // could take "Cover (2).png" away from an unrelated original.
        for((index,name) in names.withIndex()){
            active()
            if(!NexusPhoneUpload.legalName(name))return Plan(index)
            reserved.add(NexusCloudTreeOrganization.fold(name))
        }
        if(names.size==reserved.size)return Plan(-1)
        val counters=hashMapOf<String,Long>()
        val changes=linkedMapOf<Int,String>()
        for((index,name) in names.withIndex()){
            active()
            val key=NexusCloudTreeOrganization.fold(name)
            var ordinal=counters.putIfAbsent(key,1L)?:continue
            val dot=name.lastIndexOf('.').takeIf{it in 1 until name.lastIndex}?:name.length
            val base=name.substring(0,dot)
            val extension=name.substring(dot)
            while(true){
                active()
                val candidate=base+" ("+(++ordinal)+")"+extension
                // Never truncate a stem or suffix to force numbering.
                if(!NexusPhoneUpload.legalName(candidate))return Plan(index)
                if(reserved.add(NexusCloudTreeOrganization.fold(candidate))){
                    counters[key]=ordinal
                    changes[index]=candidate
                    break
                }
            }
        }
        return Plan(changes.keys.first(),changes)
    }
}
