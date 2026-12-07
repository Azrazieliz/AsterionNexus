package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

/** Reads the documented Koikatu/Party/Sunshine PNG + serialized card
 * envelope. The game, not this inspector, owns runtime/mod compatibility.
 * Range inspection does not fetch or decode the original thumbnail pixels.
 * Acquisition additionally validates the PNG CRCs against the exact file.
 */
public final class KoikatsuCards {
    private static final byte[] PNG={(byte)137,80,78,71,13,10,26,10};
    private static final byte[] END={0,0,0,0,73,69,78,68,(byte)174,66,96,(byte)130};
    public static final long MAX_CARD_BYTES=512L*1024*1024;
    private static final int MAX_INDEX=2*1024*1024;
    private static final int WINDOW=64*1024;
    private static final Set<String> MARKERS=Set.of(
        "〖KoiKatuChara〗","〖KoiKatuCharaSP〗","〖KoiKatuCharaSun〗",
        "【KoiKatuChara】","【KoiKatuCharaSP】","【KoiKatuCharaSun】");
    private KoikatsuCards(){}
    @FunctionalInterface public interface OriginalRange {byte[] read(long offset,int count)throws Exception;}
    public record Block(String name,String version,long offset,long length){}
    public record CardInfo(int product,String marker,String version,long previewBytes,
                           long faceOffset,long faceBytes,long dataOffset,long dataBytes,
                           long trailingBytes,List<Block> blocks){
        public String edition(){
            return marker.contains("CharaSun")?"Koikatsu Sunshine":
                marker.contains("CharaSP")?"Koikatsu Party":"Koikatsu";
        }
    }

