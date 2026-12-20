package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Only private content-addressed section scratch can be re-created here.
 * A signed section receipt, a retained parent and a published document
 * remain separate and immutable. */
internal object NexusWritingSectionScratch {
    private val p=NexusCorpusProtocol
    private const val BLOCK=65536

    fun location(base:File,sha:String):File{
        require(base.isDirectory&&base.canonicalFile==base&&p.sha.matches(sha))
        return File(base,"$sha.txt").also{
            require(it.canonicalFile==it&&!Files.isSymbolicLink(it.toPath())&&(!it.exists()||it.isFile))
        }
    }

    private fun matches(file:File,sha:String,extent:Long,check:()->Unit):Boolean{
        require(extent>0L&&p.sha.matches(sha))
        check()
        if(!file.isFile||file.length()!=extent)return false
        val hash=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(BLOCK)
        file.inputStream().use{input->
            var left=extent
            while(left>0L){
                check()
                val n=input.read(block,0,minOf(left,block.size.toLong()).toInt())
                if(n<0)return false
                require(n>0)
                hash.update(block,0,n);left-=n
            }
            if(input.read()!=-1)return false
        }
        check()
        return p.hex(hash.digest())==sha
    }

    fun retained(base:File,receipt:JSONObject,check:()->Unit):Boolean{
        val sha=receipt.getString("literalSha256")
        return matches(location(base,sha),sha,receipt.getLong("bytes"),check)
    }

    /** Compare the actual native operation evidence, not merely a string
     * that happens to have the intended subject or length. */
    fun requireReproduction(original:JSONObject,replay:JSONObject){
        require(NexusReviewStatements.same(original,replay)){
            "This section no longer reproduces its original signed Writing checkpoint. The original progress was kept."
        }
    }

    fun store(base:File,receipt:JSONObject,bytes:ByteArray,check:()->Unit,
              admit:(Long)->Unit,replacePrivate:(File)->Unit,syncDirectory:()->Unit){
        val sha=receipt.getString("literalSha256")
        val extent=receipt.getLong("bytes")
        require(extent==bytes.size.toLong()&&extent>0L&&p.sha.matches(sha))
        val dest=location(base,sha)
        if(matches(dest,sha,extent,check))return
        admit(extent)
        val pending=File.createTempFile("section-",null,base)
        try{
            FileOutputStream(pending).use{out->
                var offset=0
                while(offset<bytes.size){
                    check()
                    val n=minOf(BLOCK,bytes.size-offset)
                    out.write(bytes,offset,n);offset+=n
                }
                check()
                out.fd.sync()
            }
            require(matches(pending,sha,extent,check)){"The regenerated Writing scratch did not match the retained literal."}
            check()
            if(dest.exists())replacePrivate(dest)
            Files.move(pending.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory()
            require(matches(dest,sha,extent,check)){"The exact Writing scratch did not reopen."}
        }finally{pending.delete()}
    }
}
