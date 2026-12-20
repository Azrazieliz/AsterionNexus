package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NexusWritingRetainedCaptureTest {
    @get:Rule val folder=TemporaryFolder()
    private val p=NexusCorpusProtocol
    private val protocol=NexusWritingRetainedCapture

    private fun scope()=JSONObject().put("schema","nexus.writing-sequence/1").put("plan","a".repeat(64))
        .put("project","draft").put("executable","b".repeat(64)).put("revision","c".repeat(64))
        .put("maximumTextBytes",1L shl 20).put("knowledge",JSONArray("[{\"profile\":\"E07\"}]"))
        .put("qualityAccepted",false).put("canonicalWrite",false)
        .put("measuredProduction",JSONObject().put("certificate","review-one"))

    @Test fun exactHistoricalAssemblyCommitsTheEntireSavedLiteralAndItsScope(){
        val text="始まり 🌱\n\nLa suite."
        val bytes=p.utf8(text)
        val requested=scope()
        val record=p.copy(requested).put("sections",JSONArray("[]")).put("complete",true)
        val originalBasis=p.digest(record)
        record.put("literalSha256",p.digest(text))
        val proof=JSONObject().put("schema","nexus.writing-assembly/1").put("basis",originalBasis)
            .put("sha256",p.digest(text)).put("bytes",bytes.size)
        protocol.matchScope(requested,record)
        assertTrue(protocol.matchSeal(proof,record,bytes.size.toLong()))
        assertFalse(protocol.matchSeal(null,record,bytes.size.toLong()))
        assertThrows(IllegalArgumentException::class.java){protocol.matchSeal(proof,record,bytes.size.toLong()-1L)}
        val otherReview=p.copy(record).apply{getJSONObject("measuredProduction").put("certificate","review-two")}
        assertThrows(IllegalArgumentException::class.java){protocol.matchScope(requested,otherReview)}
        val otherProject=p.copy(record).put("project","other")
        assertThrows(IllegalArgumentException::class.java){protocol.matchScope(requested,otherProject)}
        val otherKnowledge=p.copy(record).put("knowledge",JSONArray())
        assertThrows(IllegalArgumentException::class.java){protocol.matchScope(requested,otherKnowledge)}
        val replacedSections=p.copy(record).put("sections",JSONArray("[{\"altered\":true}]"))
        assertThrows(IllegalArgumentException::class.java){protocol.matchSeal(proof,replacedSections,bytes.size.toLong())}
    }

    @Test fun incompletePrivateStageCanRetryWithoutAdoptingOrDeletingItsPrefix(){
        val stage=folder.newFolder().canonicalFile
        val output=File(stage,"output-0.txt")
        val original=p.utf8("序章\n\nFin.")
        val expected=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(original))
        assertNull(protocol.fullPayload(stage,original.size.toLong(),expected,{}){fail("No stage payload yet")})
        output.writeBytes(original.copyOf(5))
        assertNull(protocol.fullPayload(stage,original.size.toLong(),expected,{}){})
        assertArrayEquals(original.copyOf(5),output.readBytes())
        output.writeBytes(original)
        assertEquals(output,protocol.fullPayload(stage,original.size.toLong(),expected,{}){})
        output.appendBytes(byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java){protocol.fullPayload(stage,original.size.toLong(),expected,{}){}}
        File(stage,"receipt.json").writeText("already sealed")
        assertThrows(IllegalArgumentException::class.java){protocol.fullPayload(stage,original.size.toLong()+1L,expected,{}){}}
    }
    @Test fun damagedFullPrivatePayloadCanRetryButCannotBecomeVisible(){
        val stage=folder.newFolder().canonicalFile
        val output=File(stage,"output-0.txt")
        val original=p.utf8("序章\n\nFin.")
        val expected=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(original))
        val damaged=original.clone().apply{this[lastIndex]='!'.code.toByte()}
        output.writeBytes(damaged)
        assertNull(protocol.fullPayload(stage,original.size.toLong(),expected,{}){})
        assertArrayEquals(damaged,output.readBytes())
        assertFalse(File(stage,"receipt.json").exists())

        output.writeBytes(original)
        var calls=0
        assertThrows(IllegalStateException::class.java){
            protocol.fullPayload(stage,original.size.toLong(),expected,{if(++calls==2)error("Stop")}){}
        }
        assertArrayEquals(original,output.readBytes())
        assertEquals(output,protocol.fullPayload(stage,original.size.toLong(),expected,{}){})
    }

    @Test fun exactMultilingualDocumentReadbackDoesNotReconstructOrReplaceIt(){
        val text=listOf("始まり 🌱","La suite.")
        val payload=p.utf8(text.joinToString("\n\n"))
        val file=folder.newFile().also{it.writeBytes(payload)}
        val requested=scope()
        val producer=requested.getString("executable")
        val revision=requested.getString("revision")
        val namespace="22222222-2222-4222-8222-222222222222"
        val sections=JSONArray(text.map{literal->
            JSONObject().put("schema","asterion.writing-section/1").put("revision",revision)
                .put("namespace",namespace).put("owner",producer)
                .put("qualityAccepted",false).put("canonicalWrite",false).put("complete",true)
                .put("bytes",p.utf8(literal).size).put("literalSha256",p.digest(literal))
        })
        val sha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(payload))
        val record=p.copy(requested).put("sections",sections).put("complete",true).put("literalSha256",sha)
        val signed=JSONObject().put("schema",protocol.ASSEMBLY).put("basis",protocol.basis(record))
            .put("bytes",payload.size).put("sha256",sha)
        val saved=NexusIntegratedResults.Saved("11111111-1111-4111-8111-111111111111","E07","Document","text/plain",
            "output-0.txt",payload.size.toLong(),sha,0,"draft",namespace,revision,producer)
        protocol.matchScope(requested,record)
        assertTrue(protocol.matchSeal(signed,record,saved.bytes))
        val index=NexusAnimationWriting.index(record,saved).getJSONArray("sections")
        assertEquals(p.utf8(text.first()).size+2L,index.getJSONObject(1).getLong("offset"))
        NexusIntegratedResults.verify(file,saved)
        assertArrayEquals(payload,file.readBytes())
        file.writeBytes(payload.clone().apply{this[lastIndex]=1})
        assertThrows(IllegalArgumentException::class.java){NexusIntegratedResults.verify(file,saved)}
    }

}
