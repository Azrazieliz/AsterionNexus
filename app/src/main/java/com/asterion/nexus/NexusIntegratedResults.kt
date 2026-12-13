package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Durable user content, separate from Knowledge and internal learned state.
 * Copies only actual native output bytes after checking their captured local
 * retention right. No generation is repeated to reconstruct a lost result. */
internal object NexusIntegratedResults {
    private val p=NexusCorpusProtocol
    private const val MAX=256L shl 20
    data class Saved(val id:String,val profile:String,val name:String,val mime:String,val file:String,
                     val bytes:Long,val sha:String,val created:Long)
    private fun root(c:Context)=File(c.filesDir.canonicalFile,"nexus-generated-content").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun sync(directory:File){
        val fd=Os.open(directory.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
    }
    fun retain(c:Context,pin:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String){
        try{retainChecked(c,pin,native,raw)}catch(failure:IOException){throw failure}
        catch(failure:Exception){throw IOException("The output was generated, but could not be retained: "+failure.message,failure)}
    }
    private fun retainChecked(c:Context,pin:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String){
        require(pin.kind=="integrated"&&pin.profile in NexusIntegratedExecutables.profiles&&p.utf8(raw).size<=8*1024*1024)
        val output=JSONObject(raw)
        val id=UUID.randomUUID().toString()
        val directory=File(root(c),"pending-$id");check(directory.mkdir())
        val files=JSONArray()
        val created=System.currentTimeMillis()
        var left=minOf(MAX,directory.usableSpace/4)
        fun save(name:String,mime:String,expected:String?,extent:Long,write:(java.io.OutputStream,MessageDigest)->Unit){
            require(extent in 1..left)
            val filename="output-"+files.length()+when(mime){
                "image/png"->".png";"image/apng"->".apng";"audio/wav","audio/x-wav"->".wav"
                "model/gltf-binary"->".glb";"text/plain"->".txt";else->".json"
            }
            val file=File(directory,filename)
            val hash=MessageDigest.getInstance("SHA-256")
            file.outputStream().use{out->write(out,hash);out.fd.sync()}
            val digest=p.hex(hash.digest())
            require(file.length()==extent&&(expected==null||expected==digest)){"Generated result bytes differ from the native receipt"}
            left-=extent
            files.put(JSONObject().put("name",name).put("mime",mime).put("file",filename).put("bytes",extent).put("sha256",digest))
        }
        try{
            val artifacts=output.optJSONArray("artifacts")
            require((artifacts?.length()?:0)<=256)
            for(i in 0 until (artifacts?.length()?:0)){
                val artifact=checkNotNull(artifacts).getJSONObject(i)
                val owner=artifact.getString("namespace");val revision=artifact.getString("revision")
                val resource=artifact.getString("resource");val sha=artifact.getString("sha256")
                val size=artifact.getLong("size")
                require(p.sha.matches(sha)&&p.sha.matches(revision))
                fun request(method:String)=JSONObject().put("method",method).put("namespace",owner)
                    .put("revision",revision).put("expected",revision).apply{
                        for(field in listOf("hostView","outputView"))if(artifact.has(field))put(field,artifact.get(field))
                    }
                save(artifact.optString("filename","Generated output"),artifact.getString("mime"),sha,size){out,hash->
                    var start=0L
                    while(start<size){
                        val end=start+minOf(32768L,size-start)
                        val packet=JSONObject(native.request(request("nativeResourceRead").put("id",resource)
                            .put("retention","local").put("start",start).put("end",end).toString()))
                        require(packet.getString("resource")==resource&&packet.getString("sha256")==sha&&
                            packet.getString("namespace")==owner&&packet.getString("revision")==revision&&
                            packet.getLong("start")==start&&packet.getLong("end")==end)
                        val bytes=packet.getJSONArray("bytes");require(bytes.length().toLong()==end-start)
                        val data=ByteArray(bytes.length()){index->bytes.getInt(index).also{require(it in 0..255)}.toByte()}
                        hash.update(data);out.write(data);start=end
                    }
                }
            }
            if(pin.profile=="E07"){
                val values=output.optJSONArray("values")
                require((values?.length()?:0)<=256)
                for(i in 0 until (values?.length()?:0)){
                    val text=values?.getJSONObject(i)?.optJSONObject("value")?.opt("text") as? String?:continue
                    if(text.isEmpty())continue
                    val bytes=p.utf8(text)
                    save("Writing candidate "+(i+1),"text/plain",null,bytes.size.toLong()){out,hash->out.write(bytes);hash.update(bytes)}
                }
            }
            if(files.length()==0&&pin.profile in setOf("E08","E09")&&
                (output.optJSONArray("objects")?.length()?:0)>0){
                val handles=output.getJSONArray("objects");require(handles.length()<=256)
                val retained=mutableListOf<kotlinx.serialization.json.JsonElement>();var extent=0L
                for(i in 0 until handles.length()){
                    val handle=handles.getJSONObject(i)
                    val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                        .put("id",handle.getString("object")).put("namespace",handle.getString("namespace"))
                        .put("revision",handle.getString("revision")).put("limit",1)
                    for(flag in listOf("hostView","outputView"))if(handle.has(flag))query.put(flag,handle.get(flag))
                    val answer=Json.parseToJsonElement(native.request(query.toString())).jsonObject
                    val rows=answer["records"] as? JsonArray?:error("Native output records unavailable")
                    val actual=rows.singleOrNull()?:error("Native output has no exact semantic record")
                    require(actual.jsonObject["id"]==JsonPrimitive(handle.getString("object")))
                    extent+=p.utf8(actual.toString()).size;require(extent<=8L*1024*1024)
                    retained.add(actual)
                }
                // Preserve exact JSON number literals from native computation.
                // Handles alone cannot survive the source output-view lease.
                val document=JsonObject(mapOf("schema" to JsonPrimitive("nexus.retained-semantic-output/1"),
                    "profile" to JsonPrimitive(pin.profile),"sourceNamespace" to JsonPrimitive(pin.namespace),
                    "sourceRevision" to JsonPrimitive(pin.revision),"records" to JsonArray(retained),
                    "knowledgeFile" to JsonPrimitive(false),"qualityAccepted" to JsonPrimitive(false)))
                val bytes=p.utf8(document.toString());require(bytes.size<=8*1024*1024)
                save(if(pin.profile=="E09")"Native Knowledge construction" else "Identification observations",
                    "application/json",null,bytes.size.toLong()){out,hash->out.write(bytes);hash.update(bytes)}
            }
            if(files.length()==0)return
            val receipt=JSONObject().put("schema","nexus.generated-content/1").put("id",id).put("profile",pin.profile)
                .put("namespace",pin.namespace).put("revision",pin.revision).put("executableSha256",pin.sha)
                .put("created",created).put("files",files).put("nativeResult",output)
                .put("qualityAccepted",false).put("knowledgeFile",false)
            val bytes=p.utf8(receipt.toString());require(bytes.size<=8*1024*1024)
            File(directory,"receipt.json").outputStream().use{it.write(bytes);it.fd.sync()}
            sync(directory)
            check(directory.renameTo(File(root(c),id)))
            sync(root(c))
        }finally{if(directory.exists())directory.deleteRecursively()}
    }
    fun retainCanvas(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal?=null){
        require(pin.kind=="integrated"&&pin.profile in setOf("E01","E02"))
        retainStream(c,pin,source,record,"png","image/png","Canvas ${record.getInt("width")} × ${record.getInt("height")}",signal)
    }
    private fun streamLimit(profile:String,mime:String,record:JSONObject):Long{
        if(profile in setOf("E01","E02")&&mime=="image/png"&&record.optString("schema")=="nexus.progressive-canvas/6"&&record.has("maximumPngBytes")){
            val expected=NexusCanvasCapacity.encoded(record.getInt("width"),record.getInt("height"))
            return p.integer(record,"maximumPngBytes",expected,expected)
        }
        if(profile!="E05"||mime!="audio/wav"||record.optString("schema")!="nexus.sound-arrangement/3"||!record.has("maximumWaveBytes"))return MAX
        return p.integer(record,"maximumWaveBytes",1L shl 20,1L shl 32)
    }
    fun retainSound(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal?=null){
        require(pin.kind=="integrated"&&pin.profile=="E05")
        retainStream(c,pin,source,record,"wav","audio/wav","Arrangement · ${record.getInt("bars")} bars",signal)
    }
    fun retainPhrases(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal){
        require(pin.kind=="integrated"&&pin.profile=="E06"&&record.getString("schema")=="nexus.vocal-phrases/1")
        retainStream(c,pin,source,record,"wav","audio/wav","Voice · ${record.getJSONArray("phrases").length()} phrases",signal)
    }
    fun retainSurface(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject){
        require(pin.kind=="integrated"&&pin.profile=="E03")
        retainStream(c,pin,source,record,"glb","model/gltf-binary","Stereo surface · "+record.getInt("triangles")+" triangles")
    }
    private fun retainStream(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,
                             suffix:String,mime:String,title:String,signal:CancellationSignal?=null){
        require(record.getString("revision")==pin.revision&&record.getString("executable")==pin.sha)
        NexusIntegratedExecutables.retained(c,pin)
        val id=UUID.randomUUID().toString()
        val dir=File(root(c),"pending-$id")
        require(dir.mkdir())
        try{
            val target=File(dir,"output-0.$suffix")
            val digest=MessageDigest.getInstance("SHA-256")
            val maximum=streamLimit(pin.profile,mime,record)
            require(source.length() in 1..maximum)
            target.outputStream().use{out->
                source.inputStream().use{input->
                    val buf=ByteArray(131072)
                    var copied=0L
                    while(true){
                        signal?.throwIfCanceled()
                        val n=input.read(buf)
                        if(n<0)break
                        copied+=n
                        require(copied<=maximum)
                        digest.update(buf,0,n);out.write(buf,0,n)
                    }
                }
                out.fd.sync()
            }
            val sha=p.hex(digest.digest())
            require(target.length()==source.length())
            val asset=JSONObject().put("name",title)
                .put("mime",mime).put("file",target.name).put("bytes",target.length()).put("sha256",sha)
            val receipt=JSONObject().put("schema","nexus.generated-content/1").put("id",id).put("profile",pin.profile)
                .put("namespace",pin.namespace).put("revision",pin.revision).put("executableSha256",pin.sha)
                .put("created",System.currentTimeMillis()).put("files",JSONArray().put(asset)).put("nativeResult",record)
                .put("qualityAccepted",false).put("knowledgeFile",false)
            val bytes=p.utf8(receipt.toString())
            require(bytes.size<=8*1024*1024)
            File(dir,"receipt.json").outputStream().use{it.write(bytes);it.fd.sync()}
            sync(dir);check(dir.renameTo(File(root(c),id)));sync(root(c))
        }finally{if(dir.exists())dir.deleteRecursively()}
    }
    fun list(c:Context,profile:String):List<Saved>{
        require(profile in NexusIntegratedExecutables.profiles)
        return root(c).listFiles().orEmpty().filter{p.uuid.matches(it.name)&&it.isDirectory&&it.canonicalFile==it}
            .flatMap{directory->runCatching{
                val receipt=File(directory,"receipt.json");require(receipt.length() in 1..8L*1024*1024)
                val row=JSONObject(receipt.readText())
                require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==directory.name)
                if(row.getString("profile")!=profile)emptyList()else{
                    val files=row.getJSONArray("files")
                    (0 until files.length()).map{index->val f=files.getJSONObject(index)
                        Saved(directory.name,profile,f.getString("name"),f.getString("mime"),f.getString("file"),
                            f.getLong("bytes"),f.getString("sha256"),row.getLong("created"))}
                }
            }.getOrDefault(emptyList())}.sortedByDescending{it.created}
    }
    fun recover(c:Context){
        val base=root(c)
        for(directory in base.listFiles().orEmpty().filter{it.name.startsWith("pending-")}.take(64)){
            val id=directory.name.removePrefix("pending-")
            if(!p.uuid.matches(id)||directory.canonicalFile!=directory||!directory.isDirectory)continue
            runCatching{
                val receipt=File(directory,"receipt.json")
                require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..8L*1024*1024)
                val row=JSONObject(receipt.readText())
                require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==id&&
                    row.getString("profile") in NexusIntegratedExecutables.profiles)
                val files=row.getJSONArray("files");require(files.length() in 1..256)
                var left=if(files.length()==1)streamLimit(row.getString("profile"),files.getJSONObject(0).getString("mime"),
                    row.optJSONObject("nativeResult")?:JSONObject())else MAX
                for(i in 0 until files.length()){
                    val f=files.getJSONObject(i);val name=f.getString("file")
                    require(name.matches(Regex("output-[0-9]+\\.(png|apng|wav|glb|txt|json)")))
                    val item=Saved(id,row.getString("profile"),f.getString("name"),f.getString("mime"),name,
                        f.getLong("bytes"),f.getString("sha256"),row.getLong("created"))
                    require(item.bytes in 1..left);left-=item.bytes
                    val original=File(directory,name);require(original.canonicalFile==original)
                    verify(original,item)
                }
                sync(directory)
                val target=File(base,id)
                require(!target.exists()&&directory.renameTo(target));sync(base)
            }
        }
    }
    fun uri(c:Context,saved:Saved)=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
        .appendPath(saved.profile).appendPath(saved.id).appendPath(saved.file).build()
    fun resolve(c:Context,uri:Uri):Pair<Saved,File>{
        require(uri.scheme=="content"&&uri.authority==c.packageName+".generated-content"&&uri.pathSegments.size==3)
        val (profile,id,name)=uri.pathSegments
        require(p.uuid.matches(id)&&name.matches(Regex("output-[0-9]+\\.(png|apng|wav|glb|txt|json)")))
        val saved=list(c,profile).single{it.id==id&&it.file==name}
        val file=File(File(root(c),id),name)
        require(file.canonicalFile==file&&file.isFile&&file.length()==saved.bytes)
        return saved to file
    }
    fun verify(file:File,saved:Saved,signal:CancellationSignal?=null){
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val block=ByteArray(65536);var count:Int;var bytes=0L
            while(input.read(block).also{count=it}>=0){signal?.throwIfCanceled();hash.update(block,0,count);bytes+=count}
            require(bytes==saved.bytes&&p.hex(hash.digest())==saved.sha){"Retained generated content changed"}
        }
    }
}
