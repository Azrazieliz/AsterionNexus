package com.asterion.videoflow

import java.util.UUID

/** Encrypted by the existing retry vault as one object. A retry must use the
 * upload destination chosen for this job, not whichever browsing account
 * happens to be open after a process restart. Null is device-only. */
internal data class DirectSubmission(val root:UUID,val address:String,val destination:String?){
    init {
        require(destination==null||destination.length==36&&UUID.fromString(destination).toString()==destination)
        require(address.isNotBlank())
    }
    fun encode()=PREFIX+root+"\n"+destination.orEmpty()+"\n"+address
    companion object{
        private const val PREFIX="nexus-direct-selection/2\n"
        fun decode(root:UUID,encoded:String):DirectSubmission{
            // Old direct receipts have no proven destination. Check their
            // existing registry identity, never infer a new account grant.
            if(!encoded.startsWith(PREFIX))return DirectSubmission(root,encoded,null)
            val fields=encoded.removePrefix(PREFIX).split('\n',limit=3)
            require(fields.size==3&&fields[0]==root.toString())
            return DirectSubmission(root,fields[2],fields[1].takeIf{it.isNotBlank()})
        }
    }
}
