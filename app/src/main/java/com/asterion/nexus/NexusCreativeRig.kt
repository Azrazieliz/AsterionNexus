package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The unredacted range route is reserved for the exact direct GLB observed
 * by Files at production. A signed Control request, a GLB label or a skin
 * in a third-party document cannot authorize this route. */
internal class NexusCreativeRig private constructor(
    val sha:String,val bytes:Long,val format:JSONObject,val detail:JSONObject,val palette:String
){
    companion object{
        private const val DOMAIN="nexus.private.geometry-exchange/1\n"
        private val p=NexusCorpusProtocol
        private val media=NexusCreativeMedia
        private fun grantedFields(native:JSONObject,report:JSONObject,namespace:String,revision:String){
            require(native.getString("sourceRevision")==revision&&p.sha.matches(native.getString("operationDigest")))
            val artifacts=native.getJSONArray("artifacts")
            require(artifacts.length()==1)
            val artifact=artifacts.getJSONObject(0)
            require(artifact.get("namespace")==namespace&&artifact.get("revision")==revision&&
                artifact.get("mime")==media.mime("E03")&&artifact.get("outputView")==false&&
                artifact.getString("resource")==artifact.getString("id")&&
                artifact.get("sha256")==report.getString("sha256")&&artifact.getLong("size")==report.getLong("bytes"))
            val shape=report.getJSONObject("technical")
            val surface=report.getJSONObject("surface")
            require(p.same(shape,media.format("E03",shape))&&shape.get("skin")==true&&
                shape.getInt("textureWidth").toLong()*shape.getInt("textureHeight")<=Int.MAX_VALUE/4)
            bounds(report.getLong("bytes"),shape,surface)
            val palette=NexusAnimationSequence.unpack(report.getString("palette"),shape.getInt("joints")*38)
            require(NexusAnimationSequence.sha(palette)==surface.getString("paletteSha256"))
            require(report.get("schema")=="asterion.geometry-transfer/1"&&
                p.sha.matches(report.getString("sha256"))&&report.get("granted")==false&&
                report.get("qualityAccepted")==false&&
                p.canonical(report.getJSONArray("retention"))==p.canonical(JSONArray(listOf("local","export","share"))))
        }
        // Integer, tightly packed accessors from the direct producer. Reject
        // an envelope with missing weight sets or any hidden prefix/tail.
        internal fun bounds(bytes:Long,shape:JSONObject,surface:JSONObject){
            require(bytes>0&&bytes%4L==0L)
            val n=surface.getInt("vertices")
            val m=shape.getInt("joints")
            require(n>=3&&surface.getInt("triangles")==n-2&&m in 1..65536&&
                surface.getInt("weightedJoints") in 1..m&&shape.getInt("weightSets")==(m+3)/4)
            val first=surface.getLong("positionOffset")
            require(first in 32L until bytes&&first%4L==0L)
            var position=first
            fun span(name:String,extent:Long){
                position=Math.addExact(position,extent)
                require(position in first until bytes&&position==surface.getLong(name))
            }
            span("uvOffset",n*24L)
            span("paletteOffset",n*8L)
            span("indexOffset",n*24L*shape.getInt("weightSets"))
            span("inverseBindOffset",(n-2)*12L)
            span("pngOffset",m*64L)
            val png=surface.getLong("pngBytes")
            require(png>=33&&bytes-Math.addExact(position,png) in 0L..3L)
            for(name in listOf("skeleton","position","normal","uv","influence","index","inverseBind","png")){
                require(p.sha.matches(surface.getString(name+"Sha256")))
            }
        }
        private fun pins(rules:JSONArray):JSONArray{
            val rows=media.dependencies(rules)
            require(rows.length()<=6)
            val seen=mutableSetOf<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                require(row.getString("profile") in setOf("K02","K03","K04")&&seen.add(row.getString("namespace")))
            }
            return rows
        }
        private fun producer(namespace:String,revision:String,sha:String)=JSONObject()
            .put("profile","E03").put("namespace",namespace).put("revision",revision).put("sha256",sha)

        /** Called only from the explicit owner-produced operation, before
         * atomic retention. The native read rehashes the exact GLB again. */
        fun seal(native:JSONObject,pin:NexusPrivateReviewSource.Binding,delivery:NexusIntegratedResults.Delivery,rules:JSONArray){
            require(pin.profile=="E03"&&pin.kind=="integrated"&&!delivery.project.isNullOrBlank())
            val report=p.copy(native.getJSONObject("geometryExchange"))
            grantedFields(native,report,pin.namespace,pin.revision)
            val body=JSONObject().put("schema","nexus.private.geometry-exchange/1").put("result",delivery.outputId)
                .put("project",delivery.project).put("producer",producer(pin.namespace,pin.revision,pin.sha))
                .put("report",report).put("knowledge",pins(rules)).put("operationDigest",native.getString("operationDigest"))
            val signed=JSONObject().put("body",body).put("publicKey",p.hex(NexusExecutableKeys.operator().encoded))
                .put("signature",p.hex(NexusExecutableKeys.sign(p.utf8(DOMAIN+p.canonical(body)))))
            verify(p.copy(signed))
            native.put("geometryExchange",signed)
        }
        private fun verify(signed:JSONObject):JSONObject{
            require(NexusControlCreativeBrief.verify(signed,DOMAIN)==NexusAnimationSequence.sha(NexusExecutableKeys.operator().encoded))
            return signed.getJSONObject("body").also{require(it.get("schema")=="nexus.private.geometry-exchange/1")}
        }
        fun approve(native:JSONObject,item:NexusIntegratedResults.Saved):NexusCreativeRig{
            require(item.profile=="E03"&&item.mime==media.mime("E03")&&!item.project.isNullOrBlank()&&item.file=="output-0.glb")
            val body=verify(native.getJSONObject("geometryExchange"))
            val report=body.getJSONObject("report")
            val source=producer(item.namespace,item.revision,item.producer)
            require(body.get("result")==item.id&&body.get("project")==item.project&&
                body.get("operationDigest")==native.getString("operationDigest")&&
                p.same(body.getJSONObject("producer"),source)&&
                report.get("sha256")==item.sha&&report.getLong("bytes")==item.bytes)
            grantedFields(native,report,item.namespace,item.revision)
            val dependencies=JSONObject().put("producer",source).put("surface",report.getJSONObject("surface"))
                .put("knowledge",pins(body.getJSONArray("knowledge"))).put("operationDigest",body.getString("operationDigest"))
            return NexusCreativeRig(item.sha,item.bytes,report.getJSONObject("technical"),dependencies,report.getString("palette"))
        }

        fun reopen(file:File,item:NexusIntegratedResults.Saved):NexusCreativeRig{
            require(file.isFile&&file.canonicalFile==file&&file.name==item.file&&file.length()==item.bytes)
            val path=File(file.parentFile,"receipt.json")
            require(path.canonicalFile==path&&path.length() in 1..8L*1024*1024)
            val row=JSONObject(path.readText())
            require(row.get("id")==item.id&&row.get("project")==item.project&&row.get("profile")=="E03"&&
                row.get("namespace")==item.namespace&&row.get("revision")==item.revision&&row.get("executableSha256")==item.producer)
            return approve(row.getJSONObject("nativeResult"),item)
        }
    }
}
