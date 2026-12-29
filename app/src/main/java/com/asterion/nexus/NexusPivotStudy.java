package com.asterion.nexus;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Display-only study of the direct pivot-skin representation. This is not a
 * producer, a trust decision, an export, or an independent assessment.
 * Generic, animated, MMD or differently authored scenes stay on the normal
 * Filament path. In this narrow profile all rest rotations/scales are
 * identity and all inverse binds are translations. Compute every influence
 * before upload rather than rely on renderer-specific four-influence limits.
 */
final class NexusPivotStudy {
    record Turn(int joint,int x,int y,int z){
        boolean atRest(){return x==0&&y==0&&z==0;}
        boolean valid(int count){
            return joint>=0&&joint<count&&x>=-180&&x<=180&&y>=-180&&y<=180&&z>=-180&&z<=180;
        }
    }
    record Rig(int[] parents,double[] pivots,int[] affected,double[] strength,int vertices,int sets,Turn turn){}
    record Projection(Rig rig,ByteBuffer display){}
    private static void check(boolean ok)throws IOException{
        if(!ok)throw new IOException("Inconsistent model rig or pose");
    }
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Pose opening cancelled");
    }
    private static void fields(JSONObject value,String... allowed)throws IOException{
        outer:for(Iterator<String> i=value.keys();i.hasNext();){
            String key=i.next();
            for(String name:allowed)if(name.equals(key))continue outer;
            throw new IOException("Unsupported model rig fields");
        }
    }
    private static JSONObject only(JSONObject root,String key)throws Exception{
        JSONArray array=root.getJSONArray(key);check(array.length()==1);return array.getJSONObject(0);
    }
    private static boolean candidate(JSONObject root){
        JSONObject asset=root.optJSONObject("asset");
        if(asset==null||!"Asterion native owned output".equals(asset.optString("generator"))||
            root.has("animations")||root.has("extensionsUsed")||root.has("extensionsRequired")||root.has("extras"))return false;
        JSONArray meshes=root.optJSONArray("meshes"),skins=root.optJSONArray("skins"),materials=root.optJSONArray("materials");
        if(meshes==null||meshes.length()!=1||skins==null||skins.length()!=1||materials==null||materials.length()!=1)return false;
        JSONObject mesh=meshes.optJSONObject(0),material=materials.optJSONObject(0);
        JSONArray parts=mesh==null?null:mesh.optJSONArray("primitives");
        return mesh!=null&&"Learned surface".equals(mesh.optString("name"))&&
            parts!=null&&parts.length()==1&&!parts.optJSONObject(0).has("targets")&&
            material!=null&&"Learned UV material".equals(material.optString("name"));
    }
    private static double scalar(JSONArray row,int index)throws Exception{
        Object value=row.get(index);
        check(value instanceof Number&&Double.isFinite(((Number)value).doubleValue()));
        return ((Number)value).doubleValue();
    }
    private static double finite(float value)throws IOException{
        check(Float.isFinite(value));return value;
    }

    static Projection project(NexusGltfAdmission.Document document,byte[] original,Turn request)throws Exception{
        return project(document,ByteBuffer.wrap(original),request);
    }
    static Projection project(NexusGltfAdmission.Document document,ByteBuffer input,Turn request)throws Exception{
        ByteBuffer original=input.slice().order(ByteOrder.LITTLE_ENDIAN);
        JSONObject root=document.json();
        if(!candidate(root))return null;
        active();
        fields(root,"asset","scene","scenes","nodes","meshes","skins","materials","images","textures","buffers",
            "samplers","accessors","bufferViews");
        check(document.offset()+document.length()==original.limit());
        JSONObject def=only(root,"meshes");
        fields(def,"name","primitives");
        JSONObject part=only(def,"primitives");
        fields(part,"attributes","indices","mode","material");
        JSONObject attrs=part.getJSONObject("attributes");
        JSONArray roots=only(root,"scenes").getJSONArray("nodes");
        check(root.getInt("scene")==0&&roots.length()==2&&roots.getInt(0)==0&&roots.getInt(1)==1);
        JSONObject skin=only(root,"skins");
        fields(skin,"inverseBindMatrices","joints");
        JSONArray ids=skin.getJSONArray("joints"),nodes=root.getJSONArray("nodes");
        int joints=ids.length();
        check(joints>0&&joints<=65536&&nodes.length()==joints+1);
        int sets=(joints+3)/4,indices=3+sets*2,inverse=indices+1,png=inverse+1;
        JSONObject surface=nodes.getJSONObject(0);
        fields(surface,"mesh","name","skin");
        check(surface.getInt("mesh")==0&&surface.getInt("skin")==0&&skin.getInt("inverseBindMatrices")==inverse);
        check(attrs.length()==indices&&attrs.getInt("POSITION")==0&&attrs.getInt("NORMAL")==1&&attrs.getInt("TEXCOORD_0")==2);
        check(part.getInt("mode")==4&&part.getInt("indices")==indices&&part.getInt("material")==0);
        JSONObject image=only(root,"images"),texture=only(root,"textures"),material=only(root,"materials");
        JSONObject pbr=material.getJSONObject("pbrMetallicRoughness");
        check(image.getInt("bufferView")==png&&"image/png".equals(image.getString("mimeType"))&&
            texture.getInt("source")==0&&texture.getInt("sampler")==0&&
            pbr.getJSONObject("baseColorTexture").getInt("index")==0&&
            pbr.getJSONObject("baseColorTexture").optInt("texCoord",0)==0);
        only(root,"samplers");
        JSONArray access=root.getJSONArray("accessors"),views=root.getJSONArray("bufferViews");
        check(access.length()==png&&views.length()==png+1);
        int vertices=access.getJSONObject(0).getInt("count");
        check(vertices>=3&&vertices<=original.limit()/12);
        int[] offset=new int[png+1],length=new int[png+1];
        int cursor=document.offset();
        for(int i=0;i<=png;i++){
            active();
            JSONObject view=views.getJSONObject(i);
            fields(view,"buffer","byteOffset","byteLength");
            check(view.getInt("buffer")==0&&view.getInt("byteOffset")==cursor-document.offset()&&cursor%4==0);
            offset[i]=cursor;
            length[i]=view.getInt("byteLength");
            check(length[i]>0&&length[i]<=original.limit()-cursor);
            cursor+=length[i];
            if(i==png)break;
            JSONObject a=access.getJSONObject(i);
            if(i==0)fields(a,"bufferView","componentType","count","type","min","max");
            else fields(a,"bufferView","componentType","count","type");
            check(a.getInt("bufferView")==i);
            int component=5126,count=vertices,width;
            String shape;
            if(i<2){shape="VEC3";width=12;}
            else if(i==2){shape="VEC2";width=8;}
            else if(i<indices){
                boolean joint=(i&1)==1;
                check(attrs.getInt((joint?"JOINTS_":"WEIGHTS_")+(i-3)/2)==i);
                component=joint?5123:5126;shape="VEC4";width=joint?8:16;
            }else if(i==indices){component=5125;shape="SCALAR";width=4;count=(vertices-2)*3;}
            else{shape="MAT4";width=64;count=joints;}
            check(shape.equals(a.getString("type"))&&component==a.getInt("componentType")&&count==a.getInt("count")&&
                (long)width*count==length[i]);
        }
        check(original.limit()-cursor<=3);
        while(cursor<original.limit())check(original.get(cursor++)==0);

        ByteBuffer bin=original.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int[] parents=new int[joints];Arrays.fill(parents,-1);
        double[] pivots=new double[joints*3],residual=new double[joints*3];
        Turn turn=request==null?new Turn(0,0,0,0):request;
        check(turn.valid(joints));
        boolean[] rotated=new boolean[joints];
        for(int j=0;j<joints;j++){
            active();
            JSONObject node=nodes.getJSONObject(j+1);
            fields(node,"name","translation","rotation","scale","children");
            check(ids.getInt(j)==j+1&&("pivot-"+j).equals(node.getString("name")));
            JSONArray translation=node.getJSONArray("translation"),scale=node.getJSONArray("scale"),
                rotation=node.getJSONArray("rotation"),children=node.optJSONArray("children");
            check(translation.length()==3&&scale.length()==3&&rotation.length()==4);
            for(int i=0;i<4;i++)check(scalar(rotation,i)==(i==3?1:0));
            int parent=parents[j];
            check((parent<0)==(j==0));
            rotated[j]=j==turn.joint()||parent>=0&&rotated[parent];
            for(int axis=0;axis<3;axis++){
                check(scalar(scale,axis)==1);
                double v=scalar(translation,axis)+(parent<0?0:pivots[parent*3+axis]);
                check(Double.isFinite(v));pivots[j*3+axis]=v;
            }
            if(children!=null)for(int i=0;i<children.length();i++){
                int child=children.getInt(i)-1;
                check(child>j&&child<joints&&parents[child]<0);parents[child]=j;
            }
            int bind=offset[inverse]+64*j;
            for(int field=0;field<16;field++){
                double value=finite(bin.getFloat(bind+field*4));
                if(field>=12&&field<=14){
                    int index=j*3+field-12;
                    residual[index]=pivots[index]+value;
                    check(Math.abs(residual[index])<=2e-4);
                }else check(value==(field%5==0?1:0));
            }
        }
        return shade(root,access,original,bin,offset,length,indices,png,vertices,sets,parents,pivots,residual,rotated,turn);
    }

    private static double sin(int degrees){
        return switch(degrees){
            case -180,0,180->0;
            case -90->-1;
            case 90->1;
            default->Math.sin(Math.toRadians(degrees));
        };
    }

    private static double cos(int degrees){
        return switch(degrees){
            case -180,180->-1;
            case -90,90->0;
            case 0->1;
            default->Math.cos(Math.toRadians(degrees));
        };
    }

    /** Rz · Ry · Rx on a column vector, following the E04 object-axis convention.
     * Cardinal turns are exactly representable; avoid spurious tiny faces. */
    private static double[] rotation(Turn input){
        double cx=cos(input.x()),sx=sin(input.x()),cy=cos(input.y()),sy=sin(input.y()),cz=cos(input.z()),sz=sin(input.z());
        return new double[]{
            cz*cy,cz*sy*sx-sz*cx,cz*sy*cx+sz*sx,
            sz*cy,sz*sy*sx+cz*cx,sz*sy*cx-cz*sx,
            -sy,cy*sx,cy*cx
        };
    }
    private static long padded(long n){return (n+3)&~3L;}
    private static JSONObject view(int offset,int length)throws Exception{
        return new JSONObject().put("buffer",0).put("byteOffset",offset).put("byteLength",length);
    }

    /** Repair only singular normal blends using the actual posed faces.
     * Preserve every valid transformed vertex normal. Accumulate unit face
     * normals directly into the unused output slots so no working mesh copy
     * or learned-stream mutation is needed. A collapsed face supplies none. */
    private static void posedNormals(ByteBuffer display,int positions,int normals,int vertices,
                                     ByteBuffer source,int indices,int extent,BitSet singular)throws IOException{
        check(extent>0&&extent%12==0);
        for(int byteAt=0;byteAt<extent;byteAt+=12){
            if(((byteAt/12)&255)==0)active();
            int a=source.getInt(indices+byteAt),b=source.getInt(indices+byteAt+4),c=source.getInt(indices+byteAt+8);
            check(a>=0&&a<vertices&&b>=0&&b<vertices&&c>=0&&c<vertices);
            if(!singular.get(a)&&!singular.get(b)&&!singular.get(c))continue;
            int p=positions+12*a,q=positions+12*b,r=positions+12*c;
            double ux=(double)display.getFloat(q)-display.getFloat(p);
            double uy=(double)display.getFloat(q+4)-display.getFloat(p+4);
            double uz=(double)display.getFloat(q+8)-display.getFloat(p+8);
            double vx=(double)display.getFloat(r)-display.getFloat(p);
            double vy=(double)display.getFloat(r+4)-display.getFloat(p+4);
            double vz=(double)display.getFloat(r+8)-display.getFloat(p+8);
            double x=uy*vz-uz*vy,y=uz*vx-ux*vz,z=ux*vy-uy*vx;
            double area=Math.sqrt(x*x+y*y+z*z);
            check(Double.isFinite(area));
            if(area==0)continue;
            float nx=(float)(x/area),ny=(float)(y/area),nz=(float)(z/area);
            if(singular.get(a))addNormal(display,normals+12*a,nx,ny,nz);
            if(singular.get(b))addNormal(display,normals+12*b,nx,ny,nz);
            if(singular.get(c))addNormal(display,normals+12*c,nx,ny,nz);
        }
        for(int v=singular.nextSetBit(0);v>=0;v=singular.nextSetBit(v+1)){
            active();
            int at=normals+12*v;
            double x=display.getFloat(at),y=display.getFloat(at+4),z=display.getFloat(at+8);
            double length=Math.sqrt(x*x+y*y+z*z);
            if(!Double.isFinite(length)||length<=1e-10)
                throw new IOException("The pose has no consistent incident surface normal");
            display.putFloat(at,(float)(x/length));
            display.putFloat(at+4,(float)(y/length));
            display.putFloat(at+8,(float)(z/length));
        }
    }

    private static void addNormal(ByteBuffer display,int at,float x,float y,float z){
        display.putFloat(at,display.getFloat(at)+x);
        display.putFloat(at+4,display.getFloat(at+4)+y);
        display.putFloat(at+8,display.getFloat(at+8)+z);
    }

    private static Projection shade(JSONObject source,JSONArray access,ByteBuffer original,ByteBuffer bin,
            int[] offsets,int[] lengths,int indices,int png,int vertices,int sets,int[] parents,
            double[] pivots,double[] residual,boolean[] rotated,Turn turn)throws Exception{
        // Filament receives only the posed triangle/normal streams, unchanged
        // UVs, winding, material and texture. No skin remains to apply twice.
        JSONArray outAccess=new JSONArray(),outViews=new JSONArray();
        int[] selected={0,1,2,indices,png};
        int binary=0;
        for(int k=0;k<selected.length;k++){
            int i=selected[k];
            outViews.put(view(binary,lengths[i]));
            binary=Math.addExact(binary,lengths[i]);
            if(i!=png){
                JSONObject a=access.getJSONObject(i);
                outAccess.put(new JSONObject().put("bufferView",k).put("componentType",a.getInt("componentType"))
                    .put("count",a.getInt("count")).put("type",a.getString("type")));
            }
        }
        binary=Math.toIntExact(padded(binary));
        JSONObject attrs=new JSONObject().put("POSITION",0).put("NORMAL",1).put("TEXCOORD_0",2);
        JSONObject part=new JSONObject().put("indices",3).put("mode",4).put("material",0).put("attributes",attrs);
        JSONObject out=new JSONObject()
            .put("asset",new JSONObject().put("version","2.0"))
            .put("scene",0).put("scenes",new JSONArray().put(new JSONObject().put("nodes",new JSONArray().put(0))))
            .put("nodes",new JSONArray().put(new JSONObject().put("mesh",0)))
            .put("meshes",new JSONArray().put(new JSONObject().put("primitives",new JSONArray().put(part))))
            .put("images",new JSONArray().put(new JSONObject().put("bufferView",4).put("mimeType","image/png")))
            .put("textures",source.getJSONArray("textures")).put("samplers",source.getJSONArray("samplers"))
            .put("materials",source.getJSONArray("materials")).put("accessors",outAccess).put("bufferViews",outViews)
            .put("buffers",new JSONArray().put(new JSONObject().put("byteLength",binary)));
        // Reserve enough JSON padding for all six finite float extrema before
        // projecting, so no second full geometry copy or second pass is needed.
        int metadata=Math.toIntExact(padded(out.toString().getBytes(StandardCharsets.UTF_8).length+256L));
        int bytes=Math.addExact(28+metadata,binary);
        check(metadata<=NexusGltfWorkspace.heapRoom()/6&&bytes<=NexusGltfWorkspace.heapRoom()/2);
        ByteBuffer display=ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int start=28+metadata;
        display.position(start+lengths[0]+lengths[1]);
        for(int k=2;k<selected.length;k++){
            int i=selected[k];
            ByteBuffer member=original.duplicate();member.position(offsets[i]);member.limit(offsets[i]+lengths[i]);display.put(member);
        }
        while(display.hasRemaining())display.put((byte)0);

        int joints=parents.length;
        int[] affected=new int[joints];
        double[] strength=new double[joints],R=rotation(turn);
        double[] lo={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
        double[] hi={Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        double[] rawLo=lo.clone(),rawHi=hi.clone();
        int pivot=turn.joint()*3;
        BitSet singular=null;
        for(int v=0;v<vertices;v++){
            if((v&255)==0)active();
            int xyz=v*12;
            double x=finite(bin.getFloat(offsets[0]+xyz)),y=finite(bin.getFloat(offsets[0]+xyz+4)),z=finite(bin.getFloat(offsets[0]+xyz+8));
            double nx=finite(bin.getFloat(offsets[1]+xyz)),ny=finite(bin.getFloat(offsets[1]+xyz+4)),nz=finite(bin.getFloat(offsets[1]+xyz+8));
            check(Math.abs(nx*nx+ny*ny+nz*nz-1)<=1e-4);
            finite(bin.getFloat(offsets[2]+v*8));finite(bin.getFloat(offsets[2]+v*8+4));
            double total=0,moved=0,ax=0,ay=0,az=0,bx=0,by=0,bz=0;
            for(int set=0;set<sets;set++){
                int jointAt=offsets[3+2*set]+v*8,weightAt=offsets[4+2*set]+v*16;
                for(int lane=0;lane<4;lane++){
                    int j=Short.toUnsignedInt(bin.getShort(jointAt+2*lane));
                    double w=finite(bin.getFloat(weightAt+4*lane));
                    int ordinal=set*4+lane;
                    if(ordinal>=joints){check(j==0&&w==0);continue;}
                    check(j==ordinal&&w>=0&&w<=1);total+=w;
                    if(w==0)continue;
                    affected[j]++;strength[j]+=w;
                    if(rotated[j]){
                        moved+=w;
                        ax+=w*residual[3*j];ay+=w*residual[3*j+1];az+=w*residual[3*j+2];
                    }else{
                        bx+=w*residual[3*j];by+=w*residual[3*j+1];bz+=w*residual[3*j+2];
                    }
                }
            }
            check(Math.abs(total-1)<=1e-5);
            // A descendant receives the same rigid world-space turn about
            // the selected ancestor. Its own exact inverse bind residual is
            // rotated as well. Unaffected weights keep their rest transform.
            double rx=moved*(x-pivots[pivot])+ax,ry=moved*(y-pivots[pivot+1])+ay,rz=moved*(z-pivots[pivot+2])+az;
            double fixed=total-moved;
            double ux=fixed*nx+moved*(R[0]*nx+R[1]*ny+R[2]*nz);
            double uy=fixed*ny+moved*(R[3]*nx+R[4]*ny+R[5]*nz);
            double uz=fixed*nz+moved*(R[6]*nx+R[7]*ny+R[8]*nz);
            double norm=Math.sqrt(ux*ux+uy*uy+uz*uz);
            check(Double.isFinite(norm));
            boolean singularBlend=norm<=1e-10;
            if(singularBlend){
                if(singular==null)singular=new BitSet(vertices);
                singular.set(v);
            }
            for(int axis=0;axis<3;axis++){
                double before=axis==0?x:axis==1?y:z;
                rawLo[axis]=Math.min(rawLo[axis],before);rawHi[axis]=Math.max(rawHi[axis],before);
                double stationary=axis==0?bx:axis==1?by:bz;
                int q=axis*3;
                double after=turn.atRest()?before:(fixed*before+stationary+moved*pivots[pivot+axis]+
                    R[q]*rx+R[q+1]*ry+R[q+2]*rz)/total;
                float p=(float)after,n=singularBlend?0:(float)((axis==0?ux:axis==1?uy:uz)/norm);
                check(Float.isFinite(p)&&Float.isFinite(n));
                lo[axis]=Math.min(lo[axis],p);hi[axis]=Math.max(hi[axis],p);
                display.putFloat(start+xyz+axis*4,p);
                display.putFloat(start+lengths[0]+xyz+axis*4,n);
            }
        }
        if(singular!=null)posedNormals(display,start,start+lengths[0],vertices,bin,offsets[indices],lengths[indices],singular);
        JSONArray min=new JSONArray(),max=new JSONArray();
        JSONObject position=access.getJSONObject(0);
        for(int axis=0;axis<3;axis++){
            check((float)scalar(position.getJSONArray("min"),axis)==rawLo[axis]&&
                (float)scalar(position.getJSONArray("max"),axis)==rawHi[axis]);
            min.put(lo[axis]);max.put(hi[axis]);
        }
        outAccess.getJSONObject(0).put("min",min).put("max",max);
        byte[] header=out.toString().getBytes(StandardCharsets.UTF_8);
        check(header.length<=metadata);
        display.position(0);
        display.putInt(0x46546c67).putInt(2).putInt(bytes).putInt(metadata).putInt(0x4e4f534a).put(header);
        while(display.position()<metadata+20)display.put((byte)32);
        display.putInt(binary).putInt(0x004e4942).position(0);
        active();
        NexusGltfAdmission.inspect(display);
        return new Projection(new Rig(parents,pivots,affected,strength,vertices,sets,turn),display);
    }
}
