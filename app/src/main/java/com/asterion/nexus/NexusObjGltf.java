package com.asterion.nexus;

import java.io.*;
import java.net.URI;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Wavefront OBJ/MTL -> an actual renderable, self-contained GLB working
 * representation. Geometry, corner normals, independent texture coordinates,
 * material groups, smoothing and relative texture dependencies are preserved;
 * original OBJ, MTL and images are never rewritten or downloaded as retained
 * copies. Resources are read only via the already authorized model directory
 * or package resolver. Unsupported active material maps are reported rather
 * than represented as a successful textureless rendering. */
final class NexusObjGltf {
    private NexusObjGltf(){}
    private static final Set<String> OBJ_COMMANDS=Set.of("v","vt","vn","o","g","s","mtllib","usemtl","f","vp");
    static boolean recognizes(byte[] bytes){
        if(bytes.length<4||bytes[0]=='g'&&bytes[1]=='l'&&bytes[2]=='T'&&bytes[3]=='F')return false;
        int first=0;while(first<bytes.length&&Character.isWhitespace(bytes[first]&255))first++;
        if(first==bytes.length||bytes[first]=='{'||bytes[first]=='[')return false;
        // A text source may begin with an arbitrarily long comment roster.
        // Do not mistake glTF JSON or binary formats for OBJ.
        try(NexusMeshLines lines=new NexusMeshLines(new ByteArrayInputStream(bytes),true)){
            for(String raw;(raw=lines.readLine())!=null;){
                String line=clean(raw);if(line.isEmpty())continue;
                return OBJ_COMMANDS.contains(split(line)[0]);
            }
        }catch(IOException ignored){}
        return false;
    }
    private static String clean(String line){
        int at=line.indexOf('#');if(at>=0)line=line.substring(0,at);
        if(line.startsWith("\ufeff"))line=line.substring(1);
        return line.trim();
    }
    private static String[] split(String line){return line.split("\\s+");}
    private static String rest(String line){int n=0;while(n<line.length()&&!Character.isWhitespace(line.charAt(n)))n++;return line.substring(n).trim();}
    private static void require(boolean ok,String message)throws IOException{if(!ok)throw new IOException(message);}
    private static void active()throws IOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("OBJ opening cancelled");}
    private static float scalar(String text)throws IOException{
        try{float v=Float.parseFloat(text);if(!Float.isFinite(v))throw new NumberFormatException();return v;}
        catch(NumberFormatException e){throw new IOException("Invalid OBJ or material number",e);}
    }
    private static float unit(String text)throws IOException{return Math.max(0,Math.min(1,scalar(text)));}
    private static int index(String text,int count,boolean optional)throws IOException{
        if(optional&&text.isEmpty())return -1;
        try{
            int id=Integer.parseInt(text);if(id<0)id=count+id+1;
            if(id<1||id>count)throw new NumberFormatException();
            return id-1;
        }catch(NumberFormatException e){throw new IOException("Invalid Wavefront corner index",e);}
    }
    private static String resourcePath(String name)throws IOException{
        try{return new URI(null,null,name,null).toASCIIString();}
        catch(Exception e){throw new IOException("Invalid Wavefront resource path",e);}
    }
    private static byte[] fetch(NexusGltfEmbedded.Resource resources,String name)throws IOException{
        if(resources==null)throw new NexusGltfEmbedded.MissingResource();
        byte[] raw=resources.read(resourcePath(name));
        require(raw!=null&&raw.length>0,"Missing Wavefront dependency: "+name);
        return raw;
    }
    private record Corner(int v,int tex,int normal){}
    private record Face(Corner a,Corner b,Corner c,String material,String smoothing,double[] cross){}
    private record Smooth(int vertex,String group){}
    private static final class Material {
        final String name;
        float[] rgba={.8f,.8f,.8f,1f};
        float roughness=1f,metallic=0;
        String diffuse,normal,alpha;
        final Set<String> unresolved=new LinkedHashSet<>();
        float[] scale={1,1},offset={0,0};
        boolean clamp;
        Material(String name){this.name=name;}
    }
    private static final class Binary extends ByteArrayOutputStream{
        final long limit;
        Binary(long limit){this.limit=limit;}
        void admit(long n)throws IOException{require(n>=0&&n<=limit-count&&count+n<=Integer.MAX_VALUE-16L,"Wavefront render workspace exceeded");}
        void f(float v)throws IOException{
            admit(4);int bits=Float.floatToIntBits(v);
            write(bits);write(bits>>>8);write(bits>>>16);write(bits>>>24);
        }
        void bytes(byte[] value)throws IOException{admit(value.length);write(value);while((size()&3)!=0){admit(1);write(0);}}
        void append(ByteBuffer target){target.put(buf,0,count);}
    }
    private static final class Scene {
        final long workspace;
        final List<float[]> vertices=new ArrayList<>(),uv=new ArrayList<>(),normals=new ArrayList<>();
        final LinkedHashMap<String,List<Face>> groups=new LinkedHashMap<>();
        final LinkedHashMap<String,Material> materials=new LinkedHashMap<>();
        final Map<Smooth,double[]> sums=new HashMap<>();
        final Set<String> libraries=new LinkedHashSet<>();
        long triangles,degenerate;
        Scene(long workspace){this.workspace=workspace;materials.put("",new Material("Default"));}
        void budget()throws IOException{
            long shape=((long)vertices.size()+uv.size()+normals.size())*80L+triangles*352L+sums.size()*96L;
            require(shape<workspace,"Wavefront geometry exceeds measured working memory");
        }
        Corner corner(String text)throws IOException{
            String[] fields=text.split("/",-1);require(fields.length<=3,"Invalid Wavefront face corner");
            return new Corner(index(fields[0],vertices.size(),false),fields.length>1?index(fields[1],uv.size(),true):-1,
                fields.length>2?index(fields[2],normals.size(),true):-1);
        }
        void add(Corner a,Corner b,Corner c,String material,String smooth)throws IOException{
            float[] x=vertices.get(a.v),y=vertices.get(b.v),z=vertices.get(c.v);
            double ax=y[0]-x[0],ay=y[1]-x[1],az=y[2]-x[2],bx=z[0]-x[0],by=z[1]-x[1],bz=z[2]-x[2];
            double[] cross={ay*bz-az*by,az*bx-ax*bz,ax*by-ay*bx};
            if(length(cross)==0){degenerate++;return;}
            triangles++;budget();
            Face face=new Face(a,b,c,material,smooth,cross);
            groups.computeIfAbsent(material,k->new ArrayList<>()).add(face);
            if(!smooth.isEmpty()){
                for(Corner q:List.of(a,b,c))if(q.normal<0){
                    double[] sum=sums.computeIfAbsent(new Smooth(q.v,smooth),k->new double[3]);
                    for(int i=0;i<3;i++)sum[i]+=cross[i];
                }
            }
        }
        void read(byte[] raw)throws IOException{
            String material="",smooth="";
            try(NexusMeshLines lines=new NexusMeshLines(new ByteArrayInputStream(raw),true)){
                for(String next;(next=lines.readLine())!=null;){
                    active();String line=clean(next);if(line.isEmpty())continue;
                    String[] f=split(line);
                    switch(f[0]){
                        case "v" -> {
                            require(f.length>=4,"Invalid Wavefront vertex");
                            float x=scalar(f[1]),y=scalar(f[2]),z=scalar(f[3]);
                            if(f.length==5){float w=scalar(f[4]);require(w!=0,"Invalid homogeneous vertex");x/=w;y/=w;z/=w;}
                            require(Float.isFinite(x)&&Float.isFinite(y)&&Float.isFinite(z),"Invalid vertex");
                            vertices.add(new float[]{x,y,z});budget();
                        }
                        case "vt" -> {
                            require(f.length>=3,"Invalid Wavefront texture coordinate");
                            uv.add(new float[]{scalar(f[1]),scalar(f[2])});budget();
                        }
                        case "vn" -> {
                            require(f.length==4,"Invalid Wavefront normal");
                            normals.add(NexusObjGltf.normal(new double[]{scalar(f[1]),scalar(f[2]),scalar(f[3])}));budget();
                        }
                        case "f" -> {
                            require(f.length>=4,"Invalid Wavefront face");
                            Corner[] corners=new Corner[f.length-1];int[] ids=new int[corners.length];
                            for(int i=0;i<corners.length;i++){corners[i]=corner(f[i+1]);ids[i]=corners[i].v;}
                            String m=material,g=smooth;
                            NexusMesh.triangulate(vertices,ids,(a,b,c)->add(corners[a],corners[b],corners[c],m,g));
                        }
                        case "mtllib" -> {
                            String path=rest(line);require(!path.isBlank(),"Missing Wavefront material filename");
                            // Multiple explicit .mtl tokens or one literal
                            // filename, including spaces, are supported.
                            String[] parts=path.split("\\s+");
                            if(parts.length>1&&Arrays.stream(parts).allMatch(v->v.toLowerCase(Locale.ROOT).endsWith(".mtl")))
                                libraries.addAll(Arrays.asList(parts));
                            else libraries.add(unquote(path));
                        }
                        case "usemtl" -> {material=rest(line);require(!material.isBlank(),"Missing material name");}
                        case "s" -> {smooth=rest(line);if("off".equalsIgnoreCase(smooth)||"0".equals(smooth))smooth="";}
                        default -> {}
                    }
                }
            }
            require(triangles>0,"No actual Wavefront surface triangles");
        }
        float[] normal(Face face,Corner corner)throws IOException{
            if(corner.normal>=0)return normals.get(corner.normal);
            if(!face.smoothing.isEmpty())return NexusObjGltf.normal(sums.get(new Smooth(corner.v,face.smoothing)));
            return NexusObjGltf.normal(face.cross);
        }
        void library(String reference,byte[] raw)throws IOException{
            Material mat=null;
            try(NexusMeshLines lines=new NexusMeshLines(new ByteArrayInputStream(raw),true)){
                for(String next;(next=lines.readLine())!=null;){
                    active();String line=clean(next);if(line.isEmpty())continue;String[] f=split(line);
                    if("newmtl".equals(f[0])){
                        String id=rest(line);require(!id.isBlank()&&!materials.containsKey(id),"Repeated or empty Wavefront material");
                        mat=new Material(id);materials.put(id,mat);continue;
                    }
                    if(mat==null)continue; // file comments/header annotations
                    switch(f[0]){
                        case "Kd" -> {require(f.length==4,"Invalid diffuse material");for(int i=0;i<3;i++)mat.rgba[i]=unit(f[i+1]);}
                        case "d" -> {require(f.length==2,"Unsupported alpha material");mat.rgba[3]=unit(f[1]);}
                        case "Tr" -> {require(f.length==2,"Invalid transmission material");mat.rgba[3]=1-unit(f[1]);}
                        case "Ns" -> {require(f.length==2,"Invalid shininess");mat.roughness=(float)Math.sqrt(2/(Math.max(0,scalar(f[1]))+2));}
                        case "Pr" -> {require(f.length==2,"Invalid roughness");mat.roughness=unit(f[1]);}
                        case "Pm" -> {require(f.length==2,"Invalid metalness");mat.metallic=unit(f[1]);}
                        case "map_Kd" -> mat.diffuse=map(reference,rest(line),mat,true);
                        case "norm" -> mat.normal=map(reference,rest(line),mat,false);
                        case "map_d" -> mat.alpha=map(reference,rest(line),mat,false);
                        // An MTL bump map, opacity map, spectral reflectance or
                        // displacement is not equivalent to a normal/color map.
                        case "bump","map_Bump","map_bump","disp","decal","refl","map_Ks","map_Ns","map_Pr","map_Pm","map_Ke","map_Ka" -> mat.unresolved.add(f[0]);
                        default -> {}
                    }
                }
            }
        }
    }
    private static String unquote(String s){
        return s.length()>1&&s.startsWith("\"")&&s.endsWith("\"")?s.substring(1,s.length()-1):s;
    }
    private static String map(String parent,String raw,Material material,boolean diffuse)throws IOException{
        String[] parts=split(raw);int at=0;
        while(at<parts.length&&parts[at].startsWith("-")){
            String option=parts[at++];
            if(("-s".equals(option)||"-o".equals(option))&&diffuse){
                require(at+2<=parts.length,"Incomplete texture transform");
                float x=scalar(parts[at++]),y=scalar(parts[at++]);
                if("-s".equals(option))material.scale=new float[]{x,y};else material.offset=new float[]{x,y};
                if(at<parts.length){try{Float.parseFloat(parts[at]);at++;}catch(NumberFormatException ignored){}}
            }else if("-clamp".equals(option)&&diffuse){
                require(at<parts.length,"Invalid texture clamp");
                String value=parts[at++];require("on".equals(value)||"off".equals(value),"Invalid texture clamp");material.clamp="on".equals(value);
            }else throw new IOException("Unsupported Wavefront texture option: "+option);
        }
        require(at<parts.length,"Missing material texture");
        String path=unquote(String.join(" ",Arrays.copyOfRange(parts,at,parts.length)));
        return NexusGltfBundle.resolveResource(parent,resourcePath(path));
    }
    private static double length(double[] n){return Math.sqrt(n[0]*n[0]+n[1]*n[1]+n[2]*n[2]);}
    private static float[] normal(double[] n)throws IOException{
        double len=length(n);require(Double.isFinite(len)&&len>0,"Invalid Wavefront surface normal");
        return new float[]{(float)(n[0]/len),(float)(n[1]/len),(float)(n[2]/len)};
    }
    private static JSONArray arr(float[] values)throws JSONException{
        JSONArray a=new JSONArray();for(float v:values)a.put(v);return a;
    }
    private static int view(JSONArray views,int offset,int size,int target,int stride)throws JSONException{
        JSONObject v=new JSONObject().put("buffer",0).put("byteOffset",offset).put("byteLength",size);
        if(target!=0)v.put("target",target);if(stride!=0)v.put("byteStride",stride);
        int i=views.length();views.put(v);return i;
    }
    private static int accessor(JSONArray accessors,int view,int offset,int count,String type,float[] lo,float[] hi)throws JSONException{
        JSONObject a=new JSONObject().put("bufferView",view).put("byteOffset",offset).put("componentType",5126).put("count",count).put("type",type);
        if(lo!=null)a.put("min",arr(lo)).put("max",arr(hi));int i=accessors.length();accessors.put(a);return i;
    }
    private static String textureMime(byte[] raw)throws IOException{
        if(raw.length>=8&&(raw[0]&255)==137&&raw[1]=='P'&&raw[2]=='N'&&raw[3]=='G')return "image/png";
        if(raw.length>=3&&(raw[0]&255)==255&&(raw[1]&255)==216&&(raw[2]&255)==255)return "image/jpeg";
        return null;
    }
    private static android.graphics.Bitmap decoded(byte[] raw)throws IOException{
        android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
        require(options.outWidth>0&&options.outHeight>0,"Unsupported or corrupt Wavefront texture");
        long pixels=Math.multiplyExact((long)options.outWidth,options.outHeight);
        require(pixels<=NexusGltfWorkspace.heapRoom()/16,"Full-resolution material texture workspace unavailable");
        return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ByteBuffer.wrap(raw)),(decoder,info,source)->{
            decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setOnPartialImageListener(error->false);
        });
    }
    private static byte[] png(android.graphics.Bitmap bitmap)throws IOException{
        Binary out=new Binary(NexusGltfWorkspace.heapRoom()/4);
        OutputStream bounded=new OutputStream(){
            @Override public void write(int v)throws IOException{out.admit(1);out.write(v);}
            @Override public void write(byte[] b,int at,int n)throws IOException{out.admit(n);out.write(b,at,n);}
        };
        require(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bounded)&&out.size()>0,"Texture conversion failed");
        return out.toByteArray();
    }
    /** Preserve independent opacity maps as the actual alpha channel. No
     * lower-resolution export: the output retains the larger source raster
     * dimension, and the owner-controlled source files stay unchanged. */
    private static byte[] withAlpha(byte[] diffuse,byte[] opacity)throws IOException{
        android.graphics.Bitmap a=decoded(opacity),c=null,result=null;
        try{
            if(diffuse!=null)c=decoded(diffuse);
            int w=Math.max(a.getWidth(),c==null?0:c.getWidth()),h=Math.max(a.getHeight(),c==null?0:c.getHeight());
            require((long)w*h<=NexusGltfWorkspace.heapRoom()/20,"Full-resolution opacity compositing workspace unavailable");
            result=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888);
            int[] row=new int[w];
            for(int y=0;y<h;y++){
                active();
                for(int x=0;x<w;x++){
                    int ap=a.getPixel((int)((long)x*a.getWidth()/w),(int)((long)y*a.getHeight()/h));
                    int cp=c==null?0xffffffff:c.getPixel((int)((long)x*c.getWidth()/w),(int)((long)y*c.getHeight()/h));
                    int intensity=(((ap>>>16)&255)+((ap>>>8)&255)+(ap&255))/3;
                    int alpha=(intensity*(cp>>>24)*(ap>>>24)+32512)/65025;
                    row[x]=(cp&0x00ffffff)|(alpha<<24);
                }
                result.setPixels(row,0,w,0,y,w,1);
            }
            return png(result);
        }finally{if(result!=null)result.recycle();if(c!=null)c.recycle();a.recycle();}
    }
    private static int texture(Binary bin,JSONArray views,JSONArray images,JSONArray textures,JSONArray samplers,
                               Map<String,Integer> loaded,NexusGltfEmbedded.Resource resources,String path,String alpha,boolean clamp)throws IOException,JSONException{
        String key=path+"\u0000"+alpha+"\u0000"+clamp;Integer existing=loaded.get(key);if(existing!=null)return existing;
        byte[] raw=path==null?null:fetch(resources,path);
        if(alpha!=null)raw=withAlpha(raw,fetch(resources,alpha));
        require(raw!=null,"Missing material texture");
        String mime=textureMime(raw);
        if(mime==null){
            android.graphics.Bitmap converted=decoded(raw);
            try{raw=png(converted);mime="image/png";}finally{converted.recycle();}
        }
        int v=view(views,bin.size(),raw.length,0,0);bin.bytes(raw);
        int i=images.length();images.put(new JSONObject().put("bufferView",v).put("mimeType",mime));
        int sampler=samplers.length();samplers.put(new JSONObject().put("wrapS",clamp?33071:10497).put("wrapT",clamp?33071:10497));
        int t=textures.length();textures.put(new JSONObject().put("source",i).put("sampler",sampler));loaded.put(key,t);return t;
    }
    static byte[] asGlb(byte[] input,NexusGltfEmbedded.Resource resources)throws IOException{
        try{
            long workspace=Math.min(NexusGltfWorkspace.conversionLimit(),NexusGltfWorkspace.heapRoom()/4);
            require(workspace>input.length,"Insufficient Wavefront renderer workspace");
            Scene s=new Scene(workspace-input.length);s.read(input);
            for(String library:s.libraries){
                String normalized=NexusGltfBundle.resolveResource("model.obj",resourcePath(library));
                s.library(normalized,fetch(resources,normalized));
            }
            Binary bin=new Binary(Math.min(workspace-input.length,NexusGltfWorkspace.heapRoom()/4));
            JSONArray views=new JSONArray(),accessors=new JSONArray(),primitives=new JSONArray(),materials=new JSONArray(),
                images=new JSONArray(),textures=new JSONArray(),samplers=new JSONArray();
            Map<String,Integer> loaded=new HashMap<>();
            JSONArray unsupported=new JSONArray();
            for(var group:s.groups.entrySet()){
                active();Material mat=s.materials.get(group.getKey());
                require(mat!=null,"Missing referenced Wavefront material: "+group.getKey());
                for(String map:mat.unresolved)unsupported.put(mat.name+": "+map);
                JSONObject pbr=new JSONObject().put("baseColorFactor",arr(mat.rgba)).put("metallicFactor",mat.metallic).put("roughnessFactor",mat.roughness);
                JSONObject m=new JSONObject().put("name",mat.name).put("pbrMetallicRoughness",pbr).put("doubleSided",true);
                boolean textured=mat.diffuse!=null||mat.normal!=null||mat.alpha!=null;
                if(mat.diffuse!=null||mat.alpha!=null){
                    if(mat.alpha!=null)require(Arrays.equals(mat.scale,new float[]{1,1})&&Arrays.equals(mat.offset,new float[]{0,0}),
                        "Independent opacity texture transforms require separate coordinates");
                    int t=texture(bin,views,images,textures,samplers,loaded,resources,mat.diffuse,mat.alpha,mat.clamp);
                    pbr.put("baseColorTexture",new JSONObject().put("index",t));
                }
                if(mat.normal!=null){
                    require(Arrays.equals(mat.scale,new float[]{1,1})&&Arrays.equals(mat.offset,new float[]{0,0}),"Different material texture transforms need distinct coordinates");
                    int t=texture(bin,views,images,textures,samplers,loaded,resources,mat.normal,null,false);
                    m.put("normalTexture",new JSONObject().put("index",t));
                }
                if(mat.rgba[3]<1||mat.diffuse!=null||mat.alpha!=null)m.put("alphaMode","BLEND");
                int materialIndex=materials.length();materials.put(m);
                float[] lo={Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY},hi={-Float.MAX_VALUE,-Float.MAX_VALUE,-Float.MAX_VALUE};
                int count=Math.multiplyExact(group.getValue().size(),3),offset=bin.size(),stride=textured?32:24;
                bin.admit((long)count*stride);
                for(Face f:group.getValue()){
                    active();for(Corner q:List.of(f.a,f.b,f.c)){
                        float[] p=s.vertices.get(q.v),n=s.normal(f,q);
                        for(int k=0;k<3;k++){bin.f(p[k]);lo[k]=Math.min(lo[k],p[k]);hi[k]=Math.max(hi[k],p[k]);}
                        for(float v:n)bin.f(v);
                        if(textured){
                            require(q.tex>=0,"Textured Wavefront surface has no authored UV");
                            float[] uv=s.uv.get(q.tex);bin.f(uv[0]*mat.scale[0]+mat.offset[0]);bin.f(1-(uv[1]*mat.scale[1]+mat.offset[1]));
                        }
                    }
                }
                int v=view(views,offset,bin.size()-offset,34962,stride);
                JSONObject attrs=new JSONObject().put("POSITION",accessor(accessors,v,0,count,"VEC3",lo,hi))
                    .put("NORMAL",accessor(accessors,v,12,count,"VEC3",null,null));
                if(textured)attrs.put("TEXCOORD_0",accessor(accessors,v,24,count,"VEC2",null,null));
                primitives.put(new JSONObject().put("attributes",attrs).put("material",materialIndex).put("mode",4));
            }
            JSONObject root=new JSONObject().put("asset",new JSONObject().put("version","2.0").put("generator","Nexus Wavefront rendering"))
                .put("extras",new JSONObject().put("nexusObj",new JSONObject().put("unappliedMaterialMaps",unsupported).put("zeroAreaFaces",s.degenerate)))
                .put("scene",0).put("scenes",new JSONArray().put(new JSONObject().put("nodes",new JSONArray().put(0))))
                .put("nodes",new JSONArray().put(new JSONObject().put("mesh",0)))
                .put("meshes",new JSONArray().put(new JSONObject().put("primitives",primitives)))
                .put("buffers",new JSONArray().put(new JSONObject().put("byteLength",bin.size())))
                .put("bufferViews",views).put("accessors",accessors).put("materials",materials);
            if(images.length()>0)root.put("images",images).put("textures",textures).put("samplers",samplers);
            byte[] metadata=root.toString().getBytes(StandardCharsets.UTF_8);long padded=(metadata.length+3L)&~3L;
            long total=28+padded+bin.size();
            require(total<=workspace&&total<=NexusGltfWorkspace.heapRoom()/2&&total<=Integer.MAX_VALUE,"Wavefront GLB renderer workspace exceeded");
            ByteBuffer out=ByteBuffer.allocate((int)total).order(ByteOrder.LITTLE_ENDIAN);
            out.putInt(0x46546c67).putInt(2).putInt(out.capacity()).putInt((int)padded).putInt(0x4e4f534a).put(metadata);
            while(out.position()<20+padded)out.put((byte)' ');
            out.putInt(bin.size()).putInt(0x004e4942);bin.append(out);return out.array();
        }catch(IOException failure){throw failure;}
        catch(Exception failure){throw new IOException("Could not normalize authored Wavefront geometry and materials",failure);}
    }
}
