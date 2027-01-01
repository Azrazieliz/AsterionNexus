package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.PriorityQueue

/** Geometry alone associates a local model proposal with one independently
 * grounded native subject. Neither the box nor this assignment certifies
 * the semantic class, character identity or a pixel-perfect attribute mask. */
internal object NexusE08SubjectAssociation {
    data class Box(val x:Long,val y:Long,val w:Long,val h:Long){
        val area get()=Math.multiplyExact(w,h)
    }
    data class RegionProof(val region:Int,val digest:String)
    data class Support(val subject:Int,val group:String,val region:Int,val pixels:Long,val digest:String,val union:List<RegionProof> = emptyList())
    fun box(bounds:JSONArray?,width:Long,height:Long):Box?=runCatching{
        require(bounds?.length()==4&&width>0&&height>0)
        val a=List(4){i->when(val n=bounds!!.get(i)){is Int->n.toLong();is Long->n;else->error("non-integer coordinate")}}
        require(a[0]>=0&&a[1]>=0&&a[2]>0&&a[3]>0&&Math.addExact(a[0],a[2])<=width&&Math.addExact(a[1],a[3])<=height)
        Box(a[0],a[1],a[2],a[3])
    }.getOrNull()
    /** Exact intersection of ordered native original-coordinate half-open
     * source pixel runs and an Android raw source-coordinate rectangle.
     * Full rows are calculated analytically, never expanded per pixel. */
    fun intersection(runs:JSONArray,expected:Long,width:Long,height:Long,boxes:List<Box>,check:()->Unit,integrity:java.security.MessageDigest?=null):LongArray{
        val counts=LongArray(boxes.size)
        checkedRuns(runs,expected,width,height,check,integrity){a,z->countRun(a,z,width,boxes,counts)}
        return counts
    }
    private fun checkedRuns(runs:JSONArray,expected:Long,width:Long,height:Long,check:()->Unit,
                                   integrity:java.security.MessageDigest?,consume:(Long,Long)->Unit){
        require(width>0&&height>0)
        val area=Math.multiplyExact(width,height);require(expected in 1..area&&runs.length()>0)
        val proof=if(integrity!=null)java.nio.ByteBuffer.allocate(16)else null
        fun integer(n:Any):Long=when(n){is Int->n.toLong();is Long->n;else->error("non-integer source run")}
        var previous=0L;var total=0L
        for(i in 0 until runs.length()){
            if(i%256==0)check()
            val run=runs.getJSONArray(i);require(run.length()==2)
            val a=integer(run.get(0));val z=integer(run.get(1))
            require(a>=previous&&z>a&&z<=area)
            total=Math.addExact(total,z-a);require(total<=expected);previous=z
            proof?.let{it.clear();it.putLong(a).putLong(z);integrity!!.update(it.array())}
            consume(a,z)
        }
        require(total==expected)
    }
    private fun countRun(a:Long,z:Long,width:Long,boxes:List<Box>,counts:LongArray){
        for(j in boxes.indices){
            val box=boxes[j]
            val start=maxOf(a,Math.multiplyExact(box.y,width));val end=minOf(z,Math.multiplyExact(box.y+box.h,width))
            if(end<=start)continue
            val first=start/width;val last=(end-1)/width
            fun inRow(row:Long):Long{
                val origin=row*width
                return (minOf(end-origin,box.x+box.w)-maxOf(start-origin,box.x)).coerceAtLeast(0)
            }
            val amount=if(first==last)inRow(first)else Math.addExact(Math.addExact(inRow(first),inRow(last)),Math.multiplyExact(last-first-1,box.w))
            counts[j]=Math.addExact(counts[j],amount)
            require(counts[j]<=box.area)
        }
    }
    /** The union of multiple immutable native-region RLE streams. One
     * anonymous private scratch file, one cursor per stream, and an ordered
     * merge: no image-sized mask, no expanded pixels, no retained JSON for
     * all regions, and no multiplying pixels where members overlap. */
    private class RunUnion(directory:File?):java.io.Closeable{
        private val file=File.createTempFile("e08-subject-union-",".runs",directory)
        private val data=try{RandomAccessFile(file,"rw")}catch(error:Exception){file.delete();throw error}
        private data class Cursor(var next:Long,val end:Long,var a:Long=0,var z:Long=0)
        private val streams=ArrayList<Cursor>()
        private val writeBuffer=java.nio.ByteBuffer.allocate(64*1024)
        init{file.delete()} // Android/Linux keeps the open inode; process death cannot retain an orphan.
        fun add(runs:JSONArray,expected:Long,width:Long,height:Long,check:()->Unit,integrity:java.security.MessageDigest){
            val start=data.length();data.seek(start)
            val bytes=Math.multiplyExact(runs.length().toLong(),16L)
            require(file.parentFile!!.usableSpace>=bytes){"Working storage unavailable for exact subject support merge"}
            fun flush(){if(writeBuffer.position()>0){data.write(writeBuffer.array(),0,writeBuffer.position());writeBuffer.clear()}}
            checkedRuns(runs,expected,width,height,check,integrity){a,z->
                if(writeBuffer.remaining()<16)flush()
                writeBuffer.putLong(a).putLong(z)
            }
            flush();require(data.filePointer==Math.addExact(start,bytes))
            streams.add(Cursor(start,data.filePointer))
        }
        fun counts(width:Long,boxes:List<Box>,check:()->Unit):LongArray{
            val queue=PriorityQueue<Cursor>(compareBy<Cursor>{it.a}.thenBy{it.z})
            val readBuffer=java.nio.ByteBuffer.allocate(16)
            fun next(cursor:Cursor){
                if(cursor.next>=cursor.end)return
                data.seek(cursor.next);data.readFully(readBuffer.array());readBuffer.clear()
                cursor.a=readBuffer.long;cursor.z=readBuffer.long
                cursor.next=data.filePointer;queue.add(cursor)
            }
            for(cursor in streams){check();next(cursor)}
            val counts=LongArray(boxes.size)
            var active=false;var begin=0L;var end=0L;var work=0L
            while(queue.isNotEmpty()){
                if(work++%256L==0L)check()
                val cursor=queue.remove();val a=cursor.a;val z=cursor.z
                next(cursor)
                if(!active){begin=a;end=z;active=true}
                else if(a<=end){end=maxOf(end,z)}
                else{countRun(begin,end,width,boxes,counts);begin=a;end=z}
            }
            if(active)countRun(begin,end,width,boxes,counts)
            return counts
        }
        override fun close(){try{data.close()}finally{file.delete()}}
    }
    private fun custody(regions:List<RegionProof>)=JSONArray(regions.map{JSONObject().put("region",it.region).put("sourceSupportDigest",it.digest)})
    private fun unionProof(source:String,extent:JSONArray,group:String,box:Box,pixels:Long,regions:List<RegionProof>)=JSONObject()
        .put("schema","nexus.e08-signed-region-union/2").put("source",source).put("sourceExtent",extent).put("group",group)
        .put("sourceBounds",JSONArray(listOf(box.x,box.y,box.w,box.h))).put("unionPixels",pixels).put("regions",custody(regions))
    /** A single subject's actual region must support the majority of the
     * candidate aperture and every other subject must have zero overlap.
     * A group may provide an exact union of its validated members. Legacy
     * individual support is a lower bound, never an overlapping sum. No
     * ambiguous tie or shared region is assigned. */
    fun unique(box:Box,supports:List<Support>):Support?{
        val touched=supports.filter{it.pixels>0}
        if(touched.map{it.subject to it.group}.distinct().size!=1)return null
        return touched.maxByOrNull{it.pixels}?.takeIf{it.pixels>box.area/2}
    }
    /** Validate independent native appearance components and local-instance
     * geometry against the actual projection apertures. These proposals can
     * be inspected before signed subject segmentation exists, but are never
     * promoted to a person, canonical label, anatomical mask or semantic
     * interaction. Native and Android must agree on exact partial support. */
    fun provisionalGeometry(projection:JSONObject,body:JSONObject,native:JSONObject?){
        val extent=projection.optJSONArray("sourceExtent")?:return
        if(extent.length()!=2)return
        val width=extent.optLong(1);val height=extent.optLong(0)
        if(width<=0||height<=0)return
        val raw=projection.optJSONArray("regions")?:return
        val regions=linkedMapOf<Int,Box>()
        for(i in 0 until raw.length()){
            val row=raw.optJSONObject(i)?:return
            val id=row.optInt("region",-1)
            val bounds=box(row.optJSONArray("sourceBounds"),width,height)?:return
            if(id<0||regions.put(id,bounds)!=null)return
        }
        fun indices(rows:JSONArray?):List<Int>?=runCatching{
            require(rows!=null&&rows.length()>0)
            List(rows.length()){i->
                val v=rows.get(i);require(v is Int||v is Long&&(v in 0L..Int.MAX_VALUE.toLong()))
                (v as Number).toInt().also{require(it>=0&&regions.containsKey(it))}
            }.also{require(it==it.distinct().sorted())}
        }.getOrNull()
        fun overlap(a:Box,z:Box)=maxOf(a.x,z.x)<minOf(a.x+a.w,z.x+z.w)&&maxOf(a.y,z.y)<minOf(a.y+a.h,z.y+z.h)
        fun adjacent(a:Box,z:Box)=
            ((a.x+a.w==z.x||z.x+z.w==a.x)&&maxOf(a.y,z.y)<minOf(a.y+a.h,z.y+z.h))||
            ((a.y+a.h==z.y||z.y+z.h==a.y)&&maxOf(a.x,z.x)<minOf(a.x+a.w,z.x+z.w))
        fun verifySupport(row:JSONObject,ids:List<Int>):Boolean=runCatching{
            val cells=ids.map(regions::getValue)
            require(cells.indices.all{i->(i+1 until cells.size).none{j->overlap(cells[i],cells[j])}})
            val left=cells.minOf{it.x};val top=cells.minOf{it.y}
            val actual=Box(left,top,cells.maxOf{it.x+it.w}-left,cells.maxOf{it.y+it.h}-top)
            require(box(row.optJSONArray("sourceBounds"),width,height)==actual)
            require(row.getLong("coveredPixels")==cells.fold(0L){n,v->Math.addExact(n,v.area)})
            true
        }.getOrDefault(false)
        val proposals=projection.optJSONArray("subjectProposals")?:JSONArray()
        val accepted=JSONArray();val owner=hashMapOf<Int,Int>()
        val used=hashSetOf<Int>()
        for(i in 0 until proposals.length()){
            val row=proposals.optJSONObject(i)?:return
            val id=row.optInt("id",-1)
            val ids=indices(row.optJSONArray("regions"))?:return
            if(id!=ids.first()||!used.add(id)||row.opt("subjectEstablished")!=false||row.opt("canonicalWrite")!=false||
                row.opt("localizedRegionGroundTruth")!=false||row.optString("supportKind")!="connected-frozen-feature-apertures"||
                row.optString("coverageKind")!="sampled-aperture-area"||!verifySupport(row,ids)||
                row.optDouble("boundaryContrast",Double.NaN).let{!it.isFinite()||it !in 0.0..1.0}||
                ids.any{owner.put(it,id)!=null})return
            val touches=ids.any{val r=regions.getValue(it);r.x==0L||r.y==0L||r.x+r.w==width||r.y+r.h==height}
            if(row.opt("touchesFrame")!=touches)return
            accepted.put(NexusCorpusProtocol.copy(row))
        }
        body.put("subjectProposals",accepted).put("subjectEstablished",false)
        body.put("localGeometryComplete",false)
        if(native==null)return
        if(native.opt("canonicalWrite")!=false||native.opt("semanticLabelEstablished")!=false||
            native.opt("localGeometryComplete")!=true||native.optJSONArray("subjectProposals")?.let{
                NexusCorpusProtocol.canonical(it)==NexusCorpusProtocol.canonical(proposals)}!=true)return
        val observations=body.optJSONArray("observations")?:return
        val hits=hashMapOf<Pair<String,Int>,Double>()
        for(i in 0 until observations.length()){
            val row=observations.optJSONObject(i)?:return
            if(row.optString("scope")=="image-candidate")continue
            val c=row.optString("concept");val id=row.optInt("region",-1);val confidence=row.optDouble("confidence",Double.NaN)
            if(c.isBlank()||id !in regions||!confidence.isFinite()||confidence !in 0.0..1.0||row.opt("canonicalWrite")!=false||
                row.opt("semanticLabelEstablished")!=false)return
            val key=c to id;hits[key]=maxOf(confidence,hits[key]?:0.0)
        }
        val instances=native.optJSONArray("localInstances")?:return
        val valid=JSONArray();val byId=hashMapOf<String,List<Int>>()
        for(i in 0 until instances.length()){
            val row=instances.optJSONObject(i)?:return
            val ids=indices(row.optJSONArray("regions"))?:return
            val id=row.optString("id");val concept=row.optString("concept")
            if(!NexusCorpusProtocol.sha.matches(id)||concept.isBlank()||byId.put(id,ids)!=null||!verifySupport(row,ids)||
                row.opt("semanticLabelEstablished")!=false||row.opt("canonicalWrite")!=false||row.opt("localizedRegionGroundTruth")!=false||
                row.optString("coverageKind")!="sampled-aperture-area")return
            val expected=ids.map{hits[concept to it]?:return}.minOrNull()?:return
            if(row.optDouble("confidence",Double.NaN).let{!it.isFinite()||kotlin.math.abs(it-expected)>1e-12})return
            val names=row.optJSONArray("subjectCandidates")?:return
            val claimed=(0 until names.length()).map{names.optInt(it,-1)}
            if(claimed!=ids.mapNotNull(owner::get).distinct().sorted())return
            valid.put(NexusCorpusProtocol.copy(row))
        }
        val relations=native.optJSONArray("observedRelations")?:return
        val checked=JSONArray()
        for(i in 0 until relations.length()){
            val row=relations.optJSONObject(i)?:return
            val first=row.optString("a");val second=row.optString("b")
            val aa=byId[first]?:return;val zz=byId[second]?:return
            if(first==second||row.opt("semanticRelationEstablished")!=false||row.opt("canonicalWrite")!=false)return
            val shared=aa.any{it in zz}
            val touching=aa.any{a->zz.any{z->adjacent(regions.getValue(a),regions.getValue(z))}}
            val kind=if(shared)"overlap"else if(touching)"adjacent"else ""
            val actualKind=row.optString("kind")
            if(actualKind=="ordered-neighbor"){
                if(kind.isNotBlank())return
            }else if(kind.isBlank()||actualKind!=kind)return
            fun combined(ids:List<Int>):Box{
                val cells=ids.map(regions::getValue);val x=cells.minOf{it.x};val y=cells.minOf{it.y}
                return Box(x,y,cells.maxOf{it.x+it.w}-x,cells.maxOf{it.y+it.h}-y)
            }
            val a=combined(aa);val z=combined(zz)
            val hgap=(maxOf(a.x,z.x)-minOf(a.x+a.w,z.x+z.w)).coerceAtLeast(0)
            val vgap=(maxOf(a.y,z.y)-minOf(a.y+a.h,z.y+z.h)).coerceAtLeast(0)
            // Twice the center coordinates can exceed a signed long for
            // malformed huge dimensions; use exact integer arithmetic.
            fun center(start:Long,length:Long)=java.math.BigInteger.valueOf(start).shiftLeft(1).add(java.math.BigInteger.valueOf(length))
            if(row.opt("leftOf")!=(center(a.x,a.w)<center(z.x,z.w))||row.opt("above")!=(center(a.y,a.h)<center(z.y,z.h))||
                row.optLong("horizontalGap",-1)!=hgap||row.optLong("verticalGap",-1)!=vgap)return
            checked.put(NexusCorpusProtocol.copy(row))
        }
        body.put("localInstances",valid).put("observedRelations",checked).put("localGeometryComplete",true)
    }

