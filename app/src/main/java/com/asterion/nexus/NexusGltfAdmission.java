package com.asterion.nexus;

import org.json.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;

/** Reject malformed or externally dependent GLB before passing bytes to native code. */
final class NexusGltfAdmission {
    record Document(JSONObject json,int offset,int length,long geometryBytes){}
    static void verify(byte[] bytes)throws IOException{inspect(bytes);}
    static Document inspect(byte[] bytes)throws IOException{return inspect(ByteBuffer.wrap(bytes));}
    static Document inspect(ByteBuffer input)throws IOException{
        long heap=NexusGltfWorkspace.heapRoom();
        return inspect(input,input.remaining(),heap/6,Math.max(input.remaining(),heap/2),Long.MAX_VALUE);
    }
    static Document inspectForViewer(ByteBuffer input,long maximumSource,long maximumMetadata,long renderWorkspace)throws IOException{
        if(renderWorkspace<=0)throw new IOException("Model renderer memory workspace unavailable");
        return inspect(input,maximumSource,maximumMetadata,renderWorkspace,renderWorkspace);
    }
    /** Qualification is an actual byte observation, not an interactive viewer
     * allocation. Use its separately granted finite evidence and metadata
     * workspace rather than the preview-only byte/texture allowances. */
    static Document inspectForQualification(ByteBuffer input,long maximumBytes,long maximumMetadataBytes)throws IOException{
        return inspect(input,maximumBytes,maximumMetadataBytes,maximumBytes,Long.MAX_VALUE);
    }
    private static Document inspect(ByteBuffer input,long maximumBytes,long maximumMetadataBytes,long maximumAccessorBytes,long maximumGeometryBytes)throws IOException{
        try{
            ByteBuffer b=input.slice().order(ByteOrder.LITTLE_ENDIAN);
            int size=b.remaining();
            if(size<28||size>maximumBytes)throw new IOException("GLB size invalid");
            if(b.getInt()!=0x46546c67||b.getInt()!=2||b.getInt()!=size)throw new IOException("GLB header invalid");
            int n=b.getInt(),type=b.getInt();
            if(type!=0x4e4f534a||n<=0||n%4!=0||n>maximumMetadataBytes||n>b.remaining()-8)throw new IOException("GLB JSON invalid");
            ByteBuffer metadata=b.slice();metadata.limit(n);b.position(b.position()+n);
            JSONObject root=new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(metadata).toString());
            if(!"2.0".equals(root.getJSONObject("asset").getString("version")))throw new IOException("Unsupported glTF version");
            JSONArray buffers=root.getJSONArray("buffers");
            if(buffers.length()!=1||buffers.getJSONObject(0).has("uri"))throw new IOException("External buffers unsupported");
            int binary=b.getInt(),tag=b.getInt(),declared=buffers.getJSONObject(0).getInt("byteLength");
            if(tag!=0x004e4942||binary<=0||binary%4!=0||binary!=b.remaining()||declared<=0||declared>binary||binary-declared>3)throw new IOException("GLB buffer invalid");
            JSONArray images=root.optJSONArray("images");
            if(images!=null){
                for(int i=0;i<images.length();i++){
                    JSONObject image=images.getJSONObject(i);
                    if(image.has("uri")||!image.has("bufferView"))throw new IOException("External textures unsupported");
                }
            }
            JSONArray views=root.optJSONArray("bufferViews");
            if(views!=null)for(int i=0;i<views.length();i++){
                JSONObject v=views.getJSONObject(i);
                long start=v.optLong("byteOffset",0),length=v.getLong("byteLength");
                if(v.getInt("buffer")!=0||start<0||length<=0||start>declared||length>declared-start)throw new IOException("GLB buffer view invalid");
            }
            long geometry=NexusGltfStructure.verify(root,b.slice().order(ByteOrder.LITTLE_ENDIAN),declared,maximumAccessorBytes,maximumGeometryBytes);
            return new Document(root,b.position(),declared,geometry);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("Invalid GLB",e);}
    }
}
