package com.asterion.nexus;

import org.json.*;
import java.io.*;
import java.net.URI;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Actual MMD geometry, linear skinning hierarchy and vertex morphs are
 * transferred into a transient glTF rendering representation. Original
 * PMX/PMD bytes are never edited. Pure vertex group morphs are expanded
 * with their exact authored coefficients. Nonlinear SDEF/QDEF, MMD
 * constraints, unsupported group descendants, physics and toon/sphere
 * shading are not approximated as complete MMD operation. VMD can drive
 * complete additive vertex/bone groups on the admitted linear skin. */
final class NexusMmdPreview {
    private final long workspace;
    private final long metadataWorkspace;
    private final ByteBuffer input;
    private final boolean pmx;
    private Charset charset;
    private int vertexIndex,textureIndex,boneIndex,extraUv,materialIndex,morphIndex,bodyIndex;
    private float version;
    private String name;
    private float[] vertices;
    private int[] indices,joints;
    private float[] weights;
    private boolean nonlinearDeform,constrainedRig;
    private final ArrayList<Bone> bones=new ArrayList<>();
    private final ArrayList<Morph> morphs=new ArrayList<>();
    private final ArrayList<BoneMorph> boneMorphs=new ArrayList<>();
    private final Map<String,Integer> pmxMorphNames=new HashMap<>();
    private int unsupportedMorphs,vertexGroups;
    private record BoneOffset(float[] translation,float[] rotation){}
    private record BoneMorph(String name,SortedMap<Integer,BoneOffset> offsets){}
    private long groupExpansionWork,motionGroupWork;
    private record MotionGroup(Map<Integer,Float> vertices,Map<BoneMorph,Float> bones){}
    private final Map<String,MotionGroup> motionGroups=new HashMap<>();
    private record NamedMotionGroup(String name,MotionGroup group){}
    private final ArrayList<NamedMotionGroup> manualGroups=new ArrayList<>();
    private record WeightedMorphTrack(NavigableMap<Integer,NexusMmdMotion.MorphKey> keys,float coefficient){}
    private static float effectiveWeight(List<WeightedMorphTrack> tracks,int frame)throws IOException{
        double weight=0;
        for(var track:tracks)weight+=(double)track.coefficient*NexusMmdMotion.morph(track.keys,frame);
        require(Double.isFinite(weight)&&Math.abs(weight)<=Float.MAX_VALUE,"PMX combined morph weight overflow");
        return (float)weight;
    }
    private record MorphLink(int target,float weight){}
    private record PmxMorph(String name,int type,SortedMap<Integer,float[]> offsets,List<MorphLink> links){}
    private record Bone(String local,String english,int parent,float[] position){}
    private record Morph(String name,SortedMap<Integer,float[]> offsets){}
    private final ArrayList<Material> materials=new ArrayList<>();
    private final ArrayList<String> textures=new ArrayList<>();
    private record Material(String name,float[] rgba,int count,String texture,boolean twoSided){}
    static boolean recognizes(byte[] b){
        return b.length>=4&&b[0]=='P'&&b[1]=='M'&&b[2]=='X'&&b[3]==' '||
            b.length>=3&&b[0]=='P'&&b[1]=='m'&&b[2]=='d';
    }
    private NexusMmdPreview(byte[] b)throws IOException{
        if(!recognizes(b))throw new IOException("Invalid MMD source");
        workspace=NexusGltfWorkspace.conversionLimit();
        metadataWorkspace=NexusGltfWorkspace.heapRoom()/6;
        if(workspace<=0||metadataWorkspace<=0)throw new IOException("Insufficient MMD conversion workspace");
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
    private int memoryCount(long bytesPerRecord,long minimumEncodedBytes){
        long room=Math.min(workspace,NexusGltfWorkspace.heapRoom()/2);
        return (int)Math.min(Integer.MAX_VALUE-16L,Math.min(room/bytesPerRecord,input.remaining()/Math.max(1L,minimumEncodedBytes)));
    }
    private float f()throws IOException{float v=input.getFloat();require(Float.isFinite(v)&&Math.abs(v)<=1e20f,"Invalid MMD scalar");return v;}
    private String text()throws IOException{
        int n=count(memoryCount(8,1),"text");
        require(n<=input.remaining(),"Truncated MMD text");
        ByteBuffer raw=input.slice();raw.limit(n);input.position(input.position()+n);
        try{return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(raw).toString();}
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
        int n=count(memoryCount(16,width),"index count");require(n>0&&n%3==0&&(long)n*width<=input.remaining(),"Invalid MMD triangle index extent");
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
        vertexIndex=u8();textureIndex=u8();materialIndex=u8();boneIndex=u8();morphIndex=u8();bodyIndex=u8();
        for(int n:new int[]{vertexIndex,textureIndex,materialIndex,boneIndex,morphIndex,bodyIndex})require(n==1||n==2||n==4,"Invalid PMX index size");
        String nativeName=text(),englishName=text();name=englishName.isBlank()?nativeName:englishName;text();text();
        int n=count(memoryCount(128,38L+extraUv*16+boneIndex),"vertices");require(n>0&&(long)n*(38+extraUv*16+boneIndex)<=input.remaining(),"Truncated PMX vertices");
        allocateVertices(n);
        for(int i=0;i<n;i++){
            cancelled();vertex(i);skip(extraUv*16L);
            int type=u8(),j=i*4;
            switch(type){
                case 0:joints[j]=index(boneIndex,false);weights[j]=1;break;
                case 1:case 3:
                    joints[j]=index(boneIndex,false);joints[j+1]=index(boneIndex,false);
                    weights[j]=f();weights[j+1]=1-weights[j];
                    if(type==3){nonlinearDeform=true;for(int k=0;k<9;k++)f();}
                    break;
                case 2:case 4:
                    if(type==4){require(version>2.05f,"QDEF requires PMX 2.1");nonlinearDeform=true;}
                    for(int k=0;k<4;k++)joints[j+k]=index(boneIndex,false);
                    for(int k=0;k<4;k++)weights[j+k]=f();
                    break;
                default:throw new IOException("Unsupported PMX deform record");
            }
            validateWeights(j);f(); // edge scale
        }
        readIndices(vertexIndex);
        int tex=count(memoryCount(128,4),"texture references");
        for(int i=0;i<tex;i++){cancelled();textures.add(text());}
        int mats=count(memoryCount(256,4),"materials");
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
            int faces=count(indices.length,"material index count");
            materials.add(new Material(english.isBlank()?local:english,color,faces,base,(flags&1)!=0));
        }
        readPmxRig();
    }
    private void parsePmd()throws IOException{
        skip(3);version=f();require(Math.abs(version-1f)<.001f,"Unsupported PMD version");
        charset=Charset.forName("Shift_JIS");name=fixed(20);skip(256);
        int n=count(Math.min(memoryCount(128,38),65536),"vertices");
        require(n>0&&(long)n*38<=input.remaining(),"Truncated PMD vertices");
        allocateVertices(n);
        for(int i=0;i<n;i++){
            cancelled();vertex(i);int j=i*4;
            joints[j]=Short.toUnsignedInt(input.getShort());joints[j+1]=Short.toUnsignedInt(input.getShort());
            int weight=u8();require(weight<=100,"Invalid PMD bone weight");
            weights[j]=weight/100f;weights[j+1]=1-weights[j];u8();validateWeights(j);
        }
        readIndices(2);
        int mats=count(memoryCount(256,70),"materials");
        require((long)mats*70<=input.remaining(),"Truncated PMD materials");
        for(int i=0;i<mats;i++){
            cancelled();float[] color=rgba();
            skip(4+12+12);int toon=u8();require(toon<=9||toon==255,"Invalid PMD toon index");u8();
            int faces=count(indices.length,"material index count");
            String raw=fixed(20),base=null;
            for(String part:raw.split("\\*")){
                if(part.isBlank())continue;
                String lower=part.toLowerCase(Locale.ROOT);
                if(lower.endsWith(".sph")||lower.endsWith(".spa"))continue;
                require(base==null,"Ambiguous PMD diffuse texture");base=part;
            }
            materials.add(new Material("Material "+(i+1),color,faces,base,true));
        }
        readPmdRig();
    }
    private void allocateVertices(int n){
        vertices=new float[Math.multiplyExact(n,8)];
        joints=new int[Math.multiplyExact(n,4)];Arrays.fill(joints,-1);
        weights=new float[joints.length];
    }
    private void validateWeights(int j)throws IOException{
        double sum=0;
        for(int k=0;k<4;k++){float w=weights[j+k];require(w>=0&&w<=1,"Invalid MMD skin weight");sum+=w;}
        require(Math.abs(sum-1)<.001,"MMD skin weights do not sum to one");
        for(int k=0;k<4;k++)weights[j+k]/=(float)sum;
    }
    private float[] vector()throws IOException{return new float[]{f(),f(),-f()};}
    private void scalars(int n)throws IOException{for(int i=0;i<n;i++)f();}
    private void addOffset(SortedMap<Integer,float[]> offsets,int vertex,float[] delta)throws IOException{
        require(vertex>=0&&vertex<vertices.length/8,"MMD morph vertex outside source");
        float[] previous=offsets.get(vertex);
        if(previous==null)offsets.put(vertex,delta);
        else for(int i=0;i<3;i++){previous[i]+=delta[i];require(Float.isFinite(previous[i]),"Invalid combined morph offset");}
    }
    private float[] boneRotation()throws IOException{
        // Reflection of a left-handed rotation: (x,y,z,w) -> (-x,-y,z,w).
        float[] q={-f(),-f(),f(),f()};
        double n=0;for(float v:q)n+=(double)v*v;
        require(Double.isFinite(n)&&n>1e-20,"Invalid PMX bone morph quaternion");
        double length=Math.sqrt(n);
        for(int i=0;i<4;i++)q[i]=(float)(q[i]/length);
        // Keep the shortest interpolation from the identity.
        if(q[3]<0)for(int i=0;i<4;i++)q[i]=-q[i];
        return q;
    }
    private void readPmxRig()throws IOException{
        int boneCount=count(memoryCount(256,4),"bones");
        for(int i=0;i<boneCount;i++){
            cancelled();String local=text(),english=text();float[] position=vector();
            int parent=index(boneIndex,false);input.getInt();
            int flags=Short.toUnsignedInt(input.getShort());
            if((flags&1)!=0)index(boneIndex,false);else scalars(3);
            if((flags&0x300)!=0){constrainedRig=true;index(boneIndex,false);f();}
            if((flags&0x400)!=0){constrainedRig=true;scalars(3);}
            if((flags&0x800)!=0){constrainedRig=true;scalars(6);}
            if((flags&0x2000)!=0){constrainedRig=true;input.getInt();}
            if((flags&0x20)!=0){
                constrainedRig=true;index(boneIndex,false);input.getInt();f();
                int links=count(memoryCount(16,boneIndex+1L),"IK links");
                for(int l=0;l<links;l++){
                    cancelled();index(boneIndex,false);int limit=u8();require(limit<=1,"Invalid PMX IK limit");
                    if(limit==1)scalars(6);
                }
            }
            if((flags&0x1000)!=0)constrainedRig=true;
            bones.add(new Bone(local,english,parent,position));
        }
        int morphCount=count(memoryCount(256,10),"morphs");
        long records=0;
        ArrayList<PmxMorph> declared=new ArrayList<>(morphCount);
        Map<Integer,BoneMorph> boneLeaves=new HashMap<>();
        for(int i=0;i<morphCount;i++){
            cancelled();String local=text(),english=text();u8();int type=u8();
            int n=count(memoryCount(160,2),"morph offsets");
            require((records=Math.addExact(records,n))<=workspace/160L,"MMD morph working extent exceeded");
            SortedMap<Integer,float[]> offsets=type==1?new TreeMap<>():null;
            ArrayList<MorphLink> links=type==0||type==9?new ArrayList<>():null;
            SortedMap<Integer,BoneOffset> boneOffsets=type==2?new TreeMap<>():null;
            boolean duplicateBoneOffset=false;
            require(type>=0&&type<=10&&(type!=9&&type!=10||version>2.05f),"Unsupported PMX morph type/version");
            for(int j=0;j<n;j++){
                if((j&255)==0)cancelled();
                switch(type){
                    case 0:case 9:
                        int target=index(morphIndex,false);float coefficient=f();
                        require(target>=0&&target<morphCount,"PMX morph reference outside declared population");
                        links.add(new MorphLink(target,coefficient));break;
                    case 1:addOffset(offsets,index(vertexIndex,true),vector());break;
                    case 2:{
                        int bone=index(boneIndex,false);
                        require(bone>=0&&bone<boneCount,"PMX bone morph index outside skeleton");
                        float[] translation=vector(),rotation=boneRotation();
                        if(boneOffsets.putIfAbsent(bone,new BoneOffset(translation,rotation))!=null)duplicateBoneOffset=true;
                        break;
                    }
                    case 3:case 4:case 5:case 6:case 7:index(vertexIndex,true);scalars(4);break;
                    case 8:index(materialIndex,false);require(u8()<=1,"Invalid PMX material morph operation");scalars(28);break;
                    case 10:index(bodyIndex,false);require(u8()<=1,"Invalid PMX impulse locality");scalars(6);break;
                    default:throw new IOException("Unknown PMX morph type");
                }
            }
            String morphName=local.isBlank()?english:local;
            pmxMorphNames.merge(morphName,1,Integer::sum);
            declared.add(new PmxMorph(morphName,type,offsets,links));
            // Multiple authored offsets on the same joint have composition semantics
            // that a single two-key quaternion channel cannot reproduce.
            if(type==2&&!duplicateBoneOffset&&!boneOffsets.isEmpty()){
                BoneMorph leaf=new BoneMorph(morphName,boneOffsets);
                boneMorphs.add(leaf);boneLeaves.put(i,leaf);
            }
        }
        // Resolve the original index graph before admitting any targets.
        // Unsupported descendants invalidate the entire parent group rather
        // than silently dropping a bone/material/UV/flip/impulse effect.
        ArrayList<SortedMap<Integer,float[]>> resolved=new ArrayList<>(Collections.nCopies(morphCount,null));
        byte[] visit=new byte[morphCount];
        Map<Integer,Integer> vertexLeaves=new HashMap<>();
        for(int i=0;i<morphCount;i++){
            cancelled();
            SortedMap<Integer,float[]> offsets=resolveVertexMorph(declared,i,visit,resolved,0);
            PmxMorph source=declared.get(i);
            if(offsets!=null&&!offsets.isEmpty()){
                if(source.type==1)vertexLeaves.put(i,morphs.size());
                morphs.add(new Morph(source.name,offsets));
                if(source.type==0)vertexGroups++;
            }else unsupportedMorphs++;
        }
        // Build a second, exact leaf-index expansion for group motion. Do
        // not collapse several bone rotations into one endpoint quaternion:
        // direct and group contributions must sum at the authored leaf
        // before weighting that leaf's rotation in PMX declaration order.
        ArrayList<SortedMap<Integer,Float>> leafMaps=new ArrayList<>(Collections.nCopies(morphCount,null));
        byte[] motionVisit=new byte[morphCount];
        for(int i=0;i<morphCount;i++){
            PmxMorph row=declared.get(i);
            if(row.type!=0||resolved.get(i)!=null)continue; // pure vertex already projected
            SortedMap<Integer,Float> leaves=resolveMotionLeaves(declared,i,motionVisit,leafMaps,vertexLeaves,boneLeaves,0);
            if(leaves==null)continue;
            Map<Integer,Float> vertexWeights=new LinkedHashMap<>();
            Map<BoneMorph,Float> boneWeights=new IdentityHashMap<>();
            for(var leaf:leaves.entrySet()){
                if(vertexLeaves.containsKey(leaf.getKey()))vertexWeights.put(vertexLeaves.get(leaf.getKey()),leaf.getValue());
                else boneWeights.put(boneLeaves.get(leaf.getKey()),leaf.getValue());
            }
            if(!boneWeights.isEmpty()){
                MotionGroup group=new MotionGroup(vertexWeights,boneWeights);
                motionGroups.put(row.name,group);
                // Manual controls bind the original declaration, not a possibly
                // duplicated VMD name. Keep separate authored controls.
                manualGroups.add(new NamedMotionGroup(row.name,group));
            }
        }
    }
    private static final class MorphVisit{
        final int index;int child;
        MorphVisit(int index){this.index=index;}
    }
    private SortedMap<Integer,Float> resolveMotionLeaves(List<PmxMorph> declared,int index,byte[] visit,
            List<SortedMap<Integer,Float>> resolved,Map<Integer,Integer> vertices,
            Map<Integer,BoneMorph> bones,int unusedDepth)throws IOException{
        ArrayDeque<MorphVisit> stack=new ArrayDeque<>();
        if(visit[index]==2)return resolved.get(index);
        require(visit[index]!=1,"Cyclic PMX motion group");visit[index]=1;stack.push(new MorphVisit(index));
        while(!stack.isEmpty()){
            cancelled();
            require(64L*stack.size()<=workspace,"PMX motion group traversal workspace exceeded");
            MorphVisit frame=stack.peek();PmxMorph row=declared.get(frame.index);
            boolean direct=vertices.containsKey(frame.index)||bones.containsKey(frame.index);
            if(!direct&&row.type==0&&frame.child<row.links.size()){
                int child=row.links.get(frame.child++).target;
                require(visit[child]!=1,"Cyclic PMX motion group");
                if(visit[child]==0){visit[child]=1;stack.push(new MorphVisit(child));}
                continue;
            }
            SortedMap<Integer,Float> result=null;
            if(direct){result=new TreeMap<>();result.put(frame.index,1f);}
            else if(row.type==0){
                result=new TreeMap<>();
                for(MorphLink link:row.links){
                    var child=resolved.get(link.target);
                    if(child==null){result=null;break;}
                    require((motionGroupWork=Math.addExact(motionGroupWork,child.size()))<=workspace/96L,"PMX motion group expansion exceeds working extent");
                    for(var leaf:child.entrySet()){
                        cancelled();
                        float coefficient=result.getOrDefault(leaf.getKey(),0f)+leaf.getValue()*link.weight;
                        require(Float.isFinite(coefficient),"Invalid PMX group motion coefficient");result.put(leaf.getKey(),coefficient);
                    }
                }
            }
            if(result!=null)result.values().removeIf(x->x==0);
            resolved.set(frame.index,result);visit[frame.index]=2;stack.pop();
        }
        return resolved.get(index);
    }
    /** Memoized iterative graph traversal. Flip morphs remain explicitly
     * unsupported, but every declared descendant is still checked for cycles. */
    private SortedMap<Integer,float[]> resolveVertexMorph(List<PmxMorph> declared,int index,byte[] visit,
                List<SortedMap<Integer,float[]>> resolved,int unusedDepth)throws IOException{
        ArrayDeque<MorphVisit> stack=new ArrayDeque<>();
        if(visit[index]==2)return resolved.get(index);
        require(visit[index]!=1,"Cyclic PMX group morph");visit[index]=1;stack.push(new MorphVisit(index));
        while(!stack.isEmpty()){
            cancelled();
            require(64L*stack.size()<=workspace,"PMX group traversal workspace exceeded");
            MorphVisit frame=stack.peek();PmxMorph row=declared.get(frame.index);
            if((row.type==0||row.type==9)&&frame.child<row.links.size()){
                int child=row.links.get(frame.child++).target;
                require(visit[child]!=1,"Cyclic PMX group morph");
                if(visit[child]==0){visit[child]=1;stack.push(new MorphVisit(child));}
                continue;
            }
            SortedMap<Integer,float[]> result=null;
            if(row.type==1)result=row.offsets;
            else if(row.type==0){
                boolean supported=true;
                for(MorphLink link:row.links)if(resolved.get(link.target)==null){supported=false;break;}
                if(supported){
                    result=new TreeMap<>();
                    for(MorphLink link:row.links){
                        var child=resolved.get(link.target);
                        require((groupExpansionWork=Math.addExact(groupExpansionWork,child.size()))<=workspace/160L,"PMX group expansion exceeds working extent");
                        for(var value:child.entrySet()){
                            cancelled();float[] delta=value.getValue().clone();
                            for(int k=0;k<3;k++){
                                delta[k]*=link.weight;require(Float.isFinite(delta[k]),"Invalid PMX weighted group offset");
                            }
                            addOffset(result,value.getKey(),delta);
                        }
                    }
                    result.values().removeIf(v->v[0]==0&&v[1]==0&&v[2]==0);
                }
            }
            resolved.set(frame.index,result);visit[frame.index]=2;stack.pop();
        }
        return resolved.get(index);
    }
    private void readPmdRig()throws IOException{
        int boneCount=Short.toUnsignedInt(input.getShort());
        for(int i=0;i<boneCount;i++){
            cancelled();String local=fixed(20);
            int parent=Short.toUnsignedInt(input.getShort());input.getShort();int type=u8();input.getShort();
            if(type!=0&&type!=1)constrainedRig=true;
            bones.add(new Bone(local,"",parent==65535?-1:parent,vector()));
        }
        int ikCount=Short.toUnsignedInt(input.getShort());
        if(ikCount>0)constrainedRig=true;
        for(int i=0;i<ikCount;i++){
            cancelled();input.getShort();input.getShort();int links=u8();input.getShort();f();skip(2L*links);
        }
        int morphCount=Short.toUnsignedInt(input.getShort());require(morphCount<=memoryCount(256,25),"PMD morph workspace exceeded");
        int[] base=null;long records=0;
        for(int i=0;i<morphCount;i++){
            cancelled();String name=fixed(20);int n=count(memoryCount(160,16),"PMD morph offsets");int type=u8();
            require((records=Math.addExact(records,n))<=workspace/160L,"PMD morph working extent exceeded");
            if(type==0){
                require(base==null,"Duplicate PMD base morph");base=new int[n];
                for(int j=0;j<n;j++){
                    int vertex=input.getInt();require(vertex>=0&&vertex<vertices.length/8,"Invalid PMD base morph index");
                    base[j]=vertex;scalars(3);
                }
            }else{
                require(base!=null,"Missing PMD base morph mapping");SortedMap<Integer,float[]> offsets=new TreeMap<>();
                for(int j=0;j<n;j++){
                    if((j&255)==0)cancelled();int vertex=input.getInt();
                    require(vertex>=0&&vertex<base.length,"PMD morph index outside base mapping");
                    addOffset(offsets,base[vertex],vector());
                }
                if(!offsets.isEmpty())morphs.add(new Morph(name,offsets));
            }
        }
    }
    private static String reference(String name)throws IOException{
        String path=name.replace('\\','/');
        require(!path.startsWith("/")&&!path.contains(":")&&!path.chars().anyMatch(Character::isISOControl),"Unsafe MMD texture path");
        try{return new URI(null,null,path,null).toASCIIString();}
        catch(Exception e){throw new IOException("Invalid MMD texture path",e);}
    }
    private void pad(ByteArrayOutputStream out)throws IOException{
        while((out.size()&3)!=0){require(out.size()<workspace,"MMD preview exceeds memory extent");out.write(0);}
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
    private byte[] texturePng(byte[] raw)throws IOException{
        // Non-PNG/JPEG textures use Android's real decoder. Preserve source
        // bytes; only the transient glTF texture gets a compatible encoding.
        android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeByteArray(raw,0,raw.length,options);
        require(options.outWidth>0&&options.outHeight>0,"Unsupported or corrupt MMD diffuse texture");
        long pixels=Math.multiplyExact((long)options.outWidth,options.outHeight);
        require(pixels<=Math.min(workspace,NexusGltfWorkspace.heapRoom()/2)/8L,"Full-resolution MMD texture workspace unavailable");
        android.graphics.Bitmap b=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ByteBuffer.wrap(raw)),(decoder,info,source)->{
            decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setOnPartialImageListener(error->false);
        });
        try{
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            final long limit=Math.min(workspace,NexusGltfWorkspace.heapRoom()/3);
            OutputStream bounded=new OutputStream(){
                @Override public void write(int value)throws IOException{
                    if(out.size()>=limit)throw new IOException("MMD encoded texture workspace exceeded");
                    out.write(value);
                }
                @Override public void write(byte[] bytes,int off,int n)throws IOException{
                    if(n>limit-out.size())throw new IOException("MMD encoded texture workspace exceeded");
                    out.write(bytes,off,n);
                }
            };
            require(b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bounded)&&out.size()>0,"MMD texture conversion failed");
            return out.toByteArray();
        }finally{b.recycle();}
    }
    private int append(ByteArrayOutputStream binary,JSONArray views,byte[] bytes,int target)throws Exception{
        require(bytes.length>0&&bytes.length<=workspace-binary.size(),"MMD preview exceeds memory extent");
        int index=views.length();views.put(view(binary.size(),bytes.length,target));binary.write(bytes);pad(binary);return index;
    }
    private JSONObject buildSkin(ByteArrayOutputStream binary,JSONArray views,JSONArray accessors,JSONObject attributes,
                                 JSONArray nodes,JSONArray sceneNodes)throws Exception{
        if(bones.isEmpty())return null;
        int n=bones.size();int[] visit=new int[n];
        for(int i=0;i<n;i++){
            int parent=bones.get(i).parent;
            require(parent>=-1&&parent<n&&parent!=i,"Invalid MMD bone parent");
            int j=i;
            while(j>=0&&visit[j]==0){visit[j]=i+1;j=bones.get(j).parent;if(j>=n||j< -1)throw new IOException("Invalid MMD bone parent");}
            require(j<0||visit[j]!=i+1,"Cyclic MMD bone hierarchy");
            j=i;while(j>=0&&visit[j]==i+1){visit[j]=-1;j=bones.get(j).parent;}
        }
        TreeSet<Integer> used=new TreeSet<>();
        for(int i=0;i<joints.length;i++)if(weights[i]>0){
            require(joints[i]>=0&&joints[i]<n,"MMD skin joint outside skeleton");used.add(joints[i]);
        }
        // Filament's per-renderable palette is bounded. Never reinterpret
        // QDEF/SDEF as linear, or truncate a large weighted skeleton.
        if(nonlinearDeform||used.size()>256||used.isEmpty())return null;
        Map<Integer,Integer> palette=new HashMap<>();
        JSONArray jointNodes=new JSONArray();
        ByteBuffer bind=ByteBuffer.allocate(used.size()*64).order(ByteOrder.LITTLE_ENDIAN);
        int k=0;
        for(int j:used){
            palette.put(j,k++);jointNodes.put(j+1);
            float[] p=bones.get(j).position;
            for(int a=0;a<16;a++)bind.putFloat(a==12?-p[0]:a==13?-p[1]:a==14?-p[2]:a%5==0?1:0);
        }
        JSONArray[] children=new JSONArray[n];
        for(int i=0;i<n;i++)children[i]=new JSONArray();
        for(int i=0;i<n;i++){
            int parent=bones.get(i).parent;
            if(parent<0)sceneNodes.put(i+1);else children[parent].put(i+1);
        }
        for(int i=0;i<n;i++){
            Bone b=bones.get(i);float[] p=b.position.clone();
            if(b.parent>=0){float[] parent=bones.get(b.parent).position;for(int j=0;j<3;j++)p[j]-=parent[j];}
            JSONObject node=new JSONObject().put("name",NexusMmdManualPose.nodeName(i))
                .put("translation",array(p)).put("extras",new JSONObject().put("sourceBoneName",b.local).put("sourceBoneIndex",i));
            if(children[i].length()>0)node.put("children",children[i]);nodes.put(node);
        }
        ByteBuffer jointBytes=ByteBuffer.allocate(joints.length*2).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer weightBytes=ByteBuffer.allocate(weights.length*4).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<joints.length;i++){
            jointBytes.putShort((short)(weights[i]==0?0:palette.get(joints[i])));
            weightBytes.putFloat(weights[i]);
        }
        int a=accessors.length();
        accessors.put(accessor(append(binary,views,jointBytes.array(),34962),0,5123,vertices.length/8,"VEC4"));
        accessors.put(accessor(append(binary,views,weightBytes.array(),34962),0,5126,vertices.length/8,"VEC4"));
        accessors.put(accessor(append(binary,views,bind.array(),0),0,5126,used.size(),"MAT4"));
        attributes.put("JOINTS_0",a).put("WEIGHTS_0",a+1);
        nodes.getJSONObject(0).put("skin",0);
        return new JSONObject().put("joints",jointNodes).put("inverseBindMatrices",a+2);
    }
    private JSONArray buildMorphs(ByteArrayOutputStream binary,JSONArray views,JSONArray accessors,JSONArray names)throws Exception{
        JSONArray targets=new JSONArray();
        // Sparse offsets keep the original per-vertex identity and avoid
        // constructing N full copies of the vertex buffer on the host.
        for(Morph m:morphs){
            cancelled();
            int count=m.offsets.size();
            require(count>0&&count<=vertices.length/8&&targets.length()<256,"MMD vertex morph preview extent");
            budget(binary,(long)count*16L);
            ByteBuffer ix=ByteBuffer.allocate(Math.multiplyExact(count,4)).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer value=ByteBuffer.allocate(Math.multiplyExact(count,12)).order(ByteOrder.LITTLE_ENDIAN);
            for(Map.Entry<Integer,float[]> row:m.offsets.entrySet()){
                ix.putInt(row.getKey());for(float v:row.getValue())value.putFloat(v);
            }
            int iv=append(binary,views,ix.array(),0),vv=append(binary,views,value.array(),0);
            JSONObject sparse=new JSONObject().put("count",count)
                .put("indices",new JSONObject().put("bufferView",iv).put("componentType",5125))
                .put("values",new JSONObject().put("bufferView",vv));
            int a=accessors.length();accessors.put(new JSONObject().put("componentType",5126).put("count",vertices.length/8).put("type","VEC3").put("sparse",sparse));
            targets.put(new JSONObject().put("POSITION",a));names.put(m.name.isBlank()?"Vertex morph "+targets.length():m.name);
        }
        return targets;
    }
    /** Rendering metadata is descriptive; it never reports unsupported
     * physics, constraints or deform modes as implemented. */
    static JSONObject features(ByteBuffer buffer){
        try{
            ByteBuffer b=buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);b.position(12);
            int n=b.getInt();if(b.getInt()!=0x4e4f534a||n<=0||n>NexusGltfWorkspace.heapRoom()/6||n>b.remaining())return null;
            ByteBuffer json=b.slice();json.limit(n);
            JSONObject extras=new JSONObject(StandardCharsets.UTF_8.newDecoder().decode(json).toString()).optJSONObject("extras");
            return extras==null?null:extras.optJSONObject("nexusMmd");
        }catch(Exception e){return null;}
    }
    private static String digest(byte[] raw)throws Exception{
        byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(raw);StringBuilder out=new StringBuilder(64);
        for(byte b:hash)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    private int floatAccessor(ByteArrayOutputStream binary,JSONArray views,JSONArray accessors,ByteBuffer data,int count,String shape)throws Exception{
        int a=accessors.length();
        accessors.put(accessor(append(binary,views,data.array(),0),0,5126,count,shape));return a;
    }
    private static void track(JSONArray samplers,JSONArray channels,int input,int output,int node,String path)throws Exception{
        int s=samplers.length();samplers.put(new JSONObject().put("input",input).put("output",output).put("interpolation","LINEAR"));
        channels.put(new JSONObject().put("sampler",s).put("target",new JSONObject().put("node",node).put("path",path)));
    }
    private void budget(ByteArrayOutputStream binary,long bytes)throws IOException{
        require(bytes>0&&bytes<=workspace-binary.size(),"VMD animation exceeds bounded preview memory");
    }
    private float[] restTranslation(int index){
        Bone bone=bones.get(index);float[] rest=bone.position.clone();
        if(bone.parent>=0){float[] parent=bones.get(bone.parent).position;for(int j=0;j<3;j++)rest[j]-=parent[j];}
        return rest;
    }
    /** Exact manual controls use stable indexed leaves and the original PMX
     * declaration order. The GLB is still a transient render representation;
     * its individual animation clips are retained for existing consumers.
     * Unsupported group descendants never enter this manifest. */
    private JSONObject buildManualPose(JSONArray names)throws Exception{
        if(boneMorphs.isEmpty())return null;
        long work=0;
        long workLimit=NexusMmdManualPose.workLimit(),controlLimit=NexusMmdManualPose.controlLimit();
        TreeSet<Integer> affected=new TreeSet<>();
        for(BoneMorph leaf:boneMorphs){
            work+=leaf.offsets.size();
            if(work>workLimit)return null;
            affected.addAll(leaf.offsets.keySet());
        }
        for(NamedMotionGroup entry:manualGroups){
            work+=entry.group.vertices.size()+entry.group.bones.size();
            if(work>workLimit)return null;
        }
        if((long)names.length()+boneMorphs.size()+manualGroups.size()>controlLimit)return null;
        JSONArray jointRows=new JSONArray(),leafRows=new JSONArray(),controls=new JSONArray();
        for(int index:affected){
            cancelled();
            jointRows.put(new JSONObject().put("index",index).put("rest",array(restTranslation(index))));
        }
        IdentityHashMap<BoneMorph,Integer> leafIds=new IdentityHashMap<>();
        for(BoneMorph leaf:boneMorphs){
            cancelled();leafIds.put(leaf,leafRows.length());
            JSONArray rows=new JSONArray();
            for(var entry:leaf.offsets.entrySet()){
                BoneOffset value=entry.getValue();
                rows.put(new JSONObject().put("joint",entry.getKey()).put("translation",array(value.translation))
                    .put("rotation",array(value.rotation)));
            }
            leafRows.put(rows);
        }
        for(int i=0;i<names.length();i++)controls.put(new JSONObject().put("name",names.getString(i))
            .put("kind","vertex").put("vertices",new JSONArray().put(new JSONArray().put(i).put(1)))
            .put("bones",new JSONArray()));
        for(int i=0;i<boneMorphs.size();i++)controls.put(new JSONObject().put("name",boneMorphs.get(i).name)
            .put("kind","bone").put("vertices",new JSONArray()).put("bones",new JSONArray().put(new JSONArray().put(i).put(1))));
        for(NamedMotionGroup entry:manualGroups){
            cancelled();JSONArray vertexRows=new JSONArray(),boneRows=new JSONArray();
            for(var item:entry.group.vertices.entrySet())vertexRows.put(new JSONArray().put(item.getKey()).put(item.getValue()));
            // The manifest is deterministic even for identity-keyed leaves.
            ArrayList<Map.Entry<BoneMorph,Float>> ordered=new ArrayList<>(entry.group.bones.entrySet());
            ordered.sort(Comparator.comparingInt(value->Objects.requireNonNull(leafIds.get(value.getKey()))));
            for(var leaf:ordered)boneRows.put(new JSONArray().put(leafIds.get(leaf.getKey())).put(leaf.getValue()));
            controls.put(new JSONObject().put("name",entry.name).put("kind","group").put("vertices",vertexRows).put("bones",boneRows));
        }
        JSONObject pose=new JSONObject().put("schema","nexus-mmd-manual-pose/1").put("sourceSha256",digest(input.array()))
            .put("vertexCount",names.length()).put("joints",jointRows).put("boneLeaves",leafRows).put("controls",controls)
            .put("unappliedCount",Math.max(0,unsupportedMorphs-boneMorphs.size()-manualGroups.size()));
        return 2L*pose.toString().length()<=metadataWorkspace?pose:null;
    }
    /**
     * Actual individual direct bone-morph previews on the admitted linear skin.
     * Each selectable clip maps time 0..1 to authored morph weight 0..1.
     * Every clip resets every joint affected by the admitted morph population,
     * so switching clips cannot retain an earlier joint deformation.
     * No VMD/bone-morph composition, duplicate offsets, groups or IK are inferred.
     */
    private JSONArray buildBoneMorphClips(ByteArrayOutputStream binary,JSONArray views,JSONArray accessors,JSONObject features)throws Exception{
        JSONArray clips=new JSONArray();
        TreeSet<Integer> affected=new TreeSet<>();
        ArrayList<BoneMorph> admitted=new ArrayList<>();
        long available=Math.max(0L,Math.min(workspace-binary.size(),metadataWorkspace));
        for(BoneMorph morph:boneMorphs){
            cancelled();
            TreeSet<Integer> next=new TreeSet<>(affected);next.addAll(morph.offsets.keySet());
            long pairs=(long)(admitted.size()+1)*next.size();
            // Bound transient binary and JSON work; never truncate an individual morph.
            if(pairs>available/512L||pairs*56L+8L>available)continue;
            admitted.add(morph);affected=next;
        }
        if(admitted.isEmpty())return clips;
        ByteBuffer times=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(0).putFloat(1);
        int time=floatAccessor(binary,views,accessors,times,2,"SCALAR");
        accessors.getJSONObject(time).put("min",new JSONArray().put(0)).put("max",new JSONArray().put(1));
        for(BoneMorph morph:admitted){
            cancelled();
            JSONArray samplers=new JSONArray(),channels=new JSONArray();
            for(int index:affected){
                cancelled();BoneOffset offset=morph.offsets.get(index);
                float[] rest=restTranslation(index);
                ByteBuffer translation=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
                for(float x:rest)translation.putFloat(x);
                for(int j=0;j<3;j++){
                    float value=rest[j]+(offset==null?0:offset.translation[j]);
                    require(Float.isFinite(value),"PMX bone morph translation overflow");translation.putFloat(value);
                }
                ByteBuffer rotation=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
                rotation.putFloat(0).putFloat(0).putFloat(0).putFloat(1);
                for(float x:offset==null?new float[]{0,0,0,1}:offset.rotation)rotation.putFloat(x);
                track(samplers,channels,time,floatAccessor(binary,views,accessors,translation,2,"VEC3"),index+1,"translation");
                track(samplers,channels,time,floatAccessor(binary,views,accessors,rotation,2,"VEC4"),index+1,"rotation");
            }
            clips.put(new JSONObject().put("name","Bone morph · "+(morph.name.isBlank()?"#"+(clips.length()+1):morph.name))
                .put("samplers",samplers).put("channels",channels));
        }
        features.put("boneMorphPreviewCount",clips.length()).put("unsupportedMorphs",unsupportedMorphs-clips.length());
        return clips;
    }
    private JSONObject buildMotion(byte[] raw,boolean linear,JSONArray names,ByteArrayOutputStream binary,
                                   JSONArray views,JSONArray accessors,JSONObject features)throws Exception{
        NexusMmdMotion motion=NexusMmdMotion.read(raw);
        JSONArray samplers=new JSONArray(),channels=new JSONArray();
        Map<String,Integer> byName=new HashMap<>();Set<String> ambiguous=new HashSet<>();
        for(int i=0;i<bones.size();i++){
            String name=bones.get(i).local;
            if(byName.putIfAbsent(name,i)!=null)ambiguous.add(name);
        }
        int boneTracks=0,ignoredBones=0,morphTracks=0,boneMorphTracks=0,groupMorphTracks=0,ignoredMorphs=0;
        // A joint has exactly one local transform channel pair. Direct PMX
        // bone morphs are sampled alongside the authored VMD bone curves;
        // do not send competing animations for the same glTF node.
        Map<Integer,NavigableMap<Integer,NexusMmdMotion.BoneKey>> boneKeys=new LinkedHashMap<>();
        for(Map.Entry<String,NavigableMap<Integer,NexusMmdMotion.BoneKey>> entry:motion.bones.entrySet()){
            cancelled();Integer index=byName.get(entry.getKey());
            if(!linear||index==null||ambiguous.contains(entry.getKey())){ignoredBones++;continue;}
            boneKeys.put(index,entry.getValue());boneTracks++;
        }
        Map<String,Integer> morphIndices=new HashMap<>();Set<String> ambiguousMorphs=new HashSet<>();
        for(int i=0;i<names.length();i++){String name=names.getString(i);if(morphIndices.putIfAbsent(name,i)!=null)ambiguousMorphs.add(name);}
        Map<String,BoneMorph> boneByName=new HashMap<>();
        for(BoneMorph morph:boneMorphs)if(boneByName.putIfAbsent(morph.name,morph)!=null)ambiguousMorphs.add(morph.name);
        TreeSet<Integer> frames=new TreeSet<>();
        Map<Integer,List<WeightedMorphTrack>> mapped=new HashMap<>();
        Map<BoneMorph,List<WeightedMorphTrack>> directBoneKeys=new IdentityHashMap<>();
        long groupTrackWork=0;
        for(Map.Entry<String,NavigableMap<Integer,NexusMmdMotion.MorphKey>> entry:motion.morphs.entrySet()){
            String name=entry.getKey();
            Integer index=morphIndices.get(name);BoneMorph boneMorph=boneByName.get(name);
            MotionGroup group=motionGroups.get(name);
            if(ambiguousMorphs.contains(name)||pmxMorphNames.getOrDefault(name,1)>1||
                (index!=null&&boneMorph!=null)){ignoredMorphs++;continue;}
            if(index!=null){
                mapped.computeIfAbsent(index,k->new ArrayList<>()).add(new WeightedMorphTrack(entry.getValue(),1));
                frames.addAll(entry.getValue().keySet());morphTracks++;
            }else if(linear&&boneMorph!=null){
                directBoneKeys.computeIfAbsent(boneMorph,k->new ArrayList<>()).add(new WeightedMorphTrack(entry.getValue(),1));boneMorphTracks++;
            }else if(linear&&group!=null){
                require((groupTrackWork=Math.addExact(groupTrackWork,(long)group.vertices.size()+group.bones.size()))<=workspace/96L,"PMX group motion track extent");
                for(var leaf:group.vertices.entrySet())
                    mapped.computeIfAbsent(leaf.getKey(),k->new ArrayList<>()).add(new WeightedMorphTrack(entry.getValue(),leaf.getValue()));
                if(!group.vertices.isEmpty())frames.addAll(entry.getValue().keySet());
                for(var leaf:group.bones.entrySet())
                    directBoneKeys.computeIfAbsent(leaf.getKey(),k->new ArrayList<>()).add(new WeightedMorphTrack(entry.getValue(),leaf.getValue()));
                groupMorphTracks++;
            }else ignoredMorphs++;
        }
        record WeightedBoneOffset(BoneOffset offset,List<WeightedMorphTrack> tracks){}
        Map<Integer,List<WeightedBoneOffset>> offsetsByJoint=new LinkedHashMap<>();
        // Iterate PMX declaration order, not hash order or VMD file order.
        // This is local FK only; append/IK/external parent constraints and
        // physics are still explicitly outside the admitted rendering subset.
        for(BoneMorph morph:boneMorphs){
            cancelled();
            var keys=directBoneKeys.get(morph);
            if(keys==null)continue;
            for(var offset:morph.offsets.entrySet())
                offsetsByJoint.computeIfAbsent(offset.getKey(),k->new ArrayList<>()).add(new WeightedBoneOffset(offset.getValue(),keys));
        }
        Set<Integer> affected=new LinkedHashSet<>(boneKeys.keySet());affected.addAll(offsetsByJoint.keySet());
        long sampledOffsets=0;
        for(int index:affected){
            cancelled();
            var keys=boneKeys.get(index);
            var offsets=offsetsByJoint.getOrDefault(index,Collections.emptyList());
            int first=keys==null?Integer.MAX_VALUE:keys.firstKey(),last=keys==null?-1:keys.lastKey();
            long contributions=0;
            for(var offset:offsets)for(var track:offset.tracks){
                first=Math.min(first,track.keys.firstKey());last=Math.max(last,track.keys.lastKey());contributions++;
            }
            long countFrames=(long)last-first+1;
            require(countFrames>0&&countFrames<=Integer.MAX_VALUE/32L,"VMD joint timeline exceeds addressable workspace");
            int n=(int)countFrames;
            sampledOffsets=Math.addExact(sampledOffsets,Math.multiplyExact((long)n,contributions));
            require(sampledOffsets<=workspace/4L,"VMD bone-morph composition exceeds working extent");
            budget(binary,(long)n*32);
            ByteBuffer time=ByteBuffer.allocate(n*4).order(ByteOrder.LITTLE_ENDIAN),
                translation=ByteBuffer.allocate(n*12).order(ByteOrder.LITTLE_ENDIAN),
                rotation=ByteBuffer.allocate(n*16).order(ByteOrder.LITTLE_ENDIAN);
            float[] rest=restTranslation(index),previous=null;
            for(int frame=first;frame<=last;frame++){
                if((frame&255)==0)cancelled();
                NexusMmdMotion.BoneKey key=keys==null?null:NexusMmdMotion.bone(keys,frame);
                float[] t=rest.clone(),q=key==null?new float[]{0,0,0,1}:key.rotation().clone();
                if(key!=null)for(int j=0;j<3;j++)t[j]+=key.translation()[j];
                for(var offset:offsets){
                    float weight=effectiveWeight(offset.tracks,frame);
                    for(int j=0;j<3;j++)t[j]+=weight*offset.offset.translation[j];
                    // Bone morph rotations are quaternion powers of the
                    // authored shortest-arc offset, composed in model order.
                    q=NexusMmdMotion.composeLocal(q,NexusMmdMotion.weightedRotation(offset.offset.rotation,weight));
                }
                float timestamp=frame/30f;
                require(frame==first||timestamp>(frame-1)/30f,"VMD native float timeline cannot represent every authored frame");
                time.putFloat(timestamp);
                for(float value:t){require(Float.isFinite(value),"VMD joint translation overflow");translation.putFloat(value);}
                double dot=0;
                if(previous!=null){for(int j=0;j<4;j++)dot+=(double)q[j]*previous[j];if(dot<0)for(int j=0;j<4;j++)q[j]=-q[j];}
                for(float v:q)rotation.putFloat(v);previous=q;
            }
            int t=floatAccessor(binary,views,accessors,time,n,"SCALAR");
            accessors.getJSONObject(t).put("min",new JSONArray().put(first/30f)).put("max",new JSONArray().put(last/30f));
            int x=floatAccessor(binary,views,accessors,translation,n,"VEC3"),q=floatAccessor(binary,views,accessors,rotation,n,"VEC4");
            track(samplers,channels,t,x,index+1,"translation");track(samplers,channels,t,q,index+1,"rotation");
        }
        if(!frames.isEmpty()){
            int n=frames.size(),count=names.length();
            long contributions=0;
            for(var tracks:mapped.values())contributions+=tracks.size();
            require(Math.multiplyExact((long)n,contributions)<=workspace/4L,"VMD vertex group sampling exceeds working extent");
            budget(binary,(long)n*(4+count*4L));
            ByteBuffer time=ByteBuffer.allocate(n*4).order(ByteOrder.LITTLE_ENDIAN),weights=ByteBuffer.allocate(Math.multiplyExact(Math.multiplyExact(n,count),4)).order(ByteOrder.LITTLE_ENDIAN);
            float priorTime=-1f;
            for(int frame:frames){
                cancelled();float timestamp=frame/30f;
                require(timestamp>priorTime,"VMD native float timeline cannot represent every authored key");
                time.putFloat(timestamp);priorTime=timestamp;
                for(int j=0;j<count;j++)weights.putFloat(effectiveWeight(mapped.getOrDefault(j,Collections.emptyList()),frame));
            }
            int t=floatAccessor(binary,views,accessors,time,n,"SCALAR");
            accessors.getJSONObject(t).put("min",new JSONArray().put(frames.first()/30f)).put("max",new JSONArray().put(frames.last()/30f));
            int w=floatAccessor(binary,views,accessors,weights,n*count,"SCALAR");track(samplers,channels,t,w,0,"weights");
        }
        require(channels.length()>0,"The selected VMD contains no exactly matched supported bone or morph tracks");
        features.put("motion",new JSONObject().put("modelName",motion.modelName)
            .put("boneTracks",boneTracks).put("vertexMorphTracks",morphTracks).put("boneMorphTracks",boneMorphTracks)
            .put("groupMorphTracks",groupMorphTracks).put("composedJointTracks",affected.size())
            .put("unappliedBoneTracks",ignoredBones).put("unappliedMorphTracks",ignoredMorphs)
            .put("unappliedCameraKeys",motion.cameras).put("unappliedLightKeys",motion.lights)
            .put("unappliedShadowKeys",motion.shadows).put("unappliedIkKeys",motion.ik)
            .put("boneInterpolation","VMD Bezier sampled at authored 30 Hz frames").put("sha256",digest(raw)));
        features.put("unsupportedMorphs",Math.max(0,unsupportedMorphs-boneMorphTracks-groupMorphTracks));
        return new JSONObject().put("name","VMD · "+motion.modelName).put("samplers",samplers).put("channels",channels);
    }
    private static final class Binary extends ByteArrayOutputStream{
        Binary(int size){super(size);}
        void appendTo(ByteBuffer target){target.put(buf,0,count);}
    }
    private byte[] glb(NexusGltfEmbedded.Resource resource,byte[] motion)throws Exception{
        long assigned=0;for(Material m:materials){require(m.count>=0&&m.count%3==0,"Invalid MMD material triangle span");assigned+=m.count;}
        require(assigned==indices.length,"MMD materials do not cover the actual index buffer");
        int n=vertices.length/8;
        float[] lo={Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY};
        float[] hi={Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY};
        long geometryBytes=Math.addExact(4L*vertices.length,4L*indices.length);
        require(geometryBytes<=Math.min(workspace,NexusGltfWorkspace.heapRoom()/4)&&geometryBytes<=Integer.MAX_VALUE-16L,"MMD geometry upload workspace exceeded");
        ByteBuffer geometry=ByteBuffer.allocate((int)geometryBytes).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<vertices.length;i++){float v=vertices[i];geometry.putFloat(v);if(i%8<3){int a=i%8;lo[a]=Math.min(lo[a],v);hi[a]=Math.max(hi[a],v);}}
        require(hi[0]>lo[0]||hi[1]>lo[1]||hi[2]>lo[2],"Degenerate MMD model bounds");
        for(int i:indices)geometry.putInt(i);
        Binary binary=new Binary(geometry.capacity());binary.write(geometry.array());pad(binary);
        JSONArray views=new JSONArray().put(view(0,vertices.length*4,34962).put("byteStride",32))
            .put(view(vertices.length*4,indices.length*4,34963));
        JSONArray accessors=new JSONArray().put(accessor(0,0,5126,n,"VEC3").put("min",array(lo)).put("max",array(hi)))
            .put(accessor(0,12,5126,n,"VEC3")).put(accessor(0,24,5126,n,"VEC2"));
        JSONObject attributes=new JSONObject().put("POSITION",0).put("NORMAL",1).put("TEXCOORD_0",2);
        JSONArray nodes=new JSONArray().put(new JSONObject().put("mesh",0).put("name","nexus-mmd-mesh")
            .put("extras",new JSONObject().put("sourceModelName",name))),sceneNodes=new JSONArray().put(0);
        JSONObject skin=buildSkin(binary,views,accessors,attributes,nodes,sceneNodes);
        JSONArray morphNames=new JSONArray(),targets=buildMorphs(binary,views,accessors,morphNames);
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
                    byte[] raw=resource.read(key);require(raw!=null&&raw.length>0&&raw.length<=workspace,"MMD diffuse texture workspace unavailable");
                    String mime=textureMime(raw);
                    if(mime==null){raw=texturePng(raw);mime="image/png";}
                    require(raw.length<=workspace-binary.size(),"MMD diffuse textures exceed measured workspace");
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
            JSONObject primitive=new JSONObject().put("attributes",attributes).put("indices",a).put("material",materialIndex).put("mode",4);
            if(targets.length()>0)primitive.put("targets",targets);
            primitives.put(primitive);
            first+=mat.count;
        }
        JSONObject mesh=new JSONObject().put("primitives",primitives);
        if(targets.length()>0){
            JSONArray zero=new JSONArray();for(int i=0;i<targets.length();i++)zero.put(0);
            mesh.put("weights",zero).put("extras",new JSONObject().put("targetNames",morphNames));
        }
        JSONObject features=new JSONObject().put("boneCount",bones.size()).put("linearSkin",skin!=null)
            .put("nonlinearDeform",nonlinearDeform).put("constraintsNotApplied",constrainedRig)
            .put("vertexMorphNames",morphNames).put("vertexGroupMorphs",vertexGroups).put("motionBoneGroupCount",motionGroups.size()).put("unsupportedMorphs",unsupportedMorphs)
            .put("physicsApplied",false).put("mmdShadingApplied",false);
        features.put("boneMorphPreviewCount",0);
        if(motion==null&&skin!=null&&!boneMorphs.isEmpty()){
            JSONObject pose=buildManualPose(morphNames);
            if(pose!=null)features.put("manualPose",pose);
            else features.put("manualPoseUnavailable","Exact manual pose exceeds interactive resource extent");
        }
        JSONArray animations=motion!=null?new JSONArray().put(buildMotion(motion,skin!=null,morphNames,binary,views,accessors,features)):
            skin!=null?buildBoneMorphClips(binary,views,accessors,features):new JSONArray();
        JSONObject root=new JSONObject().put("asset",new JSONObject().put("version","2.0").put("generator","Nexus MMD rendering representation"))
            .put("extras",new JSONObject().put("nexusMmd",features))
            .put("scene",0).put("scenes",new JSONArray().put(new JSONObject().put("nodes",sceneNodes)))
            .put("nodes",nodes)
            .put("meshes",new JSONArray().put(mesh))
            .put("buffers",new JSONArray().put(new JSONObject().put("byteLength",binary.size())))
            .put("bufferViews",views).put("accessors",accessors).put("materials",glMaterials);
        if(skin!=null)root.put("skins",new JSONArray().put(skin));
        if(animations.length()>0)root.put("animations",animations);
        if(images.length()>0)root.put("images",images).put("textures",glTextures);
        byte[] json=root.toString().getBytes(StandardCharsets.UTF_8);
        if(json.length>metadataWorkspace&&features.has("manualPose")){
            features.remove("manualPose");features.put("manualPoseUnavailable","Exact manual pose exceeds GLB metadata extent");
            json=root.toString().getBytes(StandardCharsets.UTF_8);
        }
        long alignedLong=(json.length+3L)&~3L;
        require(alignedLong<=metadataWorkspace&&28L+alignedLong+binary.size()<=workspace,"Normalized MMD preview exceeds measured workspace");
        int aligned=(int)alignedLong;
        ByteBuffer out=ByteBuffer.allocate(28+aligned+binary.size()).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546c67).putInt(2).putInt(out.capacity()).putInt(aligned).putInt(0x4e4f534a).put(json);
        for(int i=json.length;i<aligned;i++)out.put((byte)32);
        out.putInt(binary.size()).putInt(0x004e4942);binary.appendTo(out);
        return out.array();
    }
    private static JSONArray array(float[] values)throws JSONException{
        JSONArray a=new JSONArray();for(float v:values)a.put((double)v);return a;
    }
    static byte[] asGlb(byte[] raw,NexusGltfEmbedded.Resource resource)throws IOException{return asGlb(raw,resource,null);}
    static byte[] asGlb(byte[] raw,NexusGltfEmbedded.Resource resource,byte[] motion)throws IOException{
        try{
            NexusMmdPreview source=new NexusMmdPreview(raw);
            if(source.pmx)source.parsePmx();else source.parsePmd();
            return source.glb(resource,motion);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("Malformed MMD preview sections",e);}
    }
}