    fun associate(body:JSONObject,source:String,taxonomy:String,task:String,objectId:String,checkpoint:JSONObject,
                  slots:JSONArray,groups:JSONArray,read:(Int)->JSONObject?,scratch:File?=null,check:()->Unit){
        if(body.optString("source")!=source||body.optString("coordinateFrame")!="original-top-left-y-down-unrotated"||
            body.opt("coordinateFrameVerified")!=true||slots.length()==0||slots.length()!=groups.length())return
        val extent=body.optJSONArray("sourceExtent")?:return
        if(extent.length()!=2)return
        val height=extent.getLong(0);val width=extent.getLong(1)
        val rows=body.optJSONArray("observations")?:return
        val candidates=(0 until rows.length()).mapNotNull{i->
            val row=rows.getJSONObject(i)
            val pin=row.optJSONObject("taxonomyPin")
            if(row.optString("taxonomyScope")!="subject"||row.optString("scope","local-candidate")!="local-candidate"||pin?.optString("sha256")!=taxonomy)return@mapNotNull null
            box(row.optJSONArray("sourceBounds"),width,height)?.let{row to it}
        }
        if(candidates.isEmpty())return
        val boxes=candidates.map{it.second}.distinct()
        val boxIndices=boxes.withIndex().associate{it.value to it.index}
        val support=List(boxes.size){mutableListOf<Support>()}
        val seen=hashSetOf<String>()
        for(i in 0 until groups.length()){
            check()
            val group=groups.getJSONObject(i);val slot=slots.getJSONObject(i)
            val identity=group.getString("identity")
            if(identity.isBlank()||!seen.add(identity)||slot.getString("group")!=identity||slot.getInt("subjectIndex")!=i)return
            val regions=group.optJSONArray("regions")?:return
            if(regions.length()==0)return
            val regionIds=(0 until regions.length()).map(regions::getInt).sorted()
            if(regionIds.any{it<0}||regionIds.distinct().size!=regionIds.size)return
            // The signed traversal's exact group roster is retained in the
            // Core slot for union proof validation on reopening.
            if(regionIds.size>1&&slot.optJSONArray("supportRegions")?.let{roster->
                    (0 until roster.length()).map(roster::getInt)==regionIds}!=true)return
            val union=if(regionIds.size>1)RunUnion(scratch)else null
            val proofs=ArrayList<RegionProof>()
            try{
                for(region in regionIds){
                    check()
                    val actual=read(region)?:return
                    if(actual.optString("source")!=source||actual.optString("encoding")!="sorted-half-open-source-pixel-runs"||
                        NexusCorpusProtocol.canonical(actual.getJSONArray("extent"))!=NexusCorpusProtocol.canonical(extent))return
                    val runs=actual.getJSONArray("runs")
                    val count=actual.getLong("count")
                    val hash=java.security.MessageDigest.getInstance("SHA-256")
                    hash.update(NexusCorpusProtocol.utf8("e08-signed-source-runs/1:$source:$height:$width:$region:$count:"))
                    if(union!=null){union.add(runs,count,width,height,check,hash);proofs+=RegionProof(region,NexusCorpusProtocol.hex(hash.digest()))}
                    else{
                        val values=intersection(runs,count,width,height,boxes,check,hash)
                        val proof=NexusCorpusProtocol.hex(hash.digest())
                        for(k in values.indices)if(values[k]>0)support[k].add(Support(i,identity,region,values[k],proof))
                    }
                }
                if(union!=null){
                    val values=union.counts(width,boxes,check)
                    for(k in values.indices)if(values[k]>0)support[k].add(Support(i,identity,-1,values[k],
                        NexusCorpusProtocol.digest(unionProof(source,extent,identity,boxes[k],values[k],proofs)),proofs))
                }
            }finally{union?.close()}
        }
        // Only after every subject region has been reconciled is any
        // assignment written. Failed reading leaves the original proposal.
        for(i in candidates.indices){
            val (row,box)=candidates[i]
            val hit=unique(box,support[boxIndices.getValue(box)])?:continue
            val union=hit.union.isNotEmpty()
            val association=JSONObject().put("schema",if(union)"nexus.e08-inferred-subject-aperture/2" else "nexus.e08-inferred-subject-aperture/1")
                .put("source",source).put("sourceExtent",extent).put("task",task).put("object",objectId)
                .put("checkpoint",NexusCorpusProtocol.digest(checkpoint)).put("group",hit.group).put("subjectIndex",hit.subject)
                .put("sourceSupportDigest",hit.digest).put("aperturePixels",box.area)
                .put("subjectSupportLowerBound",hit.pixels).put("otherSubjectSupport",0).put("allGroundedSubjectsChecked",true)
                .put("coordinateFrameVerified",true).put("semanticGroundTruth",false).put("canonicalIdentity",false).put("canonicalWrite",false)
            if(union)association.put("sourceSupportDigestKind","sha256-canonical-signed-region-union/2")
                .put("supportRegionCustody",custody(hit.union))
            else association.put("supportRegion",hit.region).put("sourceSupportDigestKind","sha256-framed-native-source-runs/1")
            row.put("subjectAssociation",association)
        }
    }
}
