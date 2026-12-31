package com.asterion.nexus;

import org.json.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;

/** Structural validation before JNI. All offsets are checked against the
 * actual admitted binary chunk. Compressed payload decoding remains the
 * native renderer's responsibility; its encoded ranges are checked here. */
final class NexusGltfStructure {
    private static void require(boolean valid,String message)throws IOException{
        if(!valid)throw new IOException("glTF: "+message);
    }
    private static JSONArray list(JSONObject o,String key)throws JSONException{
        return o.has(key)?o.getJSONArray(key):new JSONArray();
    }
    private static long integer(JSONObject o,String key,long fallback)throws Exception{
        if(!o.has(key))return fallback;
        Object v=o.get(key);
        require(v instanceof Number,"non-numeric "+key);
        double n=((Number)v).doubleValue();
        require(Double.isFinite(n)&&n>=0&&n<=0xffffffffL&&n==Math.floor(n),"invalid integer "+key);
        return (long)n;
    }
    private static int ref(JSONObject o,String key,int count)throws Exception{
        long n=integer(o,key,-1);
        require(n>=0&&n<count,"invalid "+key+" reference");
        return (int)n;
    }
    private static int ref(JSONArray a,int i,int count)throws Exception{
        Object v=a.get(i);
        require(v instanceof Number,"non-numeric array reference");
        double n=((Number)v).doubleValue();
        require(Double.isFinite(n)&&n>=0&&n<count&&n==Math.floor(n),"invalid array reference");
        return (int)n;
    }
    private static void optional(JSONObject o,String key,int count)throws Exception{
        if(o.has(key))ref(o,key,count);
    }
    private static int component(long type)throws IOException{
        return switch((int)type){
            case 5120,5121->1;
            case 5122,5123->2;
            case 5125,5126->4;
            default->throw new IOException("glTF: unsupported accessor component type");
        };
    }
    private static int extent(String type,int component)throws IOException{
        return switch(type){
            case "SCALAR"->component;
            case "VEC2"->2*component;
            case "VEC3"->3*component;
            case "VEC4"->4*component;
            case "MAT2"->2*((2*component+3)&~3);
            case "MAT3"->3*((3*component+3)&~3);
            case "MAT4"->4*((4*component+3)&~3);
            default->throw new IOException("glTF: invalid accessor shape");
        };
    }
    private record View(long offset,long length,long stride,boolean compressed){}
    private record Sparse(long count,View indices,long indexOffset,int indexSize,View values,long valueOffset){}
    private record Access(long count,long type,String shape,View view,long offset,Sparse sparse){}
    private static int lastExtent(String shape,int width,int stride){
        // Matrix column starts are 4-byte aligned. The padding after
        // the final column may be absent from the last stored element.
        if(shape.equals("MAT2"))return ((2*width+3)&~3)+2*width;
        if(shape.equals("MAT3"))return 2*((3*width+3)&~3)+3*width;
        return stride;
    }
    private static long maxIndex(NexusGeometryByteAccess binary,Access a,long[] budget)throws IOException{
        int width=component(a.type);
        Sparse sparse=a.sparse;
        if((a.view!=null&&a.view.compressed)||(sparse!=null&&(sparse.indices.compressed||sparse.values.compressed)))return -1;
        if(a.view==null&&sparse==null)return 0;
        // An implicit zero-filled accessor with sparse substitutions need
        // only visit the actual stored sparse values.
        long work=a.view==null?sparse.count:a.count;
        require(work<=budget[0],"index validation working extent");budget[0]-=work;
        if(a.view==null){
            long max=0;
            for(long i=0;i<sparse.count;i++){
                if((i&4095)==0&&Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Model opening cancelled");
                max=Math.max(max,unsigned(binary,(sparse.values.offset+sparse.valueOffset+i*width),width));
            }
            return max;
        }
        long step=a.view.stride==0?width:a.view.stride,si=0,next=-1,max=0;
        if(sparse!=null)next=unsigned(binary,(sparse.indices.offset+sparse.indexOffset),sparse.indexSize);
        for(long i=0;i<a.count;i++){
            if((i&4095)==0&&Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Model opening cancelled");
            long value;
            if(i==next){
                value=unsigned(binary,(sparse.values.offset+sparse.valueOffset+si*width),width);
                si++;
                next=si<sparse.count?unsigned(binary,(sparse.indices.offset+sparse.indexOffset+si*sparse.indexSize),sparse.indexSize):-1;
            }else value=unsigned(binary,(a.view.offset+a.offset+i*step),width);
            max=Math.max(max,value);
        }
        return max;
    }
    private static void range(View v,long offset,long count,long stride,long size,int alignment)throws IOException{
        require(offset>=0&&count>0&&stride>=size&&size>0,"invalid accessor range");
        require(offset%alignment==0&&(v.offset+offset)%alignment==0&&stride%alignment==0,"misaligned accessor");
        require(offset<=v.length&&size<=v.length-offset,"accessor begins outside view");
        require(count-1<=(v.length-offset-size)/stride,"accessor ends outside view");
    }
    private static long unsigned(NexusGeometryByteAccess bin,long offset,int size)throws IOException{
        return switch(size){
            case 1->Byte.toUnsignedInt(bin.get(offset));
            case 2->Short.toUnsignedInt(bin.getShort(offset));
            case 4->Integer.toUnsignedLong(bin.getInt(offset));
            default->throw new IOException("glTF: invalid sparse index width");
        };
    }
    static void verify(JSONObject root,ByteBuffer binary,long declared)throws Exception{
        verify(root,binary,declared,Math.max(declared,NexusGltfWorkspace.heapRoom()/2));
    }
    static void verify(JSONObject root,ByteBuffer binary,long declared,long maximumAccessorBytes)throws Exception{
        verify(root,binary,declared,maximumAccessorBytes,Long.MAX_VALUE);
    }
    static long verify(JSONObject root,ByteBuffer binary,long declared,long maximumAccessorBytes,long maximumGeometryBytes)throws Exception{
        return verify(root,NexusGeometryByteAccess.wrap(binary),declared,maximumAccessorBytes,maximumGeometryBytes);
    }
    static long verify(JSONObject root,NexusGeometryByteAccess binary,long declared,long maximumAccessorBytes,long maximumGeometryBytes)throws Exception{
        require(declared<=binary.capacity(),"binary extent mismatch");
        long geometry=0L;
        JSONArray rawViews=list(root,"bufferViews"),rawAccess=list(root,"accessors"),
            images=list(root,"images"),textures=list(root,"textures"),samplers=list(root,"samplers"),
            materials=list(root,"materials"),meshes=list(root,"meshes"),nodes=list(root,"nodes"),
            scenes=list(root,"scenes"),skins=list(root,"skins"),cameras=list(root,"cameras"),
            animations=list(root,"animations");
        View[] views=new View[rawViews.length()];
        for(int i=0;i<views.length;i++){
            JSONObject o=rawViews.getJSONObject(i);
            long start=integer(o,"byteOffset",0),length=integer(o,"byteLength",-1),stride=integer(o,"byteStride",0);
            require(integer(o,"buffer",-1)==0&&length>0&&start<=declared&&length<=declared-start,"buffer view extent");
            require(!o.has("byteStride")||stride>=4&&stride<=252&&stride%4==0,"invalid buffer stride");
            JSONObject extensions=o.optJSONObject("extensions");
            JSONObject meshopt=extensions==null?null:extensions.optJSONObject("EXT_meshopt_compression");
            if(meshopt!=null){
                long begin=integer(meshopt,"byteOffset",0),bytes=integer(meshopt,"byteLength",-1),
                    count=integer(meshopt,"count",-1),step=integer(meshopt,"byteStride",-1);
                require(integer(meshopt,"buffer",-1)==0&&bytes>0&&begin<=declared&&bytes<=declared-begin,
                    "compressed mesh extent");
                require(count>0&&step>0&&count<=length/step&&count*step==length,"compressed decoded extent");
                geometry=Math.addExact(geometry,Math.multiplyExact(length,2L));
                require(geometry<=maximumGeometryBytes,"decoded geometry workspace");
            }
            views[i]=new View(start,length,stride,meshopt!=null);
        }
        Access[] access=new Access[rawAccess.length()];
        // The budget counts actual sparse entries visited, not characters,
        // media types or an owner's catalogue size. Reject an asset that
        // multiplies the same sparse payload into unbounded validation work.
        long sparseBudget=declared;
        for(int i=0;i<access.length;i++){
            JSONObject o=rawAccess.getJSONObject(i);
            long count=integer(o,"count",-1),type=integer(o,"componentType",-1),offset=integer(o,"byteOffset",0);
            String shape=o.getString("type");int width=component(type),size=extent(shape,width);
            require(count>0&&count<=maximumAccessorBytes/size,"accessor working extent");
            // Native decoded/upload copies, including sparse and compressed
            // accessors. Count actual logical elements, not compressed source
            // bytes or a fixed model cardinality.
            geometry=Math.addExact(geometry,Math.multiplyExact(count*size,2L));
            require(geometry<=maximumGeometryBytes,"decoded geometry workspace");
            int alignment=shape.startsWith("MAT")?Math.max(4,width):width;
            View view=null;
            int last=lastExtent(shape,width,size);
            if(o.has("bufferView")){
                view=views[ref(o,"bufferView",views.length)];
                long stride=view.stride==0?size:view.stride;
                require(stride>=size,"accessor stride shorter than element");
                range(view,offset,count,stride,last,alignment);
            }else require(offset==0,"offset without buffer view");
            if(o.has("normalized"))require(type!=5125&&type!=5126||!o.getBoolean("normalized"),"invalid normalized component");
            JSONObject sparse=o.optJSONObject("sparse");
            Sparse sparseLayout=null;
            if(sparse!=null){
                long n=integer(sparse,"count",-1);
                require(n>0&&n<=count,"sparse count");
                JSONObject ix=sparse.getJSONObject("indices"),values=sparse.getJSONObject("values");
                long t=integer(ix,"componentType",-1);
                require(t==5121||t==5123||t==5125,"sparse index component");
                int step=component(t);
                View iv=views[ref(ix,"bufferView",views.length)],vv=views[ref(values,"bufferView",views.length)];
                long io=integer(ix,"byteOffset",0),vo=integer(values,"byteOffset",0);
                require(iv.stride==0&&vv.stride==0,"invalid sparse buffer view stride");
                range(iv,io,n,step,step,step);range(vv,vo,n,size,last,alignment);
                sparseLayout=new Sparse(n,iv,io,step,vv,vo);
                require(n<=sparseBudget,"sparse validation working extent");sparseBudget-=n;
                long prev=-1;
                for(long j=0;!iv.compressed&&j<n;j++){
                    if((j&4095)==0&&Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Model opening cancelled");
                    long value=unsigned(binary,(iv.offset+io+j*step),step);
                    require(value>prev&&value<count,"sparse indices not ordered/in range");prev=value;
                }
            }
            access[i]=new Access(count,type,shape,view,offset,sparseLayout);
        }
        for(int i=0;i<images.length();i++){
            JSONObject image=images.getJSONObject(i);
            ref(image,"bufferView",views.length);
            require(!image.has("uri")&&!image.optString("mimeType").isBlank(),"invalid embedded image");
        }
        for(int i=0;i<textures.length();i++){
            JSONObject tex=textures.getJSONObject(i);
            optional(tex,"source",images.length());optional(tex,"sampler",samplers.length());
            JSONObject ext=tex.optJSONObject("extensions");
            if(ext!=null)for(String key:new String[]{"KHR_texture_basisu","EXT_texture_webp","MSFT_texture_dds"}){
                if(ext.has(key))ref(ext.getJSONObject(key),"source",images.length());
            }
        }
        for(int i=0;i<materials.length();i++){
            JSONObject m=materials.getJSONObject(i),pbr=m.optJSONObject("pbrMetallicRoughness");
            for(String key:new String[]{"normalTexture","occlusionTexture","emissiveTexture"})
                if(m.has(key))ref(m.getJSONObject(key),"index",textures.length());
            if(pbr!=null)for(String key:new String[]{"baseColorTexture","metallicRoughnessTexture"})
                if(pbr.has(key))ref(pbr.getJSONObject(key),"index",textures.length());
        }
        long[] maxIndices=new long[access.length];Arrays.fill(maxIndices,Long.MIN_VALUE);
        long[] indexBudget={declared};
        for(int i=0;i<meshes.length();i++){
            JSONArray primitives=meshes.getJSONObject(i).getJSONArray("primitives");
            require(primitives.length()>0,"empty mesh");
            for(int j=0;j<primitives.length();j++){
                JSONObject p=primitives.getJSONObject(j),attrs=p.getJSONObject("attributes");
                long vertices=-1;
                int jointSets=0,weightSets=0;
                for(java.util.Iterator<String> it=attrs.keys();it.hasNext();){
                    String key=it.next();int channel=ref(attrs,key,access.length);
                    Access a=access[channel];
                    if(key.startsWith("JOINTS_")||key.startsWith("WEIGHTS_")){
                        boolean normalized=rawAccess.getJSONObject(channel).optBoolean("normalized",false);
                        boolean integer=a.type==5121||a.type==5123;
                        require(a.shape.equals("VEC4"),"skin attributes must be vectors of four");
                        if(key.startsWith("JOINTS_")){
                            require(!normalized&&integer,"invalid joint index format");
                            jointSets++;
                        }else{
                            require(integer&&normalized||a.type==5126&&!normalized,"invalid skin weight format");
                            weightSets++;
                        }
                    }
                    if(vertices<0)vertices=a.count;
                    require(a.count==vertices,"inconsistent vertex attribute count");
                    if(key.equals("POSITION"))require(a.shape.equals("VEC3"),"position is not VEC3");
                }
                require(vertices>0,"empty primitive");
                require(jointSets==weightSets,"missing paired joint/weight attributes");
                for(int k=0;k<jointSets;k++)require(attrs.has("JOINTS_"+k)&&attrs.has("WEIGHTS_"+k),
                    "skipped or mismatched joint/weight channels");
                if(p.has("indices")){
                    int id=ref(p,"indices",access.length);Access a=access[id];
                    require(a.shape.equals("SCALAR")&&(a.type==5121||a.type==5123||a.type==5125),"invalid index accessor");
                    JSONObject extensions=p.optJSONObject("extensions");
                    if(extensions==null||!extensions.has("KHR_draco_mesh_compression")){
                        if(maxIndices[id]==Long.MIN_VALUE)maxIndices[id]=maxIndex(binary,a,indexBudget);
                        require(maxIndices[id]<vertices,"triangle index outside vertex attributes");
                    }
                }
                optional(p,"material",materials.length());
                require(integer(p,"mode",4)<=6,"invalid primitive mode");
                JSONArray targets=list(p,"targets");
                for(int k=0;k<targets.length();k++){
                    JSONObject t=targets.getJSONObject(k);
                    for(java.util.Iterator<String> it=t.keys();it.hasNext();)
                        require(access[ref(t,it.next(),access.length)].count==vertices,"morph target vertex count");
                }
                JSONObject ext=p.optJSONObject("extensions");
                if(ext!=null&&ext.has("KHR_draco_mesh_compression"))
                    ref(ext.getJSONObject("KHR_draco_mesh_compression"),"bufferView",views.length);
            }
        }
        // Every node has at most one parent. Kahn traversal detects cycles
        // even in a disconnected subtree and never uses recursive traversal.
        int[] parents=new int[nodes.length()];Arrays.fill(parents,-1);
        int[][] children=new int[nodes.length()][];
        for(int i=0;i<nodes.length();i++){
            JSONObject node=nodes.getJSONObject(i);
            optional(node,"mesh",meshes.length());optional(node,"skin",skins.length());optional(node,"camera",cameras.length());
            JSONArray c=list(node,"children");children[i]=new int[c.length()];
            for(int j=0;j<c.length();j++){
                int child=ref(c,j,nodes.length());
                require(child!=i&&parents[child]==-1,"node has repeated/multiple parent");
                parents[child]=i;children[i][j]=child;
            }
        }
        ArrayDeque<Integer> queue=new ArrayDeque<>();
        for(int i=0;i<parents.length;i++)if(parents[i]==-1)queue.add(i);
        int visited=0;
        while(!queue.isEmpty()){int i=queue.removeFirst();visited++;for(int child:children[i])queue.addLast(child);}
        require(visited==nodes.length(),"cyclic node graph");
        for(int i=0;i<scenes.length();i++){
            JSONArray roots=list(scenes.getJSONObject(i),"nodes");java.util.HashSet<Integer> unique=new java.util.HashSet<>();
            for(int j=0;j<roots.length();j++){int n=ref(roots,j,nodes.length());require(parents[n]==-1&&unique.add(n),"invalid scene root");}
        }
        optional(root,"scene",scenes.length());
        for(int i=0;i<skins.length();i++){
            JSONObject skin=skins.getJSONObject(i);JSONArray joints=skin.getJSONArray("joints");
            require(joints.length()>0,"empty skin");java.util.HashSet<Integer> unique=new java.util.HashSet<>();
            for(int j=0;j<joints.length();j++)require(unique.add(ref(joints,j,nodes.length())),"duplicate skin joint");
            optional(skin,"skeleton",nodes.length());
            if(skin.has("inverseBindMatrices")){
                Access a=access[ref(skin,"inverseBindMatrices",access.length)];
                require(a.type==5126&&a.shape.equals("MAT4")&&a.count>=joints.length(),"invalid inverse bind matrices");
            }
        }
        for(int i=0;i<animations.length();i++){
            JSONObject animation=animations.getJSONObject(i);
            JSONArray s=animation.getJSONArray("samplers"),channels=animation.getJSONArray("channels");
            for(int j=0;j<s.length();j++){
                JSONObject sampler=s.getJSONObject(j);
                Access input=access[ref(sampler,"input",access.length)];
                require(input.type==5126&&input.shape.equals("SCALAR"),"invalid animation time input");
                ref(sampler,"output",access.length);
            }
            for(int j=0;j<channels.length();j++){
                JSONObject c=channels.getJSONObject(j);
                ref(c,"sampler",s.length());optional(c.getJSONObject("target"),"node",nodes.length());
            }
        }
        return geometry;
    }
}
