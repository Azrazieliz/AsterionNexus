package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/** Temporary, owner-selected inputs for an exact K05 construction, not a
 * general file-read grant. Paths exist only in the two host envelopes. The
 * prior edition owns all earlier originals and is never overwritten. */
internal class NexusArtistOriginals private constructor(
    private val directory:File,private val target:String,
    private val producer:NexusPrivateReviewSource.Binding,private val rows:JSONArray
){
    fun originals()=JSONArray(rows.toString())
    fun opening(pin:NexusPrivateReviewSource.Binding):JSONObject{
        require(pin==producer&&(pin.kind=="integrated"&&pin.profile=="E09"||
            pin.kind=="knowledge"&&pin.profile=="K05"&&pin.namespace==target))
        return JSONObject().put("schema","asterion.artist-originals/1").put("expected",pin.revision)
            .put("target",target).put("directory",directory.path).put("originals",originals())
    }

    /** Resolve *only* typed descriptors for the approved contiguous roster.
     * No supplied file name, source pack, optional offset, or unrecognized
     * descriptor crosses the signing boundary. The neutral writer rehashes
     * every page against both native and plain digests during construction. */
    fun bind(pin:NexusPrivateReviewSource.Binding,candidate:JSONObject,study:JSONObject,
             maximum:Long,signal:CancellationSignal):JSONArray{
        require(pin==producer&&candidate.getString("namespace")==target&&candidate.getString("derivative")=="K05")
        require(study.getString("revision")==pin.revision&&study.getString("creator")==pin.namespace&&
            study.getString("schema")=="asterion.artist-contrast/1"&&
            p.canonical(study.getJSONArray("originals"))==p.canonical(rows))
        val inline=inlineRoots(candidate)
        val pages=candidate.getJSONArray("chunks")
        require(pages.length()>inline.size&&pages.length()<=100000)
        val assembled=JSONArray()
        var extent=0L
        var index=0
        var offset=0L
        for(i in 0 until pages.length()){
            signal.throwIfCanceled()
            val page=pages.getJSONObject(i)
            require(p.integer(page,"kind",6,6)==6L&&p.sha.matches(page.getString("expectedDigest"))&&
                p.sha.matches(page.getString("expectedSha256")))
            val descriptor=JSONObject().put("kind",6).put("expectedDigest",page.getString("expectedDigest"))
                .put("expectedSha256",page.getString("expectedSha256"))
            if(i<inline.size){
                // The two existing mechanism wrappers and the applied
                // audition are inline. They are never host read ranges.
                require(page.keys().asSequence().toSet()==setOf("kind","bytes","expectedDigest","expectedSha256"))
                val data=page.getJSONArray("bytes")
                val expected=inline[i]
                require(data.length() in 1..PAGE&&expected.getLong("bytes")==data.length().toLong()&&
                    expected.getInt("kind")==6&&expected.getString("chunk")==page.getString("expectedDigest"))
                extent=Math.addExact(extent,data.length().toLong())
                descriptor.put("bytes",data)
            }else{
                require(page.keys().asSequence().toSet()==setOf("kind","artistOriginal","sourceOffset","length","expectedDigest","expectedSha256"))
                val row=rows.getJSONObject(index)
                val sha=row.getString("sha256")
                val length=row.getLong("bytes")
                val bytes=p.integer(page,"length",1,PAGE.toLong())
                require(page.getString("artistOriginal")==sha&&p.integer(page,"sourceOffset",0,length)==offset&&
                    bytes==minOf(PAGE.toLong(),length-offset)){"The recorded page order or extent changed"}
                val source=path(directory,sha)
                require(source.isFile&&source.length()==length)
                descriptor.put("path",source.path).put("offset",offset).put("length",bytes)
                offset+=bytes
                extent=Math.addExact(extent,bytes)
                if(offset==length){index++;offset=0}
            }
            require(extent<=maximum){"The complete recordings exceed the approved Knowledge storage or output allowance"}
            assembled.put(descriptor)
        }
        require(offset==0L&&index==rows.length()){"The complete selected recording set is required"}
        return assembled
    }

    companion object{
        private val p=NexusCorpusProtocol
        private const val PAGE=1 shl 20
        internal fun inlineRoots(candidate:JSONObject):List<JSONObject>{
            val records=candidate.getJSONObject("records")
            val exports=candidate.getJSONObject("exports")
            fun id(op:String)=exports.getJSONObject(op).getString("object")
            fun payload(key:String)=records.getJSONObject("objects").getJSONObject(key).getJSONObject("payload")
            val wrappers=listOf("artist.condition","artist.apply").map{op->
                records.getJSONObject("mechanisms").getJSONObject(id(op)).getJSONObject("payload").getJSONObject("body")
            }
            val render=payload(id("asterion.profile")).getJSONObject("content")
                .getJSONArray("artist.demonstrations").getString(0)
            val audition=payload(payload(render).getString("resource")).getJSONArray("chunks")
            require(audition.length()==1)
            return wrappers+audition.getJSONObject(0)
        }
        private fun path(dir:File,sha:String):File{
            require(p.sha.matches(sha))
            return File(dir,"$sha.wav").also{require(it.canonicalFile==it)}
        }
        /** Ordered comparison roots must remain outside fitting after every
         * revision. New training pairs go immediately before the saved pair. */
        internal fun <T> order(previous:List<T>,fresh:List<T>):List<T>{
            require(fresh.isNotEmpty()&&fresh.size%2==0&&previous.size%2==0)
            if(previous.isEmpty()){
                require(fresh.size>=6){"Choose two teaching pairs and a separate comparison pair"}
                return fresh.toList()
            }
            require(previous.size>=6)
            return previous.dropLast(2)+fresh+previous.takeLast(2)
        }
        private fun clean(dir:File){
            Files.newDirectoryStream(dir.toPath()).use{items->
                for(item in items){
                    val name=item.fileName.toString()
                    require(Files.isRegularFile(item,LinkOption.NOFOLLOW_LINKS))
                    if(name=="LOCK")continue
                    require(name=="capture.partial"||name.endsWith(".wav")&&p.sha.matches(name.removeSuffix(".wav")))
                    Files.delete(item)
                }
            }
        }
        private class Capture(val c:Context,val dir:File,val signal:CancellationSignal,var remaining:Long){
            private val keys=mutableSetOf<String>()
            fun record(expected:String?,size:Long,source:((ByteArray,Int)->Unit)->Unit):JSONObject{
                signal.throwIfCanceled()
                val temp=File(dir,"capture.partial")
                require(temp.canonicalFile==temp&&temp.createNewFile())
                val digest=MessageDigest.getInstance("SHA-256")
                var count=0L
                var untilCheck=0L
                FileOutputStream(temp).use{out->
                    source{data,n->
                        signal.throwIfCanceled()
                        require(n in 1..data.size&&n.toLong()<=remaining){"The complete recordings exceed the current study allowance"}
                        if(count>=untilCheck){
                            NexusPhoneBudget.ready(c,signal)
                            val room=NexusPhoneBudget.spendable(dir)
                            require(room>=minOf(remaining,4L shl 20)){"Preserve free storage for the signed edition"}
                            untilCheck=count+(4L shl 20)
                        }
                        digest.update(data,0,n);out.write(data,0,n);count+=n;remaining-=n
                    }
                    require(count>=44&&(size<0||size==count)){"The selected WAV is empty or incomplete"}
                    out.fd.sync()
                }
                val sha=p.hex(digest.digest())
                require(expected==null||sha==expected){"An earlier recording does not match its signed study"}
                require(keys.add(sha)){"Repeated recordings cannot count as separate evidence"}
                val destination=path(dir,sha)
                require(!destination.exists()&&temp.renameTo(destination)&&destination.setReadOnly())
                return JSONObject().put("sha256",sha).put("bytes",count)
            }
            fun selected(uri:Uri):JSONObject{
                return checkNotNull(c.contentResolver.openAssetFileDescriptor(uri,"r",signal)){"Selected WAV unavailable"}.use{fd->
                    val expected=fd.length
                    require(expected<=remaining){"The recording exceeds the current study allowance"}
                    fd.createInputStream().use{input->
                        signal.setOnCancelListener{runCatching{input.close()}}
                        try{
                            record(null,expected){write->
                                val buffer=ByteArray(128 shl 10)
                                while(true){
                                    signal.throwIfCanceled()
                                    val n=input.read(buffer)
                                    if(n<0)break
                                    write(buffer,n)
                                }
                            }
                        }finally{signal.setOnCancelListener(null)}
                    }
                }
            }
            fun previous(row:JSONObject,studyRecord:JSONObject,artist:String,progress:(String)->Unit):List<JSONObject>{
                val pin=NexusKnowledgeFiles.binding(row)
                require(pin.profile=="K05")
                val originals=studyRecord.getJSONArray("originals")
                require(originals.length()>=6&&originals.length()%2==0)
                return NexusVisualKnowledge.read(c,pin,signal){native->
                    fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",pin.namespace)
                        .put("revision",pin.revision).put("operation",op)
                    fun payload(id:String):JSONObject{
                        signal.throwIfCanceled()
                        val reply=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString()))
                        val found=reply.getJSONArray("records")
                        require(found.length()==1&&found.getJSONObject(0).getString("id")==id)
                        return found.getJSONObject(0).getJSONObject("payload")
                    }
                    val meta=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
                    require(meta.getBoolean("complete")&&meta.getString("profile")=="K05")
                    val root=payload(meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object"))
                    val study=payload(root.getJSONObject("content").getJSONArray("artist.studies").getString(0))
                    val controls=study.getJSONArray("comparators")
                    val credited=study.getJSONArray("attributed")
                    require(controls.length()==credited.length()&&controls.length()*2==originals.length())
                    List(originals.length()){i->
                        progress("Reopening recording ${i+1} of ${originals.length()}")
                        val old=originals.getJSONObject(i)
                        val key=old.getString("sha256")
                        val work=payload((if(i%2==0)controls else credited).getString(i/2))
                        val ordinal=if(old.has("sourceOrdinal"))p.integer(old,"sourceOrdinal",0,originals.length()-1L)else i.toLong()
                        require(work.getInt("pair")==i/2&&work.getString("sourceSha256")==key&&
                            work.optLong("sourceOrdinal",i.toLong())==ordinal)
                        if(i%2==0)require(work.isNull("attribution")&&old.isNull("attribution"))
                        else require(old.getString("attribution")==artist&&work.getString("attribution")==artist)
                        val resource=work.getString("resource")
                        val data=payload(resource)
                        require(data.getString("mime")=="audio/wav"&&data.getString("sha256")==key)
                        val size=p.integer(data,"size",44,remaining)
                        if(old.has("bytes"))require(old.getLong("bytes")==size)
                        val retained=record(key,size){write->
                            var offset=0L
                            while(offset<size){
                                signal.throwIfCanceled()
                                val end=minOf(offset+PAGE,size)
                                val block=native.range(resource,offset,end)
                                require(block.size.toLong()==end-offset)
                                write(block,block.size)
                                offset=end
                            }
                        }
                        if(i%2==1)retained.put("attribution",artist)
                        retained.put("sourceOrdinal",ordinal)
                    }
                }
            }
        }

        fun <T> withSources(c:Context,producer:NexusPrivateReviewSource.Binding,target:String,artist:String,
            prior:JSONObject?,record:JSONObject?,uris:List<Uri>,signal:CancellationSignal,
            progress:(String)->Unit,use:(NexusArtistOriginals)->T):T{
            require((producer.kind=="integrated"&&producer.profile=="E09"||
                producer.kind=="knowledge"&&producer.profile=="K05"&&producer.namespace==target)&&p.uuid.matches(target))
            require(artist.isNotBlank()&&artist.length<=256&&uris.isNotEmpty()&&uris.size%2==0)
            require((prior==null)==(record==null)&&uris.toSet().size==uris.size)
            val grant=NexusVisualKnowledge.studyAdmission(c,producer).resources
            val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-artist-v1")
            require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdir()||dir.isDirectory))
            val lock=File(dir,"LOCK")
            require(lock.canonicalFile==lock&&(!lock.exists()||lock.isFile))
            return RandomAccessFile(lock,"rw").use{handle->
                checkNotNull(handle.channel.tryLock()){"Another Artist study is in progress"}.use{
                    clean(dir)
                    try{
                        NexusPhoneBudget.ready(c,signal)
                        val bytes=minOf(grant.getLong("output_bytes"),grant.getLong("read_bytes"),
                            (NexusPhoneBudget.spendable(dir)-(4L shl 20)).coerceAtLeast(0)/2)
                        val capture=Capture(c,dir,signal,bytes)
                        val previous=if(prior==null)emptyList()else{
                            require(prior.getString("namespace")==target)
                            capture.previous(prior,checkNotNull(record),artist,progress)
                        }
                        val current=uris.mapIndexed{i,uri->
                            progress("Preserving full recording ${i+1} of ${uris.size}")
                            capture.selected(uri).put("sourceOrdinal",Math.addExact(previous.size,i)).apply{
                                if(i%2==1)put("attribution",artist)
                            }
                        }
                        val rows=JSONArray()
                        order(previous,current).forEach{rows.put(it)}
                        use(NexusArtistOriginals(dir,target,producer,rows))
                    }finally{runCatching{clean(dir)}}
                }
            }
        }
    }
}
