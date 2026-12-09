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
    private static byte[] vmd(){
        ByteBuffer b=ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        b.put("Vocaloid Motion Data 0002".getBytes(StandardCharsets.US_ASCII));b.position(30);
        b.put("fixture".getBytes(StandardCharsets.US_ASCII));b.position(50);b.putInt(2);
        for(int frame:new int[]{0,30}){
            int end=b.position()+15;b.put("bone1".getBytes(StandardCharsets.US_ASCII));b.position(end);
            b.putInt(frame).putFloat(frame==0?0:2).putFloat(0).putFloat(frame==0?0:1);
            b.putFloat(0).putFloat(0).putFloat(0).putFloat(1);
            byte[] curves=new byte[64];for(int i=0;i<4;i++){curves[i]=20;curves[i+4]=20;curves[i+8]=107;curves[i+12]=107;}
            b.put(curves);
        }
        b.putInt(2);
        for(int frame:new int[]{0,30}){
            int end=b.position()+15;b.put("smile".getBytes(StandardCharsets.US_ASCII));b.position(end);
            b.putInt(frame).putFloat(frame==0?0:1);
        }
        b.putInt(0).putInt(0).putInt(0).putInt(0);
        return Arrays.copyOf(b.array(),b.position());
    }
    @Test public void selectedMotionProducesActualBoneAndMorphTracks()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmd(2,3),null,vmd());
        NexusGltfAdmission.verify(result);
        ByteBuffer b=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);b.position(12);int length=b.getInt();b.getInt();
        byte[] json=new byte[length];b.get(json);b.getInt();b.getInt();int start=b.position();
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        JSONObject animation=root.getJSONArray("animations").getJSONObject(0);
        assertEquals(3,animation.getJSONArray("channels").length());
        JSONObject info=NexusMmdPreview.features(ByteBuffer.wrap(result)).getJSONObject("motion");
        assertEquals(1,info.getInt("boneTracks"));assertEquals(1,info.getInt("vertexMorphTracks"));
        JSONArray access=root.getJSONArray("accessors"),views=root.getJSONArray("bufferViews");
        JSONObject output=access.getJSONObject(animation.getJSONArray("samplers").getJSONObject(0).getInt("output"));
        int offset=views.getJSONObject(output.getInt("bufferView")).getInt("byteOffset");
        assertEquals(31,output.getInt("count"));
        assertEquals(1f,b.getFloat(start+offset+15*12),.0001f);
        assertEquals(1f,b.getFloat(start+offset+15*12+4),.0001f);
        assertEquals(-.5f,b.getFloat(start+offset+15*12+8),.0001f);
    }
    private static void text(ByteBuffer b,String s){
        byte[] value=s.getBytes(StandardCharsets.UTF_8);b.putInt(value.length).put(value);
    }
    private static void morph(ByteBuffer b,String name,int type,int count){
        text(b,name);text(b,"");b.put((byte)1).put((byte)type).putInt(count);
    }
    private static byte[] pmxGroups(int firstTarget){
        ByteBuffer b=ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'P','M','X',' '}).putFloat(2).put((byte)8)
            .put(new byte[]{1,0,1,1,1,1,1,1});
        text(b,"fixture");text(b,"");text(b,"");text(b,"");
        b.putInt(3);
        for(float[] p:new float[][]{{0,0,0},{1,0,0},{0,1,0}}){
            for(float f:p)b.putFloat(f);
            b.putFloat(0).putFloat(0).putFloat(1).putFloat(0).putFloat(0);
            b.put((byte)0).put((byte)0).putFloat(1);
        }
        b.putInt(3).put(new byte[]{0,1,2});
        b.putInt(0); // textures
        b.putInt(1);text(b,"mat");text(b,"");
        for(int i=0;i<4;i++)b.putFloat(1);
        b.position(b.position()+28);b.put((byte)1);b.position(b.position()+20);
        b.put(new byte[]{-1,-1,0,1,0});text(b,"");b.putInt(3);
        b.putInt(2);text(b,"root");text(b,"");
        b.putFloat(0).putFloat(0).putFloat(0).put((byte)-1).putInt(0).putShort((short)1).put((byte)-1);
        text(b,"child");text(b,"");
        b.putFloat(0).putFloat(2).putFloat(0).put((byte)0).putInt(0).putShort((short)1).put((byte)-1);
        b.putInt(6);
        // Group declared ahead of its child: 0.5 * (2 * vertex).
        morph(b,"outer",0,1);b.put((byte)firstTarget).putFloat(.5f);
        morph(b,"inner",0,1);b.put((byte)2).putFloat(2);
        morph(b,"vertex",1,1);b.put((byte)2).putFloat(.25f).putFloat(.5f).putFloat(.75f);
        morph(b,"bone",2,1);b.put((byte)0).putFloat(1).putFloat(2).putFloat(3).putFloat(0).putFloat(.70710677f).putFloat(0).putFloat(.70710677f);
        morph(b,"mixed",0,2);b.put((byte)2).putFloat(1).put((byte)3).putFloat(1);
        morph(b,"child pose",2,1);b.put((byte)1).putFloat(4).putFloat(0).putFloat(0).putFloat(0).putFloat(0).putFloat(0).putFloat(1);
        return Arrays.copyOf(b.array(),b.position());
    }
    @Test public void pmxNestedPureVertexGroupAppliesExactWeightsButMixedGroupIsNotProjected()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmxGroups(1),null);
        NexusGltfAdmission.verify(result);
        JSONObject features=NexusMmdPreview.features(ByteBuffer.wrap(result));
        assertEquals(2,features.getInt("vertexGroupMorphs"));
        assertEquals(1,features.getInt("unsupportedMorphs"));
        assertEquals(2,features.getInt("boneMorphPreviewCount"));
        assertEquals(3,features.getJSONArray("vertexMorphNames").length());
        assertEquals("outer",features.getJSONArray("vertexMorphNames").getString(0));
        ByteBuffer b=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);b.position(12);
        int length=b.getInt();b.getInt();byte[] json=new byte[length];b.get(json);b.getInt();b.getInt();int start=b.position();
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        JSONArray targets=root.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0).getJSONArray("targets");
        JSONArray access=root.getJSONArray("accessors"),views=root.getJSONArray("bufferViews");
        for(int i=0;i<3;i++){
            JSONObject sparse=access.getJSONObject(targets.getJSONObject(i).getInt("POSITION")).getJSONObject("sparse");
            int offset=views.getJSONObject(sparse.getJSONObject("values").getInt("bufferView")).getInt("byteOffset");
            float scale=i==1?2:1;
            assertEquals(.25f*scale,b.getFloat(start+offset),0f);
            assertEquals(.5f*scale,b.getFloat(start+offset+4),0f);
            assertEquals(-.75f*scale,b.getFloat(start+offset+8),0f);
        }
    }
    @Test public void pmxDirectBoneMorphClipsContainAuthoredTransformsAndResetOtherJoints()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmxGroups(1),null);
        NexusGltfAdmission.verify(result);
        ByteBuffer b=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);b.position(12);
        int length=b.getInt();b.getInt();byte[] json=new byte[length];b.get(json);b.getInt();b.getInt();int start=b.position();
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        JSONArray clips=root.getJSONArray("animations"),access=root.getJSONArray("accessors"),views=root.getJSONArray("bufferViews");
        assertEquals(2,clips.length());
        for(int i=0;i<2;i++){
            JSONObject clip=clips.getJSONObject(i);
            JSONArray channels=clip.getJSONArray("channels"),samplers=clip.getJSONArray("samplers");
            assertEquals(4,channels.length());
            for(int j=0;j<4;j++){
                JSONObject target=channels.getJSONObject(j).getJSONObject("target");
                JSONObject out=access.getJSONObject(samplers.getJSONObject(channels.getJSONObject(j).getInt("sampler")).getInt("output"));
                int offset=start+views.getJSONObject(out.getInt("bufferView")).getInt("byteOffset");
                assertEquals(2,out.getInt("count"));
                int node=target.getInt("node");
                if(target.getString("path").equals("translation")){
                    assertEquals(0f,b.getFloat(offset),0);
                    assertEquals(node==2?2f:0f,b.getFloat(offset+4),0);
                    assertEquals(i==0&&node==1?1f:i==1&&node==2?4f:0f,b.getFloat(offset+12),0);
                    assertEquals(node==2||i==0?2f:0f,b.getFloat(offset+16),0);
                    assertEquals(i==0&&node==1?-3f:0f,b.getFloat(offset+20),0);
                }else{
                    assertEquals(1f,b.getFloat(offset+12),0);
                    assertEquals(i==0&&node==1?-.70710677f:0f,b.getFloat(offset+20),.00001f);
                    assertEquals(i==0&&node==1?.70710677f:1f,b.getFloat(offset+28),.00001f);
                }
            }
        }
    }
    @Test public void manualPoseComposesAllAuthoredControlsAndRestoresEveryAffectedJoint()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmxGroups(1),null);
        NexusGltfAdmission.verify(result);
        JSONObject manifest=NexusMmdPreview.features(ByteBuffer.wrap(result)).getJSONObject("manualPose");
        NexusMmdManualPose pose=new NexusMmdManualPose(manifest);
        assertEquals(6,pose.count());assertEquals(3,pose.vertexCount());assertEquals(2,pose.jointCount());
        assertEquals(0,pose.unapplied());assertEquals("nexus-mmd-bone-0",pose.jointName(0));
        float[] values={.25f,0,.2f,.25f,.5f,.5f};
        NexusMmdManualPose.Pose state=pose.evaluate(values);
        assertArrayEquals(new float[]{.25f,0,.7f},state.vertexWeights(),.00001f);
        float[] root=state.matrices()[0],child=state.matrices()[1];
        // Direct bone and mixed-group contributions sum to .75 before
        // applying the authored 90-degree quaternion, rather than blending matrices.
        assertEquals(.75f,root[12],.00001f);assertEquals(1.5f,root[13],.00001f);assertEquals(-2.25f,root[14],.00001f);
        assertEquals(Math.cos(Math.PI*.75/2),root[0],.00001);
        assertEquals(2f,child[12],.00001f);assertEquals(2f,child[13],.00001f);
        values[3]=-.5f;values[5]=.5f;
        root=pose.evaluate(values).matrices()[0];assertEquals(0f,root[12],0f);assertEquals(1f,root[0],0f);
        state=pose.evaluate(new float[6]);assertArrayEquals(new float[3],state.vertexWeights(),0f);
        assertEquals(0f,state.matrices()[0][12],0f);assertEquals(0f,state.matrices()[1][12],0f);
        assertEquals(2f,state.matrices()[1][13],0f);assertEquals(1f,state.matrices()[0][0],0f);
        manifest.getJSONArray("controls").getJSONObject(5).getJSONArray("bones").getJSONArray(0).put(0,99);
        try{new NexusMmdManualPose(manifest);fail("Invalid leaf admitted");}catch(java.io.IOException expected){}
    }
    private static byte[] pmxBoneMorphMotion(){return pmxBoneMorphMotion(false);}
    private static byte[] pmxBoneMorphMotion(boolean mixed){
        ByteBuffer b=ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        b.put("Vocaloid Motion Data 0002".getBytes(StandardCharsets.US_ASCII));b.position(30);
        b.put("fixture".getBytes(StandardCharsets.US_ASCII));b.position(50);b.putInt(2);
        for(int frame:new int[]{0,30}){
            int end=b.position()+15;b.put("root".getBytes(StandardCharsets.US_ASCII));b.position(end);
            b.putInt(frame).putFloat(frame==0?0:2).putFloat(0).putFloat(0);
            b.putFloat(0).putFloat(0).putFloat(0).putFloat(1);
            byte[] curves=new byte[64];for(int i=0;i<4;i++){curves[i]=20;curves[i+4]=20;curves[i+8]=107;curves[i+12]=107;}
            b.put(curves);
        }
        b.putInt(mixed?8:6);
        for(String name:mixed?new String[]{"bone","child pose","vertex","mixed"}:new String[]{"bone","child pose","vertex"})for(int frame:new int[]{0,30}){
            int end=b.position()+15;b.put(name.getBytes(StandardCharsets.US_ASCII));b.position(end);
            b.putInt(frame).putFloat(frame==0?0:1);
        }
        b.putInt(0).putInt(0).putInt(0).putInt(0);
        return Arrays.copyOf(b.array(),b.position());
    }
    @Test public void vmdBoneMorphsComposeIntoUniqueJointChannelsWithVertexMorphs()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmxGroups(1),null,pmxBoneMorphMotion());
        NexusGltfAdmission.verify(result);
        JSONObject feature=NexusMmdPreview.features(ByteBuffer.wrap(result)).getJSONObject("motion");
        assertEquals(1,feature.getInt("boneTracks"));
        assertEquals(2,feature.getInt("boneMorphTracks"));
        assertEquals(1,feature.getInt("vertexMorphTracks"));
        assertEquals(2,feature.getInt("composedJointTracks"));
        assertEquals(0,feature.getInt("unappliedMorphTracks"));
        ByteBuffer b=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);b.position(12);
        int length=b.getInt();b.getInt();byte[] json=new byte[length];b.get(json);b.getInt();b.getInt();int start=b.position();
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        JSONObject animation=root.getJSONArray("animations").getJSONObject(0);
        JSONArray channels=animation.getJSONArray("channels"),samplers=animation.getJSONArray("samplers"),
            access=root.getJSONArray("accessors"),views=root.getJSONArray("bufferViews");
        assertEquals(5,channels.length());
        java.util.Set<String> used=new java.util.HashSet<>();
        for(int i=0;i<channels.length();i++){
            JSONObject channel=channels.getJSONObject(i),target=channel.getJSONObject("target");
            int node=target.getInt("node");String path=target.getString("path");
            assertTrue(used.add(node+":"+path));
            JSONObject output=access.getJSONObject(samplers.getJSONObject(channel.getInt("sampler")).getInt("output"));
            int offset=start+views.getJSONObject(output.getInt("bufferView")).getInt("byteOffset");
            if(node==1&&path.equals("translation")){
                assertEquals(31,output.getInt("count"));
                assertEquals(1.5f,b.getFloat(offset+15*12),.0001f);
                assertEquals(1f,b.getFloat(offset+15*12+4),.0001f);
                assertEquals(-1.5f,b.getFloat(offset+15*12+8),.0001f);
            }else if(node==1&&path.equals("rotation")){
                assertEquals((float)-Math.sin(Math.PI/8),b.getFloat(offset+15*16+4),.0001f);
                assertEquals((float)Math.cos(Math.PI/8),b.getFloat(offset+15*16+12),.0001f);
            }else if(node==2&&path.equals("translation")){
                assertEquals(2f,b.getFloat(offset+15*12),.0001f);
                assertEquals(2f,b.getFloat(offset+15*12+4),.0001f);
            }
        }
        assertTrue(used.contains("1:translation")&&used.contains("2:rotation")&&used.contains("0:weights"));
    }
    @Test public void vmdMixedGroupAccumulatesDirectLeafWeightsBeforeBoneRotationAndVertexProjection()throws Exception{
        byte[] result=NexusMmdPreview.asGlb(pmxGroups(1),null,pmxBoneMorphMotion(true));
        NexusGltfAdmission.verify(result);
        JSONObject feature=NexusMmdPreview.features(ByteBuffer.wrap(result)).getJSONObject("motion");
        assertEquals(1,feature.getInt("groupMorphTracks"));
        assertEquals(0,feature.getInt("unappliedMorphTracks"));
        ByteBuffer b=ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);b.position(12);
        int length=b.getInt();b.getInt();byte[] json=new byte[length];b.get(json);b.getInt();b.getInt();int start=b.position();
        JSONObject root=new JSONObject(new String(json,StandardCharsets.UTF_8));
        JSONObject animation=root.getJSONArray("animations").getJSONObject(0);
        JSONArray channels=animation.getJSONArray("channels"),samplers=animation.getJSONArray("samplers"),
            access=root.getJSONArray("accessors"),views=root.getJSONArray("bufferViews");
        boolean rotation=false,translation=false,weights=false;
        for(int i=0;i<channels.length();i++){
            JSONObject channel=channels.getJSONObject(i),target=channel.getJSONObject("target");
            int node=target.getInt("node");String path=target.getString("path");
            JSONObject output=access.getJSONObject(samplers.getJSONObject(channel.getInt("sampler")).getInt("output"));
            int offset=start+views.getJSONObject(output.getInt("bufferView")).getInt("byteOffset");
            if(node==1&&path.equals("translation")){
                translation=true;assertEquals(2f,b.getFloat(offset+15*12),.0001f);
            }else if(node==1&&path.equals("rotation")){
                rotation=true;assertEquals(-.70710677f,b.getFloat(offset+15*16+4),.0001f);
            }else if(node==0&&path.equals("weights")){
                weights=true;assertEquals(2f,b.getFloat(offset+5*4),.0001f);
            }
        }
        assertTrue(rotation&&translation&&weights);
    }
    @Test public void weightedBoneQuaternionSupportsSignedAuthoredWeights()throws Exception{
        float[] q={0,.70710677f,0,.70710677f};
        float[] a=NexusMmdMotion.weightedRotation(q,-.5f);
        assertEquals((float)-Math.sin(Math.PI/8),a[1],.0001f);
        assertEquals((float)Math.cos(Math.PI/8),a[3],.0001f);
        float[] b=NexusMmdMotion.weightedRotation(q,2);
        assertEquals(1f,b[1],.0001f);assertEquals(0f,b[3],.0001f);
    }
    @Test public void pmxGroupCyclesAndInvalidReferencesAreRejected()throws Exception{
        for(int target:new int[]{0,7}){
            try{NexusMmdPreview.asGlb(pmxGroups(target),null);fail("Malformed group admitted");}
            catch(java.io.IOException expected){}
        }
    }
    @Test public void rejectsBadIndicesAndIncompleteMaterialSpans()throws Exception{
        for(byte[] malformed:new byte[][]{pmd(3,3),pmd(2,0)}){
            try{NexusMmdPreview.asGlb(malformed,null);fail("Malformed source admitted");}catch(java.io.IOException expected){}
        }
    }
}
