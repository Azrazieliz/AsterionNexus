package com.asterion.nexus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
class NexusLearningCapsuleCompressionTest {
    private val pass="exact-learning-checkpoint".toCharArray()
    private fun encode(raw:ByteArray,version:Int=2)=ByteArrayOutputStream().also{sink->
        NexusLearningCapsule.encryptChecked(sink,pass,{},version){it.write(raw)}
    }.toByteArray()
    private fun decode(bytes:ByteArray)=NexusLearningCapsule.decryptChecked(ByteArrayInputStream(bytes),pass,{}){it.readBytes()}
    @Test fun exactCompressedAndLegacyFramesReopenIncludingRandomTail(){
        val raw=ByteArray(2*1024*1024+117)
        val random=ByteArray(65536);java.util.Random(13).nextBytes(random);random.copyInto(raw,raw.size-random.size)
        val old=encode(raw,1);val compact=encode(raw)
        assertArrayEquals(raw,decode(compact));assertArrayEquals(raw,decode(old))
        assertTrue(compact.size<old.size/8)
        println("Exact raw ${raw.size}, legacy ${old.size}, compressed ${compact.size}; no precision change")
    }
    @Test fun denseNumericalBytePlanesCompressWithoutChangingAnyMantissa(){
        val random=java.util.Random(31)
        val bytes=java.nio.ByteBuffer.allocate(512*1024+3).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        repeat(65536){bytes.putDouble(random.nextGaussian()*0.00025)};bytes.put(7);bytes.put(9);bytes.put(11)
        val raw=bytes.array();val plain=encode(raw,2);val shuffled=encode(raw,3)
        assertArrayEquals(raw,decode(shuffled));assertArrayEquals(raw,decode(plain))
        assertTrue(shuffled.size<plain.size)
        println("Dense numeric ${raw.size}, contiguous ${plain.size}, reversible planes ${shuffled.size}")
    }
    @Test fun authenticatedEncodedExtentAndTerminatorCannotBeChanged(){
        val raw=ByteArray(80000){(it%113).toByte()};val encoded=encode(raw)
        val header="ASTERION-LEARNING-CAPSULE\u0000".toByteArray(Charsets.US_ASCII).size+12+16+8
        val changed=encoded.copyOf();changed[header+7]=(changed[header+7].toInt() xor 1).toByte()
        assertThrows(Exception::class.java){decode(changed)}
        assertThrows(Exception::class.java){decode(encoded.copyOf(encoded.size-1))}
        assertArrayEquals(raw,decode(encoded))
    }
    @Test fun cancellationReachesActualCryptoFrameBoundariesWithoutAcceptingPartialOutput(){
        val raw=ByteArray(200000){it.toByte()}
        val sink=ByteArrayOutputStream()
        var checks=0
        assertThrows(java.util.concurrent.CancellationException::class.java){
            NexusLearningCapsule.encryptChecked(sink,pass,{
                if(++checks>=5)throw java.util.concurrent.CancellationException()
            }){it.write(raw)}
        }
        assertThrows(Exception::class.java){decode(sink.toByteArray())}
        val stop=encode(raw)
        var reads=0
        assertThrows(java.util.concurrent.CancellationException::class.java){
            NexusLearningCapsule.decryptChecked(ByteArrayInputStream(stop),pass,{
                if(++reads>=5)throw java.util.concurrent.CancellationException()
            }){it.readBytes()}
        }
    }
}
