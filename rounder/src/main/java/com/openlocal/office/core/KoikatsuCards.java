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
    /** A bounded marker search did not establish card identity. This is not
     * proof of non-card; ordinary still decoding may still use its own bytes. */
    public static final class UnresolvedTrailer extends IOException {
        UnresolvedTrailer(){super("Character trailer exceeds inspection window");}
    }
    /** A donor-format marker is recognition evidence, not proof of a
     * decodable rig, safe executable content, game compatibility or identity. */
    public static final class Evidence {
        public final long pngBytes,markerOffset;
        public final String marker;
        private Evidence(long pngBytes,long markerOffset,String marker){
            this.pngBytes=pngBytes;this.markerOffset=markerOffset;this.marker=marker;
        }
    }
    public static boolean isCharacterCard(Context context,Uri uri){
        try{return inspect(context,uri)!=null;}catch(IOException|RuntimeException unavailable){return false;}
    }
    public static Evidence inspect(Context context,Uri uri)throws IOException{
        InputStream source=context.getContentResolver().openInputStream(uri);
        if(source==null)throw new IOException("Original unavailable");
        try(InputStream in=new BufferedInputStream(source,32*1024)){
            return inspect(in);
        }
    }

    @FunctionalInterface public interface OriginalRange {
        byte[] read(long offset,int count)throws Exception;
    }

    /** Classify the selected original from exact ranges, skipping compressed PNG pixels. */
    public static boolean isCharacterCard(long length,OriginalRange original)throws IOException{
        return inspect(length,original)!=null;
    }
    public static Evidence inspect(long length,OriginalRange original)throws IOException{
        if(length<0)throw new IOException("Original size unavailable");
        if(length<PNG_SIGNATURE.length+PNG_END.length)return null;
        if(Arrays.equals(PNG_END,readRange(original,length-PNG_END.length,PNG_END.length)))return null;
        try(InputStream input=new InputStream(){
            private long position;
            private long windowStart=-1;
            private byte[] window=new byte[0];

            private int availableInWindow()throws IOException{
                if(position==length)return 0;
                if(position<windowStart||position>=windowStart+window.length){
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
        }){return inspect(input);}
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

    private static void active()throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("PNG card inspection cancelled");
    }
    private static Evidence inspect(InputStream in)throws IOException{
        byte[] header=new byte[8];
        if(!exact(in,header)||!Arrays.equals(header,PNG_SIGNATURE))return null;
        long consumed=8;
        byte[] chunk=new byte[8];
        while(true){
            active();
            if(!exact(in,chunk))throw new EOFException("PNG has no complete end chunk");
            long length=((chunk[0]&255L)<<24)|((chunk[1]&255L)<<16)|((chunk[2]&255L)<<8)|(chunk[3]&255L);
            if(consumed>Long.MAX_VALUE-12-length)throw new IOException("PNG chunk extent overflow");
            if(chunk[4]=='I'&&chunk[5]=='E'&&chunk[6]=='N'&&chunk[7]=='D'){
                byte[] expectedCrc=Arrays.copyOfRange(PNG_END,8,PNG_END.length);
                byte[] crc=new byte[expectedCrc.length];
                if(length!=0||!exact(in,crc)||!Arrays.equals(crc,expectedCrc))
                    throw new IOException("Invalid PNG end chunk");
                return characterTrailer(in,consumed+12);
            }
            skip(in,length+4);
            consumed+=12+length;
        }
    }

    private static Evidence characterTrailer(InputStream in,long pngBytes)throws IOException{
        // Creator metadata can precede the donor's serialized character payload.
        byte[] trailer=new byte[8192];
        int remaining=256*1024, carry=0;
        long scanned=0;
        while(remaining>0){
            active();
            int n=in.read(trailer,carry,Math.min(trailer.length-carry,remaining));
            if(n<0)return null;
            if(n==0)throw new EOFException("PNG trailer read stalled");
            remaining-=n;
            int size=carry+n;
            String fragment=new String(trailer,0,size,StandardCharsets.ISO_8859_1);
            int first=fragment.indexOf("KoiKatuChara"),second=fragment.indexOf("KoikatsuChara");
            if(first>=0||second>=0){
                boolean primary=first>=0&&(second<0||first<second);
                return new Evidence(pngBytes,pngBytes+scanned-carry+(primary?first:second),
                    primary?"KoiKatuChara":"KoikatsuChara");
            }
            scanned+=n;
            carry=Math.min(32,size);
            System.arraycopy(trailer,size-carry,trailer,0,carry);
        }
        if(in.read()!=-1)throw new UnresolvedTrailer();
        return null;
    }
    private static boolean exact(InputStream in,byte[] bytes)throws IOException{
        int at=0;while(at<bytes.length){
            int n=in.read(bytes,at,bytes.length-at);
            if(n<0)return false;if(n==0)throw new EOFException("PNG read stalled");at+=n;
        }return true;
    }
    private static void skip(InputStream in,long count)throws IOException{
        long left=count;
        while(left>0){
            active();
            long n=in.skip(left);
            if(n>0){left-=n;continue;}
            if(in.read()<0)throw new EOFException("Truncated PNG");
            left--;
        }
    }
}
