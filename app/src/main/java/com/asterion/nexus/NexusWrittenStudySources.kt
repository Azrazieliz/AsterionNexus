package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Exact source files are held in one private read scope, not embedded in
 * the JNI request or emitted as giant JSON strings. Both the native study
 * and local signed constructor verify their full byte ranges independently. */
internal class NexusWrittenStudySources private constructor(
    private val lease:NexusPortableStage.Lease,private val directory:File,
    private val producer:NexusPrivateReviewSource.Binding,private val signal:CancellationSignal,
    private var remaining:Long
):Closeable{
    private val p=NexusCorpusProtocol
    private val known=linkedMapOf<String,JSONObject>()
    private fun source(sha:String)=File(directory,"$sha.source").also{require(p.sha.matches(sha)&&it.canonicalFile==it)}
    override fun close()=lease.close()
    fun witness()=JSONObject().put("capsule",lease.directory.name).put("source",directory.name)

    private fun capture(expected:String?,extent:Long,resource:String?,supply:((ByteArray,Int)->Unit)->Unit):JSONObject{
        require(extent<=remaining)
        val temp=File(directory,"capture.partial");require(temp.canonicalFile==temp&&temp.createNewFile())
        val hash=MessageDigest.getInstance("SHA-256");var bytes=0L
        temp.outputStream().use{out->supply{data,n->
            signal.throwIfCanceled();require(n in 1..data.size&&n.toLong()<=remaining&&n.toLong()<=NexusPhoneBudget.spendable(directory))
            out.write(data,0,n);hash.update(data,0,n);remaining-=n;bytes=Math.addExact(bytes,n.toLong())
        };out.fd.sync()}
        require(bytes>0&&(extent<0||extent==bytes))
        val sha=p.hex(hash.digest());require((expected==null||sha==expected)&&sha !in known)
        require(temp.renameTo(source(sha))&&source(sha).setReadOnly())
        return JSONObject().put("sha256",sha).put("bytes",bytes).apply{resource?.let{put("resource",it)}}.also{known[sha]=it}
    }
    fun selected(c:Context,uri:Uri):JSONObject=
        checkNotNull(c.contentResolver.openAssetFileDescriptor(uri,"r",signal)).use{fd->
            fd.createInputStream().use{input->
                capture(null,fd.length,null){write->
                    val buffer=ByteArray(65536);signal.setOnCancelListener{runCatching{input.close()}}
                    try{while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break;write(buffer,n)}}
                    finally{signal.setOnCancelListener(null)}
                }
            }
        }
    fun prior(c:Context,pin:NexusPrivateReviewSource.Binding,rows:JSONArray):JSONArray{
        if(rows.length()==0)return JSONArray()
        return NexusVisualKnowledge.read(c,pin,signal){native->
            JSONArray().also{result->for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);require(row.keys().asSequence().toSet()==setOf("sha256","bytes","resource"))
                val bytes=row.getLong("bytes");val sha=row.getString("sha256");val resource=row.getString("resource")
                val copy=capture(sha,bytes,resource){write->
                    var at=0L
                    while(at<bytes){
                        signal.throwIfCanceled();val end=at+minOf(PAGE.toLong(),bytes-at)
                        val block=native.range(resource,at,end);require(block.size.toLong()==end-at)
                        write(block,block.size);at=end
                    }
                }
                require(p.same(row,copy));result.put(copy)
            }}
        }
    }
    fun bind(pin:NexusPrivateReviewSource.Binding,candidate:JSONObject,study:JSONObject,maximum:Long,signal:CancellationSignal):JSONArray{
        require(pin==producer&&study.getString("creator")==pin.namespace&&study.getString("revision")==pin.revision&&study.getString("writtenStudyTransport")==TRANSPORT)
        val data=candidate.getJSONArray("chunks");val pages=JSONArray();val offsets=HashMap<String,Long>();var total=0L
        val roots=candidate.getJSONArray("ownedRoots").let{a->(0 until a.length()).map(a::getString).toSet()}
        val evidence=candidate.getJSONArray("evidenceRoots").let{a->(0 until a.length()).map(a::getString).toSet()}
        val roster=HashSet<String>();val declaredPages=HashMap<String,JSONArray>();val resources=candidate.getJSONObject("records").getJSONObject("objects")
        for(key in listOf("written","meshes"))study.optJSONArray(key)?.let{rows->for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val sha=row.getString("sha256");val old=checkNotNull(known[sha]);require(roster.add(sha)&&old.getLong("bytes")==row.getLong("bytes"))
            val id=row.getString("resource");require(!old.has("resource")||old.getString("resource")==id)
            val resource=resources.getJSONObject(id);val payload=resource.getJSONObject("payload")
            require(resource.getString("type")=="native:resource"&&payload.getString("mime")=="text/plain"&&payload.getString("sha256")==sha&&payload.getLong("size")==row.getLong("bytes"))
            val chunks=payload.getJSONArray("chunks");require(chunks.length().toLong()==(old.getLong("bytes")-1)/PAGE+1);declaredPages[sha]=chunks
            require((0 until chunks.length()).all{j->chunks.getJSONObject(j).getString("chunk") in evidence})
        }}
        require(roster==known.keys)
        for(i in 0 until data.length()){
            signal.throwIfCanceled();val row=data.getJSONObject(i);val digest=row.getString("expectedDigest")
            require(digest in roots&&p.sha.matches(row.getString("expectedSha256"))&&row.getInt("kind")==6)
            val descriptor=if(row.has("writtenStudyOriginal")){
                require(row.keys().asSequence().toSet()==setOf("kind","writtenStudyOriginal","sourceOffset","length","expectedDigest","expectedSha256"))
                val sha=row.getString("writtenStudyOriginal");val bytes=checkNotNull(known[sha]).getLong("bytes")
                val at=offsets[sha]?:0L;val n=row.getLong("length")
                require(row.getLong("sourceOffset")==at&&n>0&&n==minOf(PAGE.toLong(),bytes-at)&&digest in evidence)
                val declared=checkNotNull(declaredPages[sha]).getJSONObject((at/PAGE).toInt())
                require(declared.getString("chunk")==digest&&declared.getInt("kind")==6&&declared.getLong("bytes")==n)
                val file=source(sha);require(file.isFile&&file.length()==bytes)
                RandomAccessFile(file,"r").use{read->read.seek(at);val raw=ByteArray(n.toInt());read.readFully(raw)
                    require(NexusDirectWrittenCreator.chunkHash(raw)==digest&&NexusCreatorIntake.hash(raw)==row.getString("expectedSha256"))}
                offsets[sha]=at+n
                total=Math.addExact(total,n)
                JSONObject().put("kind",6).put("path",file.path).put("offset",at).put("length",n).put("expectedDigest",digest).put("expectedSha256",row.getString("expectedSha256"))
            }else{
                require(row.keys().asSequence().toSet()==setOf("kind","bytes","expectedDigest","expectedSha256"))
                total=Math.addExact(total,row.getJSONArray("bytes").length().toLong());row
            }
            require(total<=maximum);pages.put(descriptor)
        }
        require(offsets.keys==known.keys&&known.all{(sha,row)->offsets[sha]==row.getLong("bytes")})
        return pages
    }
    companion object{
        const val TRANSPORT="asterion.written-study-originals/1"
        private const val PAGE=1 shl 20
        fun open(c:Context,pin:NexusPrivateReviewSource.Binding,admission:NexusNativeTaskOptions.Admission,signal:CancellationSignal):NexusWrittenStudySources{
            val parent=checkNotNull((if(pin.kind=="knowledge")NexusKnowledgeFiles.file(c,pin)else NexusIntegratedExecutables.file(c,pin)).parentFile)
            val root=File(parent,"held-written-study");require(root.canonicalFile==root&&(root.isDirectory||root.mkdir()))
            val lease=NexusPortableStage.open(root,signal::throwIfCanceled)
            try{
                val dir=File(lease.directory,"written-source-"+java.util.UUID.randomUUID());require(dir.canonicalFile==dir&&dir.mkdir())
                val bytes=minOf(admission.resources.getLong("read_bytes"),admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes)
                return NexusWrittenStudySources(lease,dir,pin,signal,bytes)
            }catch(e:Throwable){lease.close();throw e}
        }
    }
}
