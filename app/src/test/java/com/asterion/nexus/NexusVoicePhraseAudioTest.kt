package com.asterion.nexus

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.security.MessageDigest

class NexusVoicePhraseAudioTest {
    @get:Rule val folder=TemporaryFolder()
    private val pcm=byteArrayOf(0,0,0, 0,0,0, 1,0,0, 0,-1,-1, 0,0,-128, -1,-1,127)
    private val words=JSONArray("[1,-256,-8388608,8388607]")
    private val block=ByteArray(7) // exercise multiple uneven boundary writes
    private val start=50L
    private val end=start+pcm.size
    private val sha=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(pcm))
    private fun prefix()=ByteArray(start.toInt()){(it*19).toByte()}

    @Test fun longSilenceIsWrittenAndHashedAsActualPcmWithoutLeakingPriorBuffer(){
        RandomAccessFile(folder.newFile(),"rw").use{wave->
            val silence=120000L
            val expected=ByteArray(Math.toIntExact(silence*3))+pcm.copyOfRange(6,pcm.size)
            val end=start+expected.size
            val working=ByteArray(8191){0x55}
            val digest=NexusVoicePhraseAudio.write(wave,start,end,silence,words,working){}
            assertEquals(NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(expected)),digest)
            wave.seek(start);assertArrayEquals(expected,ByteArray(expected.size).also(wave::readFully))
        }
    }

    @Test fun shorterPrivateTakeRecoversWithTheExactEarlierNativeBytes(){
        RandomAccessFile(folder.newFile(),"rw").use{wave->
            val old=prefix()
            wave.write(old);wave.write(pcm,0,7)
            assertNull(NexusVoicePhraseAudio.diskDigest(wave,start,end,block){})
            var authorized=false
            NexusVoicePhraseAudio.restore(wave,start,end,2,words,block,sha,{}){authorized=true}
            assertTrue(authorized)
            assertEquals(sha,NexusVoicePhraseAudio.diskDigest(wave,start,end,block){})
            wave.seek(0)
            assertArrayEquals(old+pcm,ByteArray(end.toInt()).also(wave::readFully))
        }
    }

    @Test fun mismatchingReplayOrRevokedApprovalNeverWritesAndAnExactRepairLeavesNextPhraseUntouched(){
        RandomAccessFile(folder.newFile(),"rw").use{wave->
            val bad=pcm.clone().apply{this[5]=12}
            val goodNext=byteArrayOf(22,33,44,55,66,77)
            val original=prefix()+bad+goodNext
            wave.write(original)
            assertNotEquals(sha,NexusVoicePhraseAudio.diskDigest(wave,start,end,block){})
            assertThrows(IllegalArgumentException::class.java){
                NexusVoicePhraseAudio.restore(wave,start,end,2,JSONArray("[0,-256,-8388608,8388607]"),block,sha,{}){
                    fail("Mismatching regeneration did not reach authorization")
                }
            }
            assertThrows(IllegalStateException::class.java){
                NexusVoicePhraseAudio.restore(wave,start,end,2,words,block,sha,{}){error("approval ended")}
            }
            wave.seek(0)
            assertArrayEquals(original,ByteArray(original.size).also(wave::readFully))
            NexusVoicePhraseAudio.restore(wave,start,end,2,words,block,sha,{}){}
            wave.seek(0)
            assertArrayEquals(prefix()+pcm+goodNext,ByteArray(original.size).also(wave::readFully))
        }
    }

    @Test fun cancellationDuringReplayValidationDoesNotAlterScratch(){
        RandomAccessFile(folder.newFile(),"rw").use{wave->
            val original=prefix()+byteArrayOf(4,5,6)
            wave.write(original)
            var checks=0
            assertThrows(IllegalStateException::class.java){
                NexusVoicePhraseAudio.restore(wave,start,end,2,words,block,sha,{
                    if(++checks==3)error("cancelled")
                }){fail("Cancelled work must not reach writing")}
            }
            wave.seek(0)
            assertArrayEquals(original,ByteArray(original.size).also(wave::readFully))
        }
    }
    @Test fun anInterruptedRestoreCanResumeFromTheUnchangedSeal(){
        RandomAccessFile(folder.newFile(),"rw").use{wave->
            val old=prefix()
            wave.write(old)
            var admitted=false
            var writeChecks=0
            assertThrows(IllegalStateException::class.java){
                NexusVoicePhraseAudio.restore(wave,start,end,2,words,block,sha,{
                    if(admitted&&++writeChecks==4)error("cancelled after first block")
                }){admitted=true}
            }
            assertEquals(start+6,wave.length())
            NexusVoicePhraseAudio.restore(wave,start,end,2,words,block,sha,{}){}
            wave.seek(0)
            assertArrayEquals(old+pcm,ByteArray(end.toInt()).also(wave::readFully))
        }
    }

}
