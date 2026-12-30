package com.asterion.nexus

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.*
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory

/** Selected, clear, finite publisher manifests. Only exact declared
 * resources are fetched through the same bounded authenticated HTTPS
 * transport. Assemble locally and remux compressed packets without
 * invoking a legacy scheduler or a process-wide working directory. */
internal object NexusDownloadV11Segmented {
    internal data class ByteRange(val start:Long,val length:Long)
    internal data class Part(val url:String,val range:ByteRange?=null,val initialization:Boolean=false)
    internal data class Track(val role:String,val language:String?,val parts:List<Part>,val duration:Double,
                              val format:String,val audioExpected:Boolean=false,val presentationOffset:Pair<Long,Long> = 0L to 1L)
    internal data class Epoch(val startUs:Long,val durationUs:Long,val video:Track,val audio:Track?)
    internal data class Plan(val video:Track,val audio:Track?,val subtitle:Part?,val identity:String,val duration:Double,
                             val epochs:List<Epoch> = emptyList(),val epochToleranceUs:Long=1000L)
    private data class Text(val text:String,val address:String)
    private val attr=Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]+)""")
    private fun attributes(line:String)=attr.findAll(line.substringAfter(':')).associate{it.groupValues[1] to it.groupValues[2].trim('"')}
    private fun digest(raw:String)=NexusOriginalStore.sourceKey(raw)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Selected media paused")}
    private fun resolved(base:String,raw:String)=AdaptiveProviderUrl.resolve(base,raw)
        ?:throw IOException("Manifest contains an invalid HTTPS resource")
    private fun hashPrefix(file:File,length:Long,stop:()->Boolean):MessageDigest{
        require(length>=0&&file.isFile&&file.length()>=length)
        val state=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buffer=ByteArray(256*1024);var left=length
            while(left>0){
                active(stop);val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                require(n>0){"Sealed fragment prefix is missing"}
                state.update(buffer,0,n);left-=n
            }
        }
        return state
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun sha(file:File,stop:()->Boolean):String=hex(hashPrefix(file,file.length(),stop).digest())
    private fun checkpointDigest(state:MessageDigest):String?=runCatching{
        (state.clone() as MessageDigest).digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }.getOrNull()
    private fun receipt(file:File,row:JSONObject){
        val atomic=android.util.AtomicFile(file);val out=atomic.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    private fun readReceipt(file:File)=runCatching{JSONObject(android.util.AtomicFile(file).readFully().toString(Charsets.UTF_8))}.getOrNull()
    private fun move(from:File,to:File){
        require(from.parentFile==to.parentFile&&from.isFile&&!to.exists())
        if(!from.renameTo(to))throw IOException("Cannot commit completed private stream")
    }
    private class Reader(val context:Context,val publisher:String,val referer:String,
                         val route:NetworkRoute.AcquisitionBinding,val stop:()->Boolean,val admitUrl:(String)->Boolean,
                         val allowRetiredOriginal:(String)->Boolean){
        fun get(url:String,pin:GalleryV11RangePin?=null):GalleryMediaResponse{
            active(stop);require(admitUrl(url)){"Selected media resource is outside its admitted origin"};route.checkCurrent();route.requireSameRoute(url)
            val item=MediaRef(SourceId.ADAPTIVE,digest(url),"selected-stream",0,url,url,referer,
                "application/octet-stream",MediaKind.FILE)
            return AdaptiveProviderTransport(context,publisher,{!stop()&&!Thread.currentThread().isInterrupted},admitUrl=admitUrl,allowRetiredOriginal=allowRetiredOriginal).openV11(item,pin).also{response->
                if(!admitUrl(response.finalUrl)){response.close();throw IOException("Selected media response left its admitted origin")}
            }
        }
        fun text(url:String):Text=get(url).use{response->
            require(response.statusCode==200&&response.contentRange==null){"Incomplete selected manifest"}
            val max=(Runtime.getRuntime().maxMemory()/48).coerceAtLeast(64*1024L)
            val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(32*1024);var bytes=0L
            while(true){active(stop);val n=response.input.read(buffer);if(n<0)break;if(n==0)continue;bytes+=n
                require(bytes<=max){"Selected manifest exceeds available inspection memory"};out.write(buffer,0,n)}
            require(bytes>0&&(response.contentLength<0||response.contentLength==bytes)){"Selected manifest is truncated"}
            Text(out.toString("UTF-8").trimStart('\uFEFF'),response.finalUrl)
        }
        fun resource(url:String,directory:File,identity:String):File{
            val key=digest(identity+"\n"+url)
            val final=File(directory,key);val seal=File(directory,key+".json")
            val known=readReceipt(seal)
            if(final.isFile&&known!=null&&known.optLong("bytes")==final.length()&&known.optString("sha256")==sha(final,stop))return final
            val partial=File(directory,key+".part")
            if(!final.exists()&&partial.isFile&&known!=null&&known.optLong("bytes")==partial.length()&&known.optString("sha256")==sha(partial,stop)){
                move(partial,final);return final
            }
            val journal=File(directory,key+".prefix.json")
            val retained=readReceipt(journal)
            var prefix:MessageDigest?=null
            var prefixSeal:String?=null
            fun writePin(pin:GalleryV11RangePin,witness:String){
                receipt(journal,JSONObject().put("schema","nexus-fragment-range/2").put("resource",key)
                    .put("offset",pin.offset).put("total",pin.total).put("etag",pin.etag)
                    .put("urlHash",pin.urlHash).put("sha256",witness))
            }
            var pin=retained?.let{r->
                // Existing sealed strong-tag prefixes remain usable. The
                // key binds the selected finite manifest and exact resource.
                val tag=r.optString("etag").takeIf(GalleryRangePolicy::strong)
                val candidate=GalleryV11RangePin(r.optLong("offset"),r.optLong("total"),tag,r.optString("urlHash"),null)
                if(r.optString("resource")!=key||!partial.isFile||
                    !GalleryV11RangePolicy.valid(candidate)||candidate.offset !in 1L until candidate.total||
                    candidate.offset>partial.length())null
                else{
                    val state=hashPrefix(partial,candidate.offset,stop)
                    val cloned=checkpointDigest(state)
                    val witness=cloned?:hex(state.digest())
                    if(witness!=r.optString("sha256"))null
                    else{
                        prefix=if(cloned!=null)state else hashPrefix(partial,candidate.offset,stop)
                        prefixSeal=witness
                        RandomAccessFile(partial,"rw").use{it.setLength(candidate.offset);it.fd.sync()}
                        candidate
                    }
                }
            }
            var restarted=false
            var complete=false
            // The manifest may designate one very large original or byte-range
            // container. A server is permitted to return strictly bounded
            // 206 windows rather than the entire requested remainder.
            while(!complete){
                active(stop)
                val requested=pin
                val response=try{get(url,requested)}catch(e:HttpStatusException){
                    if(requested!=null&&!restarted&&e.code==416){
                        restarted=true;pin=null;prefix=null;prefixSeal=null
                        android.util.AtomicFile(journal).delete()
                        continue
                    }
                    throw e
                }
                val window=requested?.let{GalleryV11RangePolicy.window(it,response)}
                if(response.statusCode!=200&&window==null){
                    response.close()
                    if(requested!=null&&!restarted){
                        restarted=true;pin=null;prefix=null;prefixSeal=null
                        android.util.AtomicFile(journal).delete()
                        continue
                    }
                    throw IOException("Unverified fragment range")
                }
                response.use{
                    val append=window!=null
                    require(GalleryRangePolicy.identityEncoding(response.contentEncoding)&&
                        (append||response.contentRange==null)){"Encoded or contradictory fragment extent"}
                    val total=if(append)checkNotNull(requested).total else response.contentLength.takeIf{it>0}
                    val begin=window?.begin?:0L
                    val end=window?.endExclusive?:total
                    val validator=if(append)requested else total?.let{GalleryV11RangePolicy.newPin(response,it,null)}
                    if(total!=null)GalleryRangePolicy.requireSpace(directory.usableSpace,total-begin,if(append)0 else partial.length())
                    if(!append){
                        // A non-ranging replacement always starts at zero.
                        // Preserve old private bytes until a nonempty new
                        // response has passed its actual envelope checks.
                        response.input.mark(1)
                        require(response.input.read()>=0){"Empty replacement fragment"}
                        response.input.reset()
                        android.util.AtomicFile(journal).delete()
                        android.util.AtomicFile(seal).delete()
                    }
                    RandomAccessFile(partial,"rw").use{out->
                        if(!append)out.setLength(0)
                        out.seek(begin)
                        val buffer=ByteArray(256*1024);var bytes=begin;var sealed=begin
                        val running=if(append)checkNotNull(prefix) else MessageDigest.getInstance("SHA-256")
                        val boundarySeal=if(append)checkNotNull(prefixSeal)else null
                        var checkpointed=boundarySeal
                        var invalid=false
                        fun reject(message:String):Nothing{
                            invalid=true
                            if(append){
                                out.setLength(begin);out.fd.sync()
                                writePin(checkNotNull(requested),checkNotNull(boundarySeal))
                            }else android.util.AtomicFile(journal).delete()
                            throw IOException(message)
                        }
                        fun checkpoint(recompute:Boolean=false){
                            val authority=validator?:return
                            if(bytes<=sealed||bytes>=authority.total)return
                            val witness=checkpointDigest(running)?:if(recompute){
                                out.fd.sync();hex(hashPrefix(partial,bytes,stop).digest())
                            }else return
                            out.fd.sync()
                            writePin(authority.copy(offset=bytes),witness)
                            sealed=bytes;checkpointed=witness
                        }
                        try{
                            while(true){
                                active(stop)
                                val n=response.input.read(buffer);if(n<0)break;if(n==0)continue
                                if(total==null)GalleryRangePolicy.requireSpace(directory.usableSpace,n.toLong())
                                val next=Math.addExact(bytes,n.toLong())
                                if(end!=null&&next>end)reject("Selected fragment exceeds its proven interval")
                                out.write(buffer,0,n);running.update(buffer,0,n);bytes=next
                                if(bytes-sealed>=8L*1024*1024)checkpoint()
                            }
                            out.fd.sync()
                            if(bytes<=begin||end!=null&&bytes!=end)reject("Selected fragment ended before its proven interval")
                            if(total!=null&&bytes<total){
                                require(append&&validator!=null)
                                checkpoint(recompute=true)
                                require(sealed==bytes){"Bounded fragment range could not be sealed"}
                                pin=checkNotNull(validator).copy(offset=bytes)
                                prefix=running;prefixSeal=checkNotNull(checkpointed)
                            }else{
                                receipt(seal,JSONObject().put("resource",key).put("bytes",bytes).put("sha256",hex(running.digest())))
                                sealed=bytes;complete=true
                            }
                        }finally{if(!invalid&&!complete)checkpoint()}
                    }
                }
            }
            if(final.exists())require(final.delete())
            active(stop)
            move(partial,final);android.util.AtomicFile(journal).delete();return final
        }
    }

    private fun range(raw:String,previous:Long?=null):ByteRange{
        val fields=raw.split('@',limit=2)
        val length=fields[0].toLongOrNull()?.takeIf{it>0}?:throw IOException("Invalid media byte range")
        val offset=if(fields.size==2)fields[1].toLongOrNull()?.takeIf{it>=0} else previous
        require(offset!=null){"Implicit media byte range lacks its preceding exact resource"}
        Math.addExact(offset,length)
        return ByteRange(offset,length)
    }
    internal fun hlsTrack(raw:String,address:String,role:String,language:String?=null,expectedAudio:Boolean=false):Track{
        val lines=raw.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        require(lines.firstOrNull()=="#EXTM3U"&&lines.any{it=="#EXT-X-ENDLIST"}){"Only a finite complete media playlist is admitted"}
        require(lines.none{it.startsWith("#EXT-X-STREAM-INF")||it=="#EXT-X-DISCONTINUITY"||it=="#EXT-X-GAP"||it.startsWith("#EXT-X-SKIP:")||
            it.startsWith("#EXT-X-KEY:")&&attributes(it)["METHOD"]!="NONE"}){"Protected or discontinuous media requires a separately verified transport"}
        val parts=ArrayList<Part>()
        var init:Part?=null;var duration:Double?=null;var total=0.0;var nextRange:String?=null
        var priorUrl:String?=null;var priorEnd:Long?=null
        for(line in lines){
            when{
                line.startsWith("#EXT-X-MAP:")->{
                    val data=attributes(line);val url=resolved(address,data["URI"]?:throw IOException("Missing media initialization URL"))
                    val value=Part(url,data["BYTERANGE"]?.let{range(it)},true)
                    require(init==null||init==value){"Stream changes its initialization without a verified timeline"}
                    if(init==null){require(parts.isEmpty());init=value;parts+=value}
                }
                line.startsWith("#EXTINF:")->{
                    require(duration==null)
                    duration=line.substringAfter(':').substringBefore(',').toDoubleOrNull()?.takeIf{it>0&&it.isFinite()}
                        ?:throw IOException("Invalid source fragment duration")
                }
                line.startsWith("#EXT-X-BYTERANGE:")->{require(nextRange==null);nextRange=line.substringAfter(':')}
                !line.startsWith('#')->{
                    val seconds=duration?:throw IOException("Selected fragment lacks its source clock")
                    val url=resolved(address,line)
                    val selected=nextRange?.let{range(it,priorEnd.takeIf{priorUrl==url})}
                    parts+=Part(url,selected)
                    priorUrl=url;priorEnd=selected?.let{Math.addExact(it.start,it.length)}
                    total+=seconds;require(total.isFinite())
                    duration=null;nextRange=null
                }
            }
        }
        require(duration==null&&nextRange==null&&parts.any{!it.initialization})
        return Track(role,language,parts,total,if(init==null)"ts" else "fmp4",expectedAudio)
    }
    /** A discontinuity is an independently timed epoch, not permission
     * to concatenate arbitrary EXTINF durations. Require an actual absolute
     * publisher clock on every epoch, exact decimal extent, complete finite
     * original membership and compatible subsequent native packet readback. */
    private data class HlsClock(val anchor:java.time.Instant,val durationUs:Long,val track:Track)
    private fun hlsClocked(raw:String,address:String,role:String,language:String?,expectedAudio:Boolean):List<HlsClock>{
        val lines=raw.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        require(lines.firstOrNull()=="#EXTM3U"&&lines.lastOrNull()=="#EXT-X-ENDLIST"&&lines.count{it=="#EXT-X-ENDLIST"}==1)
        require(lines.none{it=="#EXT-X-GAP"||it.startsWith("#EXT-X-SKIP:")||it.startsWith("#EXT-X-PART:")||
            it.startsWith("#EXT-X-PRELOAD-HINT:")||it=="#EXT-X-I-FRAMES-ONLY"||it.startsWith("#EXT-X-DEFINE:")||it.startsWith("#EXT-X-STREAM-INF")||
            it.startsWith("#EXT-X-SESSION-KEY:")||it.startsWith("#EXT-X-KEY:")&&attributes(it)["METHOD"]!="NONE"}){
            "Incomplete or protected HLS epoch inventory"
        }
        val result=ArrayList<HlsClock>();var fragments=ArrayList<String>()
        var initialization:String?=null;var explicitMap=false;var anchor:java.time.Instant?=null
        var epochUs=0L;var pendingUs:Long?=null;var pendingDate:java.time.Instant?=null
        fun finish(){
            require(pendingUs==null&&pendingDate==null&&epochUs>0L&&anchor!=null){"HLS discontinuity lacks complete independent clock"}
            val track=hlsTrack((listOf("#EXTM3U")+fragments+"#EXT-X-ENDLIST").joinToString("\n"),address,role,language,expectedAudio)
            require(track.format=="fmp4"){"Discontinuous transport-stream clocks are not yet independently verified"}
            val start=checkNotNull(anchor)
            result.lastOrNull()?.let{previous->require(previous.anchor.plusNanos(Math.multiplyExact(previous.durationUs,1000L))==start){
                "HLS absolute epoch clocks contradict declared contiguous membership"
            }}
            result+=HlsClock(start,epochUs,track)
            fragments=ArrayList();initialization?.let{fragments+=it};anchor=null;epochUs=0L;explicitMap=false
        }
        for(line in lines){
            when{
                line=="#EXT-X-DISCONTINUITY"->finish()
                line.startsWith("#EXT-X-MAP:")->{
                    require(epochUs==0L&&pendingUs==null&&!explicitMap){"HLS initialization changed inside its clock epoch"}
                    explicitMap=true
                    initialization?.let{if(fragments.firstOrNull()==it)fragments.removeAt(0)}
                    initialization=line;fragments+=line
                }
                line.startsWith("#EXT-X-PROGRAM-DATE-TIME:")->{
                    require(pendingDate==null)
                    pendingDate=try{java.time.OffsetDateTime.parse(line.substringAfter(':')).toInstant()}
                        catch(e:Exception){throw IOException("Invalid HLS absolute program clock",e)}
                }
                line.startsWith("#EXTINF:")->{
                    require(pendingUs==null)
                    pendingUs=try{java.math.BigDecimal(line.substringAfter(':').substringBefore(',')).movePointRight(6).longValueExact()}
                        catch(e:Exception){throw IOException("HLS epoch duration lacks exact integral microsecond declaration",e)}
                    require(checkNotNull(pendingUs)>0L);fragments+=line
                }
                line.startsWith("#EXT-X-BYTERANGE:")->fragments+=line
                !line.startsWith('#')->{
                    val extent=checkNotNull(pendingUs){"HLS member lacks declared duration"}
                    if(epochUs==0L){
                        require(pendingDate!=null&&checkNotNull(pendingDate).nano%1000==0){"HLS epoch lacks its independent absolute start"}
                        anchor=pendingDate
                    }else pendingDate?.let{date->require(date==checkNotNull(anchor).plusNanos(Math.multiplyExact(epochUs,1000L))){
                        "HLS fragment absolute clock contradicts its declared preceding extent"
                    }}
                    epochUs=Math.addExact(epochUs,extent);pendingDate=null;pendingUs=null;fragments+=line
                }
            }
        }
        finish()
        return result
    }
    internal fun hlsEpochPlan(videoRaw:String,videoAddress:String,audioRaw:String?,audioAddress:String?,language:String?,
                              expectedAudio:Boolean,identity:String):Plan{
        val videos=hlsClocked(videoRaw,videoAddress,"video",null,expectedAudio)
        val audios=audioRaw?.let{hlsClocked(it,checkNotNull(audioAddress),"audio",language,false)}
        require(videos.size>1&&(audios==null||audios.size==videos.size)){"Selected HLS rendition epoch inventories disagree"}
        val epochs=ArrayList<Epoch>();var cursor=0L
        for(i in videos.indices){
            val video=videos[i];val audio=audios?.get(i)
            require(audio==null||audio.anchor==video.anchor&&audio.durationUs==video.durationUs){
                "Selected HLS audio/video absolute epoch clocks disagree"
            }
            epochs+=Epoch(cursor,video.durationUs,video.track,audio?.track);cursor=Math.addExact(cursor,video.durationUs)
        }
        return Plan(epochs.first().video,epochs.first().audio,null,identity,cursor/1_000_000.0,epochs,epochToleranceUs=1L)
    }
    private fun originalAudio(rows:List<Map<String,String>>,language:String?):Map<String,String>?{
        if(rows.isEmpty())return null
        val matching=language?.let{want->rows.filter{it["LANGUAGE"].equals(want,true)}}.orEmpty()
        if(matching.size==1)return matching.single()
        val primary=rows.filter{it["DEFAULT"]=="YES"}
        return when{primary.size==1->primary.single();rows.size==1->rows.single()
            else->throw IOException("Publisher has multiple audio renditions without a unique original/default selection")}
    }
    private fun english(rows:List<Map<String,String>>):Map<String,String>?{
        val candidates=rows.filter{it["LANGUAGE"]?.lowercase()?.let{v->v in setOf("en","eng")||v.startsWith("en-")}==true}
        return candidates.singleOrNull()?:candidates.singleOrNull{it["DEFAULT"]=="YES"}
    }
    private fun hlsPlan(reader:Reader,root:Text,wantedLanguage:String?):Plan{
        require(root.text.lineSequence().none{it.trim().startsWith("#EXT-X-SESSION-KEY:")}){"Protected HLS session initialization is not admitted"}
        if(!root.text.contains("#EXT-X-STREAM-INF:")){
            if(root.text.lineSequence().any{it.trim()=="#EXT-X-DISCONTINUITY"})return hlsEpochPlan(root.text,root.address,null,null,null,false,digest("hls-epochs/1\n"+root.address+"\n"+root.text))
            val video=hlsTrack(root.text,root.address,"video")
            return Plan(video,null,null,digest(root.text),video.duration)
        }
        val lines=root.text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        require(lines.firstOrNull()=="#EXTM3U")
        val groups=lines.filter{it.startsWith("#EXT-X-MEDIA:")}.map(::attributes)
        data class Variant(val address:String,val info:Map<String,String>,val resolution:Long,val bitrate:Long)
        val variants=lines.indices.mapNotNull{i->
            val line=lines[i];if(!line.startsWith("#EXT-X-STREAM-INF:"))return@mapNotNull null
            val data=attributes(line)
            val next=lines.getOrNull(i+1)?.takeUnless{it.startsWith('#')}?:return@mapNotNull null
            val dimensions=data["RESOLUTION"]?.split('x')
            val width=dimensions?.getOrNull(0)?.toLongOrNull()?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}?:0L
            val height=dimensions?.getOrNull(1)?.toLongOrNull()?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}?:0L
            val bitrate=(data["AVERAGE-BANDWIDTH"]?:data["BANDWIDTH"])?.toLongOrNull()?.takeIf{it>0}?:return@mapNotNull null
            Variant(resolved(root.address,next),data,width*height,bitrate)
        }.sortedWith(compareByDescending<Variant>{it.resolution}.thenByDescending{it.bitrate})
        require(variants.isNotEmpty())
        var unsupported:Exception?=null
        for(variant in variants){
            active(reader.stop)
            val media=reader.text(variant.address)
            try{
                val audioGroup=variant.info["AUDIO"]
                val audio=audioGroup?.let{group->
                    val declared=groups.filter{it["TYPE"]=="AUDIO"&&it["GROUP-ID"]==group}
                    require(declared.isNotEmpty()){"Selected audio group is missing"}
                    originalAudio(declared,wantedLanguage)
                }
                val expectedAudio=audio!=null&&audio["URI"].isNullOrBlank()||
                    variant.info["CODECS"]?.split(',')?.any{it.trim().startsWith("mp4a")||it.trim().startsWith("ac-3")||it.trim().startsWith("ec-3")}==true&&audioGroup==null
                val audioText=audio?.get("URI")?.takeIf{it.isNotBlank()}?.let{reader.text(resolved(root.address,it))}
                if(listOfNotNull(media,audioText).any{it.text.lineSequence().any{line->line.trim()=="#EXT-X-DISCONTINUITY"}}){
                    val identity=digest("hls-epochs/1\n"+root.address+"\n"+root.text+"\n"+media.address+"\n"+media.text+
                        "\n"+audioText?.address.orEmpty()+"\n"+audioText?.text.orEmpty())
                    return hlsEpochPlan(media.text,media.address,audioText?.text,audioText?.address,audio?.get("LANGUAGE"),expectedAudio,identity)
                }
                val video=hlsTrack(media.text,media.address,"video",expectedAudio=expectedAudio)
                val separate=audioText?.let{it to hlsTrack(it.text,it.address,"audio",audio?.get("LANGUAGE"))}
                val subtitle=variant.info["SUBTITLES"]?.let{group->english(groups.filter{it["TYPE"]=="SUBTITLES"&&it["GROUP-ID"]==group})}
                    ?.get("URI")?.takeIf{it.isNotBlank()}?.let{url->
                        // A single existing WebVTT is a faithful optional
                        // sidecar. Fragmented timestamp maps need their own
                        // verified reconstruction; do not generate subtitles.
                        Part(resolved(root.address,url))
                    }
                val expected=video.duration
                if(separate!=null)require(kotlin.math.abs(separate.second.duration-expected)<=0.5+0.001*(video.parts.size+separate.second.parts.size)){"Publisher video/audio durations disagree"}
                val identity=digest(root.text+"\n"+media.text+"\n"+separate?.first?.text.orEmpty()+"\n"+subtitle?.url.orEmpty())
                return Plan(video,separate?.second,subtitle,identity,expected)
            }catch(e:IllegalArgumentException){unsupported=e}
        }
        throw IOException("No complete supported rendition with its selected source audio",unsupported)
    }

    private fun children(root:Element,name:String)=buildList<Element>{
        for(i in 0 until root.childNodes.length){
            val node=root.childNodes.item(i)
            if(node is Element&&(node.localName?:node.tagName.substringAfter(':'))==name)add(node)
        }
    }
    private fun child(root:Element?,name:String)=root?.let{children(it,name).singleOrNull()}
    private fun prop(root:Element?,key:String)=root?.getAttribute(key)?.takeIf(String::isNotBlank)
    private fun duration(raw:String?)=raw?.let{runCatching{Duration.parse(it).toNanos()/1_000_000_000.0}.getOrNull()?.takeIf{n->n>0&&n.isFinite()}}
    private fun dashRange(value:String?):ByteRange?=value?.let{
        val row=it.split('-');require(row.size==2)
        val start=row[0].toLong();val end=row[1].toLong()
        require(start>=0&&end>=start);ByteRange(start,Math.addExact(Math.subtractExact(end,start),1L))
    }
    private fun base(address:String,root:Element):String{
        val rows=children(root,"BaseURL")
        require(rows.size<=1){"DASH representation has multiple unresolved base routes"}
        return rows.singleOrNull()?.textContent?.trim()?.takeIf(String::isNotBlank)?.let{resolved(address,it)}?:address
    }
    private fun document(raw:String):Element{
        val f=DocumentBuilderFactory.newInstance()
        f.isNamespaceAware=true
        require(!raw.contains("<!DOCTYPE",true)&&!raw.contains("<!ENTITY",true)){"External XML declarations are not allowed in DASH"}
        runCatching{f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)}
        runCatching{f.setFeature("http://xml.org/sax/features/external-general-entities",false)}
        runCatching{f.setFeature("http://xml.org/sax/features/external-parameter-entities",false)}
        f.isExpandEntityReferences=false
        return f.newDocumentBuilder().parse(raw.byteInputStream()).documentElement
    }
    private fun template(raw:String,id:String,bandwidth:String,number:Long,time:Long):String{
        val marker='\u0001'
        val pattern=Regex("""\$(RepresentationID|Bandwidth|Number|Time)(?:%0([1-9][0-9]?)d)?\$""")
        val substitute=pattern.replace(raw.replace("$$",marker.toString())){match->
            val tag=match.groupValues[1]
            val value=when(tag){"RepresentationID"->id;"Bandwidth"->bandwidth;"Number"->number.toString();else->time.toString()}
            val pad=match.groupValues[2].toIntOrNull()
            if(pad==null)value else value.padStart(pad,'0')
        }
        require('$' !in substitute){"Unsupported DASH template variable"}
        return substitute.replace(marker,'$')
    }
    private data class Representation(val set:Element,val item:Element,val address:String,val type:String,val language:String?,
                                      val width:Long,val height:Long,val bandwidth:Long,val primary:Boolean)
    private fun representations(period:Element,address:String):List<Representation>{
        val rows=ArrayList<Representation>()
        for(set in children(period,"AdaptationSet")){
            val setBase=base(address,set)
            for(rep in children(set,"Representation")){
                val mime=prop(rep,"mimeType")?:prop(set,"mimeType")?:continue
                val role=prop(set,"contentType")?:mime.substringBefore('/')
                // Local Android MP4 remux must actually support these
                // compressed packet formats. Do not silently drop others.
                if(role !in setOf("video","audio","text"))continue
                if(role in setOf("video","audio")&&!mime.endsWith("/mp4"))continue
                val primary=children(set,"Role").any{prop(it,"value") in setOf("main","original")}
                rows+=Representation(set,rep,base(setBase,rep),role,prop(rep,"lang")?:prop(set,"lang"),
                    prop(rep,"width")?.toLongOrNull()?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}?:0L,
                    prop(rep,"height")?.toLongOrNull()?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}?:0L,
                    prop(rep,"bandwidth")?.toLongOrNull()?.takeIf{it>0}?:0,primary)
            }
        }
        return rows
    }
    private fun dashTrack(rep:Representation,seconds:Double,stop:()->Boolean,exactPeriodUs:Long?=null):Track{
        if(exactPeriodUs!=null)for(container in listOf(rep.set,rep.item)){
            require(children(container,"SegmentTemplate").size<=1&&children(container,"SegmentList").isEmpty()&&children(container,"SegmentBase").isEmpty()){
                "Ambiguous or unsupported multi-period DASH segment declaration"
            }
        }
        val inherited=child(rep.set,"SegmentTemplate");val own=child(rep.item,"SegmentTemplate")
        val list=child(rep.item,"SegmentList")?:child(rep.set,"SegmentList")
        val parts=ArrayList<Part>()
        var presentationOffset=0L to 1L
        if(own!=null||inherited!=null){
            fun attr(key:String)=prop(own,key)?:prop(inherited,key)
            val id=prop(rep.item,"id")?:throw IOException("DASH representation identity is missing")
            val bandwidth=rep.bandwidth.toString()
            val media=attr("media")?:throw IOException("DASH media template is missing")
            val initialization=attr("initialization")?:throw IOException("DASH initialization template is missing")
            val scale=attr("timescale")?.let{raw->raw.toLongOrNull()?.takeIf{it>0}?:
                if(exactPeriodUs!=null)throw IOException("Invalid declared DASH period timescale")else 1L}?:1L
            val offset=attr("presentationTimeOffset")?.let{it.toLongOrNull()?.takeIf{n->n>=0}
                ?:throw IOException("Invalid DASH presentation offset")}?:0L
            presentationOffset=offset to scale
            var number=attr("startNumber")?.let{raw->raw.toLongOrNull()?.takeIf{it>=0}?:
                if(exactPeriodUs!=null)throw IOException("Invalid declared DASH period start number")else 1L}?:1L
            if(exactPeriodUs!=null)for(container in listOfNotNull(own,inherited))require(children(container,"SegmentTimeline").size<=1){"Ambiguous DASH period timeline"}
            val timeline=child(own,"SegmentTimeline")?:child(inherited,"SegmentTimeline")
            val ticks=if(exactPeriodUs!=null)java.math.BigDecimal.valueOf(exactPeriodUs).multiply(java.math.BigDecimal.valueOf(scale))
                .divide(java.math.BigDecimal.valueOf(1_000_000L)) else java.math.BigDecimal.valueOf(seconds).multiply(java.math.BigDecimal.valueOf(scale))
            val extent=try{ticks.longValueExact()}catch(e:ArithmeticException){throw IOException("DASH period does not have an exact integral presentation clock",e)}
            require(extent>0)
            val endOfPeriod=Math.addExact(offset,extent)
            if(offset!=0L)require(timeline!=null&&children(timeline,"S").firstOrNull()?.let{prop(it,"t")?.toLongOrNull()}==offset){
                "Nonzero DASH presentation offset lacks an exact first segment on the period clock"
            }
            parts+=Part(resolved(rep.address,template(initialization,id,bandwidth,number,offset)),initialization=true)
            fun append(time:Long){active(stop)
                require(parts.size.toLong()*256<Runtime.getRuntime().maxMemory()/8){"DASH segment inventory exceeds available memory"}
                parts+=Part(resolved(rep.address,template(media,id,bandwidth,number,time)))
                number=Math.addExact(number,1)
            }
            if(timeline!=null){
                val spans=children(timeline,"S");require(spans.isNotEmpty())
                var cursor=offset
                for(i in spans.indices){
                    val row=spans[i];val start=prop(row,"t")?.let{raw->raw.toLongOrNull()?:
                        if(exactPeriodUs!=null)throw IOException("Invalid explicit DASH period segment start")else cursor}?:cursor
                    val step=prop(row,"d")?.toLongOrNull()?.takeIf{it>0}?:throw IOException("Invalid DASH segment span")
                    val repeats=prop(row,"r")?.let{raw->raw.toLongOrNull()?:
                        if(exactPeriodUs!=null)throw IOException("Invalid explicit DASH period repetition")else 0L}?:0L
                    require(start==cursor&&repeats>=-1){"DASH timeline is discontinuous"}
                    val count=if(repeats>=0)Math.addExact(repeats,1) else{
                        val end=spans.getOrNull(i+1)?.let{prop(it,"t")?.toLongOrNull()}?:endOfPeriod
                        require(end>start&&(end-start)%step==0L){"Unresolved open-ended DASH repetition"};(end-start)/step
                    }
                    var n=0L
                    while(n<count){append(cursor);cursor=Math.addExact(cursor,step);n++}
                }
                // No trimming or interpolation of a nonzero offset:
                // the admitted source segments themselves must span the
                // exact declared period, without preroll or overhang.
                require(if(offset==0L&&exactPeriodUs==null)cursor>=endOfPeriod else cursor==endOfPeriod){"DASH representation timeline is incomplete or crosses the selected period"}
            }else{
                val step=attr("duration")?.toLongOrNull()?.takeIf{it>0}?:throw IOException("DASH representation lacks a finite segment clock")
                if(exactPeriodUs!=null)require(extent%step==0L){"Multi-period DASH segment would overhang its exact presentation epoch"}
                var time=0L
                while(time<extent){append(time);time=Math.addExact(time,step)}
            }
        }else if(list!=null){
            require(exactPeriodUs==null){"Multi-period DASH requires explicit segment clock proof for each epoch"}
            require(prop(list,"presentationTimeOffset")?.let{it.toLongOrNull()==0L}!=false){
                "Nonzero DASH segment-list offset needs an exact source timeline"
            }
            val initialization=child(list,"Initialization")?:throw IOException("DASH segment list lacks initialization")
            parts+=Part(prop(initialization,"sourceURL")?.let{resolved(rep.address,it)}?:rep.address,dashRange(prop(initialization,"range")),true)
            for(segment in children(list,"SegmentURL")){
                active(stop)
                parts+=Part(prop(segment,"media")?.let{resolved(rep.address,it)}?:rep.address,dashRange(prop(segment,"mediaRange")))
            }
        }else{
            require(exactPeriodUs==null){"Multi-period DASH requires explicit segment clock proof for each epoch"}
            // A static representation may be a complete ISO-BMFF resource
            // with its own segment index. Fetch all exact bytes rather than
            // extrapolating from an index-only SegmentBase.
            val path=java.net.URI(rep.address).path.orEmpty().lowercase(java.util.Locale.ROOT)
            require(path.endsWith(".mp4")||path.endsWith(".m4a")){"Unsupported DASH representation without a finite explicit roster"}
            parts+=Part(rep.address)
        }
        require(parts.any{!it.initialization})
        return Track(rep.type,rep.language,parts,seconds,if(parts.any{it.initialization})"fmp4" else "mp4",presentationOffset=presentationOffset)
    }
    private data class PeriodSelection(val video:Track,val audio:Track?,val subtitle:Part?)
    private fun selectPeriod(period:Element,address:String,seconds:Double,wantedLanguage:String?,stop:()->Boolean,
                             exactPeriodUs:Long?=null):PeriodSelection{
        val rows=representations(period,address)
        val videoSets=rows.filter{it.type=="video"}.groupBy{it.set}.values
        val mainVideo=videoSets.filter{set->set.any{it.primary}}
        val selectedVideo=when{mainVideo.size==1->mainVideo.single();videoSets.size==1->videoSets.single()
            else->throw IOException("No unique supported original DASH video adaptation set")}
        val video=selectedVideo.maxWithOrNull(compareBy<Representation>{it.width*it.height}.thenBy{it.bandwidth})
            ?:throw IOException("No supported clear DASH video representation")
        val audioSets=rows.filter{it.type=="audio"}.groupBy{it.set}.values
        val preferred=wantedLanguage?.let{lang->audioSets.filter{set->set.any{it.language.equals(lang,true)}}}.orEmpty()
        val primary=audioSets.filter{set->set.any{it.primary}}
        val chosen=when{preferred.size==1->preferred.single();primary.size==1->primary.single();audioSets.size==1->audioSets.single()
            audioSets.isEmpty()->null;else->throw IOException("DASH has multiple unresolved original audio adaption sets")}
        val declaresAudio=children(period,"AdaptationSet").any{set->
            prop(set,"contentType")=="audio"||prop(set,"mimeType")?.startsWith("audio/")==true||
                children(set,"Representation").any{prop(it,"mimeType")?.startsWith("audio/")==true}
        }
        require(!declaresAudio||chosen!=null){"The complete selected DASH audio format is unsupported"}
        val audio=chosen?.maxByOrNull{it.bandwidth}?.let{dashTrack(it,seconds,stop,exactPeriodUs)}
        val subtitle=rows.filter{it.type=="text"&&it.language?.lowercase()?.let{lang->lang in setOf("en","eng")||lang.startsWith("en-")}==true}
            .singleOrNull()?.address?.takeIf{java.net.URI(it).path.orEmpty().endsWith(".vtt",true)}?.let{Part(it)}
        val actualVideo=dashTrack(video,seconds,stop,exactPeriodUs)
        if(audio!=null){
            // A single shared native mux origin preserves inter-track
            // timing only when both declared source epochs are identical.
            // Compare rational values exactly, never approximate seconds.
            fun integer(value:Long)=java.math.BigInteger.valueOf(value)
            val (v,vs)=actualVideo.presentationOffset;val (a,ascale)=audio.presentationOffset
            require(integer(v)*integer(ascale)==integer(a)*integer(vs)){
                "DASH original audio and video use different presentation epochs"
            }
        }
        return PeriodSelection(actualVideo,audio,subtitle)
    }
    private fun exactMicros(raw:String?,allowZero:Boolean=false):Long?{
        if(raw==null)return null
        val duration=try{Duration.parse(raw)}catch(e:Exception){throw IOException("Invalid declared DASH period clock",e)}
        require(!duration.isNegative&&duration.nano%1000==0){"DASH presentation is not an exact Android microsecond clock"}
        val actual=Math.addExact(Math.multiplyExact(duration.seconds,1_000_000L),duration.nano/1000L)
        require(if(allowZero)actual>=0 else actual>0){"Empty DASH presentation period"}
        return actual
    }
    internal fun dashPlan(raw:String,address:String,wantedLanguage:String?,stop:()->Boolean):Plan{
        val root=document(raw)
        require(root.localName=="MPD"||root.tagName=="MPD")
        require(prop(root,"type") in listOf(null,"static")){"Live DASH is not a finite complete work"}
        require(root.getElementsByTagNameNS("*","ContentProtection").length==0&&root.getElementsByTagName("ContentProtection").length==0){"Protected DASH is not an ordinary clear stream"}
        val periods=children(root,"Period")
        require(periods.isNotEmpty()){"DASH presentation has no declared periods"}
        val rootBase=base(address,root)
        if(periods.size==1){
            val period=periods.single()
            require(prop(period,"start") in listOf(null,"PT0S","PT0.0S")){"DASH period has a nonzero offset"}
            val seconds=duration(prop(period,"duration"))?:duration(prop(root,"mediaPresentationDuration"))
                ?:throw IOException("No finite DASH duration is declared")
            val selected=selectPeriod(period,base(rootBase,period),seconds,wantedLanguage,stop)
            return Plan(selected.video,selected.audio,selected.subtitle,digest(raw),seconds)
        }
        // Static multiple periods can be independently extracted and remuxed
        // only with a complete, contiguous, integral declared presentation.
        // No guessed gap fill, skipped period, external XLink or alternate
        // source assembly is admitted here.
        val nodes=root.getElementsByTagName("*")
        for(i in 0 until nodes.length){
            val attributes=(nodes.item(i) as Element).attributes
            for(j in 0 until attributes.length){val attr=attributes.item(j)
                require(attr.namespaceURI!="http://www.w3.org/1999/xlink"){"External DASH period references are unresolved"}}
        }
        val identifiers=periods.mapNotNull{prop(it,"id")}
        require(identifiers.distinct().size==identifiers.size){"DASH period identifiers conflict"}
        val total=exactMicros(prop(root,"mediaPresentationDuration"))?:throw IOException("Multi-period DASH lacks its complete declared duration")
        val starts=periods.map{exactMicros(prop(it,"start"),true)}
        var cursor=0L
        val epochs=ArrayList<Epoch>()
        for(i in periods.indices){
            active(stop)
            val period=periods[i];val start=starts[i]?:cursor
            require(start==cursor){"DASH periods overlap or leave an unresolved presentation gap"}
            val following=starts.getOrNull(i+1)
            val duration=exactMicros(prop(period,"duration"))?:
                (following?:total.takeIf{i==periods.lastIndex})?.let{Math.subtractExact(it,start)}
                ?:throw IOException("DASH period lacks an exact end")
            require(duration>0L)
            cursor=Math.addExact(start,duration)
            require(cursor<=total&&(following==null||cursor==following)){"DASH period duration conflicts with its declared successor"}
            val selected=selectPeriod(period,base(rootBase,period),duration/1_000_000.0,wantedLanguage,stop,duration)
            epochs+=Epoch(start,duration,selected.video,selected.audio)
        }
        require(cursor==total){"DASH periods do not cover the complete declared presentation"}
        val first=epochs.first()
        require(epochs.all{epoch->(epoch.audio!=null)==(first.audio!=null)&&
            epoch.audio?.language?.lowercase(java.util.Locale.ROOT)==first.audio?.language?.lowercase(java.util.Locale.ROOT)}){
            "DASH periods change the selected original audio adaptation"
        }
        // Period-specific subtitle timing is not a standalone global VTT.
        // Unsupported optional subtitles are not spliced or fabricated.
        return Plan(first.video,first.audio,null,digest("dash-multi/1\n"+address+"\n"+raw),total/1_000_000.0,epochs)
    }

    private fun bounds(file:File,part:Part):ByteRange=part.range?.also{require(it.start>=0&&it.length>0&&it.start<=file.length()-it.length)}
        ?:ByteRange(0,file.length())
    private fun validateIso(file:File,extent:ByteRange,initialization:Boolean,fragmented:Boolean){
        RandomAccessFile(file,"r").use{input->
            val end=Math.addExact(extent.start,extent.length)
            var cursor=extent.start;var moov=false;var moof=false;var mdat=false
            while(cursor<end){
                require(end-cursor>=8){"Incomplete ISO media box"}
                input.seek(cursor)
                var size=Integer.toUnsignedLong(input.readInt())
                val name=ByteArray(4);input.readFully(name);val type=name.toString(Charsets.US_ASCII)
                val header=if(size==1L){size=input.readLong();16L}else 8L
                if(size==0L)size=end-cursor
                require(size>=header&&size<=end-cursor){"ISO media box exceeds selected fragment"}
                when(type){"moov"->moov=true;"moof"->moof=true;"mdat"->mdat=true;"pssh","senc"->error("Protected ISO media is unsupported")}
                cursor+=size
            }
            require(cursor==end)
            require(if(initialization)moov else if(fragmented)moof&&mdat else moov&&mdat){"Selected ISO resource lacks its complete required boxes"}
        }
    }
    private fun validateTs(file:File,extent:ByteRange,stop:()->Boolean){
        require(extent.length>0&&extent.length%188L==0L){"Transport stream does not contain complete packets"}
        RandomAccessFile(file,"r").use{input->
            var at=extent.start;val end=at+extent.length
            val packets=ByteArray(188*1024)
            while(at<end){
                active(stop)
                input.seek(at);val count=minOf(end-at,packets.size.toLong()).toInt();input.readFully(packets,0,count)
                for(i in 0 until count step 188)require(packets[i]==0x47.toByte()){"Transport stream packet synchronization is invalid"}
                at+=count
            }
        }
    }
    private data class TrackPiece(val source:File,val extent:ByteRange,val sha:String)
    private fun assemble(reader:Reader,track:Track,directory:File,id:String):File{
        val key=digest(id+"\n"+track.role+"\n"+track.parts.joinToString("\n"){it.url+"|"+it.range})
        val file=File(directory,key+".track");val seal=File(directory,key+".track.json")
        val partial=File(directory,key+".track.part")
        val journal=File(directory,key+".track.prefix.json")
        val prior=readReceipt(seal)
        fun sealed(candidate:File):Boolean=candidate.isFile&&prior!=null&&
            prior.optLong("bytes")==candidate.length()&&prior.optString("sha256")==sha(candidate,reader.stop)
        if(sealed(file))return file
        if(!file.exists()&&sealed(partial)){
            active(reader.stop);move(partial,file);android.util.AtomicFile(journal).delete();return file
        }
        val resources=linkedMapOf<String,Pair<File,String>>()
        var total=0L
        val pieces=track.parts.map{part->
            active(reader.stop)
            val (actual,sourceSha)=resources.getOrPut(part.url){
                val resource=reader.resource(part.url,directory,id)
                val witness=readReceipt(File(directory,resource.name+".json"))
                val sourceSha=witness?.optString("sha256")?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}
                    ?:error("Recovered fragment has no exact completed digest")
                require(checkNotNull(witness).optLong("bytes")==resource.length())
                resource to sourceSha
            }
            val extent=bounds(actual,part)
            if(track.format=="ts")validateTs(actual,extent,reader.stop)
            else validateIso(actual,extent,part.initialization,track.format=="fmp4")
            total=Math.addExact(total,extent.length)
            TrackPiece(actual,extent,sourceSha)
        }
        // The assembly frontier is bound to exact previously verified
        // fragment bytes, order and ranges, not a mere output byte count.
        val bindingState=MessageDigest.getInstance("SHA-256")
        bindingState.update(key.toByteArray(Charsets.UTF_8))
        for(piece in pieces){
            active(reader.stop)
            bindingState.update(("\n"+piece.source.name+"|"+piece.sha+"|"+piece.extent.start+"|"+piece.extent.length).toByteArray(Charsets.UTF_8))
        }
        val binding=hex(bindingState.digest())
        val previous=readReceipt(journal)
        val offset=previous?.optLong("offset",-1L)?.takeIf{n->
            previous?.optString("binding")==binding&&partial.isFile&&n in 1L until total&&n<=partial.length()
        }?:0L
        val initial=if(offset>0)hashPrefix(partial,offset,reader.stop)else null
        val cloned=initial?.let(::checkpointDigest)
        val same=initial!=null&&(cloned?:hex(initial.digest()))==previous?.optString("sha256")
        val resumed=if(same)offset else 0L
        val running=if(same&&cloned!=null)checkNotNull(initial)else if(same)
            hashPrefix(partial,resumed,reader.stop) else MessageDigest.getInstance("SHA-256")
        GalleryRangePolicy.requireSpace(directory.usableSpace,total-resumed,(partial.length()-resumed).coerceAtLeast(0L))
        if(resumed==0L)android.util.AtomicFile(journal).delete()
        // The final track receipt is independent of an in-progress copy.
        // Never reinterpret a stale complete-output witness as newly copied bytes.
        android.util.AtomicFile(seal).delete()
        RandomAccessFile(partial,"rw").use{out->
            out.setLength(resumed);out.seek(resumed)
            val buffer=ByteArray(256*1024);var bytes=resumed;var checkpointed=resumed;var cursor=0L
            fun checkpoint(recompute:Boolean=false){
                if(bytes<=checkpointed||bytes>=total)return
                val witness=checkpointDigest(running)?:if(recompute){
                    out.fd.sync();hex(hashPrefix(partial,bytes,reader.stop).digest())
                }else return
                out.fd.sync()
                receipt(journal,JSONObject().put("binding",binding).put("offset",bytes).put("sha256",witness))
                checkpointed=bytes
            }
            try{
                for(piece in pieces){
                    val end=Math.addExact(cursor,piece.extent.length)
                    if(end<=resumed){cursor=end;continue}
                    val skip=(resumed-cursor).coerceAtLeast(0L)
                    RandomAccessFile(piece.source,"r").use{input->
                        input.seek(Math.addExact(piece.extent.start,skip))
                        var remaining=piece.extent.length-skip
                        while(remaining>0){
                            active(reader.stop);val n=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                            require(n>0){"Source fragment changed during assembly"}
                            out.write(buffer,0,n);running.update(buffer,0,n)
                            bytes=Math.addExact(bytes,n.toLong());remaining-=n
                            if(bytes-checkpointed>=8L*1024*1024)checkpoint()
                        }
                    }
                    cursor=end
                    checkpoint()
                }
                require(bytes==total&&cursor==total);out.fd.sync()
                active(reader.stop)
                receipt(seal,JSONObject().put("binding",binding).put("bytes",bytes).put("sha256",hex(running.digest())))
            }finally{checkpoint()}
        }
        if(file.exists())require(file.delete())
        move(partial,file);android.util.AtomicFile(journal).delete();return file
    }
    private data class Input(val extractor:MediaExtractor,val format:MediaFormat,val role:Int)
    private fun selected(file:File,role:Int):Input?{
        val extractor=MediaExtractor()
        try{
            extractor.setDataSource(file.path)
            val prefix=if(role==0)"video/" else "audio/"
            val indices=(0 until extractor.trackCount).filter{extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix)==true}
            if(indices.isEmpty()){extractor.release();return null}
            require(indices.size==1){"Selected compressed source has multiple unresolved tracks of one role"}
            val index=indices.single()
            val format=extractor.getTrackFormat(index)
            extractor.selectTrack(index)
            require(extractor.sampleTrackIndex==index){"Selected compressed track has no packets"}
            return Input(extractor,format,role)
        }catch(e:Throwable){extractor.release();throw e}
    }
    /** Packet SHA covers exact compressed payload, extent and sync flag.
     * Timestamp anchors separately verify the actual muxed clock. */
    private class Witness(private val expected:Witness?=null){
        val counts=LongArray(2)
        private val hashes=Array(2){MessageDigest.getInstance("SHA-256")}
        private val clock:NexusEpisodePacketClock=if(expected==null)NexusEpisodePacketClock() else NexusEpisodePacketClock(expected.clock.also{it.endSpan()})
        private val header=ByteArray(5)
        fun observe(role:Int,time:Long,flags:Int,data:ByteBuffer,boundary:Boolean=false){
            val n=counts[role];val sync=flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0
            clock.observe(role,n,time,sync,boundary||n%java.lang.Long.highestOneBit(n).ushr(9).coerceAtLeast(256L)==0L)
            counts[role]=Math.addExact(n,1)
            val size=data.remaining()
            header[0]=(size ushr 24).toByte();header[1]=(size ushr 16).toByte();header[2]=(size ushr 8).toByte();header[3]=size.toByte()
            header[4]=(if(role==0&&sync)1 else 0).toByte()
            val digest=hashes[role];digest.update(header);val pos=data.position()
            try{digest.update(data)}finally{data.position(pos)}
        }
        fun endEpoch(){clock.endSpan()}
        fun verify(){
            val prior=checkNotNull(expected)
            clock.requireComplete()
            require(counts.contentEquals(prior.counts)&&counts[0]>0){"Output track packet count differs"}
            for(i in 0..1)require(MessageDigest.isEqual(hashes[i].digest(),prior.hashes[i].digest())){"Output compressed packet readback differs"}
        }
    }
    private fun ensureBuffer(data:ByteBuffer,size:Long):ByteBuffer{
        require(size>0L&&size<=Int.MAX_VALUE)
        if(size<=data.capacity())return data
        val memory=(Runtime.getRuntime().maxMemory()-Runtime.getRuntime().totalMemory()+Runtime.getRuntime().freeMemory()).coerceAtLeast(0L)
        require(size<=memory/2){"Selected source packet exceeds available working memory"}
        return ByteBuffer.allocateDirect(size.toInt())
    }
    private fun mux(video:File,audio:File?,expectedAudio:Boolean,expectedDuration:Double,fragments:Int,output:File,stop:()->Boolean,
                    expectedEpoch:Pair<Long,Long>){
        val sources=ArrayList<Input>()
        var mux:MediaMuxer?=null;var started=false
        try{
            sources+=selected(video,0)?:throw IOException("Selected source has no playable video track")
            if(audio!=null)sources+=selected(audio,1)?:throw IOException("Selected audio rendition has no playable audio track")
            else selected(video,1)?.let{sources+=it}
            require(!expectedAudio||sources.size==2){"Selected source audio is missing"}
            val measured=if(audio!=null)Math.addExact(video.length(),audio.length())else video.length()
            GalleryRangePolicy.requireSpace(output.parentFile!!.usableSpace,measured,output.length())
            if(output.exists())require(output.delete())
            val m=MediaMuxer(output.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux=m
            if(sources.first().format.containsKey("rotation-degrees"))m.setOrientationHint(sources.first().format.getInteger("rotation-degrees"))
            val outputTracks=sources.associate{it.role to m.addTrack(it.format)}
            m.start();started=true
            val info=MediaCodec.BufferInfo();var data=ByteBuffer.allocateDirect(1024*1024)
            val witness=Witness();val last=LongArray(2){-1L};val first=LongArray(2){-1L}
            // A transport MPEG clock may start at arbitrary nonzero PTS.
            // Normalize exactly once, across ALL tracks, before MP4 muxing;
            // this preserves source A/V offset and prevents muxer-specific
            // epoch normalization from invalidating the packet witnesses.
            val origin=sources.map{it.extractor.sampleTime}.filter{it>=0}.minOrNull()
                ?:throw IOException("Selected source has no initial presentation clock")
            if(expectedEpoch.first!=0L){
                // Extractors may expose the container's absolute clock or
                // its already normalized edit-list presentation. Anything
                // else contradicts this explicitly aligned MPD timeline.
                val declaredUs=expectedEpoch.first.toDouble()/expectedEpoch.second*1_000_000.0
                require(declaredUs.isFinite()&&
                    (origin<=500_000L||kotlin.math.abs(origin-declaredUs)<=500_000.0)){
                    "Actual compressed source clock contradicts the selected DASH presentation offset"
                }
            }
            while(true){
                active(stop)
                val input=sources.filter{it.extractor.sampleTrackIndex>=0}.minByOrNull{it.extractor.sampleTime}?:break
                val ex=input.extractor;val size=ex.sampleSize;val time=Math.subtractExact(ex.sampleTime,origin);val flags=ex.sampleFlags
                require(time>=0&&flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0){"Encrypted or partial source packet"}
                data=ensureBuffer(data,size);data.clear();require(ex.readSampleData(data,0)==size.toInt())
                data.position(0);data.limit(size.toInt())
                if(first[input.role]<0)first[input.role]=time
                last[input.role]=maxOf(last[input.role],time)
                witness.observe(input.role,time,flags,data)
                info.set(0,size.toInt(),time,if(flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                m.writeSampleData(outputTracks.getValue(input.role),data,info);ex.advance()
            }
            require(witness.counts[0]>0&&(!expectedAudio||witness.counts[1]>0))
            val tolerance=0.5+0.001*fragments
            for(source in sources){
                require(last[source.role]>=first[source.role]&&
                    kotlin.math.abs((last[source.role]-first[source.role])/1_000_000.0-expectedDuration)<=tolerance){
                    "Compressed source duration does not match complete declared presentation"
                }
            }
            require(last.maxOrNull()!!/1_000_000.0<=expectedDuration+tolerance) {
                "Selected source audio/video clocks disagree despite matching individual durations"
            }
            m.stop();started=false;m.release();mux=null
            active(stop)
            val actual=Witness(witness)
            val read=MediaExtractor()
            try{
                read.setDataSource(output.path)
                require(read.trackCount==sources.size)
                val roles=(0 until read.trackCount).associateWith{i->
                    val type=read.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                    sources.single{it.format.getString(MediaFormat.KEY_MIME)==type}.role
                }
                for(i in roles.keys)read.selectTrack(i)
                while(read.sampleTrackIndex>=0){
                    active(stop)
                    val role=roles.getValue(read.sampleTrackIndex)
                    val size=read.sampleSize;val flags=read.sampleFlags
                    require(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                    data=ensureBuffer(data,size);data.clear();require(read.readSampleData(data,0)==size.toInt())
                    data.position(0);data.limit(size.toInt())
                    actual.observe(role,read.sampleTime,flags,data);read.advance()
                }
                actual.verify()
            }finally{read.release()}
            java.io.RandomAccessFile(output,"rw").use{it.fd.sync()}
        }finally{
            sources.forEach{it.extractor.release()}
            mux?.let{if(started)runCatching{it.stop()};runCatching{it.release()}}
        }
    }
    /** Exact compressed compatibility for the existing verified AVC/AAC
     * native remux path. A new initialization is not authorization to splice
     * a differing decoder configuration, geometry, colour or audio layout. */
    private fun epochSignature(format:MediaFormat,role:Int):String{
        val mime=format.getString(MediaFormat.KEY_MIME)
        require(mime==(if(role==0)"video/avc" else "audio/mp4a-latm")){
            "Multi-period exact remux currently requires compatible AVC/AAC tracks"
        }
        val keys=if(role==0)listOf("width","height","profile","level","rotation-degrees","color-standard","color-range","color-transfer",
            "pixel-aspect-ratio-width","pixel-aspect-ratio-height","crop-left","crop-right","crop-top","crop-bottom")
            else listOf("sample-rate","channel-count","channel-mask","profile","aac-profile")
        if(role==1)for(key in listOf("encoder-delay","encoder-padding"))require(!format.containsKey(key)||format.getInteger(key)==0){
            "Audio priming/padding needs exact per-period edit-list handling"
        }
        val signature=StringBuilder(checkNotNull(mime))
        for(key in keys)if(format.containsKey(key))signature.append('|').append(key).append('=').append(format.getInteger(key))
        var csd=0
        for(index in 0..7){
            val data=format.getByteBuffer("csd-"+index)?.duplicate()?:continue
            require(data.hasRemaining()){"Empty decoder configuration"}
            val hash=MessageDigest.getInstance("SHA-256");hash.update(data);csd++
            signature.append('|').append(index).append('=').append(hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)})
        }
        require(csd>0){"Selected period has no exact decoder configuration"}
        return signature.toString()
    }
    private fun epochRoles(extractor:MediaExtractor):Set<Int>{
        require(extractor.drmInitData==null){"Protected period initialization is not admitted for clear remux"}
        val roles=linkedSetOf<Int>()
        for(i in 0 until extractor.trackCount){
            val type=extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            val role=when(type){"video/avc"->0;"audio/mp4a-latm"->1;else->throw IOException("Multi-period source contains an unsupported compressed track")}
            require(roles.add(role)){"Multi-period source has ambiguous duplicate tracks"}
        }
        return roles
    }
    private fun epochOriginMatches(origin:Long,offset:Pair<Long,Long>,tolerance:Long):Boolean{
        if(origin<0L)return false
        if(origin<=tolerance)return true // actual extractor-normalized period clock
        val scale=java.math.BigInteger.valueOf(offset.second)
        val actual=java.math.BigInteger.valueOf(origin)*scale
        val expected=java.math.BigInteger.valueOf(offset.first)*java.math.BigInteger.valueOf(1_000_000L)
        return (actual-expected).abs()<=scale*java.math.BigInteger.valueOf(tolerance)
    }
    /** Each independently verified period is demuxed on its own actual
     * initialization/clock. Only exact compatible packets then enter the
     * one MP4 timeline at the declared contiguous period boundary. No
     * sample trim, synthetic silence/video, speed change or transcoding. */
    private fun muxEpochs(reader:Reader,plan:Plan,directory:File,output:File,stop:()->Boolean){
        require(plan.epochs.size>1)
        val tolerance=plan.epochToleranceUs
        if(output.exists())require(output.delete())
        val clockPaths=Array(2){File(directory,"period-clock-"+it+".bin")}
        var clocks:Array<java.io.DataOutputStream>?=null
        var muxer:MediaMuxer?=null;var started=false
        val witness=Witness();val signatures=linkedMapOf<Int,String>();val outputTracks=linkedMapOf<Int,Int>()
        val endOfTrack=LongArray(2){-1L}
        var data=ByteBuffer.allocateDirect(1024*1024)
        val info=MediaCodec.BufferInfo()
        try{
            clocks=Array(2){java.io.DataOutputStream(clockPaths[it].outputStream().buffered())}
            for(epoch in plan.epochs){
                active(stop)
                // Resource seals are shared by exact manifest identity even
                // when separate periods reference the same initialization.
                val video=assemble(reader,epoch.video,directory,plan.identity)
                val audio=epoch.audio?.let{assemble(reader,it,directory,plan.identity)}
                val sources=ArrayList<Input>()
                var complete=false
                try{
                    val original=selected(video,0)?:throw IOException("Source epoch has no video track")
                    sources+=original
                    val videoRoles=epochRoles(original.extractor)
                    if(audio!=null){
                        require(videoRoles==setOf(0)){"Source separate audio conflicts with the actual video period tracks"}
                        val selectedAudio=selected(audio,1)?:throw IOException("Source epoch has no selected audio packets")
                        sources+=selectedAudio
                        require(epochRoles(selectedAudio.extractor)==setOf(1)){"Source separate audio resource has unexpected tracks"}
                    }else if(1 in videoRoles)sources+=selected(video,1)?:throw IOException("Source multiplexed audio is unavailable")
                    require(!epoch.video.audioExpected||sources.size==2){"Selected period audio was not recovered"}
                    val layout=sources.associate{it.role to epochSignature(it.format,it.role)}
                    if(muxer==null){
                        signatures.putAll(layout)
                        val m=MediaMuxer(output.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);muxer=m
                        if(original.format.containsKey("rotation-degrees"))m.setOrientationHint(original.format.getInteger("rotation-degrees"))
                        sources.forEach{outputTracks[it.role]=m.addTrack(it.format)}
                        m.start();started=true
                    }else require(layout==signatures){"Source epochs have incompatible actual decoder configuration or track layout"}
                    val m=checkNotNull(muxer)
                    val extent=if(audio!=null)Math.addExact(video.length(),audio.length())else video.length()
                    GalleryRangePolicy.requireSpace(output.parentFile!!.usableSpace,extent)
                    val origin=sources.map{it.extractor.sampleTime}.minOrNull()?:throw IOException("Empty Source epoch")
                    require(epochOriginMatches(origin,epoch.video.presentationOffset,tolerance)){
                        "Actual Source epoch origin contradicts the declared aligned presentation epoch"
                    }
                    val first=LongArray(2){-1L};val last=LongArray(2){-1L};val cadence=LongArray(2);val tailDelta=LongArray(2)
                    for(source in sources){
                        require(source.format.containsKey(MediaFormat.KEY_DURATION)&&
                            kotlin.math.abs(source.format.getLong(MediaFormat.KEY_DURATION)-epoch.durationUs)<=tolerance){
                            "Actual period track duration has no exact complete declared coverage"
                        }
                    }
                    while(true){
                        active(stop)
                        val input=sources.filter{it.extractor.sampleTrackIndex>=0}.minByOrNull{it.extractor.sampleTime}?:break
                        val role=input.role;val ex=input.extractor;val size=ex.sampleSize;val flags=ex.sampleFlags
                        val local=Math.subtractExact(ex.sampleTime,origin)
                        require(local>=0L&&local<epoch.durationUs&&flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0){
                            "Source packet falls outside its exact period or is protected/incomplete"
                        }
                        val boundary=first[role]<0L
                        if(boundary){
                            require(local<=tolerance&&(role!=0||flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)){
                                "Period must begin at its declared clock on a video random-access point"
                            }
                            first[role]=local
                            if(endOfTrack[role]>=0L)require(kotlin.math.abs(Math.addExact(epoch.startUs,local)-endOfTrack[role])<=tolerance){
                                "Actual adjacent source tracks do not share an exact boundary"
                            }
                        }else{
                            val delta=Math.subtractExact(local,last[role]);require(delta>0L){"Non-monotonic period timestamps require a different verified remux"}
                            if(cadence[role]==0L)cadence[role]=delta
                            else require(kotlin.math.abs(delta-cadence[role])<=1L){"Variable or missing period packet cadence is not yet independently verified"}
                            tailDelta[role]=delta
                        }
                        last[role]=local
                        val pts=Math.addExact(epoch.startUs,local)
                        data=ensureBuffer(data,size);data.clear();require(ex.readSampleData(data,0)==size.toInt())
                        data.position(0);data.limit(size.toInt())
                        witness.observe(role,pts,flags,data,boundary);checkNotNull(clocks)[role].writeLong(pts)
                        info.set(0,size.toInt(),pts,if(flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        m.writeSampleData(outputTracks.getValue(role),data,info);ex.advance()
                    }
                    for(source in sources){val role=source.role
                        require(first[role]>=0L&&tailDelta[role]>0L){"Insufficient actual period packets"}
                        val end=Math.addExact(last[role],tailDelta[role])
                        require(kotlin.math.abs(end-epoch.durationUs)<=tolerance){"Actual track packet cadence cannot prove the complete period end"}
                        endOfTrack[role]=Math.addExact(epoch.startUs,end)
                    }
                    witness.endEpoch();complete=true
                }finally{
                    sources.forEach{it.extractor.release()}
                    // Derived per-period tracks can be recreated from the
                    // retained exact fragment seals if final mux is paused.
                    // Avoid keeping every assembled period resident on disk.
                    if(complete){video.delete();audio?.delete()}
                }
            }
            require(witness.counts[0]>0L&&signatures.keys.all{witness.counts[it]>0L})
            val m=checkNotNull(muxer);m.stop();started=false;m.release();muxer=null
            checkNotNull(clocks).forEach{it.close()};clocks=null
            active(stop)
            val actual=Witness(witness);val read=MediaExtractor()
            val expected=Array(2){java.io.DataInputStream(clockPaths[it].inputStream().buffered())}
            try{
                read.setDataSource(output.path)
                require(epochRoles(read)==signatures.keys){"Reopened multi-period MP4 track layout changed"}
                val roles=(0 until read.trackCount).associateWith{i->
                    val f=read.getTrackFormat(i);val role=if(f.getString(MediaFormat.KEY_MIME)=="video/avc")0 else 1
                    require(epochSignature(f,role)==signatures[role]){"Reopened decoder configuration differs"}
                    val end=plan.epochs.last().let{Math.addExact(it.startUs,it.durationUs)}
                    require(f.containsKey(MediaFormat.KEY_DURATION)&&kotlin.math.abs(f.getLong(MediaFormat.KEY_DURATION)-end)<=tolerance){
                        "Reopened MP4 track duration differs from complete declared presentation"}
                    role
                }
                roles.keys.forEach(read::selectTrack)
                while(read.sampleTrackIndex>=0){
                    active(stop)
                    val role=roles.getValue(read.sampleTrackIndex);val flags=read.sampleFlags;val size=read.sampleSize
                    require(flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                    val pts=read.sampleTime
                    require(pts>=0L&&kotlin.math.abs(pts-expected[role].readLong())<=tolerance){"Reopened period presentation packet clock differs"}
                    data=ensureBuffer(data,size);data.clear();require(read.readSampleData(data,0)==size.toInt())
                    data.position(0);data.limit(size.toInt());actual.observe(role,pts,flags,data);read.advance()
                }
                actual.verify();require(expected.all{it.read()==-1}){"Reopened output omitted period packet clocks"}
            }finally{read.release();expected.forEach{it.close()}}
            RandomAccessFile(output,"rw").use{it.fd.sync()}
        }finally{
            clocks?.forEach{runCatching{it.close()}}
            muxer?.let{if(started)runCatching{it.stop()};runCatching{it.release()}}
            clockPaths.forEach{it.delete()}
        }
    }

    private fun compatibleVtt(text:String,duration:Double):Boolean{
        if(!text.startsWith("WEBVTT")||text.contains('\u0000'))return false
        if(text.lineSequence().any{line->line.startsWith("X-TIMESTAMP-MAP")&&!line.replace(" ","").contains("LOCAL:00:00:00.000,MPEGTS:0")})return false
        val cue=Regex("""(?m)^(\d{2}:)?(\d{2}):(\d{2})\.(\d{3})\s+-->\s+(\d{2}:)?(\d{2}):(\d{2})\.(\d{3})""")
        fun seconds(match:MatchResult,index:Int):Double?{
            val hour=match.groupValues[index].removeSuffix(":").toIntOrNull()?:0
            val minute=match.groupValues[index+1].toIntOrNull()?.takeIf{it<60}?:return null
            val second=match.groupValues[index+2].toIntOrNull()?.takeIf{it<60}?:return null
            return hour*3600.0+minute*60.0+second+match.groupValues[index+3].toInt()/1000.0
        }
        var seen=false
        for(match in cue.findAll(text)){
            val start=seconds(match,1)?:return false;val end=seconds(match,5)?:return false
            if(start<0||end<=start||end>duration+0.5)return false
            seen=true
        }
        return seen
    }
    fun retrieve(context:Context,publisher:String,locator:String,referer:String,originalLanguage:String?,destination:File,stop:()->Boolean,allowRetiredOriginal:(String)->Boolean={false},admitUrl:(String)->Boolean={true}):File{
        active(stop);require(admitUrl(locator)){"Selected manifest is outside its admitted origin"}
        val route=NetworkRoute.bindSystemAcquisition(context,publisher,locator)
        val reader=Reader(context,publisher,referer,route,stop,admitUrl,allowRetiredOriginal)
        val root=reader.text(locator)
        val plan=if(root.text.startsWith("#EXTM3U"))hlsPlan(reader,root,originalLanguage) else dashPlan(root.text,root.address,originalLanguage,stop)
        route.checkCurrent()
        val seal=File(destination.parentFile,destination.name+".segmented.json")
        val prior=readReceipt(seal)
        fun matchesPlan(row:JSONObject)=row.optString("plan")==plan.identity&&
            (plan.epochs.size<=1||row.optString("epochValidation")=="exact-packet-and-presentation-readback/1"&&row.optInt("epochCount")==plan.epochs.size)
        if(destination.isFile){
            require(prior!=null&&matchesPlan(prior)&&prior.optLong("bytes")==destination.length()&&
                prior.optString("sha256")==sha(destination,stop)){"Prior segmented output does not match the selected manifest"}
            return destination
        }
        val dir=File(destination.parentFile,destination.name+".fragment-store")
        require(dir.canonicalFile==dir.absoluteFile&&(dir.isDirectory||dir.mkdirs()))
        val part=File(destination.parentFile,destination.name+".segmented.part")
        if(prior!=null&&matchesPlan(prior)&&part.isFile&&prior.optLong("bytes")==part.length()&&prior.optString("sha256")==sha(part,stop)){
            move(part,destination);dir.deleteRecursively();return destination
        }
        if(plan.epochs.size>1)muxEpochs(reader,plan,dir,part,stop)
        else{
            val video=assemble(reader,plan.video,dir,plan.identity)
            val audio=plan.audio?.let{assemble(reader,it,dir,plan.identity)}
            mux(video,audio,plan.audio!=null||plan.video.audioExpected,plan.duration,plan.video.parts.size+(plan.audio?.parts?.size?:0),part,stop,plan.video.presentationOffset)
        }
        active(stop);route.checkCurrent()
        val metadata=JSONObject().put("plan",plan.identity).put("bytes",part.length()).put("sha256",sha(part,stop))
        if(plan.epochs.size>1)metadata.put("epochValidation","exact-packet-and-presentation-readback/1").put("epochCount",plan.epochs.size)
        // Preserve a compatible existing English standalone VTT as a
        // separately verified companion output. Optional unsupported or
        // absent subtitle tracks never invent new content or block a valid
        // audio/video work.
        if(plan.subtitle!=null)try{
            val text=reader.text(plan.subtitle.url).text
            if(compatibleVtt(text,plan.duration)){
                val subtitle=File(destination.parentFile,destination.name+".english.vtt")
                subtitle.writeText(text,Charsets.UTF_8)
                metadata.put("subtitleSha256",sha(subtitle,stop)).put("subtitleBytes",subtitle.length())
            }
        }catch(e:Exception){active(stop)}
        receipt(seal,metadata)
        move(part,destination);dir.deleteRecursively()
        return destination
    }
    fun subtitle(video:File,stop:()->Boolean):File?{
        val seal=readReceipt(File(video.parentFile,video.name+".segmented.json"))?:return null
        if(!seal.has("subtitleSha256"))return null
        val file=File(video.parentFile,video.name+".english.vtt")
        if(!file.isFile||file.length()!=seal.getLong("subtitleBytes")||sha(file,stop)!=seal.getString("subtitleSha256"))return null
        return file
    }
}
