package com.asterion.nexus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Structural GLB fixture; the image range is inert, never decoded or submitted to a renderer. */
public class NexusPivotStudyTest {
    private static JSONArray array(Object... values){return new JSONArray(Arrays.asList(values));}
    private static byte[] fivePivots()throws Exception{
        ByteBuffer binary=ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        JSONArray views=new JSONArray(),access=new JSONArray();
        int[] counts={3,3,3,3,3,3,3,3,5};
        int[] types={5126,5126,5126,5123,5126,5123,5126,5125,5126};
        String[] shapes={"VEC3","VEC3","VEC2","VEC4","VEC4","VEC4","VEC4","SCALAR","MAT4"};
        for(int i=0;i<10;i++){
            int start=binary.position();
            switch(i){
                case 0->{for(float f:new float[]{3,0,0, 2,2,0, 1,0,0})binary.putFloat(f);}
                case 1->{for(int j=0;j<3;j++)binary.putFloat(0).putFloat(0).putFloat(1);}
                case 2->{for(int j=0;j<3;j++)binary.putFloat(0).putFloat(0);}
                case 3->{for(int j=0;j<3;j++)for(int k=0;k<4;k++)binary.putShort((short)k);}
                case 4->{for(int j=0;j<3;j++)binary.putFloat(j*.5f).putFloat(0).putFloat(0).putFloat(0);}
                case 5->{for(int j=0;j<3;j++)binary.putShort((short)4).putShort((short)0).putShort((short)0).putShort((short)0);}
                case 6->{for(int j=0;j<3;j++)binary.putFloat(1-j*.5f).putFloat(0).putFloat(0).putFloat(0);}
                case 7->{binary.putInt(0).putInt(1).putInt(2);}
                case 8->{for(int j=0;j<5;j++)for(int k=0;k<16;k++)
                    binary.putFloat(k%5==0?1:k==12&&j>=3?2-j:0);}
                case 9->binary.putInt(0);
            }
            views.put(new JSONObject().put("buffer",0).put("byteOffset",start).put("byteLength",binary.position()-start));
            if(i<9)access.put(new JSONObject().put("bufferView",i).put("count",counts[i]).put("componentType",types[i]).put("type",shapes[i]));
        }
        access.getJSONObject(0).put("min",array(1,0,0)).put("max",array(3,2,0));
        JSONArray nodes=array(new JSONObject().put("mesh",0).put("skin",0).put("name","Learned surface"));
        for(int j=0;j<5;j++){
            JSONObject node=new JSONObject().put("name","pivot-"+j).put("translation",array(j>=3?1:0,0,0))
                .put("rotation",array(0,0,0,1)).put("scale",array(1,1,1));
            if(j<4)node.put("children",array(j+2));
            nodes.put(node);
        }
        JSONObject attributes=new JSONObject().put("POSITION",0).put("NORMAL",1).put("TEXCOORD_0",2)
            .put("JOINTS_0",3).put("WEIGHTS_0",4).put("JOINTS_1",5).put("WEIGHTS_1",6);
        JSONObject primitive=new JSONObject().put("attributes",attributes).put("indices",7).put("mode",4).put("material",0);
        JSONObject root=new JSONObject().put("asset",new JSONObject().put("version","2.0").put("generator","Asterion native owned output"))
            .put("nodes",nodes).put("scene",0).put("scenes",array(new JSONObject().put("nodes",array(0,1))))
            .put("meshes",array(new JSONObject().put("name","Learned surface").put("primitives",array(primitive))))
            .put("skins",array(new JSONObject().put("joints",array(1,2,3,4,5)).put("inverseBindMatrices",8)))
            .put("images",array(new JSONObject().put("bufferView",9).put("mimeType","image/png")))
            .put("textures",array(new JSONObject().put("source",0).put("sampler",0)))
            .put("samplers",array(new JSONObject()))
            .put("materials",array(new JSONObject().put("name","Learned UV material")
                .put("pbrMetallicRoughness",new JSONObject().put("baseColorTexture",new JSONObject().put("index",0)))))
            .put("accessors",access).put("bufferViews",views).put("buffers",array(new JSONObject().put("byteLength",binary.position())));
        byte[] raw=root.toString().getBytes(StandardCharsets.UTF_8);
        int n=(raw.length+3)&~3;
        ByteBuffer glb=ByteBuffer.allocate(28+n+binary.position()).order(ByteOrder.LITTLE_ENDIAN);
        glb.putInt(0x46546c67).putInt(2).putInt(glb.capacity()).putInt(n).putInt(0x4e4f534a).put(raw);
        while(glb.position()<20+n)glb.put((byte)32);
        glb.putInt(binary.position()).putInt(0x004e4942).put(binary.array(),0,binary.position());
        return glb.array();
    }
    @Test public void allSetsAndHierarchyContributeWithoutChangingTheSource()throws Exception{
        byte[] bytes=fivePivots(),before=bytes.clone();
        NexusGltfAdmission.Document doc=NexusGltfAdmission.inspect(bytes);
        NexusPivotStudy.Projection study=NexusPivotStudy.project(doc,bytes,new NexusPivotStudy.Turn(3,0,0,90));
        assertEquals(2,study.rig().sets());
        assertEquals(2,study.rig().affected()[4]);
        assertEquals(1.5,study.rig().strength()[4],1e-6);
        ByteBuffer rendering=study.display();
        NexusGltfAdmission.Document output=NexusGltfAdmission.inspect(rendering);
        assertFalse(output.json().has("skins"));
        assertEquals(1,rendering.getFloat(output.offset()),1e-6);
        assertEquals(2,rendering.getFloat(output.offset()+4),1e-6);
        assertEquals(.5,rendering.getFloat(output.offset()+12),1e-6);
        assertEquals(1.5,rendering.getFloat(output.offset()+16),1e-6);
        assertEquals(1,rendering.getFloat(output.offset()+24),1e-6);
        assertEquals(.5,output.json().getJSONArray("accessors").getJSONObject(0).getJSONArray("min").getDouble(0),1e-6);
        NexusPivotStudy.Projection rest=NexusPivotStudy.project(doc,bytes,null);
        int offset=NexusGltfAdmission.inspect(rest.display()).offset();
        assertEquals(3,rest.display().getFloat(offset),0);
        assertArrayEquals(before,bytes);
    }
    @Test public void turningThroughOpposingWeightsUsesTheActualPosedFaceNormal()throws Exception{
        byte[] source=fivePivots(),unchanged=source.clone();
        var doc=NexusGltfAdmission.inspect(source);
        var posed=NexusPivotStudy.project(doc,source,new NexusPivotStudy.Turn(3,0,180,0));
        ByteBuffer display=posed.display();
        var result=NexusGltfAdmission.inspect(display);
        int start=result.offset();
        // Noncollapsed world-space triangle (-1,0) -> (1,2) -> (1,0).
        // The middle vertex has equal rest and turned normals which cancel.
        assertEquals(-1,display.getFloat(start),0);
        assertEquals(1,display.getFloat(start+12),0);
        assertEquals(2,display.getFloat(start+16),0);
        assertEquals(1,display.getFloat(start+24),0);
        assertEquals(0,display.getFloat(start+36+12),0);
        assertEquals(0,display.getFloat(start+36+16),0);
        assertEquals(-1,display.getFloat(start+36+20),0);
        // Existing nonsingular transformed normals and all weights stay exact.
        assertEquals(-1,display.getFloat(start+36+8),0);
        assertEquals(1,display.getFloat(start+36+32),0);
        assertEquals(2,posed.rig().sets());
        assertArrayEquals(unchanged,source);
    }
    @Test public void aGenuinelyCollapsedFaceCannotInventAMissingNormal()throws Exception{
        byte[] source=fivePivots();
        var doc=NexusGltfAdmission.inspect(source);
        var failure=assertThrows(IOException.class,
            ()->NexusPivotStudy.project(doc,source,new NexusPivotStudy.Turn(3,180,0,0)));
        assertEquals("The pose has no consistent incident surface normal",failure.getMessage());
    }

    @Test public void noHiddenWeightOrBindChangeIsIgnored()throws Exception{
        byte[] bytes=fivePivots();
        NexusGltfAdmission.Document doc=NexusGltfAdmission.inspect(bytes);
        JSONArray views=doc.json().getJSONArray("bufferViews");
        for(int[] choice:new int[][]{{6,0},{6,4},{8,64*4+12*4}}){
            byte[] changed=bytes.clone();
            int offset=doc.offset()+views.getJSONObject(choice[0]).getInt("byteOffset")+choice[1];
            ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN).putFloat(offset,.25f);
            assertThrows(IOException.class,()->NexusPivotStudy.project(NexusGltfAdmission.inspect(changed),changed,null));
        }
        assertThrows(IOException.class,()->NexusPivotStudy.project(doc,bytes,new NexusPivotStudy.Turn(5,0,0,30)));
    }
}
