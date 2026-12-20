package com.asterion.nexus

/** An already browsed folder and the recursive search catalogue can hold
 * different observations of a path. Keep a complete observation, never
 * combine an ID, checksum, extent or clock taken from different rows. */
internal object NexusCloudSearchMerge {
    data class Key(val account:String,val path:String)
    data class Revision(val id:String,val clock:Long,val size:Long,val checksum:String?,val folder:Boolean){
        val knownId=id.toLongOrNull()?.takeIf{it>0}
        val weight=(if(knownId!=null)8 else 0)+(if(clock>0)4 else 0)+
            (if(size>=0)2 else 0)+(if(checksum!=null)1 else 0)
    }
    data class Result<T>(val rows:List<T>,val conflicts:Set<Key>)

    /** The recursive result wins a tie, not a conflict. An ordered provider
     * modification clock may supersede evidence only for the same object. */
    fun <T:Any> reconcile(hints:List<T>,indexed:List<T>,key:(T)->Key,revision:(T)->Revision):Result<T>{
        val rows=linkedMapOf<Key,T>()
        val conflicts=linkedSetOf<Key>()
        fun add(row:T){
            val address=key(row)
            if(address in conflicts)return
            val prior=rows[address]
            if(prior==null){rows[address]=row;return}
            val before=revision(prior)
            val current=revision(row)
            val bothIdentified=before.knownId!=null&&current.knownId!=null
            val bothTimed=before.clock>0&&current.clock>0
            val differentClock=bothTimed&&before.clock!=current.clock
            val changedObject=before.folder!=current.folder||bothIdentified&&before.knownId!=current.knownId
            val orderedReplacement=!changedObject&&bothIdentified&&differentClock
            val contradictory=changedObject||differentClock||
                !before.folder&&before.size>=0&&current.size>=0&&before.size!=current.size||
                before.checksum!=null&&current.checksum!=null&&before.checksum!=current.checksum
            when{
                orderedReplacement->{if(current.clock>before.clock)rows[address]=row}
                contradictory->{rows.remove(address);conflicts+=address}
                current.weight>=before.weight->rows[address]=row
            }
        }
        hints.forEach(::add)
        indexed.forEach(::add)
        return Result(rows.values.toList(),conflicts.toSet())
    }
}
