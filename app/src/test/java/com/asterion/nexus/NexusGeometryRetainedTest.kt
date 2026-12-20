package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest

class NexusGeometryRetainedTest {
    private val stage=java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).toRealPath().toFile()
    private val ns="nexus:e03:test"
    private val revision="a".repeat(64)
    private val producer="b".repeat(64)
    private val action="c".repeat(64)
    private val digest="d".repeat(64)

    private fun row(bytes:Long=440,sha:String=digest):JSONObject {
        val a=JSONObject().put("id","test:surface").put("resource","test:surface").put("namespace",ns)
            .put("revision",revision).put("outputView",false).put("mime",NexusGeometryRetained.MIME).put("size",bytes).put("sha256",sha)
        val request=JSONObject().put("schema","nexus.measured-geometry/1").put("producer",producer).put("revision",revision)
            .put("zeroSeed",true).put("instructionDigest","e".repeat(64)).put("knowledgeDigest","f".repeat(64))
        return JSONObject().put("namespace",ns).put("sourceRevision",revision).put("revision",revision).put("operationDigest",action)
            .put("geometryRequest",request).put("artifacts",JSONArray().put(a))
    }

    private fun proof(row:JSONObject)=NexusGeometryRetained.proof(row,ns,revision,producer)
    private fun deny(action:()->Unit){
        val failure=runCatching(action).exceptionOrNull()
        assertTrue("Unexpected failure: "+failure,failure is IllegalArgumentException||failure is SecurityException)
    }

    @Test fun receiptCannotMistakeAnotherArtifactForSelectedModel(){
        val witness=proof(row())
        val saved=NexusIntegratedResults.Saved("same","E03","A surface",NexusGeometryRetained.MIME,NexusGeometryRetained.FILE,
            witness.bytes,witness.sha,123,"selected",ns,revision,producer)
        witness.checkSaved(saved,"same","selected")
        deny{witness.checkSaved(saved.copy(sha="0".repeat(64)),"same","selected")}
        deny{witness.checkSaved(saved.copy(project="other"),"same","selected")}
        deny{witness.checkSaved(saved.copy(file="output-1.glb"),"same","selected")}
        deny{witness.checkSaved(saved,"another","selected")}
        for ((key,value) in listOf("mime" to "application/json","revision" to producer,"resource" to "other",
            "outputView" to true,"size" to 4,"size" to "440")){
            val changed=row()
            changed.getJSONArray("artifacts").getJSONObject(0).put(key,value)
            assertNotNull(runCatching{proof(changed)}.exceptionOrNull())
        }
    }

    @Test fun invocationBindingChecksInputAndProducer(){
        val witness=proof(row())
        val differentInput=row()
        differentInput.getJSONObject("geometryRequest").put("instructionDigest","1".repeat(64))
        assertNotEquals(witness,proof(differentInput))
        val differentKnowledge=row()
        differentKnowledge.getJSONObject("geometryRequest").put("knowledgeDigest","2".repeat(64))
        assertNotEquals(witness,proof(differentKnowledge))
        val wrongProducer=row()
        wrongProducer.getJSONObject("geometryRequest").put("producer",revision)
        deny{proof(wrongProducer)}
    }

    private fun triangle():ByteArray {
        val scene="""{"asset":{"version":"2.0"},"buffers":[{"byteLength":36}],"bufferViews":[{"buffer":0,"byteLength":36,"target":34962}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"mode":4}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}"""
        val json=scene.toByteArray()
        val aligned=(json.size+3) and -4
        return ByteBuffer.allocate(28+aligned+36).order(ByteOrder.LITTLE_ENDIAN).apply{
            putInt(0x46546c67);putInt(2);putInt(capacity())
            putInt(aligned);putInt(0x4e4f534a);put(json)
            repeat(aligned-json.size){put(32.toByte())}
            putInt(36);putInt(0x004e4942)
            for(x in floatArrayOf(0f,0f,0f,1f,0f,0f,0f,1f,0f))putFloat(x)
        }.array()
    }

    @Test fun physicalGlbAndExactRetainedShaAreCheckedSeparately(){
        val data=triangle()
        val f=Files.createTempFile(stage.toPath(),"e03-exact-model-", ".glb").toFile()
        try{
            f.writeBytes(data)
            assertEquals(36,NexusGltfAdmission.inspect(data).length())
            NexusGeometryRetained.checkGlb(f,f.length()){}
            val sha=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(data))
            val witness=proof(row(f.length(),sha))
            val saved=NexusIntegratedResults.Saved("same","E03","Retained triangle",NexusGeometryRetained.MIME,NexusGeometryRetained.FILE,
                witness.bytes,witness.sha,123,"selected",ns,revision,producer)
            NexusIntegratedResults.verify(f,saved)
            val sameExtent=data.clone()
            sameExtent[sameExtent.lastIndex]=1
            f.writeBytes(sameExtent)
            NexusGeometryRetained.checkGlb(f,f.length()){}
            deny{NexusIntegratedResults.verify(f,saved)}
            f.writeBytes(data.copyOf(data.size-4))
            deny{NexusGeometryRetained.checkGlb(f,data.size.toLong()){}}
            val badFrame=data.clone()
            val bin=data.size-36-8
            ByteBuffer.wrap(badFrame).order(ByteOrder.LITTLE_ENDIAN).putInt(bin,32)
            f.writeBytes(badFrame)
            deny{NexusGeometryRetained.checkGlb(f,data.size.toLong()){}}
        }finally{f.delete()}
    }

    @Test fun cancellationPreventsPositiveReadback(){
        val f=Files.createTempFile(stage.toPath(),"e03-cancel-model-", ".glb").toFile()
        try{
            f.writeBytes(triangle())
            var calls=0
            assertTrue(runCatching{NexusGeometryRetained.checkGlb(f,f.length()){
                if(++calls==2)throw java.util.concurrent.CancellationException()
            }}.exceptionOrNull() is java.util.concurrent.CancellationException)
            assertEquals(2,calls)
        }finally{f.delete()}
    }
}
