package com.asterion.nexus

/** Exact reachability accounting by immutable provider object, not by
 * nominal architecture capacity, nor by summing every edition's block
 * references. The archive contains model packages and their signed manifests,
 * not ordinary Library media or the separately retained optimizer journals. */
internal object NexusLearningCloudFootprint {
    data class Pin(val objectId:Long,val modified:Long)
    data class Reference(val path:String,val bytes:Long,val observed:Pin?)
    data class Result(val present:Long,val required:Long,val activeVerified:Long,val supersededOnly:Long,
                      val unclassified:Long,val unknownFolders:Long,val uncoveredEditions:Int,val uncoveredLogical:Long){
        private fun gb(n:Long)="%.3f GB".format(java.util.Locale.ROOT,n/1_000_000_000.0)
        fun label()="TeraBox learning archive: ${gb(present)} present; ${gb(required)} unique known active and predecessor bytes (${gb(activeVerified)} verified present); ${gb(supersededOnly)} superseded-only; ${gb(unclassified)} unclassified."+
            (if(uncoveredEditions>0)" $uncoveredEditions accepted edition(s), ${gb(uncoveredLogical)} logical model bytes, lack a verified roster." else "")+
            (if(unknownFolders>0)" $unknownFolders unclassified subfolder(s) not included." else "")+
            " Optimizer journals and Library originals are excluded. No deletion performed."
    }
    class Accumulator(private val uncoveredEditions:Int,private val uncoveredLogical:Long){
        private data class Expected(val bytes:Long,var active:Boolean,val pins:MutableSet<Pin> = HashSet())
        private val expected=HashMap<String,Expected>();private val seen=HashSet<String>()
        private var total=0L;private var active=0L;private var old=0L;private var unknown=0L;private var folders=0L
        fun retain(reference:Reference,required:Boolean){
            require(reference.path.startsWith("/Asterion Learning/")&&reference.bytes>0)
            val e=expected.getOrPut(reference.path){Expected(reference.bytes,required)}
            require(e.bytes==reference.bytes){"Conflicting immutable archive extent"}
            e.active=e.active||required
            reference.observed?.let{require(it.objectId>0&&it.modified>0);e.pins.add(it)}
        }
        fun observe(path:String,bytes:Long,folder:Boolean,id:Long,modified:Long){
            require(seen.add(path)&&id>0)
            if(folder){folders=Math.addExact(folders,1L);return}
            require(bytes>=0);total=Math.addExact(total,bytes)
            val e=expected[path]
            if(e==null||e.bytes!=bytes||Pin(id,modified) !in e.pins)unknown=Math.addExact(unknown,bytes)
            else if(e.active)active=Math.addExact(active,bytes)else old=Math.addExact(old,bytes)
        }
        fun finish():Result{
            val needed=expected.values.filter{it.active}.fold(0L){sum,e->Math.addExact(sum,e.bytes)}
            require(total==Math.addExact(Math.addExact(active,old),unknown)&&active<=needed)
            return Result(total,needed,active,old,unknown,folders,uncoveredEditions,uncoveredLogical)
        }
    }
}
