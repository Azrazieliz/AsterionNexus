package com.asterion.nexus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** FIPS 180-4 SHA-256 and RFC 1321 MD5 compression for resumable full-file
 * verification. Only complete-block chaining words and byte count are
 * checkpointed; no original bytes or padding are persisted. */
final class NexusReadbackDigest {
    private static final int[] SHA_INIT = {
        0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19
    };
    private static final int[] SHA_K = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
        0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
        0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
        0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
        0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    };
    private static final int[] MD5_INIT={0x67452301,0xefcdab89,0x98badcfe,0x10325476};
    private static final int[] MD5_K={
        0xd76aa478,0xe8c7b756,0x242070db,0xc1bdceee,0xf57c0faf,0x4787c62a,0xa8304613,0xfd469501,
        0x698098d8,0x8b44f7af,0xffff5bb1,0x895cd7be,0x6b901122,0xfd987193,0xa679438e,0x49b40821,
        0xf61e2562,0xc040b340,0x265e5a51,0xe9b6c7aa,0xd62f105d,0x02441453,0xd8a1e681,0xe7d3fbc8,
        0x21e1cde6,0xc33707d6,0xf4d50d87,0x455a14ed,0xa9e3e905,0xfcefa3f8,0x676f02d9,0x8d2a4c8a,
        0xfffa3942,0x8771f681,0x6d9d6122,0xfde5380c,0xa4beea44,0x4bdecfa9,0xf6bb4b60,0xbebfbc70,
        0x289b7ec6,0xeaa127fa,0xd4ef3085,0x04881d05,0xd9d4d039,0xe6db99e5,0x1fa27cf8,0xc4ac5665,
        0xf4292244,0x432aff97,0xab9423a7,0xfc93a039,0x655b59c3,0x8f0ccc92,0xffeff47d,0x85845dd1,
        0x6fa87e4f,0xfe2ce6e0,0xa3014314,0x4e0811a1,0xf7537e82,0xbd3af235,0x2ad7d2bb,0xeb86d391
    };
    private static final int[] MD5_S={7,12,17,22,5,9,14,20,4,11,16,23,6,10,15,21};
    static final int STATE_BYTES=56;
    private final int[] sha=SHA_INIT.clone(),md5=MD5_INIT.clone(),w=new int[64],m=new int[16];
    private long count;
    NexusReadbackDigest(){}
    NexusReadbackDigest(byte[] state){
        if(state.length!=STATE_BYTES)throw new IllegalArgumentException("Invalid digest state");
        ByteBuffer b=ByteBuffer.wrap(state);
        count=b.getLong();
        if(count<0||(count&63L)!=0)throw new IllegalArgumentException("Invalid digest offset");
        for(int i=0;i<8;i++)sha[i]=b.getInt();
        for(int i=0;i<4;i++)md5[i]=b.getInt();
        if(count==0&&(!java.util.Arrays.equals(sha,SHA_INIT)||!java.util.Arrays.equals(md5,MD5_INIT)))
            throw new IllegalArgumentException("Invalid initial digest");
    }
    long offset(){return count;}
    byte[] state(){
        ByteBuffer b=ByteBuffer.allocate(STATE_BYTES).putLong(count);
        for(int v:sha)b.putInt(v);
        for(int v:md5)b.putInt(v);
        return b.array();
    }
    private void shaBlock(byte[] data,int off){
        for(int i=0;i<16;i++){
            int p=off+4*i;
            w[i]=(data[p]&255)<<24|(data[p+1]&255)<<16|(data[p+2]&255)<<8|(data[p+3]&255);
        }
        for(int i=16;i<64;i++){
            int x=w[i-15],y=w[i-2];
            w[i]=w[i-16]+(Integer.rotateRight(x,7)^Integer.rotateRight(x,18)^(x>>>3))+
                w[i-7]+(Integer.rotateRight(y,17)^Integer.rotateRight(y,19)^(y>>>10));
        }
        int a=sha[0],b=sha[1],c=sha[2],d=sha[3],e=sha[4],f=sha[5],g=sha[6],h=sha[7];
        for(int i=0;i<64;i++){
            int t1=h+(Integer.rotateRight(e,6)^Integer.rotateRight(e,11)^Integer.rotateRight(e,25))+
                ((e&f)^(~e&g))+SHA_K[i]+w[i];
            int t2=(Integer.rotateRight(a,2)^Integer.rotateRight(a,13)^Integer.rotateRight(a,22))+((a&b)^(a&c)^(b&c));
            h=g;g=f;f=e;e=d+t1;d=c;c=b;b=a;a=t1+t2;
        }
        sha[0]+=a;sha[1]+=b;sha[2]+=c;sha[3]+=d;sha[4]+=e;sha[5]+=f;sha[6]+=g;sha[7]+=h;
    }
    private void md5Block(byte[] data,int off){
        for(int i=0;i<16;i++){
            int p=off+4*i;
            m[i]=(data[p]&255)|(data[p+1]&255)<<8|(data[p+2]&255)<<16|(data[p+3]&255)<<24;
        }
        int a=md5[0],b=md5[1],c=md5[2],d=md5[3];
        for(int i=0;i<64;i++){
            int f,g;
            if(i<16){f=(b&c)|(~b&d);g=i;}
            else if(i<32){f=(d&b)|(~d&c);g=(5*i+1)&15;}
            else if(i<48){f=b^c^d;g=(3*i+5)&15;}
            else{f=c^(b|~d);g=(7*i)&15;}
            int next=b+Integer.rotateLeft(a+f+MD5_K[i]+m[g],MD5_S[(i/16)*4+i%4]);
            a=d;d=c;c=b;b=next;
        }
        md5[0]+=a;md5[1]+=b;md5[2]+=c;md5[3]+=d;
    }
    void blocks(byte[] data,int off,int len){
        if(off<0||len<0||off>data.length-len||(len&63)!=0||count>Long.MAX_VALUE-len)
            throw new IllegalArgumentException("Invalid digest block extent");
        for(int p=off;p<off+len;p+=64){shaBlock(data,p);md5Block(data,p);}
        count+=len;
    }
    /** Return the two ordinary whole-file digests, not a tree or a hash of
     * block digests. Finalize a copy; original state remains resumable. */
    byte[] finish(byte[] tail,int length){
        if(length<0||length>=64||length>tail.length||count>Long.MAX_VALUE-length)
            throw new IllegalArgumentException("Invalid final digest extent");
        NexusReadbackDigest end=new NexusReadbackDigest(state());
        int size=length<56?64:128;
        byte[] pad=new byte[size];
        System.arraycopy(tail,0,pad,0,length);
        pad[length]=(byte)0x80;
        long bits=(count+length)*8L;
        ByteBuffer.wrap(pad).putLong(size-8,bits);
        for(int p=0;p<size;p+=64)end.shaBlock(pad,p);
        ByteBuffer.wrap(pad).order(ByteOrder.LITTLE_ENDIAN).putLong(size-8,bits);
        for(int p=0;p<size;p+=64)end.md5Block(pad,p);
        ByteBuffer out=ByteBuffer.allocate(48);
        for(int v:end.sha)out.putInt(v);
        out.order(ByteOrder.LITTLE_ENDIAN);
        for(int v:end.md5)out.putInt(v);
        return out.array();
    }
}
