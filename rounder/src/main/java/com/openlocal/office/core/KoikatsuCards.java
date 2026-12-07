package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** A genuine Koikatsu card is a PNG with a characteristic appended serialized
 * character payload AFTER the IEND chunk. A normal PNG is never a 3D mesh.
 */
public final class KoikatsuCards {
    private static final byte[] PNG_SIGNATURE = {(byte)137,80,78,71,13,10,26,10};
    private static final byte[] PNG_END = {0,0,0,0,73,69,78,68,(byte)174,66,96,(byte)130};
    private KoikatsuCards(){}
    public static boolean isCharacterCard(Context context,Uri uri){
        try(InputStream in=new BufferedInputStream(context.getContentResolver().openInputStream(uri),32*1024)){
            return isCharacterCard(in);
        }catch(Exception ignored){return false;}
    }

    @FunctionalInterface public interface OriginalRange {
        byte[] read(long offset,int count)throws Exception;
    }

    /** Classify the selected original from exact ranges, skipping compressed PNG pixels. */
    public static boolean isCharacterCard(long length,OriginalRange original)throws IOException{
        if(length<PNG_SIGNATURE.length+PNG_END.length)return false;
        if(Arrays.equals(PNG_END,readRange(original,length-PNG_END.length,PNG_END.length)))return false;
        try(InputStream input=new InputStream(){
            private long position;
            private long windowStart=-1;
            private byte[] window=new byte[0];
            private int reads;

            private int availableInWindow()throws IOException{
                if(position==length)return 0;
                if(position<windowStart||position>=windowStart+window.length){
                    if(++reads>64)throw new IOException("PNG card inspection exceeded its range budget");
                    windowStart=position;
                    window=readRange(original,position,(int)Math.min(32*1024,length-position));
                }
                return (int)(windowStart+window.length-position);
            }
            @Override public int read()throws IOException{
                if(availableInWindow()==0)return -1;
                return window[(int)(position++-windowStart)]&255;
            }
            @Override public int read(byte[] target,int offset,int count)throws IOException{
                if(count==0)return 0;
                int take=Math.min(count,availableInWindow());
                if(take==0)return -1;
                System.arraycopy(window,(int)(position-windowStart),target,offset,take);
                position+=take;
                return take;
            }
            @Override public long skip(long count){
                long take=Math.min(Math.max(0,count),length-position);
                position+=take;
                return take;
            }
        }){return isCharacterCard(input);}
    }

    private static byte[] readRange(OriginalRange original,long offset,int count)throws IOException{
        try{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("PNG card inspection cancelled");
            byte[] data=original.read(offset,count);
            if(data.length!=count)throw new EOFException("Incomplete PNG byte range");
            return data;
        }catch(IOException failure){throw failure;}
        catch(Exception failure){throw new IOException("Could not inspect original PNG",failure);}
    }

    private static boolean isCharacterCard(InputStream in)throws IOException{
        byte[] header=new byte[8];
        if(!exact(in,header)||!Arrays.equals(header,PNG_SIGNATURE))return false;
        long consumed=8;
        byte[] chunk=new byte[8];
        while(consumed<512L*1024*1024&&exact(in,chunk)){
            long length=((chunk[0]&255L)<<24)|((chunk[1]&255L)<<16)|((chunk[2]&255L)<<8)|(chunk[3]&255L);
            if(length>40L*1024*1024)return false;
            if(chunk[4]=='I'&&chunk[5]=='E'&&chunk[6]=='N'&&chunk[7]=='D'){
                byte[] expectedCrc=Arrays.copyOfRange(PNG_END,8,PNG_END.length);
                byte[] crc=new byte[expectedCrc.length];
                return length==0&&exact(in,crc)&&Arrays.equals(crc,expectedCrc)&&hasCharacterTrailer(in);
            }
            skip(in,length+4);
            consumed+=12+length;
        }
        return false;
    }

    private static boolean hasCharacterTrailer(InputStream in)throws IOException{
        // Creator metadata can precede the donor's serialized character payload.
        byte[] trailer=new byte[8192];
        int remaining=256*1024, carry=0;
        while(remaining>0){
            int n=in.read(trailer,carry,Math.min(trailer.length-carry,remaining));
            if(n<0)break;
            remaining-=n;
            int size=carry+n;
            String fragment=new String(trailer,0,size,StandardCharsets.ISO_8859_1);
            if(fragment.contains("KoiKatuChara")||fragment.contains("KoikatsuChara"))return true;
            carry=Math.min(32,size);
            System.arraycopy(trailer,size-carry,trailer,0,carry);
        }
        return false;
    }
    private static boolean exact(InputStream in,byte[] bytes)throws IOException{
        int at=0;while(at<bytes.length){
            int n=in.read(bytes,at,bytes.length-at);
            if(n<0)return false;at+=n;
        }return true;
    }
    private static void skip(InputStream in,long count)throws IOException{
        long left=count;
        while(left>0){
            long n=in.skip(left);
            if(n>0){left-=n;continue;}
            if(in.read()<0)throw new EOFException("Truncated PNG");
            left--;
        }
    }
}
