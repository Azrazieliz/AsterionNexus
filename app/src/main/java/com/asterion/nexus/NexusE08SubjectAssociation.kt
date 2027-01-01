package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Geometry alone associates a local model proposal with one independently
 * grounded native subject. Neither the box nor this assignment certifies
 * the semantic class, character identity or a pixel-perfect attribute mask. */
internal object NexusE08SubjectAssociation {
    data class Box(val x:Long,val y:Long,val w:Long,val h:Long){
        val area get()=Math.multiplyExact(w,h)
    }
    data class Support(val subject:Int,val group:String,val region:Int,val pixels:Long,val digest:String)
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
        val area=Math.multiplyExact(width,height);require(expected in 1..area&&runs.length()>0)
        val counts=LongArray(boxes.size);val proof=if(integrity!=null)java.nio.ByteBuffer.allocate(16)else null
        fun integer(n:Any):Long=when(n){is Int->n.toLong();is Long->n;else->error("non-integer source run")}
        var previous=0L;var total=0L
        for(i in 0 until runs.length()){
            if(i%256==0)check()
            val run=runs.getJSONArray(i);require(run.length()==2)
            val a=integer(run.get(0));val z=integer(run.get(1))
            require(a>=previous&&z>a&&z<=area)
            total=Math.addExact(total,z-a);require(total<=expected);previous=z
            proof?.let{it.clear();it.putLong(a).putLong(z);integrity!!.update(it.array())}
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
        require(total==expected);return counts
    }
    /** A single subject's actual region must support the majority of the
     * candidate aperture and every other subject must have zero overlap.
     * We use the strongest observed member as a lower bound, never add
     * overlapping members. No ambiguous tie or shared region is assigned. */
    fun unique(box:Box,supports:List<Support>):Support?{
        val touched=supports.filter{it.pixels>0}
        if(touched.map{it.subject to it.group}.distinct().size!=1)return null
        return touched.maxByOrNull{it.pixels}?.takeIf{it.pixels>box.area/2}
    }
    fun associate(body:JSONObject,source:String,taxonomy:String,task:String,objectId:String,checkpoint:JSONObject,
                  slots:JSONArray,groups:JSONArray,read:(Int)->JSONObject?,check:()->Unit){
        if(body.optString("source")!=source||body.optString("coordinateFrame")!="original-top-left-y-down-unrotated"||
            body.opt("coordinateFrameVerified")!=true||slots.length()==0||slots.length()!=groups.length())return
        val extent=body.optJSONArray("sourceExtent")?:return
        if(extent.length()!=2)return
        val height=extent.getLong(0);val width=extent.getLong(1)
        val rows=body.optJSONArray("observations")?:return
        val candidates=(0 until rows.length()).mapNotNull{i->
            val row=rows.getJSONObject(i)
            val pin=row.optJSONObject("taxonomyPin")
            if(row.optString("taxonomyScope")!="subject"||pin?.optString("sha256")!=taxonomy)return@mapNotNull null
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
            val indices=hashSetOf<Int>()
            for(j in 0 until regions.length()){
                check()
                val region=regions.getInt(j)
                if(region<0||!indices.add(region))return
                val actual=read(region)?:return
                if(actual.optString("source")!=source||actual.optString("encoding")!="sorted-half-open-source-pixel-runs"||
                    NexusCorpusProtocol.canonical(actual.getJSONArray("extent"))!=NexusCorpusProtocol.canonical(extent))return
                val runs=actual.getJSONArray("runs")
                val count=actual.getLong("count")
                val hash=java.security.MessageDigest.getInstance("SHA-256")
                hash.update(NexusCorpusProtocol.utf8("e08-signed-source-runs/1:$source:$height:$width:$region:$count:"))
                val values=intersection(runs,count,width,height,boxes,check,hash)
                val proof=NexusCorpusProtocol.hex(hash.digest())
                for(k in values.indices)if(values[k]>0)support[k].add(Support(i,identity,region,values[k],proof))
            }
        }
        // Only after every subject region has been reconciled is any
        // assignment written. Failed reading leaves the original proposal.
        for(i in candidates.indices){
            val (row,box)=candidates[i]
            val hit=unique(box,support[boxIndices.getValue(box)])?:continue
            row.put("subjectAssociation",JSONObject().put("schema","nexus.e08-inferred-subject-aperture/1")
                .put("source",source).put("sourceExtent",extent).put("task",task).put("object",objectId)
                .put("checkpoint",NexusCorpusProtocol.digest(checkpoint)).put("group",hit.group).put("subjectIndex",hit.subject)
                .put("supportRegion",hit.region).put("sourceSupportDigest",hit.digest).put("sourceSupportDigestKind","sha256-framed-native-source-runs/1").put("aperturePixels",box.area)
                .put("subjectSupportLowerBound",hit.pixels).put("otherSubjectSupport",0).put("allGroundedSubjectsChecked",true)
                .put("coordinateFrameVerified",true).put("semanticGroundTruth",false).put("canonicalIdentity",false).put("canonicalWrite",false))
        }
    }
}
