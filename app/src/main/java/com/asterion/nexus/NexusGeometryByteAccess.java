package com.asterion.nexus;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Absolute little-endian reads over a GLB binary chunk. Long offsets are
 * needed for the format's unsigned 32-bit extent. Paged files do not map
 * or allocate the whole model. Callers own the input file lifetime. */
interface NexusGeometryByteAccess {
    long capacity();
    byte get(long offset)throws IOException;
    short getShort(long offset)throws IOException;
    int getInt(long offset)throws IOException;
    default float getFloat(long offset)throws IOException{return Float.intBitsToFloat(getInt(offset));}
    static NexusGeometryByteAccess wrap(ByteBuffer input){
        ByteBuffer b=input.slice().order(ByteOrder.LITTLE_ENDIAN);
        return new NexusGeometryByteAccess(){
            public long capacity(){return b.capacity();}
            public byte get(long offset){return b.get(Math.toIntExact(offset));}
            public short getShort(long offset){return b.getShort(Math.toIntExact(offset));}
            public int getInt(long offset){return b.getInt(Math.toIntExact(offset));}
        };
    }
    static NexusGeometryByteAccess paged(RandomAccessFile file,long start,long size,long availableBytes,Runnable check)throws IOException{
        if(start<0||size<=0||start>file.length()||size>file.length()-start||availableBytes<4)
            throw new IOException("GLB binary extent or read workspace unavailable");
        // Up to four separately cached pages suit index/vertex/skin
        // access streams. This is a working set, not a content limit.
        final int page=(int)Math.min(1L<<20, Math.max(4L,availableBytes/4));
        final int pages=(int)Math.min(4L,availableBytes/page);
        return new NexusGeometryByteAccess(){
            final byte[][] data=new byte[pages][page]; final long[] base=new long[pages];
            final long[] last=new long[pages]; long stamp;
            {java.util.Arrays.fill(base,-1);}
            public long capacity(){return size;}
            private void range(long offset,int extent)throws IOException{
                if(offset<0||offset>size-extent)throw new IOException("GLB binary read outside verified extent");
            }
            public byte get(long offset)throws IOException{
                range(offset,1);
                long wanted=offset/page*page;
                int victim=0;
                for(int i=0;i<pages;i++){
                    if(base[i]==wanted){last[i]=++stamp;return data[i][(int)(offset-wanted)];}
                    if(last[i]<last[victim])victim=i;
                }
                check.run();file.seek(start+wanted);
                file.readFully(data[victim],0,(int)Math.min(page,size-wanted));
                base[victim]=wanted;last[victim]=++stamp;return data[victim][(int)(offset-wanted)];
            }
            public short getShort(long offset)throws IOException{
                range(offset,2);return (short)(Byte.toUnsignedInt(get(offset))|(Byte.toUnsignedInt(get(offset+1))<<8));
            }
            public int getInt(long offset)throws IOException{
                range(offset,4);return Byte.toUnsignedInt(get(offset))|(Byte.toUnsignedInt(get(offset+1))<<8)|
                    (Byte.toUnsignedInt(get(offset+2))<<16)|(Byte.toUnsignedInt(get(offset+3))<<24);
            }
        };
    }
}
