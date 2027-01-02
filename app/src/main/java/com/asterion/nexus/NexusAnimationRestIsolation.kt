package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Physically remove all future animation-only source byte windows before
 * an independent rig prediction, not merely hide the animations property.
 * Retain original geometry, skin and material bytes without reconstruction.
 * Unknown extension-specific buffer references cannot safely be claimed as
 * isolated; ordinary original motion learning is not restricted by this. */
internal object NexusAnimationRestIsolation {
    data class Result(val model:ByteArray,val removedAccessors:Int,val removedViews:Int,val scrubbedBytes:Long)
    private fun rows(a:JSONArray)= (0 until a.length()).map{a.getJSONObject(it)}
    private fun array(d:JSONObject,key:String)=d.optJSONArray(key)?:JSONArray()
    private fun noExtendedReferences(value:Any?){
        when(value){
            is JSONObject->{
                require((value.optJSONObject("extensions")?.length()?:0)==0&&(value.optJSONArray("extensionsUsed")?.length()?:0)==0&&(value.optJSONArray("extensionsRequired")?.length()?:0)==0)
                // Extra payloads may contain untyped independent future
                // tracks. No such unmeasured source is a held rig target.
                require(!value.has("extras"))
                value.keys().forEach{noExtendedReferences(value.get(it))}
            }
            is JSONArray->for(i in 0 until value.length())noExtendedReferences(value.get(i))
        }
    }
    fun isolate(raw:ByteArray,check:()->Unit={}):Result{
        check();val parsed=NexusAnimationLabModels.reopen(raw);val d=parsed.document;val bin=parsed.binary
        noExtendedReferences(d)
        val accessors=rows(d.getJSONArray("accessors"));val views=rows(d.getJSONArray("bufferViews"))
        val animations=rows(d.getJSONArray("animations"));require(animations.isNotEmpty())
        val motion=animations.flatMap{a->rows(a.getJSONArray("samplers")).flatMap{s->listOf(s.getInt("input"),s.getInt("output"))}}.toSet()
        require(motion.isNotEmpty()&&motion.all{it in accessors.indices})
        val references=mutableListOf<Pair<JSONObject,String>>()
        fun ref(o:JSONObject,key:String){if(o.has(key))references.add(o to key)}
        for(mesh in rows(array(d,"meshes")))for(primitive in rows(mesh.getJSONArray("primitives"))){
            ref(primitive,"indices");val attributes=primitive.getJSONObject("attributes");attributes.keys().forEach{ref(attributes,it)}
            for(target in rows(array(primitive,"targets")))target.keys().forEach{ref(target,it)}
        }
        for(skin in rows(array(d,"skins")))ref(skin,"inverseBindMatrices")
        require(references.all{(o,key)->o.getInt(key) in accessors.indices&&o.getInt(key) !in motion}){"Animation and retained model share an accessor"}
        fun viewRefs(a:JSONObject):List<Pair<JSONObject,String>> = buildList{
            if(a.has("bufferView"))add(a to "bufferView")
            a.optJSONObject("sparse")?.let{sp->for(key in listOf("indices","values")){val x=sp.getJSONObject(key);add(x to "bufferView")}}
        }
        val motionViews=motion.flatMap{i->viewRefs(accessors[i]).map{(o,k)->o.getInt(k)}}.toSet()
        val retainedViewRefs=accessors.withIndex().filter{it.index !in motion}.flatMap{viewRefs(it.value)}+
            rows(array(d,"images")).filter{it.has("bufferView")}.map{it to "bufferView"}
        require(motionViews.isNotEmpty()&&motionViews.all{it in views.indices}&&retainedViewRefs.all{(o,key)->o.getInt(key) in views.indices&&o.getInt(key) !in motionViews}){"Animation and retained model share a byte view"}
        data class Extent(val start:Int,val end:Int)
        val extents=views.map{v->
            check();require(v.getInt("buffer")==0)
            val start=v.optInt("byteOffset",0);val end=Math.addExact(start,v.getInt("byteLength"));require(start>=0&&end>start&&end<=bin.size)
            Extent(start,end)
        }
        for(i in motionViews)for(j in views.indices)if(j !in motionViews){
            val a=extents[i];val b=extents[j];require(a.end<=b.start||b.end<=a.start){"Motion byte window overlaps retained model data"}
        }
        // Scrub all animation-only bytes, including source target tangents,
        // clocks and any view padding. Source bytes remain untouched.
        var scrubbed=0L
        val spans=motionViews.map{extents[it]}.sortedBy{it.start}
        var previousEnd=0
        for(span in spans){check();bin.fill(0,span.start,span.end);scrubbed+=maxOf(0,span.end-maxOf(previousEnd,span.start));previousEnd=maxOf(previousEnd,span.end)}
        val accessorMap=accessors.indices.filter{it !in motion}.withIndex().associate{it.value to it.index}
        for((o,key) in references)o.put(key,accessorMap.getValue(o.getInt(key)))
        val viewMap=views.indices.filter{it !in motionViews}.withIndex().associate{it.value to it.index}
        for((o,key) in retainedViewRefs)o.put(key,viewMap.getValue(o.getInt(key)))
        d.remove("animations");d.put("accessors",JSONArray(accessors.indices.filter{it !in motion}.map{accessors[it]}))
        d.put("bufferViews",JSONArray(views.indices.filter{it !in motionViews}.map{views[it]}))
        val text=d.toString().toByteArray(Charsets.UTF_8);val padded=Math.addExact(text.size,3) and -4
        require(bin.size%4==0&&d.getJSONArray("buffers").length()==1)
        val out=ByteBuffer.allocate(Math.addExact(Math.addExact(28,padded),bin.size)).order(ByteOrder.LITTLE_ENDIAN).apply{
            putInt(0x46546c67).putInt(2).putInt(capacity()).putInt(padded).putInt(0x4e4f534a).put(text)
            repeat(padded-text.size){put(32.toByte())};putInt(bin.size).putInt(0x004e4942).put(bin)
        }.array()
        val reopened=NexusAnimationLabModels.reopen(out)
        require(!reopened.document.has("animations")&&reopened.document.getJSONArray("accessors").length()==accessorMap.size&&
            reopened.document.getJSONArray("bufferViews").length()==viewMap.size&&reopened.binary.contentEquals(bin)&&scrubbed>0)
        return Result(out,motion.size,motionViews.size,scrubbed)
    }
}