    public static boolean isCharacterCard(Context context,Uri uri){
        try{return inspect(context,uri,false)!=null;}catch(Exception unavailable){return false;}
    }
    public static boolean isCharacterCard(long length,OriginalRange original)throws IOException{
        return inspect(length,original)!=null;
    }
    public static CardInfo inspect(Context context,Uri uri,boolean allowSequential)throws Exception{
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            FgTeraboxDocumentsProvider.ScopedFile file=FgTeraboxDocumentsProvider.scopedFile(uri);
            FgTeraboxClient client=FgTeraboxClient.forScope(context,file.scope);
            client.requireScope(file.scope);
            CardInfo result=inspect(file.size,(offset,count)->client.readRange(file.path,offset,count));
            client.requireScope(file.scope);
            return result;
        }
        try(ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(uri,"r")){
            if(fd==null)throw new IOException("Selected original unavailable");
            long length=fd.getStatSize();
            if(length>=0){
                // Duplicate so that channel closure has one unambiguous owner.
                try(ParcelFileDescriptor.AutoCloseInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(
                        ParcelFileDescriptor.dup(fd.getFileDescriptor()))){
                    java.nio.channels.FileChannel channel=input.getChannel();
                    boolean seekable;
                    try{channel.position(0);seekable=true;}catch(IOException unsupported){seekable=false;}
                    if(seekable)return inspect(length,(offset,count)->{
                        ByteBuffer bytes=ByteBuffer.allocate(count);
                        channel.position(offset);
                        while(bytes.hasRemaining()){
                            interrupt();
                            if(channel.read(bytes)<=0)throw new EOFException("Incomplete card range");
                        }
                        return bytes.array();
                    });
                }
            }
        }
        if(!allowSequential)throw new IOException("Provider does not expose seekable card ranges");
        File temporary=File.createTempFile("kk-inspection-",".png",context.getCacheDir());
        try{
            try(InputStream input=context.getContentResolver().openInputStream(uri);
                OutputStream output=new FileOutputStream(temporary)){
                if(input==null)throw new IOException("Selected original unavailable");
                byte[] buffer=new byte[128*1024];long total=0;
                for(int n;(n=input.read(buffer))!=-1;){
                    interrupt();if(n==0)continue;
                    if(n>MAX_CARD_BYTES-total||temporary.getParentFile().getUsableSpace()<64L*1024*1024)
                        throw new IOException("Card inspection exceeds temporary storage limit");
                    output.write(buffer,0,n);total+=n;
                }
            }
            return inspectFile(temporary,true);
        }finally{temporary.delete();}
    }
    public static CardInfo inspectFile(File file,boolean validatePng)throws IOException{
        try(RandomAccessFile original=new RandomAccessFile(file,"r")){
            CardInfo info=inspect(original.length(),(offset,count)->{
                byte[] bytes=new byte[count];original.seek(offset);original.readFully(bytes);return bytes;
            });
            if(info!=null&&validatePng){
                verifyPng(original,0,info.previewBytes());
                if(info.faceBytes()>0)verifyPng(original,info.faceOffset(),info.faceBytes());
            }
            return info;
        }
    }
    public static CardInfo inspect(long length,OriginalRange original)throws IOException{
        if(length<PNG.length+END.length)return null;
        if(length>MAX_CARD_BYTES)throw new IOException("Card exceeds supported inspection extent");
        // Ordinary PNGs end at IEND; do not read their original pixels.
        if(Arrays.equals(END,range(original,length-END.length,END.length)))return null;
        Cursor in=new Cursor(length,original);
        if(!Arrays.equals(PNG,in.bytes(8)))return null;
        long preview=pngEnd(in);
        if(in.remaining()<6)return null;
        int product=in.le32();
        // Non-card PNGs can have arbitrary appended bytes. Only recognize an
        // actual length-prefixed marker, never a marker buried in random data.
        String marker;
        try{marker=in.string(128);}catch(IOException invalid){return null;}
        if(!MARKERS.contains(marker))return null;
        require(product>0&&product<=1000000,"Invalid card product number");
        String version=in.string(128);
        require(version.matches("[0-9]+(\\.[0-9]+){1,3}"),"Invalid card version");
        int face=in.le32();
        require(face>=0&&face<=in.remaining(),"Invalid face preview extent");
        long faceOffset=in.position;
        if(face>0){
            require(face>=20&&Arrays.equals(PNG,in.bytes(8)),"Invalid face preview PNG");
            in.seek(faceOffset+face-END.length);
            require(Arrays.equals(END,in.bytes(END.length)),"Truncated face preview PNG");
        }
        in.seek(faceOffset+face);
        int indexLength=in.le32();
        require(indexLength>0&&indexLength<=MAX_INDEX&&indexLength<=in.remaining()-8,
            "Invalid card block index extent");
        List<Block> blocks=decodeIndex(in.bytes(indexLength));
        long dataLength=in.le64();
        long dataOffset=in.position;
        require(dataLength>0&&dataLength<=in.remaining(),"Truncated card data");
        Set<String> names=new HashSet<>();
        ArrayList<Block> ordered=new ArrayList<>(blocks);
        ordered.sort(Comparator.comparingLong(Block::offset));
        long end=0;
        for(Block block:ordered){
            require(names.add(block.name()),"Duplicate card block");
            require(block.offset()>=0&&block.length()>=0&&block.offset()<=dataLength&&
                block.length()<=dataLength-block.offset(),"Card block outside data extent");
            if(block.length()>0){
                require(block.offset()>=end,"Overlapping card blocks");
                end=block.offset()+block.length();
            }
        }
        require(names.contains("Custom")&&names.contains("Parameter"),"Required character blocks missing");
        return new CardInfo(product,marker,version,preview,faceOffset,face,dataOffset,dataLength,
            length-dataOffset-dataLength,List.copyOf(blocks));
    }
    private static long pngEnd(Cursor in)throws IOException{
        boolean first=true,hasPixels=false;
        for(int chunks=0;chunks<16384;chunks++){
            long n=in.be32();byte[] type=in.bytes(4);
            require(n<=in.remaining()-4,"Truncated PNG chunk");
            String name=new String(type,StandardCharsets.US_ASCII);
            if(first){
                require(name.equals("IHDR")&&n==13,"Missing PNG image header");
                byte[] header=in.bytes(13);
                ByteBuffer dimensions=ByteBuffer.wrap(header);
                require(dimensions.getInt()>0&&dimensions.getInt()>0,"Invalid PNG dimensions");
                in.skip(4);first=false;continue;
            }
            if(name.equals("IDAT"))hasPixels=true;
            if(name.equals("IEND")){
                require(n==0&&hasPixels&&in.be32()==0xae426082L,"Invalid PNG end");
                return in.position;
            }
            in.skip(n+4);
        }
        throw new IOException("Too many PNG chunks");
    }
    private static void verifyPng(RandomAccessFile file,long start,long size)throws IOException{
        long end=start+size;file.seek(start);byte[] signature=new byte[8];file.readFully(signature);
        require(Arrays.equals(PNG,signature),"Invalid PNG signature");
        byte[] buffer=new byte[64*1024],type=new byte[4];
        while(file.getFilePointer()<end){
            interrupt();require(end-file.getFilePointer()>=12,"Truncated PNG");
            long count=Integer.toUnsignedLong(file.readInt());file.readFully(type);
            require(count<=end-file.getFilePointer()-4,"Truncated PNG chunk");
            CRC32 crc=new CRC32();crc.update(type);
            for(long remaining=count;remaining>0;){
                interrupt();int n=(int)Math.min(buffer.length,remaining);file.readFully(buffer,0,n);
                crc.update(buffer,0,n);remaining-=n;
            }
            require(crc.getValue()==Integer.toUnsignedLong(file.readInt()),"PNG chunk checksum differs");
            if(Arrays.equals(type,new byte[]{73,69,78,68})){
                require(count==0&&file.getFilePointer()==end,"Invalid PNG extent");
                return;
            }
        }
        throw new IOException("PNG has no end chunk");
    }
    private static List<Block> decodeIndex(byte[] bytes)throws IOException{
        Pack reader=new Pack(bytes);
        Object root=reader.value(0);
        require(reader.at==bytes.length&&root instanceof Map,"Invalid MessagePack card index");
        Object entries=((Map<?,?>)root).get("lstInfo");
        require(entries instanceof List,"Missing card block index");
        ArrayList<Block> result=new ArrayList<>();
        for(Object value:(List<?>)entries){
            require(value instanceof Map,"Invalid card block");
            Map<?,?> row=(Map<?,?>)value;
            Object name=row.get("name"),version=row.get("version"),offset=row.get("pos"),length=row.get("size");
            require(name instanceof String&&version instanceof String&&offset instanceof Long&&length instanceof Long,
                "Invalid card block descriptor");
            require(!((String)name).isBlank()&&((String)name).length()<=128&&((String)version).length()<=128,
                "Invalid block name or version");
            result.add(new Block((String)name,(String)version,(Long)offset,(Long)length));
        }
        require(!result.isEmpty(),"Empty card block index");
        return result;
    }

    /** Bounded MessagePack subset for the real index; opaque character/mod
     * payloads are not interpreted or rewritten by this reader. */
    private static final class Pack{
        final byte[] bytes;int at,nodes;
        Pack(byte[] bytes){this.bytes=bytes;}
        int u8()throws IOException{if(at>=bytes.length)throw new EOFException("Truncated block index");return bytes[at++]&255;}
        long number(int n)throws IOException{long value=0;for(int i=0;i<n;i++)value=(value<<8)|u8();return value;}
        int count(long value)throws IOException{require(value>=0&&value<=4096,"Card index collection too large");return (int)value;}
        String string(int n)throws IOException{
            require(n>=0&&n<=8192&&n<=bytes.length-at,"Invalid card index string");
            String text=utf8(Arrays.copyOfRange(bytes,at,at+n));at+=n;return text;
        }
        Object value(int depth)throws IOException{
            require(depth<=16&&++nodes<=65536,"Card index nesting limit");
            int tag=u8();
            if(tag<=0x7f)return (long)tag;
            if(tag>=0xe0)return (long)(byte)tag;
            if((tag&0xe0)==0xa0)return string(tag&31);
            if((tag&0xf0)==0x90)return list(tag&15,depth);
            if((tag&0xf0)==0x80)return map(tag&15,depth);
            return switch(tag){
                case 0xc0->null;case 0xc2->false;case 0xc3->true;
                case 0xcc->number(1);case 0xcd->number(2);case 0xce->number(4);
                case 0xcf->{long v=number(8);require(v>=0,"Unsigned block integer out of range");yield v;}
                case 0xd0->(long)(byte)number(1);case 0xd1->(long)(short)number(2);
                case 0xd2->(long)(int)number(4);case 0xd3->number(8);
                case 0xd9->string((int)number(1));case 0xda->string((int)number(2));
                case 0xdb->{long n=number(4);require(n<=8192,"Index string too large");yield string((int)n);}
                case 0xdc->list(count(number(2)),depth);case 0xdd->list(count(number(4)),depth);
                case 0xde->map(count(number(2)),depth);case 0xdf->map(count(number(4)),depth);
                default->throw new IOException("Unsupported card index encoding");
            };
        }
        List<Object> list(int n,int depth)throws IOException{
            ArrayList<Object> out=new ArrayList<>(n);for(int i=0;i<n;i++)out.add(value(depth+1));return out;
        }
        Map<String,Object> map(int n,int depth)throws IOException{
            Map<String,Object> out=new LinkedHashMap<>();
            for(int i=0;i<n;i++){
                Object key=value(depth+1);require(key instanceof String,"Invalid card index key");
                require(!out.containsKey(key),"Duplicate card index key");
                out.put((String)key,value(depth+1));
            }return out;
        }
    }
    private static final class Cursor{
        final long length;final OriginalRange original;long position,windowStart=-1;
        byte[] window=new byte[0];int reads;
        Cursor(long length,OriginalRange original){this.length=length;this.original=original;}
        long remaining(){return length-position;}
        void seek(long value)throws IOException{require(value>=0&&value<=length,"Card offset outside original");position=value;}
        void skip(long count)throws IOException{require(count>=0&&count<=remaining(),"Truncated card");seek(position+count);}
        byte[] bytes(int count)throws IOException{
            require(count>=0&&count<=remaining(),"Truncated card");
            byte[] out=new byte[count];int at=0;
            while(at<count){
                interrupt();
                if(position<windowStart||position>=windowStart+window.length){
                    if(++reads>192)throw new IOException("Card range budget exceeded");
                    windowStart=position;window=range(original,position,(int)Math.min(WINDOW,remaining()));
                }
                int n=Math.min(count-at,(int)(windowStart+window.length-position));
                System.arraycopy(window,(int)(position-windowStart),out,at,n);position+=n;at+=n;
            }
            return out;
        }
        int u8()throws IOException{return bytes(1)[0]&255;}
        int le32()throws IOException{return ByteBuffer.wrap(bytes(4)).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();}
        long le64()throws IOException{return ByteBuffer.wrap(bytes(8)).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong();}
        long be32()throws IOException{return Integer.toUnsignedLong(ByteBuffer.wrap(bytes(4)).getInt());}
        String string(int max)throws IOException{
            int n=0;
            for(int shift=0;shift<28;shift+=7){
                int b=u8();n|=(b&127)<<shift;
                require(n>=0&&n<=max,"Card string exceeds supported extent");
                if((b&128)==0)return utf8(bytes(n));
            }
            throw new IOException("Invalid card string length");
        }
    }
    private static String utf8(byte[] bytes)throws IOException{
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }
    private static byte[] range(OriginalRange source,long offset,int count)throws IOException{
        interrupt();
        try{byte[] data=source.read(offset,count);if(data==null||data.length!=count)
            throw new EOFException("Incomplete original card range");return data;}
        catch(IOException failure){throw failure;}
        catch(Exception failure){throw new IOException("Original card range unavailable",failure);}
    }
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    private static void interrupt()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Card inspection cancelled");
    }
}
