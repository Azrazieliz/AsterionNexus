package com.asterion.nexus;

import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Normalize a self-contained glTF 2.0 JSON model to GLB without fetching external resources.
 * Source bytes are never changed. All binary buffers and embedded images are bounded. */
final class NexusGltfEmbedded {
    static boolean hasExternalReferences(ByteBuffer json)throws IOException{
        try{
            JSONObject root=new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(json.slice()).toString());
            return hasExternalReferences(root);
        }catch(Exception e){throw new IOException("Invalid glTF metadata",e);}
    }
    private static boolean hasExternalReferences(JSONObject root)throws Exception{
        for(String field:new String[]{"buffers","images"}){
            JSONArray list=root.optJSONArray(field);
            if(list!=null)for(int i=0;i<list.length();i++)if(list.getJSONObject(i).has("uri"))return true;
        }
        return false;
    }
    private static byte[] data(String uri,String prefix)throws IOException{
        if(!uri.startsWith(prefix))throw new IOException("External or unsupported resource; import an embedded GLB");
        try{return Base64.getDecoder().decode(uri.substring(prefix.length()));}
        catch(IllegalArgumentException ex){throw new IOException("Malformed embedded resource",ex);}
    }
    static final class MissingResource extends IOException {
        MissingResource(){super("Select the directory containing the model and its relative resources");}
    }
    private static byte[] external(Resource resource,String uri)throws IOException{
        if(resource==null)throw new MissingResource();
        return resource.read(uri);
    }
    private static void pad(ByteArrayOutputStream out,int limit)throws IOException{
        while((out.size()&3)!=0){if(out.size()>=limit)throw new IOException("Model budget exceeded");out.write(0);}
    }
    private static void append(ByteArrayOutputStream out,byte[] bytes,int limit)throws IOException{
        if(bytes.length>limit-out.size())throw new IOException("Model budget exceeded");
        out.write(bytes);pad(out,limit);
    }
    private static final class Binary extends ByteArrayOutputStream{
        void appendTo(ByteBuffer target){target.put(buf,0,count);}
    }
    interface Resource { byte[] read(String uri)throws IOException; }
    static byte[] asGlb(byte[] input)throws IOException{return asGlb(input,null);}
    static byte[] asGlb(byte[] input,Resource resource)throws IOException{
        final int limit=NexusGltfWorkspace.conversionLimit();
        final long jsonLimit=NexusGltfWorkspace.heapRoom()/6;
        if(input.length<4||limit<=0)throw new IOException("Model workspace unavailable");
        try{
            JSONObject root;
            ByteBuffer embedded=null;
            ByteBuffer source=ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN);
            if(source.getInt(0)==0x46546c67){
                if(source.remaining()<20||source.getInt()!=0x46546c67||source.getInt()!=2||source.getInt()!=input.length)
                    throw new IOException("Invalid GLB header");
                int length=source.getInt(),tag=source.getInt();
                if(tag!=0x4e4f534a||length<=0||length>jsonLimit||length%4!=0||length>source.remaining())
                    throw new IOException("Invalid GLB JSON");
                ByteBuffer json=source.slice();json.limit(length);source.position(source.position()+length);
                root=new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(json).toString());
                if(source.remaining()>0){
                    if(source.remaining()<8)throw new IOException("Incomplete GLB binary chunk");
                    length=source.getInt();tag=source.getInt();
                    if(tag!=0x004e4942||length<=0||length%4!=0||length!=source.remaining())
                        throw new IOException("Invalid GLB binary chunk");
                    embedded=source.slice();embedded.limit(length);
                }
                // Self-contained assets keep their exact original binary.
                if(!hasExternalReferences(root))return input;
            }else{
                if(input.length>jsonLimit)throw new IOException("glTF JSON exceeds budget");
                root=new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(input)).toString());
            }
            if(!"2.0".equals(root.getJSONObject("asset").getString("version")))throw new IOException("Unsupported glTF version");
            JSONArray buffers=root.getJSONArray("buffers"),views=root.optJSONArray("bufferViews");
            if(buffers.length()<1||8L*buffers.length()>NexusGltfWorkspace.heapRoom()/8)throw new IOException("Buffer count invalid");
            if(views==null){views=new JSONArray();root.put("bufferViews",views);}
            Binary bin=new Binary();
            int[] offsets=new int[buffers.length()],lengths=new int[buffers.length()];
            for(int i=0;i<buffers.length();i++){
                JSONObject b=buffers.getJSONObject(i);
                byte[] bytes;
                if(!b.has("uri")){
                    int declared=b.getInt("byteLength");
                    if(i!=0||embedded==null||declared<=0||declared>embedded.remaining()||embedded.remaining()-declared>3)
                        throw new IOException("Invalid embedded GLB buffer");
                    if(declared>limit-bin.size())throw new IOException("Embedded GLB workspace exceeded");
                    bytes=new byte[declared];embedded.duplicate().get(bytes);
                }else{
                    String uri=b.getString("uri");
                    String prefix=uri.startsWith("data:application/gltf-buffer;base64,")?"data:application/gltf-buffer;base64,":"data:application/octet-stream;base64,";
                    bytes=uri.startsWith("data:")?data(uri,prefix):external(resource,uri);
                }
                if(bytes.length<=0||bytes.length!=b.getInt("byteLength"))throw new IOException("Embedded buffer length mismatch");
                offsets[i]=bin.size();lengths[i]=bytes.length;append(bin,bytes,limit);
            }
            for(int i=0;i<views.length();i++){
                JSONObject view=views.getJSONObject(i);
                int old=view.getInt("buffer");long offset=view.optLong("byteOffset",0),length=view.getLong("byteLength");
                if(old<0||old>=lengths.length||offset<0||length<=0||offset>lengths[old]||length>lengths[old]-offset)throw new IOException("Embedded buffer view invalid");
                // Extension-specific alternate buffer locations cannot safely be rewritten.
                if(view.has("extensions"))throw new IOException("Extended buffer views require native GLB");
                view.put("buffer",0).put("byteOffset",offsets[old]+offset);
            }
            JSONArray images=root.optJSONArray("images");
            if(images!=null){
                for(int i=0;i<images.length();i++){
                    JSONObject image=images.getJSONObject(i);
                    if(!image.has("uri"))continue;
                    if(image.has("bufferView"))throw new IOException("Ambiguous image resource");
                    String uri=image.getString("uri");
                    String mime=uri.startsWith("data:image/png;base64,")?"image/png":uri.startsWith("data:image/jpeg;base64,")?"image/jpeg":null;
                    byte[] bytes;
                    if(uri.startsWith("data:")){
                        if(mime==null)throw new IOException("Unsupported embedded image resource");
                        bytes=data(uri,"data:"+mime+";base64,");
                    }else{
                        bytes=external(resource,uri);
                        String name=uri.toLowerCase(java.util.Locale.ROOT);
                        mime=image.optString("mimeType",name.endsWith(".png")?"image/png":name.endsWith(".jpg")||name.endsWith(".jpeg")?"image/jpeg":"");
                        if(!"image/png".equals(mime)&&!"image/jpeg".equals(mime))throw new IOException("Unsupported image resource");
                    }
                    if(bytes.length==0)throw new IOException("Empty texture");
                    int offset=bin.size();append(bin,bytes,limit);
                    int view=views.length();
                    views.put(new JSONObject().put("buffer",0).put("byteOffset",offset).put("byteLength",bytes.length));
                    image.remove("uri");image.put("bufferView",view).put("mimeType",mime);
                }
            }
            root.put("buffers",new JSONArray().put(new JSONObject().put("byteLength",bin.size())));
            byte[] json=root.toString().getBytes(StandardCharsets.UTF_8);
            long alignedLong=(json.length+3L)&~3L;
            if(alignedLong>jsonLimit||12L+8+alignedLong+8+bin.size()>limit)throw new IOException("Normalized GLB workspace exceeded");
            int aligned=(int)alignedLong;
            ByteBuffer result=ByteBuffer.allocate(12+8+aligned+8+bin.size()).order(ByteOrder.LITTLE_ENDIAN);
            result.putInt(0x46546c67).putInt(2).putInt(result.capacity());
            result.putInt(aligned).putInt(0x4e4f534a).put(json);
            for(int i=json.length;i<aligned;i++)result.put((byte)32);
            result.putInt(bin.size()).putInt(0x004e4942);bin.appendTo(result);
            return result.array();
        }catch(IOException ex){throw ex;}catch(Exception ex){throw new IOException("Invalid embedded glTF",ex);}
    }
}
