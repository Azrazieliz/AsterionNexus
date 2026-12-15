package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;

public class NexusGltfAdmissionTest {
    private static byte[] glb(String json){
        byte[] raw=json.getBytes(StandardCharsets.UTF_8);
        int n=(raw.length+3)&~3;
        ByteBuffer b=ByteBuffer.allocate(12+8+n+8+4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46546c67).putInt(2).putInt(b.capacity());
        b.putInt(n).putInt(0x4e4f534a).put(raw);
        for(int i=raw.length;i<n;i++)b.put((byte)32);
        b.putInt(4).putInt(0x004e4942).putInt(0);
        return b.array();
    }
    private static final String BASE="{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"byteLength\":4}],\"bufferViews\":[{\"buffer\":0,\"byteLength\":4}]";
    @Test public void acceptsEmbeddedResourcesAndAnimationMetadata()throws Exception{
        NexusGltfAdmission.verify(glb(BASE+",\"images\":[{\"bufferView\":0,\"mimeType\":\"image/png\"}],\"animations\":[]}"));
    }
    @Test public void rejectsExternalImage(){
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(BASE+",\"images\":[{\"uri\":\"https://example.com/image.png\"}]}")));
    }
    @Test public void rejectsOutOfBoundsView(){
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(BASE.replace("\"buffer\":0,\"byteLength\":4","\"buffer\":0,\"byteOffset\":3,\"byteLength\":4")+"}")));
    }
    @Test public void rejectsTruncatedContainer(){
        byte[] valid=glb(BASE+"}");
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(java.util.Arrays.copyOf(valid,valid.length-1)));
    }
    @Test public void rejectsAccessorOverrunAndInvalidHierarchy(){
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(BASE+
            ",\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":2,\"type\":\"SCALAR\"}]}")));
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(BASE+
            ",\"nodes\":[{\"children\":[1]},{\"children\":[0]}]}")));
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(BASE+
            ",\"nodes\":[{\"children\":[2]},{\"children\":[2]},{}]}")));
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(BASE+
            ",\"images\":[{\"bufferView\":9,\"mimeType\":\"image/png\"}]}")));
    }
    @Test public void acceptsBoundedAccessorAndForest()throws Exception{
        NexusGltfAdmission.verify(glb(BASE+
            ",\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":1,\"type\":\"SCALAR\"}],\"nodes\":[{\"children\":[1]},{}],\"scenes\":[{\"nodes\":[0]}],\"scene\":0}"));
    }
    @Test public void rejectsActualIndexBeyondVertexCount()throws Exception{
        String model=BASE+",\"accessors\":[{\"componentType\":5126,\"count\":1,\"type\":\"VEC3\"},"+
            "{\"bufferView\":0,\"componentType\":5121,\"count\":1,\"type\":\"SCALAR\"}],"+
            "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0},\"indices\":1}]}]}";
        byte[] valid=glb(model);NexusGltfAdmission.verify(valid);
        valid[valid.length-4]=1;
        assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(valid));
    }
    @Test public void multipleInfluenceSetsArePreservedAndCannotBeMismatched()throws Exception{
        String model=BASE+",\"accessors\":[{\"componentType\":5126,\"count\":3,\"type\":\"VEC3\"},"+
            "{\"componentType\":5123,\"count\":3,\"type\":\"VEC4\"},"+
            "{\"componentType\":5126,\"count\":3,\"type\":\"VEC4\"}],"+
            "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"JOINTS_0\":1,\"WEIGHTS_0\":2,"+
            "\"JOINTS_1\":1,\"WEIGHTS_1\":2}}]}]}";
        byte[] bytes=glb(model);
        NexusGltfAdmission.Document document=NexusGltfAdmission.inspect(bytes);
        assertEquals(4,document.length());
        assertEquals(bytes.length-4,document.offset());
        for(String invalid:new String[]{model.replace("WEIGHTS_1","WEIGHTS_2"),model.replace("JOINTS_1","JOINTS_9"),
            model.replace("JOINTS_1\":1","JOINTS_1\":2"),model.replace("WEIGHTS_1\":2","WEIGHTS_1\":1")})
            assertThrows(java.io.IOException.class,()->NexusGltfAdmission.verify(glb(invalid)));
    }
}
