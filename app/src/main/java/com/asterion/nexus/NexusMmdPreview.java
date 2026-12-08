package com.asterion.nexus;

import org.json.*;
import java.io.*;
import java.net.URI;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Read the actual MMD rest-pose vertex, normal, UV, triangle and base
 * material sections. Convert only a transient display representation to
 * glTF; do not rewrite the PMX/PMD, rig, morphs, physics or motion data.
 * Diffuse textures are resolved only through the granted package/directory
 * resource callback. MMD toon/sphere shading is explicitly not emulated. */
final class NexusMmdPreview {
    private static final int LIMIT=NexusMesh.MAX_BYTES;
    private static final int MAX_VERTICES=500000,MAX_INDICES=900000;
    private final ByteBuffer input;
    private final boolean pmx;
    private Charset charset;
    private int vertexIndex,textureIndex,boneIndex,extraUv;
    private float version;
    private String name;
    private float[] vertices;
    private int[] indices;
    private final ArrayList<Material> materials=new ArrayList<>();
    private final ArrayList<String> textures=new ArrayList<>();
    private record Material(String name,float[] rgba,int count,String texture,boolean twoSided){}
    static boolean recognizes(byte[] b){
        return b.length>=4&&b[0]=='P'&&b[1]=='M'&&b[2]=='X'&&b[3]==' '||
            b.length>=3&&b[0]=='P'&&b[1]=='m'&&b[2]=='d';
    }
    private NexusMmdPreview(byte[] b)throws IOException{
        if(!recognizes(b)||b.length>LIMIT)throw new IOException("Invalid MMD source");
        input=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        pmx=b[1]=='M';
    }
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    private static void cancelled()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Model opening cancelled");}
    private void skip(long n)throws IOException{require(n>=0&&n<=input.remaining(),"Truncated MMD section");input.position(input.position()+(int)n);}
    private int u8(){return Byte.toUnsignedInt(input.get());}
    private int count(int maximum,String field)throws IOException{
        int n=input.getInt();require(n>=0&&n<=maximum,"MMD "+field+" exceeds supported working extent");return n;
    }
    private float f()throws IOException{float v=input.getFloat();require(Float.isFinite(v)&&Math.abs(v)<=1e20f,"Invalid MMD scalar");return v;}
    private String text()throws IOException{
        int n=count(1024*1024,"text");
        require(n<=input.remaining(),"Truncated MMD text");
        byte[] raw=new byte[n];input.get(raw);
        try{return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();}
        catch(CharacterCodingException e){throw new IOException("Invalid MMD text encoding",e);}
    }
    private String fixed(int size)throws IOException{
        byte[] raw=new byte[size];input.get(raw);int length=0;while(length<size&&raw[length]!=0)length++;
        try{return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw,0,length)).toString();}
        catch(CharacterCodingException e){throw new IOException("Invalid PMD Shift-JIS field",e);}
    }
    private int index(int bytes,boolean unsigned)throws IOException{
        return switch(bytes){
            case 1->unsigned?u8():input.get();
            case 2->unsigned?Short.toUnsignedInt(input.getShort()):input.getShort();
            case 4->input.getInt();
            default->throw new IOException("Unsupported MMD index width");
        };
    }
    private void vertex(int i)throws IOException{
        int j=i*8;
        vertices[j]=f();vertices[j+1]=f();vertices[j+2]=-f();
        float x=f(),y=f(),z=-f();double length=Math.sqrt((double)x*x+(double)y*y+(double)z*z);
        require(length>1e-12&&Double.isFinite(length),"Invalid MMD vertex normal");
        vertices[j+3]=(float)(x/length);vertices[j+4]=(float)(y/length);vertices[j+5]=(float)(z/length);
        vertices[j+6]=f();vertices[j+7]=f();
    }
    private float[] rgba()throws IOException{
        float[] color={f(),f(),f(),f()};
        for(float c:color)require(c>=0&&c<=1,"MMD diffuse material outside normalized range");
        return color;
    }
    private void readIndices(int width)throws IOException{
        int n=count(MAX_INDICES,"index count");require(n>0&&n%3==0&&(long)n*width<=input.remaining(),"Invalid MMD triangle index extent");
        indices=new int[n];
        for(int i=0;i<n;i+=3){
            cancelled();
            int a=index(width,true),b=index(width,true),c=index(width,true);
            int total=vertices.length/8;
            require(a>=0&&b>=0&&c>=0&&a<total&&b<total&&c<total,"MMD triangle index outside vertices");
            // MMD is left handed; flip Z and reverse winding together.
            indices[i]=a;indices[i+1]=c;indices[i+2]=b;
        }
    }
    private String textureAt(int i)throws IOException{
        if(i==-1)return null;
        require(i>=0&&i<textures.size(),"MMD texture index out of bounds");return textures.get(i);
    }
    private void parsePmx()throws IOException{
        skip(4);version=f();require(Math.abs(version-2f)<.001f||Math.abs(version-2.1f)<.001f,"Unsupported PMX version");
        int header=u8();require(header==8,"Unsupported PMX global header");
        int enc=u8();require(enc==0||enc==1,"Invalid PMX encoding");charset=enc==0?StandardCharsets.UTF_16LE:StandardCharsets.UTF_8;
        extraUv=u8();require(extraUv<=4,"Invalid PMX extra UV count");
        vertexIndex=u8();textureIndex=u8();int materialIndex=u8();boneIndex=u8();int morph=u8(),body=u8();
        for(int n:new int[]{vertexIndex,textureIndex,materialIndex,boneIndex,morph,body})require(n==1||n==2||n==4,"Invalid PMX index size");
        String nativeName=text(),englishName=text();name=englishName.isBlank()?nativeName:englishName;text();text();
        int n=count(MAX_VERTICES,"vertices");require(n>0&&(long)n*(38+extraUv*16+boneIndex)<=input.remaining(),"Truncated PMX vertices");
        vertices=new float[Math.multiplyExact(n,8)];
        for(int i=0;i<n;i++){
            cancelled();vertex(i);skip(extraUv*16L);
            int type=u8();
            switch(type){
                case 0:skip(boneIndex);break; // BDEF1
                case 1:skip(2L*boneIndex+4);break; // BDEF2
                case 2:skip(4L*boneIndex+16);break; // BDEF4
                case 3:skip(2L*boneIndex+40);break; // SDEF
                case 4:require(version>2.05f,"QDEF requires PMX 2.1");skip(4L*boneIndex+16);break;
                default:throw new IOException("Unsupported PMX deform record");
            }
            f(); // edge scale
        }
        readIndices(vertexIndex);
        int tex=count(4096,"texture references");
        for(int i=0;i<tex;i++){cancelled();textures.add(text());}
        int mats=count(16384,"materials");
        for(int i=0;i<mats;i++){
            cancelled();String local=text(),english=text();float[] color=rgba();
            skip(12+4+12);int flags=u8();skip(16+4);
            String base=textureAt(index(textureIndex,false));textureAt(index(textureIndex,false));
            int sphere=u8();require(sphere<=3,"Invalid PMX sphere mode");
            int shared=u8();
            if(shared==0)textureAt(index(textureIndex,false));
            else if(shared==1)require(u8()<=9,"Invalid PMX shared toon index");
            else throw new IOException("Invalid PMX toon mode");
            text();
            int faces=count(MAX_INDICES,"material index count");
            materials.add(new Material(english.isBlank()?local:english,color,faces,base,(flags&1)!=0));
        }
    }
    private void parsePmd()throws IOException{
        skip(3);version=f();require(Math.abs(version-1f)<.001f,"Unsupported PMD version");
        charset=Charset.forName("Shift_JIS");name=fixed(20);skip(256);
        int n=count(Math.min(MAX_VERTICES,65536),"vertices");
        require(n>0&&(long)n*38<=input.remaining(),"Truncated PMD vertices");
        vertices=new float[Math.multiplyExact(n,8)];
        for(int i=0;i<n;i++){cancelled();vertex(i);skip(6);}
        readIndices(2);
        int mats=count(16384,"materials");
        require((long)mats*70<=input.remaining(),"Truncated PMD materials");
        for(int i=0;i<mats;i++){
            cancelled();float[] color=rgba();
            skip(4+12+12);int toon=u8();require(toon<=9||toon==255,"Invalid PMD toon index");u8();
            int faces=count(MAX_INDICES,"material index count");
            String raw=fixed(20),base=null;
            for(String part:raw.split("\\*")){
                if(part.isBlank())continue;
                String lower=part.toLowerCase(Locale.ROOT);
                if(lower.endsWith(".sph")||lower.endsWith(".spa"))continue;
                require(base==null,"Ambiguous PMD diffuse texture");base=part;
            }
            materials.add(new Material("Material "+(i+1),color,faces,base,true));
        }
    }
    private static String reference(String name)throws IOException{
        String path=name.replace('\\','/');
        require(!path.startsWith("/")&&!path.contains(":")&&!path.chars().anyMatch(Character::isISOControl),"Unsafe MMD texture path");
        try{return new URI(null,null,path,null).toASCIIString();}
        catch(Exception e){throw new IOException("Invalid MMD texture path",e);}
    }
    private static void pad(ByteArrayOutputStream out)throws IOException{
        while((out.size()&3)!=0){require(out.size()<LIMIT,"MMD preview exceeds memory extent");out.write(0);}
    }
    private static JSONObject view(int offset,int length,int target)throws JSONException{
        JSONObject v=new JSONObject().put("buffer",0).put("byteOffset",offset).put("byteLength",length);
        if(target!=0)v.put("target",target);return v;
    }
    private static JSONObject accessor(int view,int offset,int type,int count,String shape)throws JSONException{
        return new JSONObject().put("bufferView",view).put("byteOffset",offset).put("componentType",type).put("count",count).put("type",shape);
    }
    private static String textureMime(byte[] raw)throws IOException{
        if(raw.length>=8&&raw[0]==(byte)137&&raw[1]==80&&raw[2]==78&&raw[3]==71)return "image/png";
        if(raw.length>=3&&raw[0]==(byte)255&&raw[1]==(byte)216&&raw[2]==(byte)255)return "image/jpeg";
        return null;
    }
    private static byte[] texturePng(byte[] raw)throws IOException{
        // Non-PNG/JPEG textures use Android's real decoder. Preserve source
        // bytes; only the transient glTF texture gets a compatible encoding.
        android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
        require(options.outWidth>0&&options.outHeight>0,"Unsupported or corrupt MMD diffuse texture");
        double ratio=Math.min(1.0,Math.min(4096.0/Math.max(options.outWidth,options.outHeight),Math.sqrt(12_000_000.0/((double)options.outWidth*options.outHeight))));
        android.graphics.Bitmap b=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ByteBuffer.wrap(raw)),(decoder,info,source)->{
            decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
            if(ratio<1.0)decoder.setTargetSize(Math.max(1,(int)(options.outWidth*ratio)),Math.max(1,(int)(options.outHeight*ratio)));
            decoder.setOnPartialImageListener(error->false);
        });
        try{
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            require(b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out)&&out.size()>0&&out.size()<=LIMIT,"MMD texture conversion failed");
            return out.toByteArray();
        }finally{b.recycle();}
    }
    private byte[] glb(NexusGltfEmbedded.Resource resource)throws Exception{
        long assigned=0;for(Material m:materials){require(m.count>=0&&m.count%3==0,"Invalid MMD material triangle span");assigned+=m.count;}
        require(assigned==indices.length,"MMD materials do not cover the actual index buffer");
        int n=vertices.length/8;
        float[] lo={Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY};
        float[] hi={Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY};
        ByteBuffer geometry=ByteBuffer.allocate(Math.addExact(vertices.length*4,indices.length*4)).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<vertices.length;i++){float v=vertices[i];geometry.putFloat(v);if(i%8<3){int a=i%8;lo[a]=Math.min(lo[a],v);hi[a]=Math.max(hi[a],v);}}
        require(hi[0]>lo[0]||hi[1]>lo[1]||hi[2]>lo[2],"Degenerate MMD model bounds");
        for(int i:indices)geometry.putInt(i);
        ByteArrayOutputStream binary=new ByteArrayOutputStream(geometry.capacity());binary.write(geometry.array());pad(binary);
        JSONArray views=new JSONArray().put(view(0,vertices.length*4,34962).put("byteStride",32))
            .put(view(vertices.length*4,indices.length*4,34963));
        JSONArray accessors=new JSONArray().put(accessor(0,0,5126,n,"VEC3").put("min",array(lo)).put("max",array(hi)))
            .put(accessor(0,12,5126,n,"VEC3")).put(accessor(0,24,5126,n,"VEC2"));
        JSONArray glMaterials=new JSONArray(),primitives=new JSONArray(),images=new JSONArray(),glTextures=new JSONArray();
        Map<String,Integer> loaded=new HashMap<>();
        int first=0;
        for(Material mat:materials){
            cancelled();
            if(mat.count==0)continue;
            JSONObject pbr=new JSONObject().put("baseColorFactor",array(mat.rgba)).put("metallicFactor",0).put("roughnessFactor",1);
            if(mat.texture!=null&&!mat.texture.isBlank()){
                String key=reference(mat.texture);Integer tid=loaded.get(key);
                if(tid==null){
                    if(resource==null)throw new NexusGltfEmbedded.MissingResource();
                    byte[] raw=resource.read(key);require(raw!=null&&raw.length>0&&raw.length<=LIMIT,"Empty MMD diffuse texture");
                    String mime=textureMime(raw);
                    if(mime==null){raw=texturePng(raw);mime="image/png";}
                    require(images.length()<128&&raw.length<=LIMIT-binary.size(),"MMD diffuse textures exceed preview extent");
                    int v=views.length();views.put(view(binary.size(),raw.length,0));binary.write(raw);pad(binary);
                    int image=images.length();images.put(new JSONObject().put("bufferView",v).put("mimeType",mime));
                    tid=glTextures.length();glTextures.put(new JSONObject().put("source",image));loaded.put(key,tid);
                }
                pbr.put("baseColorTexture",new JSONObject().put("index",tid));
            }
            JSONObject material=new JSONObject().put("name",mat.name).put("pbrMetallicRoughness",pbr).put("doubleSided",mat.twoSided);
            // Texture alpha is meaningful for MMD hair and fabric. Use
            // blending for explicit material alpha or a diffuse texture.
            if(mat.rgba[3]<1||pbr.has("baseColorTexture"))material.put("alphaMode","BLEND");
            int materialIndex=glMaterials.length();glMaterials.put(material);
            int a=accessors.length();accessors.put(accessor(1,first*4,5125,mat.count,"SCALAR"));
            primitives.put(new JSONObject().put("attributes",new JSONObject().put("POSITION",0).put("NORMAL",1).put("TEXCOORD_0",2))
                .put("indices",a).put("material",materialIndex).put("mode",4));
            first+=mat.count;
        }
        JSONObject root=new JSONObject().put("asset",new JSONObject().put("version","2.0").put("generator","Nexus MMD static preview"))
            .put("scene",0).put("scenes",new JSONArray().put(new JSONObject().put("nodes",new JSONArray().put(0))))
            .put("nodes",new JSONArray().put(new JSONObject().put("mesh",0).put("name",name)))
            .put("meshes",new JSONArray().put(new JSONObject().put("primitives",primitives)))
            .put("buffers",new JSONArray().put(new JSONObject().put("byteLength",binary.size())))
            .put("bufferViews",views).put("accessors",accessors).put("materials",glMaterials);
        if(images.length()>0)root.put("images",images).put("textures",glTextures);
        byte[] json=root.toString().getBytes(StandardCharsets.UTF_8);
        int aligned=(json.length+3)&~3;
        require(aligned<=8*1024*1024&&28L+aligned+binary.size()<=LIMIT,"Normalized MMD preview exceeds working extent");
        ByteBuffer out=ByteBuffer.allocate(28+aligned+binary.size()).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546c67).putInt(2).putInt(out.capacity()).putInt(aligned).putInt(0x4e4f534a).put(json);
        for(int i=json.length;i<aligned;i++)out.put((byte)32);
        out.putInt(binary.size()).putInt(0x004e4942).put(binary.toByteArray());
        return out.array();
    }
    private static JSONArray array(float[] values)throws JSONException{
        JSONArray a=new JSONArray();for(float v:values)a.put((double)v);return a;
    }
    static byte[] asGlb(byte[] raw,NexusGltfEmbedded.Resource resource)throws IOException{
        try{
            NexusMmdPreview source=new NexusMmdPreview(raw);
            if(source.pmx)source.parsePmx();else source.parsePmd();
            return source.glb(resource);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("Malformed MMD preview sections",e);}
    }
}
