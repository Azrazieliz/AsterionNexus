package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;

public class NexusMeshTest {
    private static byte[] utf(String s){return s.getBytes(StandardCharsets.UTF_8);}
    @Test public void actualConcaveObjUsesEarClipping()throws Exception{
        NexusMesh mesh=NexusMesh.obj(utf("mtllib external.mtl\nv 0 0 0\nv 2 0 0\nv 2 2 0\nv 1 1 0\nv 0 2 0\nf -5 -4 -3 -2 -1\n"));
        assertEquals(3,mesh.triangles);
        assertTrue(mesh.externalMaterials);
        assertEquals(27,mesh.positions.length);
        double area=0;
        for(int i=0;i<mesh.positions.length;i+=9){
            float[] p=mesh.positions;
            area+=Math.abs((p[i+3]-p[i])*(p[i+7]-p[i+1])-(p[i+4]-p[i+1])*(p[i+6]-p[i]))/2;
        }
        assertEquals(3.0,area,1e-5);
    }
    @Test public void binaryStlActualTriangle()throws Exception{
        ByteBuffer b=ByteBuffer.allocate(134).order(ByteOrder.LITTLE_ENDIAN);
        b.position(80);b.putInt(1);
        for(float f:new float[]{0,0,1,0,0,0,1,0,0,0,1,0})b.putFloat(f);
        b.putShort((short)0);
        NexusMesh mesh=NexusMesh.stl(b.array());
        assertEquals(1,mesh.triangles);assertEquals(1f,mesh.normals[2],1e-6);
    }
    @Test public void asciiStlActualTriangle()throws Exception{
        NexusMesh mesh=NexusMesh.stl(utf("solid model\nfacet normal 0 0 1\nouter loop\nvertex 0 0 0\nvertex 1 0 0\nvertex 0 1 0\nendloop\nendfacet\nendsolid model\n"));
        assertEquals(1,mesh.triangles);
    }
    @Test public void invalidMeshesFailClosed()throws Exception{
        for(String obj:new String[]{"v 0 0 0\nf 1 2 3\n","v NaN 0 0\n","v 0 0 0\nv 1 1 0\nv 0 1 0\nv 1 0 0\nf 1 2 3 4\n"}){
            try{NexusMesh.obj(utf(obj));fail("Malformed mesh admitted");}catch(IOException expected){}
        }
    }
    @Test public void streamedGeometryRetainsSourceDimensionsAndMixedLineEndings()throws Exception{
        String obj="# accepted comment\rv -2 2 4\r\nv 4 2 4\nv -2 10 4\rf 1 2 3";
        NexusMesh mesh=NexusMesh.open(new ByteArrayInputStream(utf(obj)),"study.obj",null);
        assertEquals(6,mesh.width,1e-6);
        assertEquals(8,mesh.height,1e-6);
        assertEquals(0,mesh.depth,0);
        assertEquals(24,mesh.surfaceArea,1e-6);
        assertEquals(1,mesh.nondegenerateFaces);
        assertEquals(0,NexusMesh.previewBudget(128L<<20,121L<<20));
        assertTrue(NexusMesh.previewBudget(256L<<20,20L<<20)>NexusMesh.previewBudget(256L<<20,80L<<20));
    }
    @Test public void largeCommentsDoNotConsumeGeometryParsingWorkspace()throws Exception{
        String obj="#"+"a".repeat(1024*1024)+"\rv 0 0 0\r\nv 1 0 0 #"+"b".repeat(1024*1024)+"\nv 0 1 0\nf 1 2 3";
        NexusMesh mesh=NexusMesh.open(new ByteArrayInputStream(utf(obj)),"model.obj",null);
        assertEquals(1,mesh.triangles);
        assertEquals(.5,mesh.surfaceArea,1e-6);
        // Same production reader with a small supplied workspace: ignored
        // comments fit, while actual token-bearing syntax is still bounded.
        try(NexusMeshLines lines=new NexusMeshLines(new ByteArrayInputStream(utf(obj)),true,()->96L*64)){
            assertEquals("",lines.readLine());
            assertEquals("v 0 0 0",lines.readLine());
            assertEquals("v 1 0 0 ",lines.readLine());
        }
    }
    @Test public void actualSyntaxCannotExceedAvailableParsingWorkspace()throws Exception{
        InputStream huge=new InputStream(){
            int length;
            public int read(){
                if(++length>32768)throw new AssertionError("Read past actual parsing workspace and input buffer");
                return 'a';
            }
        };
        try(NexusMeshLines lines=new NexusMeshLines(huge,true,()->96L*64)){
            assertThrows(IOException.class,lines::readLine);
        }
    }
    @Test public void binaryStlPipeCanStartWithSolidButNotCarryTrailingData()throws Exception{
        ByteBuffer b=ByteBuffer.allocate(135).order(ByteOrder.LITTLE_ENDIAN);
        b.put(utf("solid embedded"));
        b.position(80);b.putInt(1);
        for(float f:new float[]{0,0,1,0,0,0,1,0,0,0,1,0})b.putFloat(f);
        b.putShort((short)0);
        assertEquals(1,NexusMesh.open(new ByteArrayInputStream(b.array(),0,134),"x.stl",null).triangles);
        for(int size:new int[]{133,135})try{
            NexusMesh.open(new ByteArrayInputStream(b.array(),0,size),"x.stl",null);
            fail("Accepted changed binary STL size");
        }catch(IOException expected){}
    }
}
