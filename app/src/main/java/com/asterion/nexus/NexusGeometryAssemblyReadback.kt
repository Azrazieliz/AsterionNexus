package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Independent scene-space readback of actual admitted GLB bytes.
 * Column-major glTF TRS and normalized linear skinning at the exported
 * default pose. Morph positions are applied before skinning; dense and sparse target
 * deltas are read directly from the embedded buffer. Unsupported compressed
 * data remains unmeasured, never reconstructed. No visual or contact verdict. */
internal class NexusGeometryAssemblyReadback(private val doc:JSONObject,private val binary:NexusGeometryByteAccess,
                                               private val maximumMatrixBytes:Long,private val check:()->Unit){
    constructor(doc:JSONObject,binary:java.nio.ByteBuffer,maximumMatrixBytes:Long,check:()->Unit):this(doc,NexusGeometryByteAccess.wrap(binary),maximumMatrixBytes,check)
    private fun array(name:String)=doc.optJSONArray(name)?:JSONArray()
    private val nodes=array("nodes")
    private val world=HashMap<Int,DoubleArray>()
    private fun identity()=DoubleArray(16){if(it%5==0)1.0 else 0.0}
    private fun multiply(a:DoubleArray,b:DoubleArray)=DoubleArray(16){i->
        val r=i%4;val c=i/4;(0..3).sumOf{k->a[k*4+r]*b[c*4+k]}
    }
    private fun affine(m:DoubleArray)=m.all{it.isFinite()}&&m[3]==0.0&&m[7]==0.0&&m[11]==0.0&&m[15]==1.0
    private fun vector(a:JSONArray?,defaults:DoubleArray):DoubleArray?{
        if(a==null)return defaults
        if(a.length()!=defaults.size)return null
        return DoubleArray(a.length()){a.getDouble(it)}.takeIf{it.all(Double::isFinite)}
    }
    private fun matrix(node:JSONObject):DoubleArray?{
        if(node.has("matrix")){
            if(listOf("scale","rotation","translation").any(node::has))return null
            val m=vector(node.getJSONArray("matrix"),identity())?:return null
            return m.takeIf(::affine)
        }
        val s=vector(node.optJSONArray("scale"),doubleArrayOf(1.0,1.0,1.0))?:return null
        val t=vector(node.optJSONArray("translation"),DoubleArray(3))?:return null
        val q=vector(node.optJSONArray("rotation"),doubleArrayOf(0.0,0.0,0.0,1.0))?:return null
        val length=hypot(hypot(q[0],q[1]),hypot(q[2],q[3]));if(length==0.0||!length.isFinite())return null
        val x=q[0]/length;val y=q[1]/length;val z=q[2]/length;val w=q[3]/length
        return doubleArrayOf((1-2*(y*y+z*z))*s[0],2*(x*y+z*w)*s[0],2*(x*z-y*w)*s[0],0.0,
            2*(x*y-z*w)*s[1],(1-2*(x*x+z*z))*s[1],2*(y*z+x*w)*s[1],0.0,
            2*(x*z+y*w)*s[2],2*(y*z-x*w)*s[2],(1-2*(x*x+y*y))*s[2],0.0,t[0],t[1],t[2],1.0)
    }
    init{
        // Include actual temporary traversal and matrix overhead. If the
        // physical grant cannot admit it, retain local geometry evidence.
        if(Math.multiplyExact(nodes.length().toLong(),256L)<=maximumMatrixBytes/2){
            val roots=array("scenes").getJSONObject(doc.optInt("scene",0)).getJSONArray("nodes")
            val pending=ArrayDeque<Pair<Int,DoubleArray?>>()
            for(i in 0 until roots.length())pending.add(roots.getInt(i) to identity())
            while(pending.isNotEmpty()){
                check();val (n,parent)=pending.removeFirst();val node=nodes.getJSONObject(n)
                val composed=if(parent==null)null else matrix(node)?.let{multiply(parent,it)}?.takeIf(::affine)
                if(composed!=null)world[n]=composed
                val children=node.optJSONArray("children")?:JSONArray()
                for(i in 0 until children.length())pending.add(children.getInt(i) to composed)
            }
        }
    }
    private data class Span(val start:Long,val stride:Int,val component:Int,val size:Int)
    private fun span(index:Int,type:String,components:Int,count:Int):Span?{
        val a=array("accessors").getJSONObject(index)
        if(a.optString("type")!=type||a.getInt("count")<count||a.has("sparse")||!a.has("bufferView"))return null
        val view=array("bufferViews").getJSONObject(a.getInt("bufferView"))
        if(view.optJSONObject("extensions")?.has("EXT_meshopt_compression")==true)return null
        val component=a.getInt("componentType")
        val size=when(component){5121->1;5123->2;5126->4;else->return null}
        val start=Math.addExact(view.optLong("byteOffset",0),a.optLong("byteOffset",0))
        val stride=view.optInt("byteStride",Math.multiplyExact(size,components))
        val extent=Math.addExact(start.toLong(),Math.addExact(Math.multiplyExact((count-1).toLong(),stride.toLong()),Math.multiplyExact(size,components).toLong()))
        require(count>0&&start>=0&&stride>=size*components&&extent<=binary.capacity())
        return Span(start,stride,component,size)
    }
    private fun value(s:Span,i:Int,channel:Int):Double{
        val at=Math.addExact(s.start,Math.addExact(Math.multiplyExact(s.stride.toLong(),i.toLong()),Math.multiplyExact(s.size,channel).toLong()))
        return when(s.component){5121->(binary.get(at).toInt() and 255).toDouble();5123->(binary.getShort(at).toInt() and 65535).toDouble();5126->binary.getFloat(at).toDouble();else->error("Unsupported component")}
    }
    // Morph delta accessors use FLOAT VEC3 values. The base buffer view may
    // be absent (implicit zero), with sparse overrides. Validate every
    // sparse index once, then binary search the exact source's packed data.
    // No materialized vertex bank or fixed target-count limit.
    private data class MorphSpan(val start:Long,val stride:Int)
    private fun morphSpan(viewIndex:Int,offset:Long,count:Int,size:Int,allowStride:Boolean):MorphSpan?{
        val view=array("bufferViews").getJSONObject(viewIndex)
        if(view.getInt("buffer")!=0||view.optJSONObject("extensions")?.has("EXT_meshopt_compression")==true)return null
        if(!allowStride&&view.has("byteStride"))return null
        val stride=view.optInt("byteStride",size)
        val begin=view.optLong("byteOffset",0);val length=view.getLong("byteLength")
        require(count>0&&offset>=0&&stride>=size&&begin>=0&&length>=0)
        val end=Math.addExact(offset,Math.addExact(Math.multiplyExact((count-1).toLong(),stride.toLong()),size.toLong()))
        require(end<=length&&Math.addExact(begin,length)<=binary.capacity()){"Morph target exceeds its embedded buffer view"}
        return MorphSpan(Math.addExact(begin,offset),stride)
    }
    private fun positionMorph(index:Int,count:Int):((Int,Int)->Double)?{
        val a=array("accessors").getJSONObject(index)
        if(a.optString("type")!="VEC3"||a.getInt("componentType")!=5126||a.optBoolean("normalized")||a.getInt("count")!=count)return null
        val base=if(a.has("bufferView"))morphSpan(a.getInt("bufferView"),a.optLong("byteOffset",0),count,12,true)?:return null else null
        require(base!=null||a.optLong("byteOffset",0)==0L){"Morph target without base buffer must not offset implicit zeros"}
        val sparse=a.optJSONObject("sparse")
        if(sparse==null)return {vertex,axis->base?.let{binary.getFloat(it.start+it.stride.toLong()*vertex+4L*axis).toDouble()}?:0.0}
        val sparseCount=sparse.getInt("count")
        require(sparseCount in 1..count)
        val indices=sparse.getJSONObject("indices");val values=sparse.getJSONObject("values")
        val type=indices.getInt("componentType")
        val size=when(type){5121->1;5123->2;5125->4;else->return null}
        val ip=morphSpan(indices.getInt("bufferView"),indices.optLong("byteOffset",0),sparseCount,size,false)?:return null
        val vp=morphSpan(values.getInt("bufferView"),values.optLong("byteOffset",0),sparseCount,12,false)?:return null
        fun sparseIndex(i:Int):Long{
            val at=ip.start+ip.stride.toLong()*i
            return when(type){5121->(binary.get(at).toInt() and 255).toLong()
                5123->(binary.getShort(at).toInt() and 65535).toLong()
                else->binary.getInt(at).toLong() and 0xffff_ffffL}
        }
        var previous=-1L
        repeat(sparseCount){i->
            if(i%2048==0)check()
            val actual=sparseIndex(i);require(actual>previous&&actual<count.toLong()){"Invalid sparse morph target index sequence"}
            previous=actual
            // Check every sparse value, even if its vertex has no triangle.
            repeat(3){axis->require(binary.getFloat(vp.start+vp.stride.toLong()*i+4L*axis).isFinite()){"Nonfinite sparse morph delta"}}
        }
        // Face reads frequently revisit the same vertex's XYZ values.
        // Reuse the lookup only within this accessor, not across revisions.
        var last=-1;var located=-1
        fun location(vertex:Int):Int{
            if(vertex==last)return located
            var lo=0;var hi=sparseCount-1;var found=-1
            while(lo<=hi){
                val mid=lo+(hi-lo)/2
                val item=sparseIndex(mid)
                if(item==vertex.toLong()){found=mid;break}
                if(item<vertex.toLong())lo=mid+1 else hi=mid-1
            }
            last=vertex;located=found;return found
        }
        return {vertex,axis->
            val row=location(vertex)
            if(row>=0)binary.getFloat(vp.start+vp.stride.toLong()*row+4L*axis).toDouble()
            else base?.let{binary.getFloat(it.start+it.stride.toLong()*vertex+4L*axis).toDouble()}?:0.0
        }
    }
    private fun transform(m:DoubleArray,p:DoubleArray)=DoubleArray(3){r->m[r]*p[0]+m[4+r]*p[1]+m[8+r]*p[2]+m[12+r]}
    data class Weights(val mass:Double,val invalidPalette:Boolean,val invalidWeight:Boolean,val position:DoubleArray?)
    inner class Primitive internal constructor(val skinned:Boolean, private val rigid:DoubleArray?,
                                               private val influences:((Int,DoubleArray?)->Weights?)?,val textureBindings:Int,val textureMissing:Int,
                                               val activeMorph:Boolean,private val morphPosition:((Int,DoubleArray)->DoubleArray?)?){
        fun weights(vertex:Int):Weights?=influences?.invoke(vertex,null)
        fun position(vertex:Int,local:DoubleArray):DoubleArray?{
            val shaped=if(activeMorph){morphPosition?.invoke(vertex,local)?:return null}else local
            return if(skinned)influences?.invoke(vertex,shaped)?.position else rigid?.let{transform(it,shaped)}?.takeIf{it.all(Double::isFinite)}
        }
    }
    fun primitive(id:Int,mesh:JSONObject,part:JSONObject,count:Int):Primitive{
        val node=nodes.getJSONObject(id);val attributes=part.getJSONObject("attributes")
        // Core material texture references require their selected UV set.
        // Extensions are not treated as recognized material requirements.
        var textureBindings=0;var textureMissing=0
        if(part.has("material")){
            val mat=array("materials").getJSONObject(part.getInt("material"));val pbr=mat.optJSONObject("pbrMetallicRoughness")
            for(ref in listOf(pbr?.optJSONObject("baseColorTexture"),pbr?.optJSONObject("metallicRoughnessTexture"),
                mat.optJSONObject("normalTexture"),mat.optJSONObject("occlusionTexture"),mat.optJSONObject("emissiveTexture")).filterNotNull()){
                val uv=ref.optJSONObject("extensions")?.optJSONObject("KHR_texture_transform")?.optInt("texCoord",ref.optInt("texCoord",0))?:ref.optInt("texCoord",0)
                val key="TEXCOORD_$uv"
                val accessor=if(attributes.has(key))array("accessors").getJSONObject(attributes.getInt(key))else null
                if(accessor?.optString("type")=="VEC2"&&accessor.optInt("count")==count)textureBindings++ else textureMissing++
            }
        }
        val morph=node.optJSONArray("weights")?:mesh.optJSONArray("weights")
        val targets=part.optJSONArray("targets")
        if(morph!=null)require(morph.length()==(targets?.length()?:0)){"The actual mesh and node morph arities differ"}
        val weights=if(morph!=null)DoubleArray(morph.length()){i->morph.getDouble(i).also{require(it.isFinite())}}else DoubleArray(0)
        val activeMorph=weights.any{it!=0.0}
        val deltas=(weights.indices).filter{weights[it]!=0.0&&checkNotNull(targets).getJSONObject(it).has("POSITION")}.map{i->
            weights[i] to positionMorph(checkNotNull(targets).getJSONObject(i).getInt("POSITION"),count)
        }
        // Missing positional target means zero POSITION delta, not a missing
        // normal/tangent target. A compressed/unavailable POSITION target is
        // instead unsupported and must never be treated as an unchanged vertex.
        val shape:((Int,DoubleArray)->DoubleArray?)?=if(deltas.any{it.second==null})null else {vertex,point->
            val out=point.copyOf()
            for((weight,delta) in deltas){
                val actual=checkNotNull(delta)
                for(axis in 0..2)out[axis]+=weight*actual(vertex,axis)
            }
            out.takeIf{it.all(Double::isFinite)}
        }
        val skinned=node.has("skin")
        if(!skinned)return Primitive(false,world[id],null,textureBindings,textureMissing,activeMorph,shape)
        val skin=array("skins").getJSONObject(node.getInt("skin"));val palette=skin.getJSONArray("joints")
        val sets=attributes.keys().asSequence().filter{it.startsWith("JOINTS_")}.count()
        val bind=if(skin.has("inverseBindMatrices"))span(skin.getInt("inverseBindMatrices"),"MAT4",16,palette.length())?.takeIf{it.component==5126}else null
        val matrices=if(skin.has("inverseBindMatrices")&&bind==null||Math.multiplyExact(palette.length().toLong(),256L)>maximumMatrixBytes/2)null else
            List(palette.length()){j->
                world[palette.getInt(j)]?.let{joint->
                    val inverse=if(bind==null)identity()else DoubleArray(16){k->value(bind,j,k)}
                    inverse.takeIf(::affine)?.let{multiply(joint,it)}?.takeIf(::affine)
                }
            }
        val channels=(0 until sets).map{k->
            val j=span(attributes.getInt("JOINTS_$k"),"VEC4",4,count)?.takeIf{it.component in setOf(5121,5123)}
            val w=span(attributes.getInt("WEIGHTS_$k"),"VEC4",4,count)
            j to w
        }
        val influence:((Int,DoubleArray?)->Weights?)?=if(sets==0||channels.any{it.first==null||it.second==null})null else {index,local->
            var invalidPalette=false;var invalidWeight=false;var supported=matrices!=null;var sum=0.0
            val out=DoubleArray(3)
            for((joint,weight) in channels){
                val j=checkNotNull(joint);val w=checkNotNull(weight)
                for(k in 0..3){
                    val amount=value(w,index,k)/when(w.component){5121->255.0;5123->65535.0;else->1.0}
                    if(!amount.isFinite()||amount<0){invalidWeight=true;continue}
                    if(amount==0.0)continue
                    sum+=amount;val target=value(j,index,k).toInt()
                    if(target !in 0 until palette.length()){invalidPalette=true;continue}
                    if(local!=null){
                        val m=matrices?.get(target)
                        if(m==null)supported=false else{val point=transform(m,local);for(axis in 0..2)out[axis]+=amount*point[axis]}
                    }
                }
            }
            val result=out.takeIf{local!=null&&!invalidPalette&&!invalidWeight&&supported&&sum>0.0&&sum.isFinite()}?.apply{for(i in indices)this[i]/=sum}?.takeIf{it.all(Double::isFinite)}
            Weights(sum,invalidPalette,invalidWeight,result)
        }
        return Primitive(true,null,influence,textureBindings,textureMissing,activeMorph,shape)
    }
    companion object{
        fun twiceArea(a:DoubleArray,b:DoubleArray,c:DoubleArray):Double{
            val x=DoubleArray(3){b[it]-a[it]};val y=DoubleArray(3){c[it]-a[it]}
            return hypot(hypot(x[1]*y[2]-x[2]*y[1],x[2]*y[0]-x[0]*y[2]),x[0]*y[1]-x[1]*y[0])
        }
    }
}
