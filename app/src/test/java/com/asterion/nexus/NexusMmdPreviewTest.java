package com.asterion.nexus;
import org.junit.Test;
import org.json.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.Assert.*;
public class NexusMmdPreviewTest {
    private static byte[] pmd(int lastIndex,int materialCount){
        ByteBuffer b=ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'P','m','d'}).putFloat(1);
        b.position(b.position()+20+256);
        b.putInt(3);
        float[][] positions={{0,0,1},{1,0,2},{0,1,3}};
        for(float[] p:positions){for(float f:p)b.putFloat(f);b.putFloat(0).putFloat(0).putFloat(1).putFloat(0).putFloat(0);b.putShort((short)0).putShort((short)1).put((byte)75).put((byte)0);}
        b.putInt(3).putShort((short)0).putShort((short)1).putShort((short)lastIndex);
        b.putInt(1).putFloat(.8f).putFloat(.3f).putFloat(.1f).putFloat(1);
        b.position(b.position()+28);b.put((byte)0).put((byte)0).putInt(materialCount);b.position(b.position()+20);
        b.putShort((short)2);
        for(int i=0;i<2;i++){
            byte[] name=("bone"+i).getBytes(StandardCharsets.US_ASCII);int end=b.position()+20;b.put(name);b.position(end);
            b.putShort((short)(i==0?65535:0)).putShort((short)0).put((byte)0).putShort((short)0);
            b.putFloat(0).putFloat(i).putFloat(0);
        }
        b.putShort((short)0); // IK
        b.putShort((short)2); // base and vertex morph
        int end=b.position()+20;b.put("base".getBytes(StandardCharsets.US_ASCII));b.position(end);
        b.putInt(1).put((byte)0).putInt(2).putFloat(0).putFloat(1).putFloat(3);
        end=b.position()+20;b.put("smile".getBytes(StandardCharsets.US_ASCII));b.position(end);
        b.putInt(1).put((byte)3).putInt(0).putFloat(.25f).putFloat(.5f).putFloat(.75f);
        return Arrays.copyOf(b.array(),b.position());
    }
    @Test public void actualGeometryAndMaterialArePreservedInTransientGlb()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmd(2,3),null);
        NexusGltfAdmission.verify(result);
        ByteBuffer b=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);b.position(12);int length=b.getInt();b.getInt();
        byte[] json=new byte[length];b.get(json);
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        assertEquals(.8,root.getJSONArray("materials").getJSONObject(0).getJSONObject("pbrMetallicRoughness").getJSONArray("baseColorFactor").getDouble(0),.0001);
        b.getInt();b.getInt();int start=b.position();
        assertEquals(-1f,b.getFloat(start+8),0f); // handedness
        assertEquals(0,b.getInt(start+96));assertEquals(2,b.getInt(start+100));assertEquals(1,b.getInt(start+104));
        JSONObject mesh=root.getJSONArray("meshes").getJSONObject(0);
        JSONObject primitive=mesh.getJSONArray("primitives").getJSONObject(0);
        assertTrue(primitive.getJSONObject("attributes").has("JOINTS_0"));
        assertTrue(primitive.getJSONObject("attributes").has("WEIGHTS_0"));
        assertEquals(2,root.getJSONArray("skins").getJSONObject(0).getJSONArray("joints").length());
        assertEquals(1,root.getJSONArray("nodes").getJSONObject(1).getJSONArray("children").length());
        assertEquals("smile",mesh.getJSONObject("extras").getJSONArray("targetNames").getString(0));
        JSONObject sparse=root.getJSONArray("accessors").getJSONObject(primitive.getJSONArray("targets").getJSONObject(0).getInt("POSITION")).getJSONObject("sparse");
        JSONArray views=root.getJSONArray("bufferViews");
        int io=views.getJSONObject(sparse.getJSONObject("indices").getInt("bufferView")).getInt("byteOffset");
        int vo=views.getJSONObject(sparse.getJSONObject("values").getInt("bufferView")).getInt("byteOffset");
        assertEquals(2,b.getInt(start+io));assertEquals(.25f,b.getFloat(start+vo),0);
        assertEquals(.5f,b.getFloat(start+vo+4),0);assertEquals(-.75f,b.getFloat(start+vo+8),0);
        assertTrue(NexusMmdPreview.features(ByteBuffer.wrap(result)).getBoolean("linearSkin"));
    }
    @Test public void rejectsBadIndicesAndIncompleteMaterialSpans()throws Exception{
        for(byte[] malformed:new byte[][]{pmd(3,3),pmd(2,0)}){
            try{NexusMmdPreview.asGlb(malformed,null);fail("Malformed source admitted");}catch(java.io.IOException expected){}
        }
    }
}
