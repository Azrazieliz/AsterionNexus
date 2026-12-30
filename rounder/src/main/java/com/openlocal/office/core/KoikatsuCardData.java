package com.openlocal.office.core;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/**
 * Read-only Koikatsu/Party/Sunshine character container decoder.
 * The file has a PNG followed by a .NET little-endian envelope and a
 * MessagePack block table. Neither a PNG nor the table itself contains the
 * game's complete base meshes, rigs, shaders or studio/mod resources.
 * Never reserialize the original or execute plugin data.
 *
 * Format references: great-majority/KoikatuCharaLoader (KoikatuCharaData),
 * jim60105/PluginDataReader (KoikatuAndKoikatsuSunshineHandler).
 */
public final class KoikatsuCardData {
    private KoikatsuCardData() {}
    public record Block(String name,String version,long offset,long size) {}
    /** Exact Sideloader references, not guesses from a portrait or a file name.
     * Slot and category are the card's authored integers, not the current
     * runtime's reassigned IDs. They require the matching installed manifest. */
    public record Dependency(String modId,long slot,String property,long category) {}
    public record Card(String variant,String version,int product,long dataOffset,
                       long dataLength,List<Block> blocks,long extendedBytes,
                       List<String> decodedSections,List<String> unresolvedSections,
                       List<String> plugins,List<Dependency> dependencies) {
        public Card {
            blocks=List.copyOf(blocks); decodedSections=List.copyOf(decodedSections);
            unresolvedSections=List.copyOf(unresolvedSections); plugins=List.copyOf(plugins);
            dependencies=List.copyOf(dependencies);
        }
        public List<String> missingCoreBlocks(){
            Set<String> names=new HashSet<>();
            for(Block b:blocks)if(b.size()>0)names.add(b.name());
            List<String> result=new ArrayList<>();
            for(String required:List.of("Custom","Coordinate","Parameter","Status"))
                if(!names.contains(required))result.add(required);
            return result;
        }
    }

    /** Source is the exact read-only original including any extension tail.
     * Each block retains its absolute span; unknown extension data isn't
     * silently thrown away, decoded as executable code or reconstructed. */
    public static Card read(long size,KoikatsuCards.OriginalRange original,
                            KoikatsuCards.Evidence marker)throws IOException{
        if(marker==null)throw new IOException("No Koikatsu character marker");
        if(marker.pngBytes<0||marker.pngBytes>=size)throw new IOException("Invalid character envelope");
        Cursor in=new Cursor(size,original,marker.pngBytes);
        int product=in.le32();
        String kind=in.dotnetString();
        if(product<0||product>100||!Set.of("〖KoiKatuChara〗","〖KoiKatuCharaSP〗",
                "〖KoiKatuCharaSun〗").contains(kind))
            throw new IOException("Character marker found, but the card envelope is unsupported");
        String version=in.dotnetString();
        if(!version.matches("[0-9]+(?:\\.[0-9]+){1,3}"))throw new IOException("Invalid card version");
        int face=in.le32();
        if(face<0)throw new IOException("Invalid face image extent");
        in.skip(face);
        int header=in.le32();
        if(header<=0)throw new IOException("Missing character block table");
        long tableEnd=in.extent(header);
        Msg table=new Msg(in,tableEnd);
        List<RawBlock> rows=table.readTable();
        if(in.position!=tableEnd)throw new IOException("Unexpected block table data");
        long length=in.le64(),start=in.position;
        if(length<0||length>size-start)throw new IOException("Truncated character block payload");
        Set<String> names=new HashSet<>();
        List<Block> blocks=new ArrayList<>();
        long previousEnd=0;
        rows.sort(Comparator.comparingLong(RawBlock::offset).thenComparingLong(RawBlock::size));
        for(RawBlock row:rows){
            if(!names.add(row.name)||row.offset<previousEnd||row.offset>length||row.size>length-row.offset)
                throw new IOException("Overlapping, repeated or out-of-range character block: "+row.name);
            blocks.add(new Block(row.name,row.version,start+row.offset,row.size));
            previousEnd=row.offset+row.size;
        }
        String variant=kind.contains("Sun")?"Koikatsu Sunshine":kind.contains("SP")?"Koikatsu Party":"Koikatsu";
        List<String> decoded=new ArrayList<>(),unresolved=new ArrayList<>(),plugins=new ArrayList<>();
        List<Dependency> dependencies=new ArrayList<>();
        for(Block block:blocks){
            if(block.size()==0)continue;
            Cursor content=new Cursor(block.offset()+block.size(),original,block.offset());
            try{
                Msg data=new Msg(content,block.offset()+block.size());
                switch(block.name()){
                    case "Custom" -> {
                        data.lengthPrefixedMap();
                        data.lengthPrefixedMap();
                        data.lengthPrefixedMap();
                    }
                    case "Coordinate" -> {
                        // Koikatu 0.0.0 contains one binary payload per outfit.
                        // A newer layout remains opaque, never guessed.
                        if(!"0.0.0".equals(block.version()))throw new IOException("Unrecognized coordinate layout");
                        data.coordinates();
                    }
                    case "Parameter","Status","About" -> data.skipValue();
                    case "KKEx" -> {
                        List<String> declaredPlugins=new ArrayList<>();
                        List<Dependency> declaredMods=new ArrayList<>();
                        data.modRoster(declaredPlugins,declaredMods);
                        data.complete();
                        plugins.addAll(declaredPlugins); dependencies.addAll(declaredMods);
                    }
                    default -> {
                        unresolved.add(block.name()+" (extension)");
                        continue;
                    }
                }
                data.complete();
                decoded.add(block.name());
            }catch(InterruptedIOException interrupted){throw interrupted;}
            catch(IOException unsupported){unresolved.add(block.name()+" ("+unsupported.getMessage()+")");}
        }
        return new Card(variant,version,product,start,length,blocks,size-start-length,
            decoded,unresolved,plugins,dependencies);
    }

