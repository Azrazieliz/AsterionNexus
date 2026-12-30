package com.asterion.nexus

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.RandomAccessFile
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** An actual non-identical but strictly improved rendition: the entire
 * existing MP4 track roster, sample payloads, clocks, edit lists, codec
 * descriptors and metadata remain exact, with a new usable declared-English
 * timed-text track appended. No statistical similarity or claimed resolution
 * is accepted as content equivalence. */
internal object NexusDownloadV11MediaEvidence {
    data class Track(val id:Int,val handler:String,val mime:String,val language:String,val clockUs:Long,val structure:String,
                     val format:String,val samples:String,val count:Long,val first:Long,val last:Long,val validEnglishText:Boolean){
        fun json()=JSONObject().put("id",id).put("handler",handler).put("mime",mime).put("language",language).put("clockUs",clockUs)
            .put("structure",structure).put("format",format).put("samples",samples).put("count",count).put("first",first).put("last",last)
            .put("validEnglishText",validEnglishText)
    }
    data class Proof(val metadata:String,val tracks:List<Track>){fun json()=JSONObject().put("metadata",metadata).put("tracks",JSONArray(tracks.map{it.json()}))}
    /** Strict append, not a missing-track match or transcode assertion. */
    fun improves(old:Proof,new:Proof):Boolean{
        if(old.metadata!=new.metadata||old.tracks.none{it.handler=="vide"}||old.tracks.size+1!=new.tracks.size||new.tracks.take(old.tracks.size)!=old.tracks)return false
        if(old.tracks.any{it.handler in setOf("text","sbtl","subt")&&english(it.language)})return false
        val added=new.tracks.last();val duration=old.tracks.filter{it.handler=="vide"||it.handler=="soun"}.maxOf{it.clockUs}
        return added.id !in old.tracks.map{it.id}&&added.handler in setOf("text","sbtl","subt")&&added.mime=="text/3gpp"&&english(added.language)&&added.validEnglishText&&added.count>0&&added.first>=0&&added.last<duration&&added.clockUs<=duration
    }
    /** A smaller native container with exactly identical media tracks and
     * retained meaningful metadata is a real storage improvement, not a
     * re-encode or a claim that fewer pixels are better. */
    fun improvementKind(old:Proof,new:Proof,oldBytes:Long,newBytes:Long):String?=when{
        improves(old,new)->"same-publisher-all-original-packets-and-timed-text-superset/1"
        old.metadata==new.metadata&&old.tracks==new.tracks&&old.tracks.any{it.handler=="vide"}&&newBytes in 1 until oldBytes->
            "same-publisher-exact-packets-smaller-original-container/1"
        else->null
    }
    /** Ordinary M4A already contains a compressed recording. A strictly
     * smaller self-contained container is an improvement only when every
     * audio packet, track, presentation clock and authored field is exact.
     * This is lossless container compaction, not a claim that AAC is PCM
     * lossless or that a different encode sounds similar. */
    fun audioImprovementKind(old:Proof,new:Proof,oldBytes:Long,newBytes:Long):String?=
        if(newBytes in 1 until oldBytes&&old.metadata==new.metadata&&old.tracks==new.tracks&&
            old.tracks.isNotEmpty()&&old.tracks.all{it.handler=="soun"&&it.mime.startsWith("audio/")})
            "same-member-exact-audio-packets-smaller-mp4-container/1" else null
    /** Exact requested-content compaction for two independently bound
     * renditions of one publisher member. A verified unique declared default
     * (or sole audio) is required; absent/ambiguous language or an extra
     * same-language track cannot establish an unrelated dub. Retain every
     * original video and caption stream (English included) exactly. */
    fun selectedMainImprovement(oldFile:File,newFile:File,old:Proof,new:Proof,stop:()->Boolean):Boolean {
        if(newFile.length() !in 1 until oldFile.length()||old.metadata!=new.metadata||
            old.tracks.count{it.handler=="vide"}!=1||new.tracks.count{it.handler=="vide"}!=1||
            !old.tracks.containsAll(new.tracks))return false
        fun main(file:File,proof:Proof):Track? {
            val reader=MediaExtractor()
            try{
                reader.setDataSource(file.absolutePath)
                require(reader.trackCount==proof.tracks.size)
                val audio=proof.tracks.filter{it.handler=="soun"}
                val selected=ArrayList<Track>()
                for(i in 0 until reader.trackCount){
                    active(stop)
                    val format=reader.getTrackFormat(i);val track=proof.tracks[i]
                    require(format.getInteger("track-id")==track.id)
                    if(track.handler=="soun"&&format.containsKey("is-default")&&format.getInteger("is-default")==1)
                        selected.add(track)
                }
                return if(audio.size==1)audio.single() else selected.singleOrNull()
            }finally{reader.release()}
        }
        val original=main(oldFile,old)?:return false
        if(main(newFile,new)!=original)return false
        val language=NexusEpisodeLanguage.declared(original.language)?:return false
        val discarded=old.tracks.filter{it !in new.tracks}
        return discarded.isNotEmpty()&&discarded.all{track->
            track.handler=="soun"&&NexusEpisodeLanguage.declared(track.language)?.let{it!=language}==true
        }
    }
    private fun english(s:String)=s.equals("en",true)||s.equals("eng",true)||s.startsWith("en-",true)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Media edition assessment paused")}
    private fun digest()=MessageDigest.getInstance("SHA-256")
    private fun hex(d:MessageDigest)=d.digest().joinToString(""){"%02x".format(it)}
    private fun field(d:MessageDigest,value:String){val b=value.toByteArray(Charsets.UTF_8);d.update(ByteBuffer.allocate(4).putInt(b.size).array());d.update(b)}
    private fun number(d:MessageDigest,v:Long){d.update(ByteBuffer.allocate(8).putLong(v).array())}
    private data class Box(val type:String,val data:Long,val end:Long){val size get()=end-data}
    private data class Extent(val start:Long,val end:Long)
    private data class StructuralTrack(val id:Int,val handler:String,val proof:String,val count:Long,val extents:List<Extent>,val geometry:NexusAvcSpatialEvidence.Geometry?=null)
    private data class Structure(val metadata:String,val tracks:List<StructuralTrack>)
    private fun boxes(f:RandomAccessFile,start:Long,end:Long,stop:()->Boolean):List<Box>{
        require(start>=0&&end>=start&&end<=f.length());val result=ArrayList<Box>();var at=start
        while(at<end){active(stop);require(end-at>=8);f.seek(at)
            var bytes=f.readInt().toLong() and 0xffffffffL;val type=String(ByteArray(4).also{f.readFully(it)},Charsets.ISO_8859_1)
            var header=8L;if(bytes==1L){bytes=f.readLong();header=16;require(bytes>=header)}else if(bytes==0L)bytes=end-at
            require(bytes>=header&&bytes<=end-at);result+=Box(type,at+header,at+bytes);at+=bytes
        };return result
    }
    private fun child(f:RandomAccessFile,b:Box,stop:()->Boolean)=boxes(f,b.data,b.end,stop)
    private fun raw(f:RandomAccessFile,b:Box,d:MessageDigest,stop:()->Boolean){
        field(d,b.type);number(d,b.size);f.seek(b.data);var left=b.size;val buf=ByteArray(128*1024)
        while(left>0){active(stop);val n=minOf(left,buf.size.toLong()).toInt();f.readFully(buf,0,n);d.update(buf,0,n);left-=n}
    }
    /** Ignorable container padding really must be padding. A nonzero
     * free/skip/wide payload may contain authored or private data; retain
     * its exact bytes/structure in the equivalence proof. */
    private fun paddingIsZero(f:RandomAccessFile,b:Box,stop:()->Boolean):Boolean{
        f.seek(b.data);var left=b.size;val bytes=ByteArray(64*1024)
        while(left>0){active(stop);val n=minOf(left,bytes.size.toLong()).toInt();f.readFully(bytes,0,n)
            if((0 until n).any{bytes[it]!=0.toByte()})return false;left-=n}
        return true
    }
    private fun meaningful(f:RandomAccessFile,b:Box,d:MessageDigest,stop:()->Boolean){
        if(b.type !in setOf("free","skip","wide")||!paddingIsZero(f,b,stop))raw(f,b,d,stop)
    }
    /** All sample tables interpreted here must refer to the actual selected
     * original file, not a URL or another data reference. */
    private fun requireLocalData(f:RandomAccessFile,minf:List<Box>,stop:()->Boolean){
        val dinf=minf.single{it.type=="dinf"}
        val dref=child(f,dinf,stop).single();require(dref.type=="dref"&&dref.size>=8)
        f.seek(dref.data);require(f.readInt()==0&&f.readInt()==1)
        val ref=boxes(f,dref.data+8,dref.end,stop).single();require(ref.type=="url "&&ref.size==4L)
        f.seek(ref.data);require(f.readInt()==1){"Nonlocal media reference"}
    }
    /** Interpret either standard uint32 stsz or ISO compact 4/8/16-bit
     * stz2. Both carry the same exact ordered sample sizes, with validated
     * FullBox flags, reserved bits, count, extent and terminal nibble. */
    private class SampleSizes(private val f:RandomAccessFile,table:List<Box>){
        private val box=table.single{it.type=="stsz"||it.type=="stz2"}
        val count:Long
        private val fixed:Long
        private val bits:Int
        init{
            require(box.size>=12L);f.seek(box.data);require(f.readInt()==0)
            val layout=f.readInt();count=Integer.toUnsignedLong(f.readInt());require(count>0)
            if(box.type=="stsz"){
                fixed=Integer.toUnsignedLong(layout);bits=32
                require(box.size==12L+if(fixed==0L)Math.multiplyExact(count,4L)else 0L)
            }else{
                fixed=0L;require((layout ushr 8)==0);bits=layout and 255
                require(bits in setOf(4,8,16))
                val packed=Math.addExact(Math.multiplyExact(count,bits.toLong()),7L)/8L
                require(box.size==Math.addExact(12L,packed))
                if(bits==4&&count%2L!=0L){
                    f.seek(box.end-1L);require((f.readUnsignedByte() and 15)==0){"Nonzero compact sample padding"}
                }
            }
        }
        fun extent(index:Long):Long{
            require(index>=0L&&index<count)
            if(fixed!=0L)return fixed
            val at=box.data+12L
            return when(bits){
                32->{f.seek(at+Math.multiplyExact(index,4L));Integer.toUnsignedLong(f.readInt())}
                16->{f.seek(at+Math.multiplyExact(index,2L));f.readUnsignedShort().toLong()}
                8->{f.seek(at+index);f.readUnsignedByte().toLong()}
                else->{f.seek(at+index/2L);val byte=f.readUnsignedByte();(if(index%2L==0L)byte ushr 4 else byte and 15).toLong()}
            }
        }
    }
    /** Only timestamps and movie next-track counter are bookkeeping fields.
     * Preserve exact durations, transforms, media timescale, languages and
     * track-id/flags. Unknown versions fail closed. */
    private fun header(f:RandomAccessFile,b:Box,d:MessageDigest,stop:()->Boolean,spatial:Boolean=false,preserveClocks:Boolean=false):ByteBuffer{
        active(stop);require(b.size in 20..512);val bytes=ByteArray(b.size.toInt());f.seek(b.data);f.readFully(bytes)
        val v=bytes[0].toInt() and 255;require(v==0||v==1)
        require(bytes.size==when(b.type){"mvhd"->if(v==0)100 else 112;"tkhd"->if(v==0)84 else 96;"mdhd"->if(v==0)24 else 36;else->error("Unknown MP4 header")})
        val normalized=bytes.clone();val clockBytes=if(v==0)8 else 16;require(bytes.size>=4+clockBytes)
        if(!preserveClocks)normalized.fill(0,4,4+clockBytes)
        if(b.type=="mvhd")normalized.fill(0,normalized.size-4,normalized.size)
        if(spatial){require(b.type=="tkhd");normalized.fill(0,normalized.size-8,normalized.size)}
        field(d,b.type);number(d,b.size);d.update(normalized)
        return ByteBuffer.wrap(bytes)
    }
    /** One avc1 sample description: preserve every sample-entry field and
     * ancillary box except actual integer spatial dimensions and the
     * specifically parsed SPS geometry. Unknown semantics are not discarded. */
    private fun spatialDescription(f:RandomAccessFile,stsd:Box,d:MessageDigest,stop:()->Boolean):NexusAvcSpatialEvidence.Geometry{
        require(stsd.size>=8);f.seek(stsd.data);val version=f.readInt();require(f.readInt()==1)
        val entry=boxes(f,stsd.data+8,stsd.end,stop).single();require(entry.type=="avc1"&&entry.size>=78)
        val base=ByteArray(78);f.seek(entry.data);f.readFully(base)
        val w=ByteBuffer.wrap(base).getShort(24).toInt() and 65535
        val h=ByteBuffer.wrap(base).getShort(26).toInt() and 65535
        base.fill(0,24,28)
        field(d,"avc1-spatial-description/1");number(d,version.toLong());d.update(base)
        var geometry:NexusAvcSpatialEvidence.Geometry?=null
        for(box in boxes(f,entry.data+78,entry.end,stop)){
            active(stop)
            if(box.type=="avcC"){
                require(geometry==null&&box.size>0&&box.size<=Int.MAX_VALUE)
                val runtime=Runtime.getRuntime();require(box.size<=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()))/8)
                val data=ByteArray(box.size.toInt());f.seek(box.data);f.readFully(data)
                field(d,box.type);geometry=NexusAvcSpatialEvidence.configuration(data,d)
            }else raw(f,box,d,stop)
        }
        val exact=checkNotNull(geometry);require(exact.width==w&&exact.height==h)
        return exact
    }
    /** The extractor is not allowed to silently hide source bytes or an
     * unobserved sample description. Verify all declared chunk/sample
     * extents from the actual MP4 and require every mdat byte to be either
     * referenced once or demonstrable zero padding. */
    private fun sampleExtents(f:RandomAccessFile,table:List<Box>,packetDigest:MessageDigest,stop:()->Boolean,spatial:Boolean=false,
                              segments:List<Long>?=null,segmentResults:MutableList<String>?=null):Pair<Long,List<Extent>>{
        fun uint()=f.readInt().toLong() and 0xffffffffL
        fun entryCount(b:Box,width:Int,header:Int):Long{require(b.size>=header);f.seek(b.data);require(f.readInt()==0);f.seek(b.data+header-4);val n=uint()
            require(Math.addExact(header.toLong(),Math.multiplyExact(n,width.toLong()))==b.size);return n}
        val descriptions=table.single{it.type=="stsd"};require(descriptions.size>=8);f.seek(descriptions.data);require(f.readInt()==0&&uint()==1L)
        val description=boxes(f,descriptions.data+8,descriptions.end,stop).single();require(description.size>=8L)
        f.seek(description.data);repeat(6){require(f.readUnsignedByte()==0)}
        require(f.readUnsignedShort()==1){"Nonlocal sample description"}
        val sizes=SampleSizes(f,table);val sampleCount=sizes.count
        val chunkMap=table.single{it.type=="stsc"};val mapCount=entryCount(chunkMap,12,8);require(mapCount in 1..Int.MAX_VALUE.toLong())
        val vm=Runtime.getRuntime()
        fun heapRoom()=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        require(Math.multiplyExact(mapCount,48L)<=heapRoom()/4){"MP4 sample table workspace unavailable"}
        data class Rule(val first:Long,val samples:Long)
        f.seek(chunkMap.data+8);val rules=ArrayList<Rule>();repeat(mapCount.toInt()){
            active(stop);val first=uint();val samples=uint();require(samples>0&&uint()==1L&&(rules.lastOrNull()?.first?:0L)<first);rules+=Rule(first,samples)
        };require(rules.first().first==1L)
        val offsets=table.single{it.type=="stco"||it.type=="co64"};val width=if(offsets.type=="stco")4 else 8;val chunks=entryCount(offsets,width,8);require(chunks>0&&rules.last().first<=chunks)
        require(Math.multiplyExact(chunks,48L)<=heapRoom()/4){"MP4 exact extent index workspace unavailable"}
        val extents=ArrayList<Extent>();var cursor=0L;var rule=0;var chunk=1L;val buffer=ByteArray(128*1024)
        val domain=if(spatial)"exact-avc-sample-side-data/1" else "exact-original-sample-payloads/1"
        field(packetDigest,domain);number(packetDigest,sampleCount)
        require((segments==null)==(segmentResults==null))
        val segmentHashes=segments?.map{n->require(n>0);digest().also{field(it,domain);number(it,n)}}
        if(segments!=null)require(segments.fold(0L){sum,n->Math.addExact(sum,n)}==sampleCount)
        var segmentIndex=0;var segmentEnd=segments?.firstOrNull()?:sampleCount
        while(chunk<=chunks){active(stop);while(rule+1<rules.size&&rules[rule+1].first<=chunk)rule++
            val n=rules[rule].samples;require(n<=sampleCount-cursor);f.seek(offsets.data+8+(chunk-1)*width)
            val start=if(width==4)uint()else f.readLong();require(start>=0&&start<=f.length())
            var at=start;var k=0L
            while(k<n){
                active(stop)
                val extent=sizes.extent(cursor+k)
                require(extent>0&&extent<=f.length()-at)
                if(segments!=null&&cursor+k==segmentEnd){segmentIndex++;segmentEnd=Math.addExact(segmentEnd,segments[segmentIndex])}
                val sampleHash=segmentHashes?.get(segmentIndex)?:packetDigest
                if(spatial)NexusAvcSpatialEvidence.sample(f,at,extent,sampleHash,buffer,stop) else{
                number(sampleHash,extent);f.seek(at)
                // Compare exact raw compressed packet bytes as authored in
                // the container, not solely a platform extractor's possibly
                // normalized NAL/codec representation.
                var left=extent;while(left>0){active(stop);val used=minOf(left,buffer.size.toLong()).toInt();f.readFully(buffer,0,used);sampleHash.update(buffer,0,used);left-=used}
                }
                at+=extent;k++
            }
            extents+=Extent(start,at);cursor+=n;chunk++
        };require(cursor==sampleCount);segmentHashes?.forEach{checkNotNull(segmentResults).add(hex(it))};return sampleCount to extents
    }
    private fun verifyCoverage(f:RandomAccessFile,media:List<Box>,extents:List<Extent>,stop:()->Boolean){
        val vm=Runtime.getRuntime();require(extents.size.toLong()*16L<=(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/4){"MP4 coverage ordering workspace unavailable"}
        val sorted=extents.sortedBy{it.start};var index=0
        val zeros=ByteArray(128*1024)
        fun padding(start:Long,end:Long){require(end>=start);f.seek(start);var left=end-start
            while(left>0){active(stop);val n=minOf(zeros.size.toLong(),left).toInt();f.readFully(zeros,0,n);require((0 until n).all{zeros[it]==0.toByte()}){"Unaccounted original media data"};left-=n}}
        for(box in media){var cursor=box.data
            while(index<sorted.size&&sorted[index].start<box.end){active(stop);val span=sorted[index++];require(span.start>=cursor&&span.end<=box.end);padding(cursor,span.start);cursor=span.end}
            padding(cursor,box.end)
        };require(index==sorted.size)
    }
    private fun structure(file:File,stop:()->Boolean,spatial:Boolean=false,preserveClocks:Boolean=false):Structure=RandomAccessFile(file,"r").use{f->
        val top=boxes(f,0,f.length(),stop);require(top.count{it.type=="moov"}==1&&top.count{it.type=="ftyp"}==1&&top.any{it.type=="mdat"}&&top.none{it.type=="moof"||it.type=="mfra"})
        val global=digest();top.filter{it.type !in setOf("moov","mdat")}.forEach{meaningful(f,it,global,stop)}
        val movie=child(f,top.single{it.type=="moov"},stop);require(movie.count{it.type=="mvhd"}==1)
        movie.filter{it.type!="trak"}.forEach{if(it.type=="mvhd")header(f,it,global,stop,preserveClocks=preserveClocks)else meaningful(f,it,global,stop)}
        val tracks=movie.filter{it.type=="trak"}.map{track->
            val d=digest();val parts=child(f,track,stop);val tk=parts.single{it.type=="tkhd"}
            val mdia=parts.single{it.type=="mdia"}
            val media=child(f,mdia,stop);val handler=media.single{it.type=="hdlr"};require(handler.size>=12);f.seek(handler.data+8)
            val type=String(ByteArray(4).also{f.readFully(it)},Charsets.ISO_8859_1);require(type in setOf("vide","soun","text","sbtl","subt"))
            val spatialVideo=spatial&&type=="vide"
            val h=header(f,tk,d,stop,spatialVideo,preserveClocks)
            val id=h.getInt(if(h.get(0).toInt()==0)12 else 20);require(id>0)
            parts.filter{it.type !in setOf("tkhd","mdia")}.forEach{meaningful(f,it,d,stop)}
            media.filter{it.type!="minf"}.forEach{if(it.type=="mdhd")header(f,it,d,stop,preserveClocks=preserveClocks)else meaningful(f,it,d,stop)}
            val minf=child(f,media.single{it.type=="minf"},stop)
            requireLocalData(f,minf,stop)
            minf.filter{it.type!="stbl"}.forEach{meaningful(f,it,d,stop)}
            val samples=child(f,minf.single{it.type=="stbl"},stop);require(samples.count{it.type=="stsd"}==1)
            // File offsets/chunk layout may change. The actual complete
            // sample stream proves sizes, timing and extents independently.
            var geometry:NexusAvcSpatialEvidence.Geometry?=null
            samples.filter{it.type !in setOf("stco","co64","stsc","stsz","stz2")}.forEach{
                if(spatialVideo&&it.type=="stsd")geometry=spatialDescription(f,it,d,stop) else meaningful(f,it,d,stop)
            }
            if(spatialVideo){
                val g=checkNotNull(geometry)
                require((h.getInt(h.limit()-8).toLong() and 0xffffffffL)==g.width.toLong()*65536L&&
                    (h.getInt(h.limit()-4).toLong() and 0xffffffffL)==g.height.toLong()*65536L)
            }
            val (count,extents)=sampleExtents(f,samples,d,stop,spatialVideo)
            StructuralTrack(id,type,hex(d),count,extents,geometry)
        };require(tracks.isNotEmpty()&&tracks.map{it.id}.distinct().size==tracks.size)
        verifyCoverage(f,top.filter{it.type=="mdat"},tracks.flatMap{it.extents},stop)
        Structure(hex(global),tracks)
    }
    /** Strict full-episode metadata subset: no edit lists, external media,
     * unknown authored boxes, timed text, side tracks or changing sample
     * descriptions. Compare all remaining non-clock header fields, the
     * complete AVC side-data and exact raw audio payload per segment.
     * Durations are independently compared by the native packet/decoder
     * clock; sample and chunk table layout itself may change. */
    data class AssemblyMetadata(val geometry:NexusAvcSpatialEvidence.Geometry,val global:String,
        val videoMetadata:String,val audioMetadata:String?,val videoSides:List<String>,val audioPackets:List<String>)
    private fun assemblyHeader(f:RandomAccessFile,b:Box,d:MessageDigest,stop:()->Boolean):ByteBuffer{
        active(stop);require(b.size in 20..512);val bytes=ByteArray(b.size.toInt());f.seek(b.data);f.readFully(bytes)
        val version=bytes[0].toInt() and 255;require(version in 0..1)
        require(bytes.size==when(b.type){"mvhd"->if(version==0)100 else 112;"tkhd"->if(version==0)84 else 96;"mdhd"->if(version==0)24 else 36;else->error("Unknown assembly header")})
        val normalized=bytes.clone();normalized.fill(0,4,if(version==0)12 else 20)
        val at=when(b.type){"mvhd","mdhd"->if(version==0)16 else 24;else->if(version==0)20 else 28}
        normalized.fill(0,at,at+if(version==0)4 else 8)
        if(b.type=="mvhd")normalized.fill(0,normalized.size-4,normalized.size)
        // Track number is an independently bound container identity, not
        // a picture or soundtrack attribute; the muxer may renumber it.
        if(b.type=="tkhd"){val idAt=if(version==0)12 else 20;normalized.fill(0,idAt,idAt+4)}
        field(d,b.type);number(d,b.size);d.update(normalized);return ByteBuffer.wrap(bytes)
    }
    fun inspectAssemblyMetadata(file:File,videoCounts:List<Long>,audioCounts:List<Long>?,stop:()->Boolean,selectedTrackIds:Set<Int>?=null):AssemblyMetadata=RandomAccessFile(file,"r").use{f->
        require(videoCounts.isNotEmpty()&&(audioCounts==null||audioCounts.size==videoCounts.size))
        fun permitted(list:List<Box>,types:Set<String>){require(list.all{it.type in types}){"Unverified authored container metadata or side track"}}
        val top=boxes(f,0,f.length(),stop);permitted(top,setOf("ftyp","moov","mdat","free","skip","wide"))
        require(top.count{it.type=="ftyp"}==1&&top.count{it.type=="moov"}==1&&top.any{it.type=="mdat"})
        val movie=child(f,top.single{it.type=="moov"},stop);permitted(movie,setOf("mvhd","trak","free","skip"))
        val global=digest();assemblyHeader(f,movie.single{it.type=="mvhd"},global,stop)
        val inventory=movie.filter{it.type=="trak"}
        val byId=inventory.associateBy{box->
            val tk=child(f,box,stop).single{it.type=="tkhd"}
            require(tk.size>=24);f.seek(tk.data);val version=f.readUnsignedByte();require(version in 0..1)
            f.seek(tk.data+(if(version==0)12 else 20));f.readInt().also{require(it>0)}
        }
        require(byId.size==inventory.size)
        val tracks=if(selectedTrackIds==null)inventory else selectedTrackIds.map{byId.getValue(it)}
        require(tracks.size==(if(audioCounts==null)1 else 2))
        val allExtents=ArrayList<Extent>();val videoSides=ArrayList<String>();val audioPackets=ArrayList<String>()
        var geometry:NexusAvcSpatialEvidence.Geometry?=null;var videoMetadata:String?=null;var audioMetadata:String?=null
        for(box in tracks){
            val parts=child(f,box,stop);permitted(parts,setOf("tkhd","mdia","free","skip"))
            val media=child(f,parts.single{it.type=="mdia"},stop);permitted(media,setOf("mdhd","hdlr","minf","free","skip"))
            val handler=media.single{it.type=="hdlr"};require(handler.size>=12);f.seek(handler.data+8)
            val kind=String(ByteArray(4).also{f.readFully(it)},Charsets.ISO_8859_1);require(kind in setOf("vide","soun"))
            val video=kind=="vide";val counts=if(video)videoCounts else checkNotNull(audioCounts)
            val d=digest();val tk=assemblyHeader(f,parts.single{it.type=="tkhd"},d,stop)
            assemblyHeader(f,media.single{it.type=="mdhd"},d,stop);raw(f,handler,d,stop)
            val minf=child(f,media.single{it.type=="minf"},stop);permitted(minf,setOf(if(video)"vmhd" else "smhd","dinf","stbl","free","skip"))
            raw(f,minf.single{it.type==(if(video)"vmhd" else "smhd")},d,stop)
            val dinf=minf.single{it.type=="dinf"};val dref=child(f,dinf,stop).single();require(dref.type=="dref"&&dref.size>=8)
            f.seek(dref.data);require(f.readInt()==0&&f.readInt()==1)
            val reference=boxes(f,dref.data+8,dref.end,stop).single();require(reference.type=="url "&&reference.size==4L)
            f.seek(reference.data);require(f.readInt()==1){"Nonlocal media reference"};raw(f,dinf,d,stop)
            val table=child(f,minf.single{it.type=="stbl"},stop)
            permitted(table,setOf("stsd","stts","ctts","stss","stsc","stsz","stz2","stco","co64","free","skip"))
            val description=table.single{it.type=="stsd"}
            if(video){require(geometry==null);val g=spatialDescription(f,description,d,stop);geometry=g
                require((tk.getInt(tk.limit()-8).toLong() and 0xffffffffL)==g.width.toLong()*65536L&&
                    (tk.getInt(tk.limit()-4).toLong() and 0xffffffffL)==g.height.toLong()*65536L)
                videoMetadata=hex(d)
            }else{require(audioMetadata==null);raw(f,description,d,stop);audioMetadata=hex(d)}
            val packetHash=digest();val (_,extents)=sampleExtents(f,table,packetHash,stop,video,counts,if(video)videoSides else audioPackets)
            allExtents.addAll(extents)
        }
        val mediaExtents=top.filter{it.type=="mdat"}
        if(selectedTrackIds==null||tracks.size==inventory.size)verifyCoverage(f,mediaExtents,allExtents,stop)
        else {
            var end=-1L
            for(extent in allExtents.sortedBy{it.start}){
                active(stop)
                require(extent.start>=end&&mediaExtents.any{extent.start>=it.data&&extent.end<=it.end})
                end=extent.end
            }
        }
        AssemblyMetadata(checkNotNull(geometry),hex(global),checkNotNull(videoMetadata),audioMetadata,videoSides,audioPackets)
    }
    private fun format(format:MediaFormat,geometry:NexusAvcSpatialEvidence.Geometry?=null):String{
        val d=digest()
        for(key in format.keys.sorted()){
            if(key in setOf("track-id","max-input-size","bitrate"))continue // measured separately, not codec semantics
            if(geometry!=null){
                when(key){
                    "width","max-width"->{require(format.getInteger(key)==geometry.width);continue}
                    "height","max-height"->{require(format.getInteger(key)==geometry.height);continue}
                    "crop-left","crop-top"->{require(format.getInteger(key)==0);continue}
                    "crop-right"->{require(format.getInteger(key)==geometry.width-1);continue}
                    "crop-bottom"->{require(format.getInteger(key)==geometry.height-1);continue}
                    "csd-0","csd-1"->continue // exact independently parsed avcC
                }
            }
            field(d,key);val type=format.getValueTypeForKey(key);number(d,type.toLong())
            when(type){
                MediaFormat.TYPE_NULL->Unit
                MediaFormat.TYPE_INTEGER->number(d,format.getInteger(key).toLong())
                MediaFormat.TYPE_LONG->number(d,format.getLong(key))
                MediaFormat.TYPE_FLOAT->number(d,format.getFloat(key).toRawBits().toLong())
                MediaFormat.TYPE_STRING->field(d,format.getString(key).orEmpty())
                MediaFormat.TYPE_BYTE_BUFFER->{val b=checkNotNull(format.getByteBuffer(key)).duplicate();number(d,b.remaining().toLong());d.update(b)}
                else->error("Unknown media format metadata type")
            }
        };return hex(d)
    }
    private class State(val structural:StructuralTrack,val format:MediaFormat){
        val digest=digest();val mime=format.getString(MediaFormat.KEY_MIME).orEmpty();val language=format.getString(MediaFormat.KEY_LANGUAGE).orEmpty()
        val duration=format.getLong(MediaFormat.KEY_DURATION);var count=0L;var first=Long.MAX_VALUE;var last=-1L;var useful=0L;var valid=true
        fun finish()=Track(structural.id,structural.handler,mime,language,duration,structural.proof,format(format,structural.geometry),hex(digest),count,first,last,
            structural.handler in setOf("text","sbtl","subt")&&mime=="text/3gpp"&&english(language)&&valid&&useful>0)
    }
    private fun textSample(b:ByteBuffer):Boolean?{
        val s=b.duplicate();if(s.remaining()<2)return null;val n=s.short.toInt() and 65535;if(n>s.remaining())return null
        val bytes=ByteArray(n);s.get(bytes)
        // tx3g optional style boxes are not silently accepted as subtitles
        // unless their extents are well formed.
        while(s.hasRemaining()){if(s.remaining()<8)return null;val size=s.int;if(size<8||size-4>s.remaining())return null;s.position(s.position()+size-4)}
        if(n==0)return false
        return try{
            val charset=if(bytes.size>=2&&((bytes[0].toInt() and 255)==254&&(bytes[1].toInt() and 255)==255||
                (bytes[0].toInt() and 255)==255&&(bytes[1].toInt() and 255)==254))Charsets.UTF_16 else Charsets.UTF_8
            charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString().isNotBlank()
        }catch(_:Exception){null}
    }
    fun inspect(file:File,stop:()->Boolean):Proof=inspectInternal(file,stop,false).proof
    // A recording may carry authored creation/modification dates. Unlike
    // historical publisher video comparisons, retain those exact header
    // clocks for this narrow same-member audio compaction route.
    fun inspectAudioContainer(file:File,stop:()->Boolean):Proof=inspectInternal(file,stop,false,true).proof
    data class SpatialInspection(val proof:Proof,val geometry:NexusAvcSpatialEvidence.Geometry?,val videoTrack:Int,val frames:Long)
    fun inspectSpatial(file:File,stop:()->Boolean):SpatialInspection=inspectInternal(file,stop,true)
    private fun inspectInternal(file:File,stop:()->Boolean,spatial:Boolean,preserveClocks:Boolean=false):SpatialInspection{
        val structural=structure(file,stop,spatial,preserveClocks);val reader=MediaExtractor()
        try{
            reader.setDataSource(file.absolutePath);require(reader.trackCount==structural.tracks.size)
            val states=(0 until reader.trackCount).map{i->
                val f=reader.getTrackFormat(i);val track=structural.tracks[i];require(f.getInteger("track-id")==track.id)
                State(track,f).also{s->require(s.duration>0&&when(track.handler){"vide"->s.mime.startsWith("video/");"soun"->s.mime.startsWith("audio/");else->s.mime=="text/3gpp"});reader.selectTrack(i)}
            }
            var buffer=ByteBuffer.allocate(0)
            while(reader.sampleTrackIndex>=0){active(stop);val state=states[reader.sampleTrackIndex];val size=reader.sampleSize;val time=reader.sampleTime;val flags=reader.sampleFlags
                require(size in 1..Int.MAX_VALUE.toLong()&&time>=0&&time<=state.duration&&flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0)
                if(buffer.capacity()<size){require(size<Runtime.getRuntime().maxMemory()-Runtime.getRuntime().totalMemory()+Runtime.getRuntime().freeMemory());buffer=ByteBuffer.allocate(size.toInt())}
                buffer.clear();require(reader.readSampleData(buffer,0).toLong()==size);buffer.position(0);buffer.limit(size.toInt())
                number(state.digest,time);number(state.digest,flags.toLong());if(state.structural.geometry==null){number(state.digest,size);state.digest.update(buffer.duplicate())}
                state.first=minOf(state.first,time);state.last=maxOf(state.last,time);state.count=Math.addExact(state.count,1L)
                if(state.mime=="text/3gpp")when(textSample(buffer)){true->state.useful++;null->state.valid=false;else->Unit}
                if(!reader.advance())break
            }
            require(states.all{it.count==it.structural.count})
            val video=structural.tracks.withIndex().filter{it.value.geometry!=null}
            if(spatial)require(video.size==1&&states[video.single().index].mime=="video/avc")
            val selected=video.singleOrNull()
            return SpatialInspection(Proof(structural.metadata,states.map{it.finish()}),selected?.value?.geometry,selected?.index?:-1,selected?.value?.count?:0L)
        }finally{reader.release()}
    }
}
