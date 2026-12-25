package com.asterion.nexus

import java.io.File
import java.security.MessageDigest

/** Verify exact bytes from a private retained intake snapshot. A URI or
 * same-name file is never sufficient evidence of immutable source identity. */
internal object NexusKnowledgeSourcePin{
    fun sha256(file:File,checkpoint:()->Unit={}):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val block=ByteArray(128*1024)
            while(true){checkpoint();val n=input.read(block);if(n<0)break;require(n>0);digest.update(block,0,n)}
        }
        return digest.digest().joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')}
    }
    fun verify(file:File,sha:String,bytes:Long,checkpoint:()->Unit={}):File{
        require(file.canonicalFile==file&&file.isFile&&bytes>0L&&file.length()==bytes&&
            sha.matches(Regex("[0-9a-f]{64}"))&&sha256(file,checkpoint)==sha){
            "The exact Knowledge evidence snapshot is missing or changed; no substitute was used."
        }
        return file
    }
}