    private record RawBlock(String name,String version,long offset,long size) {}

    /** One small range window; skips over the face raster and large block
     * payloads without copying them. The caller retains the exact source pin. */
    private static final class Cursor {
        final long size;
        final KoikatsuCards.OriginalRange source;
        long position,start=-1;
        byte[] window=new byte[0];
        Cursor(long size,KoikatsuCards.OriginalRange source,long position){
            this.size=size;this.source=source;this.position=position;
        }
        long extent(long n)throws IOException{
            if(n<0||position>size||n>size-position)throw new EOFException("Incomplete character data");
            return position+n;
        }
        void skip(long n)throws IOException{position=extent(n);}
        int u8()throws IOException{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Card inspection interrupted");
            extent(1);
            if(position<start||position-start>=window.length){
                start=position;
                int count=(int)Math.min(32768,size-position);
                try{window=source.read(start,count);}
                catch(IOException e){throw e;}
                catch(Exception e){throw new IOException("Character source unavailable",e);}
                if(window.length!=count)throw new EOFException("Character range incomplete");
            }
            return window[(int)(position++-start)]&255;
        }
        int le32()throws IOException{
            int n=0;for(int i=0;i<4;i++)n|=u8()<<(8*i);return n;
        }
        long le64()throws IOException{
            long n=0;for(int i=0;i<8;i++)n|=(long)u8()<<(8*i);return n;
        }
        long be(int bytes)throws IOException{
            long n=0;for(int i=0;i<bytes;i++)n=(n<<8)|u8();return n;
        }
        String utf8(long n)throws IOException{
            extent(n);
            // Metadata fields have real memory costs. Refuse allocation when
            // the current heap cannot safely hold the row, not by card size.
            Runtime rt=Runtime.getRuntime();
            long available=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory());
            if(n>Integer.MAX_VALUE||n>available/8)throw new IOException("Character metadata exceeds current memory");
            byte[] data=new byte[(int)n];
            for(int i=0;i<data.length;i++)data[i]=(byte)u8();
            try{
                return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
            }catch(CharacterCodingException e){throw new IOException("Invalid character string",e);}
        }
        String dotnetString()throws IOException{
            long n=0;
            for(int shift=0;shift<35;shift+=7){
                int b=u8();n|=(long)(b&127)<<shift;
                if((b&128)==0){
                    if(n>Integer.MAX_VALUE)throw new IOException("Invalid card string extent");
                    return utf8(n);
                }
            }
            throw new IOException("Invalid card string length");
        }
    }

    /** Strict MessagePack table vocabulary, independently validating actual
     * map/array/string/integer boundaries before consuming payload offsets. */
    private static final class Msg {
        final Cursor in;
        final long end;
        Msg(Cursor in,long end){this.in=in;this.end=end;}
        void admit(long n)throws IOException{
            if(n<0||in.position>end||n>end-in.position)throw new EOFException("Incomplete character block table");
        }
        int byteValue()throws IOException{admit(1);return in.u8();}
        long be(int bytes)throws IOException{admit(bytes);return in.be(bytes);}
        long mapCount()throws IOException{
            int t=byteValue();
            long n=(t&0xf0)==0x80?(t&15):t==0xde?be(2):t==0xdf?be(4):-1;
            if(n<0||n>(end-in.position)/2)throw new IOException("Invalid MessagePack map");
            return n;
        }
        long arrayCount()throws IOException{
            int t=byteValue();
            long n=(t&0xf0)==0x90?(t&15):t==0xdc?be(2):t==0xdd?be(4):-1;
            admit(n);return n;
        }
        String string()throws IOException{
            int t=byteValue();
            long n=(t&0xe0)==0xa0?(t&31):t==0xd9?be(1):t==0xda?be(2):t==0xdb?be(4):-1;
            admit(n);return in.utf8(n);
        }
        long nonnegative()throws IOException{
            int t=byteValue();
            long n=t<=127?t:t==0xcc?be(1):t==0xcd?be(2):t==0xce?be(4):
                t==0xcf?be(8):t==0xd0?(byte)be(1):t==0xd1?(short)be(2):
                t==0xd2?(int)be(4):t==0xd3?be(8):-1;
            if(n<0)throw new IOException("Invalid MessagePack block extent");return n;
        }
        void complete()throws IOException{
            if(in.position!=end)throw new IOException("Incomplete or trailing block data");
        }
        void skipBytes(long n)throws IOException{admit(n);in.skip(n);}
        int peek()throws IOException{int t=byteValue();in.position--;return t;}
        boolean isNil()throws IOException{if(peek()==0xc0){byteValue();return true;}return false;}
        long signedInteger()throws IOException{
            int t=byteValue();
            if(t<=127)return t;
            if(t>=0xe0)return (byte)t;
            return switch(t){
                case 0xcc -> be(1); case 0xcd -> be(2); case 0xce -> be(4); case 0xcf -> be(8);
                case 0xd0 -> (byte)be(1); case 0xd1 -> (short)be(2); case 0xd2 -> (int)be(4); case 0xd3 -> be(8);
                default -> throw new IOException("Invalid MessagePack integer");
            };
        }
        long binaryLength()throws IOException{
            int t=byteValue();
            long n=t==0xc4?be(1):t==0xc5?be(2):t==0xc6?be(4):-1;
            admit(n);return n;
        }
        /** Consume one complete MessagePack value. A single count tracks the
         * remaining nested tokens, so adversarial depth cannot cause Java
         * stack overflow. Long blobs remain exact skipped ranges. */
        void skipValue()throws IOException{
            long pending=1;
            while(pending>0){
                if(pending>end-in.position)throw new EOFException("Incomplete MessagePack value");
                int t=byteValue();pending--;
                if(t<=0x7f||t>=0xe0||t==0xc0||t==0xc2||t==0xc3)continue;
                if((t&0xe0)==0xa0){skipBytes(t&31);continue;}
                if((t&0xf0)==0x80){pending+=2L*(t&15);continue;}
                if((t&0xf0)==0x90){pending+=t&15;continue;}
                switch(t){
                    case 0xc4,0xd9 -> skipBytes(be(1));
                    case 0xc5,0xda -> skipBytes(be(2));
                    case 0xc6,0xdb -> skipBytes(be(4));
                    case 0xc7 -> {long n=be(1);skipBytes(n+1);}
                    case 0xc8 -> {long n=be(2);skipBytes(n+1);}
                    case 0xc9 -> {long n=be(4);skipBytes(n+1);}
                    case 0xca,0xce,0xd2 -> skipBytes(4);
                    case 0xcb,0xcf,0xd3 -> skipBytes(8);
                    case 0xcc,0xd0 -> skipBytes(1);
                    case 0xcd,0xd1 -> skipBytes(2);
                    case 0xd4 -> skipBytes(2); case 0xd5 -> skipBytes(3);
                    case 0xd6 -> skipBytes(5); case 0xd7 -> skipBytes(9); case 0xd8 -> skipBytes(17);
                    case 0xdc -> pending+=be(2);case 0xdd -> pending+=be(4);
                    case 0xde -> pending+=2L*be(2);case 0xdf -> pending+=2L*be(4);
                    default -> throw new IOException("Invalid MessagePack type");
                }
            }
        }
        void lengthPrefixedMap()throws IOException{
            admit(4);int n=in.le32();admit(n);
            if(n<=0)throw new IOException("Empty appearance section");
            Msg section=new Msg(in,in.position+n);
            long count=section.mapCount();
            for(long i=0;i<count;i++){section.skipValue();section.skipValue();}
            section.complete();
        }
        void coordinates()throws IOException{
            long count=arrayCount();
            if(count==0)throw new IOException("Empty coordinate list");
            for(long i=0;i<count;i++){
                long n=binaryLength();Msg coordinate=new Msg(in,in.position+n);
                coordinate.lengthPrefixedMap();coordinate.lengthPrefixedMap();
                int flag=coordinate.byteValue();
                if(flag!=0&&flag!=1)throw new IOException("Invalid coordinate makeup flag");
                coordinate.lengthPrefixedMap();
                coordinate.complete();
            }
        }
        void modRoster(List<String> plugins,List<Dependency> mods)throws IOException{
            // ExtensibleSaveFormat top-level map, with one PluginData
            // [version, data map] per plugin. Sideloader's own published
            // ResolveInfo contract uses ModID, Slot, Property, CategoryNo.
            // Source: IllusionMods/BepisPlugins, Core.UAR.ResolveInfo.cs.
            long count=mapCount();
            Set<String> seen=new HashSet<>();
            for(long i=0;i<count;i++){
                String key=string();
                if(key.isBlank()||!seen.add(key))throw new IOException("Invalid plugin data identifier");
                plugins.add(key);
                if(!"com.bepis.sideloader.universalautoresolver".equals(key)){skipValue();continue;}
                if(isNil())continue;
                if(arrayCount()!=2)throw new IOException("Unknown Sideloader extension layout");
                skipValue(); // plugin version
                if(isNil())continue;
                long fields=mapCount();boolean found=false;
                for(long j=0;j<fields;j++){
                    String field=string();
                    if(!"info".equals(field)){skipValue();continue;}
                    if(found)throw new IOException("Repeated Sideloader info");
                    found=true;
                    long rows=arrayCount();
                    for(long k=0;k<rows;k++){
                        long length=binaryLength();
                        Msg record=new Msg(in,in.position+length);
                        long entries=record.mapCount();String guid=null,property="";
                        long slot=-1,category=-1;Set<String> keys=new HashSet<>();
                        for(long m=0;m<entries;m++){
                            String name=record.string();
                            if(!keys.add(name))throw new IOException("Repeated mod dependency field");
                            switch(name){
                                case "ModID" -> {if(!record.isNil())guid=record.string();}
                                case "Slot" -> slot=record.signedInteger();
                                case "Property" -> {if(!record.isNil())property=record.string();}
                                case "CategoryNo" -> category=record.signedInteger();
                                default -> record.skipValue();
                            }
                        }
                        record.complete();
                        // Some hard-mod entries have no manifest GUID. Keep
                        // the exact slot/category reference, not a guessed mod.
                        if(guid!=null&&!guid.isBlank())mods.add(new Dependency(guid,slot,property,category));
                        else if(slot>=0)mods.add(new Dependency("",slot,property,category));
                        else throw new IOException("Unresolved mod dependency record");
                    }
                }
            }
        }
        List<RawBlock> readTable()throws IOException{
            long fields=mapCount();
            if(fields!=1||!"lstInfo".equals(string()))throw new IOException("Unsupported character block table schema");
            long count=arrayCount();
            if(count==0)throw new IOException("Empty character block table");
            List<RawBlock> result=new ArrayList<>();
            for(long i=0;i<count;i++){
                long n=mapCount();if(n!=4)throw new IOException("Unsupported character block row schema");
                String name=null,version=null;Long pos=null,size=null;
                for(long j=0;j<n;j++){
                    String key=string();
                    switch(key){
                        case "name" -> {if(name!=null)throw new IOException("Duplicate block field");name=string();}
                        case "version" -> {if(version!=null)throw new IOException("Duplicate block field");version=string();}
                        case "pos" -> {if(pos!=null)throw new IOException("Duplicate block field");pos=nonnegative();}
                        case "size" -> {if(size!=null)throw new IOException("Duplicate block field");size=nonnegative();}
                        default -> throw new IOException("Unrecognized character block field");
                    }
                }
                if(name==null||name.isBlank()||version==null||pos==null||size==null)
                    throw new IOException("Incomplete character block record");
                result.add(new RawBlock(name,version,pos,size));
            }
            return result;
        }
    }
}
