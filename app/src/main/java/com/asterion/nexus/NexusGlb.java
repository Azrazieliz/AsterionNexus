package com.asterion.nexus;

import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Static glTF 2.0 geometry preview. Reject external buffers, required
 * extensions, skinning, morphing and nontriangle topology rather than
 * guessing the shape. Embedded materials are retained but not rendered. */
final class NexusGlb {
    private final JSONObject root;
    private final Binary data;
    private final long bufferLength;
    private final boolean geometryOnly;
    @FunctionalInterface interface RangeReader {byte[] read(long offset,int count)throws Exception;}
    private interface Binary {
        long limit();
        int value(long offset,int width)throws IOException;
        default float coordinate(long offset)throws IOException{return Float.intBitsToFloat(value(offset,4));}
    }
    private static final class BufferBinary implements Binary {
        private final ByteBuffer buffer;
        BufferBinary(ByteBuffer buffer){this.buffer=buffer;}
        public long limit(){return buffer.limit();}
        public int value(long offset,int width){
            int at=Math.toIntExact(offset);
            return width==1?buffer.get(at)&255:width==2?buffer.getShort(at)&65535:buffer.getInt(at);
        }
    }
    /** Small access-order windows; only positions/index bytes actually
     * consumed by the static scene are fetched, never unrelated BIN data.
     * Resource limits on the retained geometry remain measured separately. */
    private static final class RangeBinary implements Binary {
        private static final int PAGE=256*1024;
        private final RangeReader reader;
        private final long offset,length;
        private final LinkedHashMap<Long,byte[]> pages=new LinkedHashMap<>(16,.75f,true);
        RangeBinary(RangeReader reader,long offset,long length){this.reader=reader;this.offset=offset;this.length=length;}
        public long limit(){return length;}
        private int octet(long at)throws IOException{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("GLB preview cancelled");
            require(at>=0&&at<length,"GLB binary range invalid");
            long page=at/PAGE*PAGE;
            byte[] bytes=pages.get(page);
            if(bytes==null){
                int count=(int)Math.min(PAGE,length-page);
                bytes=exact(reader,offset+page,count);
                if(pages.size()>=16)pages.remove(pages.keySet().iterator().next());
                pages.put(page,bytes);
            }
            return bytes[(int)(at-page)]&255;
        }
        public int value(long at,int width)throws IOException{
            int result=0;
            for(int i=0;i<width;i++)result|=octet(at+i)<<(8*i);
            return result;
        }
    }
    private static byte[] exact(RangeReader reader,long offset,int count)throws IOException{
        try{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("GLB preview cancelled");
            byte[] bytes=reader.read(offset,count);
            require(bytes!=null&&bytes.length==count,"Incomplete GLB source range");
            return bytes;
        }catch(IOException failure){throw failure;}catch(Exception failure){throw new IOException("GLB source range unavailable",failure);}
    }
    private final NexusMesh.Builder builder=new NexusMesh.Builder();
    private final HashSet<Integer> visited=new HashSet<>();
    private record PendingNode(int id,double[] parent){}
    private NexusGlb(JSONObject root,Binary data,boolean geometryOnly)throws Exception{
        this.root=root;this.data=data;this.geometryOnly=geometryOnly;
        require("2.0".equals(root.getJSONObject("asset").getString("version")),"Unsupported glTF version");
        require(root.optJSONArray("extensionsRequired")==null||root.getJSONArray("extensionsRequired").length()==0,"Required glTF extension unsupported");
        require(root.optJSONArray("animations")==null||root.getJSONArray("animations").length()==0,"Animated glTF requires animation renderer");
        JSONArray buffers=root.getJSONArray("buffers");
        require(buffers.length()==1,"GLB requires one embedded buffer");
        JSONObject buffer=buffers.getJSONObject(0);
        require(!buffer.has("uri"),"External glTF buffers unavailable");
        bufferLength=buffer.getLong("byteLength");
        require(bufferLength>0&&bufferLength<=data.limit()&&data.limit()-bufferLength<=3,"Invalid GLB buffer length");
        builder.materials=root.optJSONArray("materials")!=null||root.optJSONArray("textures")!=null;
        if(geometryOnly)require(!builder.materials&&!root.has("images")&&!root.has("skins")&&
            !root.has("extensions")&&!root.has("extensionsUsed"),"Static geometry preview requires an unmaterialized ordinary GLB");
    }
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    static NexusMesh open(byte[] bytes)throws IOException{
        try{
            require(bytes.length>=28,"GLB size invalid");
            ByteBuffer input=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            require(input.getInt()==0x46546c67&&input.getInt()==2&&input.getInt()==bytes.length,"Invalid GLB header");
            JSONObject json=null;ByteBuffer bin=null;
            while(input.remaining()>0){
                require(input.remaining()>=8,"Incomplete GLB chunk");
                int length=input.getInt(),type=input.getInt();
                require(length>=0&&length%4==0&&length<=input.remaining(),"Invalid GLB chunk size");
                if(type==0x4e4f534a){
                    require(json==null&&bin==null&&length<=NexusGltfWorkspace.heapRoom()/6,"GLB metadata workspace exceeded");
                    ByteBuffer raw=input.slice();raw.limit(length);input.position(input.position()+length);
                    String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(raw).toString();
                    json=new JSONObject(text);
                }else if(type==0x004e4942){
                    require(json!=null&&bin==null,"Invalid GLB binary chunk");
                    bin=input.slice().order(ByteOrder.LITTLE_ENDIAN);bin.limit(length);
                    input.position(input.position()+length);
                }else throw new IOException("Unknown GLB chunk");
            }
            require(json!=null&&bin!=null,"Missing GLB geometry");
            return new NexusGlb(json,new BufferBinary(bin),false).scene();
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("Invalid GLB: "+e.getClass().getSimpleName(),e);}
    }
    /** Exact static self-contained GLB subset. Chunk extent/header and
     * metadata are complete; the binary is used only through its validated
     * geometry accessors. This is a preview, not full original certification. */
    static NexusMesh openStaticRanges(long size,RangeReader reader)throws IOException{
        try{
            require(size>=28&&size<=0xffffffffL,"GLB container extent invalid");
            ByteBuffer head=ByteBuffer.wrap(exact(reader,0,20)).order(ByteOrder.LITTLE_ENDIAN);
            require(head.getInt()==0x46546c67&&head.getInt()==2&&Integer.toUnsignedLong(head.getInt())==size,"Invalid GLB header");
            long metadata=Integer.toUnsignedLong(head.getInt());
            require(head.getInt()==0x4e4f534a&&metadata>0&&metadata%4==0&&metadata<=size-28&&
                metadata<=NexusGltfWorkspace.heapRoom()/6&&metadata<=Integer.MAX_VALUE-16L,"GLB metadata workspace exceeded");
            byte[] jsonBytes=new byte[(int)metadata];
            int at=0;
            while(at<jsonBytes.length){
                int n=Math.min(256*1024,jsonBytes.length-at);
                System.arraycopy(exact(reader,20L+at,n),0,jsonBytes,at,n);at+=n;
            }
            String jsonText=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(jsonBytes)).toString();
            JSONObject json=new JSONObject(jsonText);
            ByteBuffer bin=ByteBuffer.wrap(exact(reader,20L+metadata,8)).order(ByteOrder.LITTLE_ENDIAN);
            long length=Integer.toUnsignedLong(bin.getInt());
            require(bin.getInt()==0x004e4942&&length>0&&length%4==0&&28L+metadata+length==size,"Invalid exact GLB binary extent");
            return new NexusGlb(json,new RangeBinary(reader,28L+metadata,length),true).scene();
        }catch(IOException failure){throw failure;}catch(Exception failure){throw new IOException("Static GLB geometry unavailable",failure);}
    }
    private JSONObject get(String array,int id)throws Exception{
        JSONArray list=root.getJSONArray(array);
        require(id>=0&&id<list.length(),"GLB index outside "+array);
        return list.getJSONObject(id);
    }
    private NexusMesh scene()throws Exception{
        JSONObject scene=get("scenes",root.optInt("scene",0));
        JSONArray list=scene.getJSONArray("nodes");
        ArrayDeque<PendingNode> pending=new ArrayDeque<>();
        double[] base=identity();
        require(256L*list.length()<=NexusGltfWorkspace.heapRoom()/2,"Scene traversal workspace exceeded");
        for(int i=list.length()-1;i>=0;i--)pending.push(new PendingNode(list.getInt(i),base));
        while(!pending.isEmpty()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("GLB cancelled");
            PendingNode next=pending.pop();node(next.id,next.parent,pending);
            require(256L*(pending.size()+(long)visited.size())<=NexusGltfWorkspace.heapRoom()/2,"Scene traversal workspace exceeded");
        }
        return builder.finish();
    }
    private static double[] identity(){double[] a=new double[16];a[0]=a[5]=a[10]=a[15]=1;return a;}
    private static double[] mul(double[] a,double[] b){
        double[] c=new double[16];
        for(int col=0;col<4;col++)for(int row=0;row<4;row++)for(int k=0;k<4;k++)c[col*4+row]+=a[k*4+row]*b[col*4+k];
        return c;
    }
    private static double[] vector(JSONObject object,String key,double[] defaults)throws Exception{
        if(!object.has(key))return defaults;
        JSONArray list=object.getJSONArray(key);
        require(list.length()==defaults.length,"Invalid node transform");
        double[] out=new double[defaults.length];
        for(int i=0;i<out.length;i++){out[i]=list.getDouble(i);require(Double.isFinite(out[i])&&Math.abs(out[i])<=1e20,"Invalid node transform value");}
        return out;
    }
    private static double[] transform(JSONObject n)throws Exception{
        if(n.has("matrix")){
            require(!n.has("translation")&&!n.has("rotation")&&!n.has("scale"),"Conflicting node transforms");
            double[] m=vector(n,"matrix",identity());
            require(m[3]==0&&m[7]==0&&m[11]==0&&m[15]==1,"Non-affine node matrix");
            return m;
        }
        double[] t=vector(n,"translation",new double[]{0,0,0}),s=vector(n,"scale",new double[]{1,1,1}),
            q=vector(n,"rotation",new double[]{0,0,0,1});
        double len=Math.sqrt(q[0]*q[0]+q[1]*q[1]+q[2]*q[2]+q[3]*q[3]);
        require(Math.abs(len-1)<.001,"Non-unit node quaternion");
        double x=q[0]/len,y=q[1]/len,z=q[2]/len,w=q[3]/len;
        double[] m=identity();
        m[0]=(1-2*y*y-2*z*z)*s[0];m[1]=(2*x*y+2*z*w)*s[0];m[2]=(2*x*z-2*y*w)*s[0];
        m[4]=(2*x*y-2*z*w)*s[1];m[5]=(1-2*x*x-2*z*z)*s[1];m[6]=(2*y*z+2*x*w)*s[1];
        m[8]=(2*x*z+2*y*w)*s[2];m[9]=(2*y*z-2*x*w)*s[2];m[10]=(1-2*x*x-2*y*y)*s[2];
        m[12]=t[0];m[13]=t[1];m[14]=t[2];return m;
    }
    private void node(int id,double[] parent,ArrayDeque<PendingNode> pending)throws Exception{
        require(visited.add(id),"Cyclic or repeated scene node");
        JSONObject n=get("nodes",id);
        require(!n.has("skin")&&!n.has("weights")&&!n.has("extensions"),"Unsupported node deformation or extension");
        double[] world=mul(parent,transform(n));
        if(n.has("mesh")){
            JSONObject mesh=get("meshes",n.getInt("mesh"));
            require(!mesh.has("weights"),"Morph mesh unsupported");
            JSONArray primitives=mesh.getJSONArray("primitives");
            for(int i=0;i<primitives.length();i++)primitive(primitives.getJSONObject(i),world);
        }
        JSONArray children=n.optJSONArray("children");
        if(children!=null){
            require(256L*(pending.size()+(long)visited.size()+children.length())<=NexusGltfWorkspace.heapRoom()/2,"Scene traversal workspace exceeded");
            for(int i=children.length()-1;i>=0;i--)pending.push(new PendingNode(children.getInt(i),world));
        }
    }
    private final class Accessor{
        final int count,stride,type;
        final long start;
        Accessor(int id,boolean position)throws Exception{
            JSONObject a=get("accessors",id);
            require(!a.has("sparse")&&!a.optBoolean("normalized",false),"Sparse/normalized accessor unsupported");
            type=a.getInt("componentType");count=a.getInt("count");
            int width;
            if(position){
                require(type==5126&&"VEC3".equals(a.getString("type")),"Position accessor must be float VEC3");
                width=12;
            }else{
                require("SCALAR".equals(a.getString("type"))&&(type==5121||type==5123||type==5125),"Index format unsupported");
                width=type==5121?1:type==5123?2:4;
            }
            JSONObject view=get("bufferViews",a.getInt("bufferView"));
            require(view.getInt("buffer")==0&&!view.has("extensions"),"External/compressed buffer unsupported");
            long offset=view.optLong("byteOffset",0),length=view.getLong("byteLength"),relative=a.optLong("byteOffset",0);
            stride=view.optInt("byteStride",width);
            int component=position?4:width;
            require(count>0&&offset>=0&&length>0&&relative>=0&&stride>=width&&stride<=252&&stride%component==0&&
                offset<=bufferLength&&length<=bufferLength-offset&&relative<=length&&
                (offset+relative)%component==0&&(long)(count-1)*stride+width<=length-relative,"Accessor exceeds buffer bounds");
            start=offset+relative;
        }
        int index(int i)throws IOException{
            require(i>=0&&i<count,"Index outside accessor");
            long at=start+(long)i*stride;
            long v=type==5121?data.value(at,1):type==5123?data.value(at,2):Integer.toUnsignedLong(data.value(at,4));
            require(v<=Integer.MAX_VALUE,"Index overflow");return (int)v;
        }
        float[] position(int i,double[] m)throws IOException{
            require(i>=0&&i<count,"Vertex index outside accessor");
            long at=start+(long)i*stride;double x=data.coordinate(at),y=data.coordinate(at+4),z=data.coordinate(at+8);
            float[] out=new float[3];
            for(int k=0;k<3;k++){
                double v=m[k]*x+m[k+4]*y+m[k+8]*z+m[k+12];
                require(Double.isFinite(v)&&Math.abs(v)<=1e20,"Invalid transformed position");out[k]=(float)v;
            }
            return out;
        }
    }
    private void primitive(JSONObject p,double[] world)throws Exception{
        require(p.optInt("mode",4)==4&&!p.has("targets")&&!p.has("extensions"),"Only static triangle primitives supported");
        JSONObject attrs=p.getJSONObject("attributes");
        require(!attrs.has("JOINTS_0")&&!attrs.has("WEIGHTS_0"),"Skin attributes unsupported");
        if(geometryOnly){
            require(!p.has("material"),"Authored material preview requires renderer");
            for(Iterator<String> it=attrs.keys();it.hasNext();){
                String attr=it.next();
                require(attr.equals("POSITION")||attr.equals("NORMAL")||attr.equals("TANGENT")||
                    attr.startsWith("TEXCOORD_"),"Authored vertex color or deformation requires renderer");
            }
        }
        Accessor positions=new Accessor(attrs.getInt("POSITION"),true);
        Accessor indices=p.has("indices")?new Accessor(p.getInt("indices"),false):null;
        int count=indices==null?positions.count:indices.count;
        require(count>0&&count%3==0,"Triangle count invalid");
        builder.reserve(0,builder.length/9L+count/3L);
        for(int i=0;i<count;i+=3){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("GLB cancelled");
            float[] a=positions.position(indices==null?i:indices.index(i),world);
            float[] b=positions.position(indices==null?i+1:indices.index(i+1),world);
            float[] c=positions.position(indices==null?i+2:indices.index(i+2),world);
            builder.triangle(a[0],a[1],a[2],b[0],b[1],b[2],c[0],c[1],c[2]);
        }
    }
}
