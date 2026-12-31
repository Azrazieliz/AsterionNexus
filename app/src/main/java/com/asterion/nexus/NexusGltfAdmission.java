package com.asterion.nexus;

import org.json.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Reject malformed or externally dependent GLB before passing bytes to native code. */
final class NexusGltfAdmission {
    record Document(JSONObject json,int offset,int length,long geometryBytes){}
    record PagedDocument(JSONObject json,NexusGeometryByteAccess binary,long geometryBytes){}
    /** The GLB header is unsigned 32-bit. Parse only the scene declarations
     * into heap and validate every referenced binary range via long offsets. */
    static PagedDocument inspectForQualification(RandomAccessFile file,long maximumBytes,long maximumMetadataBytes,long pageBytes,Runnable check)throws IOException{
        try{
            check.run();long size=file.length();file.seek(0);
            if(size<28||size>maximumBytes||size>0xffffffffL)throw new IOException("GLB size invalid");
            if(word(file)!=0x46546c67L||word(file)!=2||word(file)!=size)throw new IOException("GLB header invalid");
            long n=word(file),type=word(file);
            if(type!=0x4e4f534aL||n<=0||n%4!=0||n>maximumMetadataBytes||n>Integer.MAX_VALUE||n>size-28)
                throw new IOException("GLB JSON invalid for current metadata workspace");
            byte[] metadata=new byte[(int)n];file.readFully(metadata);
            JSONObject root=new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(metadata)).toString());
            long declared=declared(root),binary=word(file),tag=word(file);
            if(tag!=0x004e4942L||binary<=0||binary%4!=0||binary!=size-file.getFilePointer()||declared<=0||declared>binary||binary-declared>3)
                throw new IOException("GLB buffer invalid");
            NexusGeometryByteAccess paged=NexusGeometryByteAccess.paged(file,file.getFilePointer(),declared,pageBytes,check);
            // Qualification reads exact ordinals from paged storage; logical
            // sparse extent can exceed the physical embedded payload.
            long geometry=validate(root,paged,declared,Long.MAX_VALUE,Long.MAX_VALUE);
            check.run();return new PagedDocument(root,paged,geometry);
        }catch(IOException e){throw e;}catch(android.os.OperationCanceledException e){throw e;}catch(Exception e){throw new IOException("Invalid GLB",e);}
    }
    private static long word(RandomAccessFile file)throws IOException{return Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()));}
    private static long declared(JSONObject root)throws Exception{
        if(!"2.0".equals(root.getJSONObject("asset").getString("version")))throw new IOException("Unsupported glTF version");
        JSONArray buffers=root.getJSONArray("buffers");
        if(buffers.length()!=1||buffers.getJSONObject(0).has("uri"))throw new IOException("External buffers unsupported");
        Object v=buffers.getJSONObject(0).get("byteLength");
        if(!(v instanceof Number))throw new IOException("Invalid GLB buffer byteLength");
        double n=((Number)v).doubleValue();
        if(!Double.isFinite(n)||n<=0||n>0xffffffffL||n!=Math.floor(n))throw new IOException("Invalid GLB buffer byteLength");
        return (long)n;
    }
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
        return inspect(input,maximumBytes,maximumMetadataBytes,Long.MAX_VALUE,Long.MAX_VALUE);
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
            long declared=declared(root);
            int binary=b.getInt(),tag=b.getInt();
            if(tag!=0x004e4942||binary<=0||binary%4!=0||binary!=b.remaining()||declared>binary||binary-declared>3)throw new IOException("GLB buffer invalid");
            long geometry=validate(root,NexusGeometryByteAccess.wrap(b.slice()),declared,maximumAccessorBytes,maximumGeometryBytes);
            return new Document(root,b.position(),Math.toIntExact(declared),geometry);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("Invalid GLB",e);}
    }
    private static long validate(JSONObject root,NexusGeometryByteAccess binary,long declared,long maximumAccessorBytes,long maximumGeometryBytes)throws Exception{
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
        return NexusGltfStructure.verify(root,binary,declared,maximumAccessorBytes,maximumGeometryBytes);
    }
}
