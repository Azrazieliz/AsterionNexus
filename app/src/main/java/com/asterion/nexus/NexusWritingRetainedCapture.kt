package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** The existing assembly seal binds final bytes to the exact full native
 * result. It can rejoin an already visible result without section scratch. */
internal object NexusWritingRetainedCapture {
    private val p=NexusCorpusProtocol
    const val ASSEMBLY="nexus.writing-assembly/1"
    private val scope=setOf("schema","plan","project","executable","revision","maximumTextBytes","knowledge",
        "qualityAccepted","canonicalWrite","measuredProduction","parentResult","signedTask","creative","outline")

    fun basis(record:JSONObject)=p.digest(p.copy(record).apply{remove("literalSha256")})

    fun matchScope(expected:JSONObject,retained:JSONObject){
        val expectedKeys=expected.keys().asSequence().toSet()
        require(expectedKeys==scope.intersect(retained.keys().asSequence().toSet())&&expectedKeys.all{key->
            p.canonical(expected.get(key))==p.canonical(retained.get(key))
        }){"The retained document no longer matches this exact Writing plan and approval."}
    }

    fun matchSeal(seal:JSONObject?,record:JSONObject,extent:Long):Boolean{
        if(seal==null)return false
        val literal=record.getString("literalSha256")
        require(extent>0L&&p.sha.matches(literal)&&
            seal.keys().asSequence().toSet()==setOf("schema","basis","sha256","bytes")&&
            seal.getString("schema")==ASSEMBLY&&seal.getString("basis")==basis(record)&&
            seal.getString("sha256")==literal&&p.integer(seal,"bytes",1L,Long.MAX_VALUE)==extent){
            "The original signed assembly does not match the retained Writing result."
        }
        return true
    }

    /** Only classify an unsealed private copy. A short or damaged payload
     * stays untouched until exact section assembly reproduces the signed result. */
    fun fullPayload(stage:File,extent:Long,sha:String,checkCanceled:()->Unit,
                    checkPrivate:(File)->Unit):File?{
        require(extent>0&&p.sha.matches(sha)&&stage.canonicalFile==stage&&!Files.isSymbolicLink(stage.toPath()))
        checkCanceled()
        if(!stage.exists())return null
        require(stage.isDirectory)
        val entries=checkNotNull(stage.listFiles())
        for(file in entries){
            require(file.name in setOf("output-0.txt","receipt.pending")&&file.canonicalFile==file&&
                file.isFile&&!Files.isSymbolicLink(file.toPath()))
            checkPrivate(file)
        }
        val payload=entries.singleOrNull{it.name=="output-0.txt"}?:return null
        val bytes=payload.length()
        require(bytes<=extent){"The private Writing stage exceeds its signed assembly length."}
        if(bytes!=extent)return null
        val digest=MessageDigest.getInstance("SHA-256")
        payload.inputStream().use{input->
            val block=ByteArray(65536)
            var remaining=extent
            while(remaining>0){
                checkCanceled()
                val count=input.read(block,0,minOf(remaining,block.size.toLong()).toInt())
                require(count>0){"The private Writing stage changed during readback."}
                remaining-=count
                digest.update(block,0,count)
            }
            require(input.read()==-1){"The private Writing stage changed during readback."}
        }
        checkCanceled()
        require(!Files.isSymbolicLink(payload.toPath())&&payload.canonicalFile==payload&&
            payload.isFile&&payload.length()==extent&&!File(stage,"receipt.json").exists())
        checkPrivate(payload)
        return payload.takeIf{p.hex(digest.digest())==sha}
    }
}
