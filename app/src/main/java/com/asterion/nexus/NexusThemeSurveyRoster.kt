package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Exact full K03 regional and whole-view observations live in the held
 * source scope, not the aggregate JNI request. The native generated pack
 * remains in that scope until the existing signed constructor consumed and
 * independently verified every chunk. No user-provided path is admitted. */
internal class NexusThemeSurveyRoster private constructor(
    private val lease:NexusPortableStage.Lease,private val directory:File,private val roster:JSONObject
):Closeable{
    private val p=NexusCorpusProtocol
    override fun close()=lease.close()
    fun witness()=JSONObject().put("capsule",lease.directory.name).put("source",directory.name)
    fun roster()=p.copy(roster)
    private fun source(role:String)=File(directory,"$role.ndjson").also{require(role in listOf("originals","surveys")&&it.canonicalFile==it)}

    private fun verifyRows(role:String,actual:JSONArray,signal:CancellationSignal){
        val pin=roster.getJSONObject(role);val file=source(role)
        require(file.isFile&&file.length()==pin.getLong("bytes")&&actual.length()==pin.getInt("rows"))
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            var bytes=0L
            for(i in 0 until actual.length()){
                signal.throwIfCanceled()
                val max=pin.getLong("maxRowBytes")
                val line=java.io.ByteArrayOutputStream()
                while(true){
                    val b=input.read();require(b>=0&&line.size().toLong()<max)
                    if(b==10){break}
                    line.write(b)
                }
                val raw=line.toByteArray();hash.update(raw);hash.update(10.toByte());bytes=Math.addExact(bytes,raw.size.toLong()+1)
                require(raw.isNotEmpty()&&p.same(JSONObject(raw.toString(Charsets.UTF_8)),actual.getJSONObject(i))){"A retained Theme reference changed"}
            }
            require(input.read()==-1&&bytes==pin.getLong("bytes")&&p.hex(hash.digest())==pin.getString("sha256"))
        }
    }
    fun bind(candidate:JSONObject,study:JSONObject,maximum:Long,signal:CancellationSignal):JSONArray{
        require(candidate.getString("derivative")=="K03"&&candidate.getJSONObject("themeSurveyPack").getJSONObject("roster").let{p.same(it,roster)})
        for(role in listOf("originals","surveys"))verifyRows(role,study.getJSONArray(role),signal)
        val file=File(directory,"theme-issued.pack");val bytes=candidate.getJSONObject("themeSurveyPack").getLong("bytes")
        require(bytes in 1..minOf(maximum,roster.getLong("packMaximum"))&&file.canonicalFile==file&&file.isFile&&file.length()==bytes)
        val chunks=candidate.getJSONArray("chunks");val result=JSONArray();var offset=0L
        val declared=candidate.getJSONArray("ownedRoots").let{a->(0 until a.length()).map(a::getString).toSet()}
        val seen=HashSet<String>();val domain=p.utf8("chunk/v1/")+byteArrayOf(6,0)
        RandomAccessFile(file,"r").use{input->
            val buffer=ByteArray(65536)
            for(i in 0 until chunks.length()){
                signal.throwIfCanceled();val row=chunks.getJSONObject(i)
                require(row.keys().asSequence().toSet()==setOf("kind","themePackOffset","length","expectedDigest","expectedSha256")&&
                    row.getInt("kind")==6&&row.getLong("themePackOffset")==offset)
                val n=row.getLong("length");require(n in 1..(bytes-offset));val raw=MessageDigest.getInstance("SHA-256");val native=MessageDigest.getInstance("SHA-256")
                val prefix=java.nio.ByteBuffer.allocate(16+domain.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putLong(domain.size.toLong()).put(domain).putLong(n).array()
                native.update(p.utf8("ASTERION\u0000SHA256\u0000"));native.update(prefix)
                var left=n
                while(left>0){signal.throwIfCanceled();val size=minOf(buffer.size.toLong(),left).toInt();input.readFully(buffer,0,size)
                    raw.update(buffer,0,size);native.update(buffer,0,size);left-=size}
                require(p.hex(raw.digest())==row.getString("expectedSha256")&&p.hex(native.digest())==row.getString("expectedDigest")&&row.getString("expectedDigest") in declared)
                seen+=row.getString("expectedDigest")
                result.put(JSONObject().put("kind",6).put("path",file.path).put("offset",offset).put("length",n)
                    .put("expectedDigest",row.getString("expectedDigest")).put("expectedSha256",row.getString("expectedSha256")))
                offset=Math.addExact(offset,n)
            }
            require(offset==bytes&&input.read()==-1&&seen==declared)
        }
        return result
    }
    companion object{
        const val TRANSPORT="asterion.theme-survey-roster/1"
        fun open(c:Context,pin:NexusPrivateReviewSource.Binding,admission:NexusNativeTaskOptions.Admission,
                 originals:JSONArray,surveys:JSONArray,signal:CancellationSignal):NexusThemeSurveyRoster{
            val p=NexusCorpusProtocol
            require(originals.length()>=3&&surveys.length()>=3)
            val parent=checkNotNull((if(pin.kind=="knowledge")NexusKnowledgeFiles.file(c,pin)else NexusIntegratedExecutables.file(c,pin)).parentFile)
            val root=File(parent,"held-theme-survey");require(root.canonicalFile==root&&(root.isDirectory||root.mkdir()))
            val lease=NexusPortableStage.open(root,signal::throwIfCanceled)
            try{
                val dir=File(lease.directory,"theme-source-"+java.util.UUID.randomUUID());require(dir.canonicalFile==dir&&dir.mkdir())
                var remaining=minOf(admission.resources.getLong("read_bytes"),admission.maximumScratchStorageBytes,admission.maximumScratchWriteBytes)
                val roster=JSONObject()
                for((role,rows) in listOf("originals" to originals,"surveys" to surveys)){
                    val file=File(dir,"$role.ndjson");require(file.canonicalFile==file&&file.createNewFile())
                    val hash=MessageDigest.getInstance("SHA-256");var bytes=0L;var max=0L
                    file.outputStream().use{out->for(i in 0 until rows.length()){
                        signal.throwIfCanceled();val row=p.utf8(rows.getJSONObject(i).toString()+"\n")
                        require(row.size.toLong()<=minOf(remaining,NexusPhoneBudget.spendable(dir)))
                        out.write(row);hash.update(row);remaining-=row.size;bytes=Math.addExact(bytes,row.size.toLong());max=maxOf(max,row.size.toLong())
                    };out.fd.sync()}
                    require(file.length()==bytes&&file.setReadOnly())
                    roster.put(role,JSONObject().put("rows",rows.length()).put("bytes",bytes).put("maxRowBytes",max).put("sha256",p.hex(hash.digest())))
                }
                val pack=minOf(remaining,admission.resources.getLong("output_bytes"),NexusPhoneBudget.spendable(dir));require(pack>0)
                roster.put("packMaximum",pack)
                return NexusThemeSurveyRoster(lease,dir,roster)
            }catch(e:Throwable){lease.close();throw e}
        }
    }
}
