package com.asterion.nexus

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class NexusResultSamplesTest {
    private fun sample(bytes:ByteArray,check:(File)->Unit){
        val file=File.createTempFile("nexus-sample-","-media")
        try{file.writeBytes(bytes);check(file)}
        finally{file.delete()}
    }

    @Test fun stereoPeaksUseBothChannelsAndLastFrameWithoutClippingNegativeMinimum(){
        val header=NexusArrangement.header(2,48000,2)
        val frames=byteArrayOf(0,0,0,0,0,-128,0,0,64,0,0,0)
        sample(header+frames){file->
            val result=NexusResultSamples.wave(file){}
            assertArrayEquals(floatArrayOf(1f,.5f),result.peaks,0f)
            assertEquals(2.0/48000,result.seconds,0.0000001)
            assertEquals(24,result.bits)
        }
        sample(header+frames.dropLast(1).toByteArray()){file->
            assertThrows(IllegalArgumentException::class.java){NexusResultSamples.wave(file){}}
        }
        sample(header+frames){file->
            assertThrows(InterruptedException::class.java){NexusResultSamples.wave(file){throw InterruptedException()}}
        }
    }

    private fun triangle(index:Int):ByteArray{
        val body="""{"asset":{"version":"2.0"},"buffers":[{"byteLength":54}],
          "bufferViews":[{"buffer":0,"byteLength":48,"byteStride":16},{"buffer":0,"byteLength":6,"byteOffset":48}],
          "accessors":[{"bufferView":0,"componentType":5126,"type":"VEC3","count":3},
          {"bufferView":1,"componentType":5123,"type":"SCALAR","count":3}],
          "meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}]}"""
        val json=body.padEnd((body.length+3)/4*4).toByteArray()
        return ByteBuffer.allocate(28+json.size+56).order(ByteOrder.LITTLE_ENDIAN).apply{
            putInt(0x46546c67);putInt(2);putInt(capacity())
            putInt(json.size);putInt(0x4e4f534a);put(json)
            putInt(56);putInt(0x004e4942)
            for(i in 0..2){
                putFloat(if(i==1)1f else 0f);putFloat(if(i==2)1f else 0f);putFloat(0f);putFloat(999f)
            }
            putShort(1);putShort(0);putShort(index.toShort());putShort(0)
        }.array()
    }
    @Test fun interleavedTriangleUsesBoundedViewAndRealIndexOrder(){
        sample(triangle(2)){file->
            val mesh=NexusResultSamples.mesh(file){}
            assertEquals(1,mesh.triangles)
            assertArrayEquals(floatArrayOf(.5f,-.5f,0f,-.5f,-.5f,0f,-.5f,.5f,0f),mesh.points,0f)
        }
        sample(triangle(3)){file->
            assertThrows(IllegalArgumentException::class.java){NexusResultSamples.mesh(file){}}
        }
    }
}
