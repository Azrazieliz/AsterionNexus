package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Independent readback of the emitted GLB, using the existing interchange
 * reader rather than trusting the generator's geometry or quality receipts.
 * These are measured local-mesh facts, not an artistic or semantic verdict. */
internal object NexusGeometryTrialObservation {
    private fun array(root:JSONObject,name:String)=root.optJSONArray(name)?:JSONArray()
    private fun rows(a:JSONArray)= (0 until a.length()).map{a.getJSONObject(it)}
    private fun extent(buffer:NexusGeometryByteAccess,doc:JSONObject,a:JSONObject,width:Int,elementBytes:Int):Pair<Long,Int>?{
        if(a.has("sparse")||!a.has("bufferView"))return null
        val view=array(doc,"bufferViews").getJSONObject(a.getInt("bufferView"))
        if(view.optJSONObject("extensions")?.has("EXT_meshopt_compression")==true)return null
        val start=Math.addExact(view.optLong("byteOffset",0),a.optLong("byteOffset",0));val stride=view.optInt("byteStride",elementBytes)
        val n=a.getLong("count");require(n>0&&stride>=elementBytes&&width>0)
        val end=Math.addExact(start.toLong(),Math.addExact(Math.multiplyExact((n-1).toLong(),stride.toLong()),elementBytes.toLong()))
        require(start>=0&&end<=buffer.capacity());return start to stride
    }
    private fun observedIndex(b:NexusGeometryByteAccess,position:Long,type:Int):Long=when(type){
        5121->(b.get(position).toInt() and 255).toLong();5123->(b.getShort(position).toInt() and 65535).toLong()
        5125->b.getInt(position).toLong() and 0xffffffffL;else->error("Unknown GLB index representation")
    }
    fun inspect(bytes:ByteBuffer,check:()->Unit,maximumBytes:Long=bytes.remaining().toLong(),metadataBytes:Long=bytes.remaining().toLong(),assemblyReadback:Boolean=false,shapeReadback:Boolean=false):JSONObject{
        check();val admitted=NexusGltfAdmission.inspectForQualification(bytes.duplicate(),maximumBytes,metadataBytes);val doc=admitted.json()
        val binary=bytes.duplicate().apply{position(admitted.offset());limit(Math.addExact(admitted.offset(),admitted.length()))}.slice().order(ByteOrder.LITTLE_ENDIAN)
        return inspectAdmitted(doc,NexusGeometryByteAccess.wrap(binary),check,metadataBytes,assemblyReadback,shapeReadback)
    }
    fun inspect(file:java.io.RandomAccessFile,check:()->Unit,maximumBytes:Long,metadataBytes:Long,assemblyReadback:Boolean=false,shapeReadback:Boolean=false):JSONObject{
        val pageBytes=metadataBytes/8
        val admitted=NexusGltfAdmission.inspectForQualification(file,maximumBytes,metadataBytes-pageBytes,pageBytes,Runnable{check()})
        return inspectAdmitted(admitted.json(),admitted.binary(),check,metadataBytes-pageBytes,assemblyReadback,shapeReadback)
    }
    private fun inspectAdmitted(doc:JSONObject,binary:NexusGeometryByteAccess,check:()->Unit,metadataBytes:Long,assemblyReadback:Boolean,shapeReadback:Boolean):JSONObject{
        val nodes=array(doc,"nodes");val meshes=array(doc,"meshes");val accessors=array(doc,"accessors");val scenes=array(doc,"scenes")
        val active=linkedSetOf<Int>();val stack=ArrayDeque<Int>();val roots=scenes.getJSONObject(doc.optInt("scene",0)).getJSONArray("nodes")
        for(i in 0 until roots.length())stack.add(roots.getInt(i))
        while(stack.isNotEmpty()){check();val n=stack.removeLast();if(!active.add(n))continue;val children=array(nodes.getJSONObject(n),"children");for(i in 0 until children.length())stack.add(children.getInt(i))}
        var triangles=0L;var vertices=0L;var degenerates=0L;var measured=0L;var unknown=0;var parts=0;var uv=0;var rigged=0;var material=0
        val matrixBytes=if(assemblyReadback||shapeReadback)metadataBytes/4 else 0L
        val incidenceBytes=metadataBytes-matrixBytes
        val assembly=if(assemblyReadback||shapeReadback)NexusGeometryAssemblyReadback(doc,binary,matrixBytes,check)else null
        val shape=if(shapeReadback)NexusGeometryShapeReadback.Accumulator()else null
        var assemblyMeasured=0L;var assemblyPrimitives=0L;var deformedPrimitives=0L;var measuredWeightPrimitives=0L;var textureBindings=0L;var textureMissing=0L
        var worldArea=0.0;var activeMorphPrimitives=0L;var measuredMorphPrimitives=0L
        var area=0.0;val lo=DoubleArray(3){Double.POSITIVE_INFINITY};val hi=DoubleArray(3){Double.NEGATIVE_INFINITY}
        val defects=JSONArray();val coverage=JSONArray()
        fun defect(node:Int,mesh:Int,primitive:Int,kind:String,family:String,count:Long,opportunities:Long){
            require(count in 0..opportunities)
            coverage.put(JSONObject().put("node",node).put("mesh",mesh).put("primitive",primitive).put("defect",kind).put("family",family).put("count",count).put("opportunities",opportunities))
            if(count>0)defects.put(JSONObject().put("node",node).put("mesh",mesh).put("primitive",primitive).put("defect",kind).put("family",family).put("count",count).put("opportunities",opportunities))
        }
        for(n in active){val node=nodes.getJSONObject(n);if(!node.has("mesh"))continue
            val meshIndex=node.getInt("mesh")
            val mesh=meshes.getJSONObject(meshIndex)
            for((primitive,part) in rows(mesh.getJSONArray("primitives")).withIndex()){
                check();if(part.optInt("mode",4)!=4){unknown++;continue};parts++
                val attrs=part.getJSONObject("attributes");val pos=accessors.getJSONObject(attrs.getInt("POSITION"));val vertexCount=pos.getLong("count")
                vertices=Math.addExact(vertices,vertexCount);if(attrs.has("TEXCOORD_0"))uv++;if(node.has("skin")&&attrs.has("JOINTS_0")&&attrs.has("WEIGHTS_0"))rigged++;if(part.has("material"))material++
                val indices=if(part.has("indices"))accessors.getJSONObject(part.getInt("indices"))else null
                val amount=indices?.getLong("count")?:vertexCount;require(amount%3L==0L);triangles=Math.addExact(triangles,amount/3)
                if(vertexCount>Int.MAX_VALUE||pos.getInt("componentType")!=5126||pos.getString("type")!="VEC3"){unknown++;continue}
                val count=Math.toIntExact(vertexCount)
                val placedPrimitive=assembly?.primitive(n,mesh,part,count)
                val actualAssembly=placedPrimitive.takeIf{assemblyReadback}
                if(actualAssembly!=null){
                textureBindings=Math.addExact(textureBindings,actualAssembly.textureBindings.toLong())
                textureMissing=Math.addExact(textureMissing,actualAssembly.textureMissing.toLong())
                if(actualAssembly.textureBindings+actualAssembly.textureMissing>0)
                    defect(n,meshIndex,primitive,"unbound-texture-coordinate","surface-construction",
                        actualAssembly.textureMissing.toLong(),(actualAssembly.textureBindings+actualAssembly.textureMissing).toLong())
                }
                val coords=extent(binary,doc,pos,4,12);if(coords==null){unknown++;continue}
                val type=indices?.getInt("componentType")?:0
                val size=when(type){0,5121->1;5123->2;5125->4;else->error("Unknown GLB index type")}
                val ix=indices?.let{extent(binary,doc,it,size,size)}
                if(indices!=null&&ix==null){unknown++;continue}
                fun point(i:Int):DoubleArray{
                    require(i in 0 until count);val at=Math.addExact(coords.first,Math.multiplyExact(i.toLong(),coords.second.toLong()))
                    return DoubleArray(3){k->binary.getFloat(at+4*k).toDouble().also{require(it.isFinite())}}
                }
                fun index(i:Long):Int=if(ix==null)Math.toIntExact(i) else Math.toIntExact(observedIndex(binary,Math.addExact(ix.first,Math.multiplyExact(i,ix.second.toLong())),type))
                // One primitive at a time; large originals keep their
                // area/face observations even when actual memory grant
                // cannot admit the optional complete incidence workset.
                val usedBytes=(count.toLong()+7)/8
                val edgeBytes=Math.multiplyExact(amount.toLong(),8L)
                val incidence=if(amount<=Int.MAX_VALUE&&Math.addExact(usedBytes,edgeBytes)<=incidenceBytes)LongArray(amount.toInt())else null
                val used=if(usedBytes<=incidenceBytes-(if(incidence==null)0L else edgeBytes))java.util.BitSet(count)else null
                var localDegenerate=0L;var observedAssembly=0L;var collapsed=0L;var comparableFaces=0L
                fun edge(a:Int,b:Int)=minOf(a,b).toLong().shl(32) or (maxOf(a,b).toLong() and 0xffffffffL)
                for(i in 0 until count){if(i%2048==0)check();val v=point(i);for(k in 0..2){lo[k]=min(lo[k],v[k]);hi[k]=max(hi[k],v[k])}}
                for(i in 0L until amount step 3L){if(i%2046L==0L)check();val ai=index(i);val bi=index(i+1);val ci=index(i+2);val a=point(ai);val b=point(bi);val c=point(ci)
                    used?.set(ai);used?.set(bi);used?.set(ci)
                    incidence?.let{val first=i.toInt();it[first]=edge(ai,bi);it[first+1]=edge(bi,ci);it[first+2]=edge(ci,ai)}
                    val x=DoubleArray(3){b[it]-a[it]};val y=DoubleArray(3){c[it]-a[it]}
                    val cross=doubleArrayOf(x[1]*y[2]-x[2]*y[1],x[2]*y[0]-x[0]*y[2],x[0]*y[1]-x[1]*y[0]);val twice=hypot(hypot(cross[0],cross[1]),cross[2]);require(twice.isFinite())
                    if(twice==0.0){degenerates++;localDegenerate++} else area+=twice/2;measured++
                    val wa=placedPrimitive?.position(ai,a);val wb=placedPrimitive?.position(bi,b);val wc=placedPrimitive?.position(ci,c)
                    if(wa!=null&&wb!=null&&wc!=null){
                        val worldTwice=NexusGeometryAssemblyReadback.twiceArea(wa,wb,wc)
                        if(worldTwice.isFinite()){
                            shape?.triangle(wa,wb,wc,worldTwice/2)
                            if(assemblyReadback){
                                observedAssembly++;worldArea+=worldTwice/2
                                if(twice>0.0){comparableFaces++;if(worldTwice==0.0)collapsed++}
                            }
                        }
                    }
                }
                defect(n,meshIndex,primitive,"zero-area-face","surface-construction",localDegenerate,amount.toLong()/3)
                assemblyMeasured=Math.addExact(assemblyMeasured,observedAssembly)
                if(observedAssembly==amount.toLong()/3){
                    assemblyPrimitives++
                    if(actualAssembly?.skinned==true)deformedPrimitives++
                    if(actualAssembly?.activeMorph==true)measuredMorphPrimitives++
                }
                if(comparableFaces>0)
                    defect(n,meshIndex,primitive,if(actualAssembly?.skinned==true)"default-skin-collapsed-face" else "world-transform-collapsed-face",
                        "geometry-reconstruction",collapsed,comparableFaces)
                used?.let{defect(n,meshIndex,primitive,"unreferenced-vertex","surface-construction",count.toLong()-it.cardinality(),count.toLong())}
                incidence?.let{edges->
                    check();java.util.Arrays.sort(edges);var first=0;var unique=0L;var excessive=0L
                    while(first<edges.size){check();var end=first+1;while(end<edges.size&&edges[end]==edges[first])end++
                        if(end-first>2)excessive++;unique++;first=end}
                    defect(n,meshIndex,primitive,"nonmanifold-edge-incidence","surface-construction",excessive,unique)
                }
                // All admitted joint/weight sets contribute to a vertex.
                // A zero first set is not a defect if another set carries it.
                if(actualAssembly?.skinned==true){
                    var noMass=0L;var invalidPalette=0L;var invalidWeights=0L;var covered=0L
                    for(v in 0 until count){
                        if(v%2048==0)check()
                        val weights=actualAssembly.weights(v)?:continue
                        covered++
                        if(weights.mass==0.0)noMass++
                        if(weights.invalidPalette)invalidPalette++
                        if(weights.invalidWeight)invalidWeights++
                    }
                    if(covered==count.toLong()){
                        measuredWeightPrimitives++
                        defect(n,meshIndex,primitive,"unweighted-skinned-vertex","geometry-reconstruction",noMass,covered)
                        defect(n,meshIndex,primitive,"out-of-palette-weighted-joint","geometry-reconstruction",invalidPalette,covered)
                        defect(n,meshIndex,primitive,"invalid-skin-weight","geometry-reconstruction",invalidWeights,covered)
                    }
                }else if(!assemblyReadback){
                if(node.has("skin")&&attrs.has("JOINTS_0")&&attrs.has("WEIGHTS_0")){
                    val ja=accessors.getJSONObject(attrs.getInt("JOINTS_0"));val wa=accessors.getJSONObject(attrs.getInt("WEIGHTS_0"))
                    val jt=ja.getInt("componentType");val wt=wa.getInt("componentType")
                    val js=when(jt){5121->1;5123->2;else->0};val ws=when(wt){5121->1;5123->2;5126->4;else->0}
                    if(js>0&&ws>0&&ja.getString("type")=="VEC4"&&wa.getString("type")=="VEC4"&&ja.getInt("count")==count&&wa.getInt("count")==count){
                        val jx=extent(binary,doc,ja,4,4*js);val wx=extent(binary,doc,wa,4,4*ws)
                        val palette=array(doc,"skins").getJSONObject(node.getInt("skin")).getJSONArray("joints").length()
                        if(jx!=null&&wx!=null){var noMass=0L;var invalidPalette=0L
                            for(v in 0 until count){if(v%2048==0)check();var sum=0.0;var invalid=false
                                for(k in 0 until 4){
                                    val weightOffset=wx.first+v.toLong()*wx.second+k*ws
                                    val weight=if(wt==5126)binary.getFloat(weightOffset).toDouble() else observedIndex(binary,weightOffset,wt).toDouble()/if(wt==5121)255.0 else 65535.0
                                    require(weight.isFinite()&&weight>=0.0);sum+=weight
                                    val joint=observedIndex(binary,jx.first+v.toLong()*jx.second+k*js,jt)
                                    if(weight>0.0&&joint>=palette)invalid=true
                                }
                                if(sum==0.0)noMass++;if(invalid)invalidPalette++
                            }
                            defect(n,meshIndex,primitive,"unweighted-skinned-vertex","geometry-reconstruction",noMass,count.toLong())
                            defect(n,meshIndex,primitive,"out-of-palette-weighted-joint","geometry-reconstruction",invalidPalette,count.toLong())
                        }
                    }
                }
                }
            }
        }
        check();require(area.isFinite()&&worldArea.isFinite());return JSONObject().put("schema","nexus.geometry-trial-observation/2")
            .put("activeNodes",active.size).put("trianglePrimitives",parts).put("vertices",vertices).put("triangles",triangles).put("measuredTriangles",measured)
            .put("zeroAreaTriangles",degenerates).put("localSurfaceArea",area).put("localBounds",if(lo.all{it.isFinite()}&&hi.all{it.isFinite()})JSONArray().put(JSONArray(lo.toList())).put(JSONArray(hi.toList()))else JSONObject.NULL)
            .put("uvPrimitives",uv).put("riggedPrimitives",rigged).put("materialPrimitives",material).put("materials",array(doc,"materials").length()).put("embeddedImages",array(doc,"images").length())
            .apply{if(assemblyReadback)put("assemblyReadback",JSONObject().put("schema","nexus.geometry-assembly-readback/1")
                .put("measurementFrame","default scene instance; exact active POSITION morph deltas before normalized linear skinning")
                .put("observedTriangles",assemblyMeasured).put("unmeasuredTriangles",triangles-assemblyMeasured)
                .put("completePrimitives",assemblyPrimitives).put("completeSkinPrimitives",deformedPrimitives)
                .put("completeWeightPrimitives",measuredWeightPrimitives).put("worldSurfaceArea",worldArea)
                .put("activeMorphPrimitives",activeMorphPrimitives).put("completeMorphPrimitives",measuredMorphPrimitives)
                .put("boundTextureCoordinates",textureBindings).put("missingTextureCoordinates",textureMissing))}
            .put("unmeasuredPrimitives",unknown).put("localDefects",defects).put("localMeasuredOpportunities",coverage).put("independentStructuralReadback",true).put("artisticAcceptance",false).put("measurementFrame","primitive-local; counts include active instances")
            .apply{shape?.finish(triangles,unknown==0)?.let{put("worldShapeEvidence",it)}}
    }
}
