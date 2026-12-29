package com.asterion.nexus;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exact source-derived manual PMX state. Controls are independent, their
 * contributions sum at authored leaves, and bone rotations are evaluated
 * at the current weight rather than interpolated between baked poses.
 * This is local FK on the admitted linear skin, not an IK/physics solver. */
final class NexusMmdManualPose {
    static long workLimit(){return NexusGltfWorkspace.heapRoom()/256L;}
    static long controlLimit(){return NexusGltfWorkspace.heapRoom()/1024L;}
    private record Joint(String name,float[] rest){}
    private record Offset(int joint,float[] translation,float[] rotation){}
    private record Weight(int index,float coefficient){}
    private record Control(String name,String kind,Weight[] vertices,Weight[] bones){}
    record Pose(float[] vertexWeights,float[][] matrices){}
    private final String fingerprint;
    private final int vertexCount,unapplied;
    private final Joint[] joints;
    private final Offset[][] leaves;
    private final Control[] controls;

    static String nodeName(int index){return "nexus-mmd-bone-"+index;}
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    private static float scalar(double value)throws IOException{
        require(Double.isFinite(value)&&Math.abs(value)<=Float.MAX_VALUE,"Invalid manual morph scalar");
        return (float)value;
    }
    private static float[] vector(JSONArray row,int extent)throws Exception{
        require(row.length()==extent,"Invalid manual pose vector");
        float[] value=new float[extent];
        for(int i=0;i<extent;i++)value[i]=scalar(row.getDouble(i));
        return value;
    }
    private static Weight[] weights(JSONArray rows,int count,long workLimit)throws Exception{
        require(rows.length()<=workLimit,"Manual morph map exceeds working extent");
        Weight[] result=new Weight[rows.length()];HashSet<Integer> seen=new HashSet<>();
        for(int i=0;i<result.length;i++){
            JSONArray row=rows.getJSONArray(i);require(row.length()==2,"Invalid manual morph link");
            int index=row.getInt(0);require(index>=0&&index<count&&seen.add(index),"Invalid or duplicate manual morph link");
            result[i]=new Weight(index,scalar(row.getDouble(1)));
        }
        return result;
    }
    NexusMmdManualPose(JSONObject value)throws Exception{
        require("nexus-mmd-manual-pose/1".equals(value.getString("schema")),"Unknown manual pose schema");
        fingerprint=value.getString("sourceSha256");
        require(fingerprint.matches("[0-9a-f]{64}"),"Invalid manual pose source");
        vertexCount=value.getInt("vertexCount");unapplied=value.getInt("unappliedCount");
        require(vertexCount>=0&&vertexCount<=256&&unapplied>=0,"Invalid manual pose extent");
        JSONArray jr=value.getJSONArray("joints"),br=value.getJSONArray("boneLeaves"),cr=value.getJSONArray("controls");
        long workLimit=workLimit(),controlLimit=controlLimit();
        require(jr.length()<=workLimit&&br.length()<=controlLimit&&cr.length()>0&&cr.length()<=controlLimit,"Manual pose exceeds working extent");
        joints=new Joint[jr.length()];leaves=new Offset[br.length()][];controls=new Control[cr.length()];
        HashMap<Integer,Integer> indices=new HashMap<>();
        for(int i=0;i<joints.length;i++){
            JSONObject row=jr.getJSONObject(i);int index=row.getInt("index");
            require(index>=0&&indices.putIfAbsent(index,i)==null,"Duplicate manual pose joint");
            joints[i]=new Joint(nodeName(index),vector(row.getJSONArray("rest"),3));
        }
        long work=0;
        for(int i=0;i<leaves.length;i++){
            JSONArray rows=br.getJSONArray(i);work+=rows.length();
            require(rows.length()>0&&work<=workLimit,"Manual pose leaf extent");
            Offset[] offsets=new Offset[rows.length()];HashSet<Integer> seen=new HashSet<>();
            for(int j=0;j<offsets.length;j++){
                JSONObject row=rows.getJSONObject(j);Integer joint=indices.get(row.getInt("joint"));
                require(joint!=null&&seen.add(joint),"Invalid manual pose leaf joint");
                float[] rotation=vector(row.getJSONArray("rotation"),4);
                // Validate actual quaternion even before any nonzero weight.
                NexusMmdMotion.weightedRotation(rotation,1);
                offsets[j]=new Offset(joint,vector(row.getJSONArray("translation"),3),rotation);
            }
            leaves[i]=offsets;
        }
        for(int i=0;i<controls.length;i++){
            JSONObject row=cr.getJSONObject(i);String kind=row.getString("kind"),name=row.getString("name");
            require(kind.equals("vertex")||kind.equals("bone")||kind.equals("group"),"Invalid manual morph kind");
            Weight[] vertices=weights(row.getJSONArray("vertices"),vertexCount,workLimit),bones=weights(row.getJSONArray("bones"),leaves.length,workLimit);
            work+=vertices.length+bones.length;
            require(work<=workLimit+controlLimit,"Manual pose control extent");
            require((kind.equals("vertex")&&vertices.length==1&&bones.length==0)||
                (kind.equals("bone")&&vertices.length==0&&bones.length==1)||
                (kind.equals("group")&&bones.length>0),"Invalid manual control mapping");
            controls[i]=new Control(name,kind,vertices,bones);
        }
    }
    String fingerprint(){return fingerprint;}
    int count(){return controls.length;}
    int vertexCount(){return vertexCount;}
    int unapplied(){return unapplied;}
    String label(int index){
        Control c=controls[index];return c.kind+" · "+(c.name.isBlank()?"#"+(index+1):c.name)+" ["+(index+1)+"]";
    }
    int jointCount(){return joints.length;}
    String jointName(int index){return joints[index].name;}
    private static float[] matrix(float[] t,float[] q){
        float x=q[0],y=q[1],z=q[2],w=q[3];
        return new float[]{
            1-2*(y*y+z*z),2*(x*y+z*w),2*(x*z-y*w),0,
            2*(x*y-z*w),1-2*(x*x+z*z),2*(y*z+x*w),0,
            2*(x*z+y*w),2*(y*z-x*w),1-2*(x*x+y*y),0,
            t[0],t[1],t[2],1};
    }
    Pose evaluate(float[] values)throws IOException{
        require(values.length==controls.length,"Manual pose control population changed");
        double[] vertices=new double[vertexCount],boneWeights=new double[leaves.length];
        for(int i=0;i<values.length;i++){
            float weight=values[i];
            require(Float.isFinite(weight)&&weight>=-1&&weight<=1,"Manual pose weight outside signed unit range");
            if(weight==0)continue;
            for(Weight link:controls[i].vertices)vertices[link.index]+=(double)weight*link.coefficient;
            for(Weight link:controls[i].bones)boneWeights[link.index]+=(double)weight*link.coefficient;
        }
        float[] targetWeights=new float[vertexCount];
        for(int i=0;i<vertexCount;i++)targetWeights[i]=scalar(vertices[i]);
        float[][] t=new float[joints.length][],q=new float[joints.length][];
        for(int i=0;i<joints.length;i++){t[i]=joints[i].rest.clone();q[i]=new float[]{0,0,0,1};}
        // All direct and group contributions have already been combined at
        // each leaf. Compose distinct leaves in authored declaration order.
        for(int i=0;i<leaves.length;i++){
            float weight=scalar(boneWeights[i]);if(weight==0)continue;
            for(Offset offset:leaves[i]){
                int j=offset.joint;
                for(int axis=0;axis<3;axis++)t[j][axis]=scalar((double)t[j][axis]+(double)weight*offset.translation[axis]);
                q[j]=NexusMmdMotion.composeLocal(q[j],NexusMmdMotion.weightedRotation(offset.rotation,weight));
            }
        }
        float[][] matrices=new float[joints.length][];
        for(int i=0;i<joints.length;i++)matrices[i]=matrix(t[i],q[i]);
        return new Pose(targetWeights,matrices);
    }
}
