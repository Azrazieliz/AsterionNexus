package com.asterion.nexus;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** VMD 0002 authored tracks; exact names, no inferred retargeting. */
final class NexusMmdMotion {
    record BoneKey(int frame,float[] translation,float[] rotation,byte[] interpolation){}
    record MorphKey(int frame,float weight){}
    final Map<String,NavigableMap<Integer,BoneKey>> bones=new LinkedHashMap<>();
    final Map<String,NavigableMap<Integer,MorphKey>> morphs=new LinkedHashMap<>();
    String modelName;
    int cameras,lights,shadows,ik;
    private static void require(boolean ok,String message)throws IOException{if(!ok)throw new IOException(message);}
    private static void cancelled()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("VMD opening cancelled");}
    private static String text(ByteBuffer b,int size,Charset charset)throws IOException{
        byte[] raw=new byte[size];b.get(raw);int n=0;while(n<size&&raw[n]!=0)n++;
        try{return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw,0,n)).toString();}
        catch(CharacterCodingException e){throw new IOException("Malformed VMD name",e);}
    }
    private static int count(ByteBuffer b,int maximum,int minimumBytes)throws IOException{
        long n=Integer.toUnsignedLong(b.getInt());
        require(n<=maximum&&n*minimumBytes<=b.remaining(),"Invalid VMD record extent");return (int)n;
    }
    private static int frame(ByteBuffer b)throws IOException{
        long n=Integer.toUnsignedLong(b.getInt());require(n<Integer.MAX_VALUE,"VMD frame exceeds addressable native timeline");return (int)n;
    }
    private static float scalar(ByteBuffer b)throws IOException{
        float f=b.getFloat();require(Float.isFinite(f)&&Math.abs(f)<=1e12f,"Invalid VMD scalar");return f;
    }
    private static float[] normal(float[] q)throws IOException{
        double norm=0;for(float v:q)norm+=(double)v*v;
        require(norm>1e-14&&Double.isFinite(norm),"Invalid VMD quaternion");
        double s=1/Math.sqrt(norm);for(int i=0;i<4;i++)q[i]*=(float)s;return q;
    }
    private static void skip(ByteBuffer b,long n)throws IOException{require(n>=0&&n<=b.remaining(),"Truncated VMD section");b.position(b.position()+(int)n);}
    static NexusMmdMotion read(byte[] raw)throws IOException{
        try{
            require(raw!=null&&raw.length>=54,"Invalid VMD extent");
            long workspace=NexusGltfWorkspace.heapRoom()/3;
            require(workspace>0,"VMD track workspace unavailable");
            ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            require(text(b,30,StandardCharsets.US_ASCII).equals("Vocaloid Motion Data 0002"),"Only VMD 0002 motion is admitted");
            Charset sjis=Charset.forName("Shift_JIS");
            NexusMmdMotion out=new NexusMmdMotion();out.modelName=text(b,20,sjis);
            int n=count(b,(int)Math.min(Integer.MAX_VALUE,workspace/320L),111);
            for(int i=0;i<n;i++){
                if((i&255)==0)cancelled();
                String name=text(b,15,sjis);int frame=frame(b);
                require(!name.isEmpty(),"Empty VMD bone identity");
                float[] t={scalar(b),scalar(b),-scalar(b)};
                // Reflect left-handed rotation as well as position.
                float[] q=normal(new float[]{-scalar(b),-scalar(b),scalar(b),scalar(b)});
                byte[] curve=new byte[64];b.get(curve);
                for(int c=0;c<16;c++)require(Byte.toUnsignedInt(curve[c])<=127,"Invalid VMD Bezier control");
                BoneKey key=new BoneKey(frame,t,q,Arrays.copyOf(curve,16));
                require(out.bones.computeIfAbsent(name,k->new TreeMap<>()).putIfAbsent(frame,key)==null,"Duplicate VMD bone key");
            }
            int m=count(b,(int)Math.min(Integer.MAX_VALUE,Math.min(workspace-n*320L,NexusGltfWorkspace.heapRoom()/2)/192L),23);
            for(int i=0;i<m;i++){
                if((i&255)==0)cancelled();
                String name=text(b,15,sjis);int frame=frame(b);float weight=scalar(b);
                require(!name.isEmpty()&&Math.abs(weight)<=100,"Invalid VMD morph key");
                require(out.morphs.computeIfAbsent(name,k->new TreeMap<>()).putIfAbsent(frame,new MorphKey(frame,weight))==null,"Duplicate VMD morph key");
            }
            if(b.hasRemaining()){out.cameras=count(b,Integer.MAX_VALUE,61);skip(b,61L*out.cameras);}
            if(b.hasRemaining()){out.lights=count(b,Integer.MAX_VALUE,28);skip(b,28L*out.lights);}
            if(b.hasRemaining()){out.shadows=count(b,Integer.MAX_VALUE,9);skip(b,9L*out.shadows);}
            if(b.hasRemaining()){
                out.ik=count(b,Integer.MAX_VALUE,9);
                for(int i=0;i<out.ik;i++){
                    if((i&255)==0)cancelled();frame(b);require(Byte.toUnsignedInt(b.get())<=1,"Invalid VMD visibility command");
                    int links=count(b,Integer.MAX_VALUE,21);for(int j=0;j<links;j++){text(b,20,sjis);require(Byte.toUnsignedInt(b.get())<=1,"Invalid VMD IK command");}
                }
            }
            require(!b.hasRemaining(),"Unexpected VMD trailing records");return out;
        }catch(IOException e){throw e;}catch(RuntimeException e){throw new IOException("Malformed VMD motion",e);}
    }
    private static double bezier(double t,double a,double b){double u=1-t;return 3*u*u*t*a+3*u*t*t*b+t*t*t;}
    static float factor(byte[] c,int axis,float f){
        if(f<=0)return 0;if(f>=1)return 1;
        double x1=Byte.toUnsignedInt(c[axis])/127.0,y1=Byte.toUnsignedInt(c[axis+4])/127.0,x2=Byte.toUnsignedInt(c[axis+8])/127.0,y2=Byte.toUnsignedInt(c[axis+12])/127.0;
        double lo=0,hi=1;
        for(int i=0;i<24;i++){double t=(lo+hi)*.5;if(bezier(t,x1,x2)<f)lo=t;else hi=t;}
        return (float)bezier((lo+hi)*.5,y1,y2);
    }
    static float[] slerp(float[] a,float[] b,float f)throws IOException{
        double dot=0;for(int i=0;i<4;i++)dot+=(double)a[i]*b[i];
        double sign=dot<0?-1:1;dot=Math.min(1,Math.abs(dot));float[] q=new float[4];
        if(dot>.9995){for(int i=0;i<4;i++)q[i]=(float)(a[i]*(1-f)+sign*b[i]*f);}
        else{
            double angle=Math.acos(dot),sin=Math.sin(angle),aa=Math.sin((1-f)*angle)/sin,bb=sign*Math.sin(f*angle)/sin;
            for(int i=0;i<4;i++)q[i]=(float)(a[i]*aa+b[i]*bb);
        }
        return normal(q);
    }
    /** Shortest-arc quaternion exponent, including signed/extrapolated
     * authored morph weights. This is not a normalized linear blend. */
    static float[] weightedRotation(float[] rotation,float weight)throws IOException{
        require(Float.isFinite(weight),"Invalid VMD morph weight");
        float[] q=normal(rotation.clone());
        if(q[3]<0)for(int i=0;i<4;i++)q[i]=-q[i];
        double length=Math.sqrt((double)q[0]*q[0]+(double)q[1]*q[1]+(double)q[2]*q[2]);
        if(length==0||weight==0)return new float[]{0,0,0,1};
        double theta=Math.atan2(length,q[3])*weight,s=Math.sin(theta)/length;
        return normal(new float[]{(float)(q[0]*s),(float)(q[1]*s),(float)(q[2]*s),(float)Math.cos(theta)});
    }
    static float[] composeLocal(float[] a,float[] b)throws IOException{
        return normal(new float[]{
            a[3]*b[0]+a[0]*b[3]+a[1]*b[2]-a[2]*b[1],
            a[3]*b[1]-a[0]*b[2]+a[1]*b[3]+a[2]*b[0],
            a[3]*b[2]+a[0]*b[1]-a[1]*b[0]+a[2]*b[3],
            a[3]*b[3]-a[0]*b[0]-a[1]*b[1]-a[2]*b[2]});
    }
    static BoneKey bone(NavigableMap<Integer,BoneKey> keys,int frame)throws IOException{
        Map.Entry<Integer,BoneKey> lo=keys.floorEntry(frame),hi=keys.ceilingEntry(frame);
        if(lo==null)return hi.getValue();if(hi==null)return lo.getValue();
        BoneKey a=lo.getValue(),b=hi.getValue();if(a.frame==b.frame)return a;
        float f=(float)(frame-a.frame)/(b.frame-a.frame);float[] t=new float[3];
        for(int i=0;i<3;i++){float k=factor(b.interpolation,i,f);t[i]=a.translation[i]+(b.translation[i]-a.translation[i])*k;}
        return new BoneKey(frame,t,slerp(a.rotation,b.rotation,factor(b.interpolation,3,f)),b.interpolation);
    }
    static float morph(NavigableMap<Integer,MorphKey> keys,int frame){
        if(keys==null||keys.isEmpty())return 0;
        Map.Entry<Integer,MorphKey> lo=keys.floorEntry(frame),hi=keys.ceilingEntry(frame);
        if(lo==null)return hi.getValue().weight;if(hi==null)return lo.getValue().weight;
        MorphKey a=lo.getValue(),b=hi.getValue();if(a.frame==b.frame)return a.weight;
        return a.weight+(b.weight-a.weight)*(frame-a.frame)/(b.frame-a.frame);
    }
}
