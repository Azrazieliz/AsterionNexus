package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** Sparse fixture keeps disk allocation tiny while exercising genuine
 * unsigned file and accessor offsets beyond the JVM ByteBuffer range. */
class NexusGeometryPagedObservationTest {
    private fun fixture(file:File,bad:Boolean=false){
        val offset=0x80000000L
        val extent=offset+48
        val json="""{"asset":{"version":"2.0"},"buffers":[{"byteLength":$extent}],"bufferViews":[{"buffer":0,"byteOffset":$offset,"byteLength":36},{"buffer":0,"byteOffset":${offset+36},"byteLength":12}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5125,"count":3,"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}""".toByteArray()
        val n=(json.size+3) and -4
        RandomAccessFile(file,"rw").use{r->
            fun word(x:Long)=r.writeInt(Integer.reverseBytes(x.toInt()))
            val total=28+n+extent;r.setLength(total)
            word(0x46546c67);word(2);word(total);word(n.toLong());word(0x4e4f534a);r.write(json);repeat(n-json.size){r.writeByte(32)}
            word(extent);word(0x004e4942);val start=r.filePointer
            r.seek(start+offset)
            for(v in floatArrayOf(0f,0f,0f,2f,0f,0f,0f,3f,0f))word(v.toRawBits().toLong())
            word(0);word(1);word(if(bad)3 else 2)
        }
    }
    @Test fun independentlyMeasuresTriangleAndWorldAreaBeyondSignedIntOffset(){
        val file=File.createTempFile("geometry-paged-",".glb")
        try{
            fixture(file)
            assertTrue(file.length()>Int.MAX_VALUE)
            RandomAccessFile(file,"r").use{input->
                val observed=NexusGeometryTrialObservation.inspect(input,{},file.length(),1024L*1024,assemblyReadback=true)
                assertEquals(3L,observed.getLong("vertices"));assertEquals(1L,observed.getLong("measuredTriangles"))
                assertEquals(3.0,observed.getDouble("localSurfaceArea"),1e-8)
                assertEquals(3.0,observed.getJSONObject("assemblyReadback").getDouble("worldSurfaceArea"),1e-8)
                assertEquals(0L,observed.getJSONObject("assemblyReadback").getLong("unmeasuredTriangles"))
                assertFalse(observed.getBoolean("artisticAcceptance"))
            }
        }finally{file.delete()}
    }
    @Test fun invalidIndexBeyondSignedIntOffsetStillFailsStructuralAdmission(){
        val file=File.createTempFile("geometry-paged-invalid-",".glb")
        try{
            fixture(file,true)
            try{
                RandomAccessFile(file,"r").use{NexusGeometryTrialObservation.inspect(it,{},file.length(),1024L*1024)}
                fail("Invalid triangle index must not qualify")
            }catch(expected:java.io.IOException){assertTrue(expected.message.orEmpty().contains("triangle index"))}
        }finally{file.delete()}
    }
}
