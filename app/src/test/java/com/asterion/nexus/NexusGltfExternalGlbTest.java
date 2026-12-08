package com.asterion.nexus;

import org.junit.Test;
import org.json.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class NexusGltfExternalGlbTest {
    @Test public void externalGlbBufferIsJoinedToRealEmbeddedBuffer()throws Exception{
        byte[] raw=("{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"byteLength\":4},{\"uri\":\"mesh.bin\",\"byteLength\":4}],\"bufferViews\":[{\"buffer\":0,\"byteLength\":4},{\"buffer\":1,\"byteLength\":4}]}").getBytes(StandardCharsets.UTF_8);
        int n=(raw.length+3)&~3;
        ByteBuffer b=ByteBuffer.allocate(12+8+n+8+4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46546c67).putInt(2).putInt(b.capacity()).putInt(n).putInt(0x4e4f534a).put(raw);
        for(int i=raw.length;i<n;i++)b.put((byte)32);
        b.putInt(4).putInt(0x004e4942).putInt(0x12345678);
        byte[] output=NexusGltfEmbedded.asGlb(b.array(),name->{assertEquals("mesh.bin",name);return new byte[]{1,2,3,4};});
        NexusGltfAdmission.verify(output);
        ByteBuffer result=ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN);
        result.position(12);int len=result.getInt();result.getInt();
        byte[] json=new byte[len];result.get(json);
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        assertEquals(4,root.getJSONArray("bufferViews").getJSONObject(1).getInt("byteOffset"));
        assertEquals(8,result.getInt());assertEquals(0x004e4942,result.getInt());
        assertEquals(0x12345678,result.getInt());assertEquals(0x04030201,result.getInt());
    }
}
