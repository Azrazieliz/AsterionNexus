package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class NexusVoiceFinalReadbackTest{
    @get:Rule val folder=TemporaryFolder()
    private val p=NexusCorpusProtocol
    private val revision="a".repeat(64)
    private val work="b".repeat(64)
    private val rate=24000;private val channels=1;private val frames=5;private val gap=2L
    private val suffix=JSONArray(listOf(-8388608,8388607))
    private fun fixture(block:(File,JSONArray,String)->Unit){
        val wave=folder.newFile().canonicalFile
        val rows=JSONArray()
        fun record(previous:String,offset:Long,start:Long,frames:Int,sha:String)=JSONObject()
            .put("revision",revision).put("sampleRate",rate).put("channels",channels).put("previous",previous)
            .put("request",p.digest("boundary/$offset")).put("timeline",JSONObject().put("end",frames))
            .put("offset",offset).put("startFrame",start).put("pcmDigest",sha)
        val chain=RandomAccessFile(wave,"rw").use{
            val left=NexusVoicePhraseAudio.write(it,44L,47L,0L,JSONArray().put(170001),ByteArray(6)){}
            val first=record(work,44L,0L,1,left)
            rows.put(first)
            val right=NexusVoicePhraseAudio.write(it,47L,59L,2L,suffix,ByteArray(6)){}
            val last=record(p.digest(first),47L,3L,2,right)
            rows.put(last)
            NexusSoundWaveContainer.finalizePcm(it,5L,channels,NexusArrangement.header(frames,rate,channels)){}
            p.digest(last)
        }
        block(wave,rows,chain)
    }
    private fun read(wave:File,rows:JSONArray,chain:String,check:()->Unit={}):String=
        RandomAccessFile(wave,"r").use{
            NexusVoicePhraseAudio.finalizedDigest(it,frames,rate,channels,gap,revision,work,chain,rows,1,ByteArray(7),check)
        }

    @Test fun exactOddPcmPausesAndStructuralPadCommitOneWholeHash(){
        fixture{wave,rows,chain->
            val source=wave.readBytes()
            assertEquals(60,source.size)
            assertEquals(p.hex(MessageDigest.getInstance("SHA-256").digest(source)),read(wave,rows,chain))
            val saved=p.digest(p.canonical(rows))
            var checks=0
            assertThrows(CancellationException::class.java){
                read(wave,rows,chain){if(++checks==5)throw CancellationException()}
            }
            assertArrayEquals(source,wave.readBytes())
            assertEquals(saved,p.digest(p.canonical(rows)))
        }
    }

    @Test fun aSameExtentSampleChangeCannotBeSealedAndNativeRepairCanResume(){
        fixture{wave,rows,chain->
            val before=wave.readBytes()
            RandomAccessFile(wave,"rw").use{
                it.seek(53L);it.writeByte(9)
                assertEquals(60L,it.length())
                val failure=assertThrows(IllegalArgumentException::class.java){read(wave,rows,chain)}
                assertTrue(failure.message!!.contains("samples changed"))
                val phrase=rows.getJSONObject(1)
                NexusVoicePhraseAudio.restore(it,47L,59L,2L,suffix,ByteArray(9),phrase.getString("pcmDigest"),{}){}
            }
            assertArrayEquals(before,wave.readBytes())
            assertEquals(p.hex(MessageDigest.getInstance("SHA-256").digest(before)),read(wave,rows,chain))
        }
    }

    @Test fun refusesChangedPauseEvenIfItsDigestMatchesAndRefusesWrongClockOrPad(){
        fixture{wave,rows,chain->
            val original=wave.readBytes()
            for(at in listOf(47L,59L))RandomAccessFile(wave,"rw").use{
                it.seek(at);it.writeByte(1)
                val latest=JSONArray(p.canonical(rows))
                val last=latest.getJSONObject(1)
                if(at==47L)last.put("pcmDigest",NexusVoicePhraseAudio.diskDigest(it,47L,59L,ByteArray(6)){})
                assertThrows(IllegalArgumentException::class.java){read(wave,latest,p.digest(last))}
                wave.writeBytes(original)
            }
            val changed=JSONArray(p.canonical(rows))
            val wrong=changed.getJSONObject(1).put("startFrame",4)
            assertThrows(IllegalArgumentException::class.java){read(wave,changed,p.digest(wrong))}
            assertEquals(64,read(wave,rows,chain).length)
        }
    }
}
