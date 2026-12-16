package com.asterion.nexus

/** Navigation only. Keep the opaque Android IDs, human labels and exact
 * grant together. The current grant is rechecked before a spool can open. */
internal data class NexusDeviceTrail(
    val tree:String,val connection:String,val ids:List<String>,val names:List<String>
){
    init{
        require(tree.isNotBlank()&&connection.isNotBlank())
        require(ids.isNotEmpty()&&ids.size==names.size&&ids.toSet().size==ids.size)
        require(ids.none{it.isBlank()}&&names.none{it.isBlank()})
    }

    fun record():List<String> = listOf(tree,connection)+ids+names

    fun through(count:Int):NexusDeviceTrail?{
        require(count in 0..ids.size)
        return if(count==0)null else copy(ids=ids.take(count),names=names.take(count))
    }

    fun child(id:String,name:String):NexusDeviceTrail =
        copy(ids=ids+id,names=names+name.ifBlank{"Device folder"})

    companion object{
        // An explicit On this phone entry is not a search jump (three
        // fields) or a saved path (four or more). It carries no URI or
        // authority. Only consume this after any pending path has restored.
        val rootRequest=listOf("device:registered-root:1")
        fun read(record:List<String>):NexusDeviceTrail?{
            if(record.size<4||record.size%2!=0)return null
            val middle=record.size/2+1
            return try{
                NexusDeviceTrail(record[0],record[1],record.subList(2,middle),record.subList(middle,record.size))
            }catch(_:IllegalArgumentException){null}
        }
    }
}
