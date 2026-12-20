package com.asterion.nexus

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusVoiceAlignedWaveTest {
    @get:Rule val folder=TemporaryFolder()
    private val source=byteArrayOf(1,0,0, -1,-1,-1, 0,0,-128)
    private fun header()=NexusArrangement.header(3,24000,1)

    @Test fun oddVoiceWaveKeepsTheExactNativeSamplesAndOriginalDataLength(){
        val wave=folder.newFile()
        val old=header()
        RandomAccessFile(wave,"rw").use{
            NexusVoicePhraseAudio.write(it,44,53,0,JSONArray("[1,-1,-8388608]"),ByteArray(6)){}
            assertEquals(1,NexusSoundWaveContainer.finalizePcm(it,3,1,old){})
            NexusSoundWaveContainer.verify(it,3,1,1,old)
        }
        assertEquals(54L,wave.length())
        val bytes=wave.readBytes()
        assertArrayEquals(source,bytes.copyOfRange(44,53))
        val data=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(46,data.getInt(4))
        assertEquals(9,data.getInt(40))
        assertEquals(0,bytes.last().toInt())
        assertThrows(IllegalArgumentException::class.java){
            RandomAccessFile(wave,"r").use{NexusSoundWaveContainer.verify(it,3,1,null,old)}
        }
        RandomAccessFile(wave,"rw").use{
            it.seek(53);it.write(15)
            assertThrows(IllegalArgumentException::class.java){NexusSoundWaveContainer.verify(it,3,1,1,old)}
        }
    }

    @Test fun unchangedVoiceIsNotAnEditJustBecauseOneContainerHasARealPad(){
        val old=folder.newFile().also{it.writeBytes(header()+source)}
        val next=folder.newFile().also{it.writeBytes(NexusSoundWaveContainer.expectedHeader(header(),1)+source+byteArrayOf(0))}
        RandomAccessFile(old,"r").use{NexusSoundWaveContainer.verify(it,3,1,null,header())}
        assertFalse(NexusVoicePhraseAudio.differs(old,44,next,44,9){})
        RandomAccessFile(next,"rw").use{it.seek(52);it.write(65)}
        assertTrue(NexusVoicePhraseAudio.differs(old,44,next,44,9){})
    }

    @Test fun interruptionAfterUpdatingOnlyTheHeaderKeepsTheLegacyPrefixUsable(){
        val legacy=header()
        val aligned=NexusSoundWaveContainer.expectedHeader(legacy,1)
        val work=folder.newFile().also{it.writeBytes(legacy+source.copyOf(5))}
        RandomAccessFile(work,"rw").use{file->
            assertThrows(IllegalStateException::class.java){
                NexusVoicePhraseAudio.resumeHeader(file,aligned,legacy){error("Cancelled before header write")}
            }
            assertArrayEquals(legacy+source.copyOf(5),work.readBytes())
            NexusVoicePhraseAudio.resumeHeader(file,aligned,legacy){}
            assertArrayEquals(aligned+source.copyOf(5),work.readBytes())
            NexusVoicePhraseAudio.resumeHeader(file,aligned,legacy){fail("Reopening the written header should not write again")}
            file.seek(20);file.write(0)
            assertThrows(IllegalArgumentException::class.java){NexusVoicePhraseAudio.resumeHeader(file,aligned,legacy){}}
        }
    }

    @Test fun E04CueUsesVoiceSampleCountNotItsPhysicalRiFFPad(){
        val voice=E04Sound("E06","11111111-1111-4111-8111-111111111111","output-0.wav",
            "a".repeat(64),54L,"22222222-2222-4222-8222-222222222222","b".repeat(64),"c".repeat(64),
            24000,1,3)
        val cue=E04Cue(voice,0)
        val placement=cue.place(1,24,24000)
        assertEquals(3L,placement.until-placement.first)
        assertEquals(54L,E04Sound.read(voice.json()).bytes)
    }
}
