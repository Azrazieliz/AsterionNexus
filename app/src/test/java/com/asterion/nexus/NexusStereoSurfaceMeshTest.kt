package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusStereoSurfaceMeshTest {
    @get:Rule val folder=TemporaryFolder()

    // Two accepted native triangles per rectified region. The caller supplies
    // positions for seam observations independently, as overlapping crops do.
    private fun region(vararg positions:List<Double>)=JSONObject()
        .put("points",JSONArray(positions.map{JSONArray(it+listOf(.5,.5,.95))}))
        .put("faces",JSONArray("[[0,1,2],[1,3,2]]"))
    private fun xyz(x:Double,y:Double,z:Double=-2.0)=listOf(x,y,z)

    @Test fun glbAccessorDescribesOnlyBytesEmittedAfterHorizontalAndVerticalWelds(){
        val mesh=NexusStereoSurface.Mesh(3,3,folder.root.canonicalFile)
        RandomAccessFile(mesh.points,"rw").use{p->
            DataOutputStream(mesh.faces.outputStream()).use{f->
                mesh.append(region(xyz(-1.0,0.0),xyz(3.0,0.0),xyz(-1.0,1.0),xyz(3.0,1.0)),0,0,2,2,p,f)
                mesh.append(region(xyz(3.00001,-.0000004,-2.000004),xyz(2.0,0.0),
                    xyz(3.00001,1.0,-1.999996),xyz(2.0,1.0)),1,0,2,2,p,f)
                mesh.append(region(xyz(-1.000004,1.0),xyz(3.0,1.0),
                    xyz(-1.0,2.0),xyz(3.0,2.0)),0,1,2,2,p,f)
                mesh.append(region(xyz(3.0,1.0),xyz(2.0,1.0),
                    xyz(3.00001,2.00001),xyz(2.0,2.0)),1,1,2,2,p,f)
            }
        }
        val binary=ByteBuffer.wrap(mesh.points.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val index=ByteBuffer.wrap(mesh.faces.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val document=JSONObject(mesh.glbDocument(3L,JSONObject()).toString(Charsets.UTF_8))
        val accessor=document.getJSONArray("accessors").getJSONObject(0)
        assertEquals(9,accessor.getInt("count"))
        assertEquals(9*20,binary.capacity())
        assertEquals(24,index.capacity()/4)
        assertEquals(listOf(0,1,2,1,3,2,1,4,3,4,5,3,2,3,6,3,7,6,3,5,7,5,8,7),
            List(index.capacity()/4){index.int})
        val stored=List(accessor.getInt("count")){vertex->List(3){axis->binary.getFloat(20*vertex+4*axis)}}
        val lo=List(3){axis->stored.minOf{it[axis]}}
        val hi=List(3){axis->stored.maxOf{it[axis]}}
        assertEquals(listOf(-1f, 0f, -2f),lo)
        assertEquals(listOf(3f, 2f, -2f),hi)
        assertEquals(lo,List(3){accessor.getJSONArray("min").getDouble(it).toFloat()})
        assertEquals(hi,List(3){accessor.getJSONArray("max").getDouble(it).toFloat()})
    }

    @Test fun coordinateMismatchStillRefusesToWeld(){
        val mesh=NexusStereoSurface.Mesh(3,2,folder.root.canonicalFile)
        RandomAccessFile(mesh.points,"rw").use{p->
            DataOutputStream(mesh.faces.outputStream()).use{f->
                mesh.append(region(xyz(-1.0,0.0),xyz(3.0,0.0),xyz(-1.0,1.0),xyz(3.0,1.0)),0,0,2,2,p,f)
                val before=mesh.points.readBytes()
                val incompatible=region(xyz(3.01,0.0),xyz(2.0,0.0),xyz(3.0,1.0),xyz(2.0,1.0))
                val error=assertThrows(IllegalArgumentException::class.java){mesh.append(incompatible,1,0,2,2,p,f)}
                assertEquals("Conflicting stereo depth at region boundary",error.message)
                assertArrayEquals(before,mesh.points.readBytes())
            }
        }
    }
}
