package com.asterion.nexus

import org.json.JSONObject

/** Exact scalar access to an independently admitted embedded glTF accessor.
 * Core POSITION/index/skin and morph observations share the same dense and
 * sparse law. Sparse substitution is not expansion: memory remains bounded
 * and Long offsets/ordinals preserve the unsigned GLB extent.
 * Quantized/compressed representations whose decoder is not available here
 * return unsupported, rather than silently treating encoded bytes as geometry.
 */
internal class NexusGeometryAccessor private constructor(
    private val binary:NexusGeometryByteAccess,val component:Int,val count:Long,
    private val components:Int,private val size:Int,private val base:Span?,private val sparse:Sparse?
){
    private data class Span(val start:Long,val stride:Int)
    private data class Sparse(val count:Long,val indices:Span,val indexType:Int,val values:Span)
    private var lastElement=-1L
    private var lastSparse=-1L
    private fun read(at:Long,type:Int):Double=when(type){
        5121->(binary.get(at).toInt() and 255).toDouble()
        5123->(binary.getShort(at).toInt() and 65535).toDouble()
        5125->(binary.getInt(at).toLong() and 0xffff_ffffL).toDouble()
        5126->binary.getFloat(at).toDouble()
        else->error("Unsupported actual glTF component")
    }
    private fun offset(span:Span,index:Long,channel:Int,bytes:Int)=
        Math.addExact(span.start,Math.addExact(Math.multiplyExact(span.stride.toLong(),index),Math.multiplyExact(channel.toLong(),bytes.toLong())))
    private fun sparseIndex(s:Sparse,index:Long):Long=read(offset(s.indices,index,0,1),s.indexType).toLong()
    private fun location(s:Sparse,element:Long):Long{
        if(element==lastElement)return lastSparse
        var lo=0L;var hi=s.count-1;var found=-1L
        while(lo<=hi){
            val mid=lo+(hi-lo)/2
            val actual=sparseIndex(s,mid)
            if(actual==element){found=mid;break}
            if(actual<element)lo=mid+1 else hi=mid-1
        }
        lastElement=element;lastSparse=found;return found
    }
    fun raw(element:Long,channel:Int):Double{
        require(element in 0L until count&&channel in 0 until components)
        val s=sparse
        if(s!=null){
            val row=location(s,element)
            if(row>=0)return read(offset(s.values,row,channel,size),component)
        }
        return base?.let{read(offset(it,element,channel,size),component)}?:0.0
    }
    companion object{
        private fun bytes(type:Int)=when(type){5121->1;5123->2;5125,5126->4;else->0}
        private fun span(doc:JSONObject,binary:NexusGeometryByteAccess,viewIndex:Int,offset:Long,count:Long,elementBytes:Int,allowStride:Boolean):Span?{
            val view=doc.getJSONArray("bufferViews").getJSONObject(viewIndex)
            if(view.getInt("buffer")!=0||view.optJSONObject("extensions")?.has("EXT_meshopt_compression")==true)return null
            if(!allowStride&&view.has("byteStride"))return null
            val stride=view.optInt("byteStride",elementBytes)
            val begin=view.optLong("byteOffset",0);val length=view.getLong("byteLength")
            require(count>0&&offset>=0&&stride>=elementBytes&&begin>=0&&length>=0)
            val end=Math.addExact(offset,Math.addExact(Math.multiplyExact(count-1,stride.toLong()),elementBytes.toLong()))
            require(end<=length&&Math.addExact(begin,length)<=binary.capacity()){"Actual accessor exceeds its embedded buffer view"}
            return Span(Math.addExact(begin,offset),stride)
        }
        fun open(doc:JSONObject,binary:NexusGeometryByteAccess,index:Int,shape:String,components:Int,count:Long,
                 accepted:Set<Int>,check:()->Unit):NexusGeometryAccessor?{
            val a=doc.getJSONArray("accessors").getJSONObject(index)
            val type=a.getInt("componentType");val size=bytes(type)
            if(a.optString("type")!=shape||a.getLong("count")!=count||type !in accepted||size==0)return null
            val elementBytes=Math.multiplyExact(size,components)
            require(count>0)
            val base=if(a.has("bufferView"))span(doc,binary,a.getInt("bufferView"),a.optLong("byteOffset",0),count,elementBytes,true)?:return null else null
            require(base!=null||a.optLong("byteOffset",0)==0L){"Accessor cannot offset implicit zeros"}
            val sparse=a.optJSONObject("sparse")?.let{v->
                val sparseCount=v.getLong("count");require(sparseCount in 1L..count)
                val ix=v.getJSONObject("indices");val vals=v.getJSONObject("values")
                val indexType=ix.getInt("componentType")
                if(indexType !in setOf(5121,5123,5125))return null
                val ip=span(doc,binary,ix.getInt("bufferView"),ix.optLong("byteOffset",0),sparseCount,bytes(indexType),false)?:return null
                val vp=span(doc,binary,vals.getInt("bufferView"),vals.optLong("byteOffset",0),sparseCount,elementBytes,false)?:return null
                Sparse(sparseCount,ip,indexType,vp)
            }
            val result=NexusGeometryAccessor(binary,type,count,components,size,base,sparse)
            sparse?.let{s->
                var previous=-1L
                for(i in 0L until s.count){
                    if(i%2048L==0L)check()
                    val actual=result.sparseIndex(s,i)
                    require(actual>previous&&actual<count){"Invalid sparse accessor index sequence"}
                    previous=actual
                    if(type==5126)for(axis in 0 until components)
                        require(result.read(result.offset(s.values,i,axis,size),type).isFinite()){"Nonfinite sparse accessor value"}
                }
            }
            return result
        }
    }
}
