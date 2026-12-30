package com.asterion.nexus;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import com.openlocal.office.core.SeekableZip;
import com.openlocal.office.core.LegacyOfficeReader;
import com.openlocal.office.core.SdocxTextProjection;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;
import java.nio.charset.*;
import java.security.*;

/** Read-only text projection for packaged Office formats already supported by
 * Rounder. Actual ordered slide/office-body XML is streamed into a private
 * temporary UTF-16 projection. It is not a full native office layout editor,
 * and no book-sized string, original ZIP copy or persistent offline pin is
 * retained. Content size is governed by available workspace, not a 3M preview. */
public final class NexusOfficeTextStream implements Closeable {
    private static final String REL="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_REL="http://purl.oclc.org/ooxml/officeDocument/relationships";
    private static final String ODF_OFFICE="urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    private static final String ODF_TEXT="urn:oasis:names:tc:opendocument:xmlns:text:1.0";
    private static final String ODF_DRAW="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0";
    private static final String ODF_TABLE="urn:oasis:names:tc:opendocument:xmlns:table:1.0";
    private final NexusSpreadsheetStream.Scratch scratch;
    private RandomAccessFile pages;
    private long chars,checked;
    private long firstSourceText=-1L;
    private String rawSourceSha;
    private NexusFb2Images fb2Images;
    private int count;
    private boolean closed;
    private NexusOfficeTextStream(Context c)throws IOException{scratch=new NexusSpreadsheetStream.Scratch(c,"office-text-sessions");}
    public static boolean supported(String kind){return kind!=null&&Set.of("pptx","odt","ods","odp","sdocx").contains(kind);}
    public static NexusOfficeTextStream open(Context c,ParcelFileDescriptor descriptor,long expected,
            NexusSpreadsheetStream.StreamSource fallback,String kind)throws Exception{
        if(!supported(kind)){if(descriptor!=null)descriptor.close();throw new IOException("No streaming document adapter for this format");}
        NexusOfficeTextStream result;
        try{result=new NexusOfficeTextStream(c);}catch(Exception e){if(descriptor!=null)descriptor.close();throw e;}
        boolean ok=false;
        try{
            File projection=new File(result.scratch.directory,"text.utf16");
            // withZip verifies the original extent and every consumed XML
            // member; no partial projection is shown before parser EOF.
            NexusSpreadsheetStream.withZip(result.scratch,descriptor,expected,fallback,zip->{
                try(FileOutputStream file=new FileOutputStream(projection);DataOutputStream out=new DataOutputStream(new BufferedOutputStream(file,64*1024))){
                    if(kind.equals("pptx"))result.slides(zip,out);
                    else if(kind.equals("sdocx"))SdocxTextProjection.read(zip,value->result.append(out,value));
                    else result.opendocument(zip,out,kind);
                    out.flush();file.getFD().sync();
                }
            });
            result.openProjection(projection);ok=true;return result;
        }finally{if(!ok)result.close();}
    }
    /** Plain UTF-8 has the same UTF-16 offsets as the previous strict String
     * decoder (including BOM and newline characters). RTF and HTML are instead
     * passive body-text projections, not byte-offset or layout claims.
     * Never require a Library import or translation merely to read a selected
     * original; prefer its exact completed index when already available. */
    public static NexusOfficeTextStream raw(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String expectedSha,String kind)throws Exception{
        return raw(c,source,expected,expectedSha,kind,false,false);
    }
    /** An independently selected archive text member accepts its genuine
     * UTF BOM and empty text. Ordinary plain-file offset contracts retain
     * their historical strict UTF-8 behavior. */
    static NexusOfficeTextStream archiveText(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String kind)throws Exception{
        return raw(c,source,expected,null,kind,true,false);
    }
    static NexusOfficeTextStream fictionBookReader(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String expectedSha,String expectedMd5)throws Exception{
        return checkedBook(c,source,expected,expectedSha,expectedMd5,"fb2",true);
    }
    static NexusOfficeTextStream mobiReader(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String expectedSha,String expectedMd5)throws Exception{
        return checkedBook(c,source,expected,expectedSha,expectedMd5,"mobi",false);
    }
    private static NexusOfficeTextStream checkedBook(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String expectedSha,String expectedMd5,String kind,boolean images)throws Exception{
        if(expectedMd5==null)return raw(c,source,expected,expectedSha,kind,false,images);
        if(!expectedMd5.matches("[0-9a-f]{32}"))throw new IOException("Invalid book cloud checksum");
        MessageDigest md5=MessageDigest.getInstance("MD5");
        NexusOfficeTextStream result=raw(c,()->new DigestInputStream(source.open(),md5),expected,expectedSha,kind,false,images);
        StringBuilder exact=new StringBuilder(32);
        for(byte b:md5.digest()){int n=b&255;exact.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}
        if(!expectedMd5.contentEquals(exact)){result.close();throw new IOException("Book cloud original checksum changed");}
        return result;
    }
    private static NexusOfficeTextStream raw(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String expectedSha,String kind,boolean member,boolean images)throws Exception{
        NexusOfficeTextStream result=new NexusOfficeTextStream(c);
        boolean ok=false;
        try{
            File projection=new File(result.scratch.directory,"text.utf16");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream original=source.open()){
                if(original==null)throw new IOException("Cannot open selected text");
                CountedInput verified=new CountedInput(original,digest,expected);
                try(FileOutputStream file=new FileOutputStream(projection);
                    DataOutputStream out=new DataOutputStream(new BufferedOutputStream(file,64*1024))){
                    if("fb2".equals(kind)){
                        if(images)result.fb2Images=new NexusFb2Images(result.scratch.directory,()->result.chars);
                        NexusFictionBookText.project(verified,value->result.sourceText(out,value),result.fb2Images);
                    }
                    else if("mobi".equals(kind)){
                        NexusMobiText book=new NexusMobiText(verified,expected);
                        Reader text=new InputStreamReader(book,book.charset().newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
                        if(book.html())NexusHtmlTextStream.project(text,value->result.sourceText(out,value));
                        else{
                            char[] buf=new char[8192];int n;
                            while((n=text.read(buf))!=-1){NexusSpreadsheetStream.active();if(n==0)throw new IOException("Incomplete MOBI text read");result.sourceText(out,new String(buf,0,n));}
                        }
                        book.completeOriginal();
                    }
                    else if("rtf".equals(kind))NexusRtfTextStream.project(verified,value->result.append(out,value));
                    else {
                        // Closing the outer original handles both paths.
                        boolean html="html".equals(kind)||"htm".equals(kind)||"xhtml".equals(kind);
                        Reader text=html?NexusHtmlTextStream.reader(verified):member?memberReader(verified):
                            new InputStreamReader(verified,StandardCharsets.UTF_8.newDecoder()
                                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
                        if(html)NexusHtmlTextStream.project(text,value->result.append(out,value));
                        else{
                            char[] buf=new char[8192];
                            int n;while((n=text.read(buf))!=-1){
                                NexusSpreadsheetStream.active();if(n==0)throw new IOException("Incomplete text read");
                                result.append(out,new String(buf,0,n));
                            }
                        }
                    }
                    result.rawSourceSha=verified.verify(expectedSha);
                    if(result.fb2Images!=null)result.fb2Images.seal();
                    out.flush();file.getFD().sync();
                }
            }
            result.openProjection(projection,member||images);ok=true;return result;
        }finally{if(!ok)result.close();}
    }
    /** A native first-page projection has a different contract from a
     * complete Reader/index. Reuse the actual passive RTF/HTML parser, but
     * do not retain a document-sized UTF-16 scratch projection or parse
     * unrelated later pages once the first page is available.
     *
     * A provider caller may use an independently revision-pinned prefix
     * (like an exact video frame); it still owns the surrounding same-object,
     * extent, clock and MD5 checks. A local Library caller instead consumes
     * the rest through the digest without parsing it, so a stale local file
     * cannot certify pixels for the immutable registered SHA. A completed
     * short document always verifies its whole supplied digest. */
    static String previewRaw(NexusSpreadsheetStream.StreamSource source,long expected,
            String expectedSha,String expectedMd5,boolean pinnedCloud,String kind)throws Exception{
        boolean html=Set.of("html","htm","xhtml").contains(kind);
        if(!html&&!"rtf".equals(kind))throw new IOException("Unsupported native raw preview");
        if(expected<=0||pinnedCloud&&(expectedMd5==null||!expectedMd5.matches("[0-9a-f]{32}"))||
            !pinnedCloud&&(expectedSha==null||!expectedSha.matches("[0-9a-f]{64}")))
            throw new IOException("Exact document preview selection unavailable");
        int limit=com.openlocal.office.core.FgTextPagePreview.PAGE_CHARS;
        StringBuilder prefix=new StringBuilder(limit+1);
        class FirstPage extends IOException{}
        NexusHtmlTextStream.TextSink sink=value->{
            if(value==null||value.isEmpty())return;
            int take=Math.min(value.length(),limit+1-prefix.length());
            if(take>0)prefix.append(value,0,take);
            if(prefix.length()>limit)throw new FirstPage();
        };
        try(InputStream raw=source.open()){
            if(raw==null)throw new IOException("Selected document unavailable");
            CountedInput verified=new CountedInput(raw,MessageDigest.getInstance(pinnedCloud?"MD5":"SHA-256"),expected);
            boolean pageFinished=false;
            try{
                if(html)NexusHtmlTextStream.projectProse(NexusHtmlTextStream.reader(verified),sink);
                else NexusRtfTextStream.project(verified,sink::write);
            }catch(FirstPage finished){pageFinished=true;}
            if(!pageFinished||!pinnedCloud){
                // A local preview's prefix is independently bound to the
                // registered whole original. Read remaining bytes once without
                // parsing or staging; the parser's buffered read-ahead is
                // already accounted for by CountedInput.
                byte[] remainder=new byte[64*1024];
                while(!verified.eof&&verified.read(remainder)!=-1){}
                verified.verify(pinnedCloud?expectedMd5:expectedSha);
            }
        }
        if(prefix.length()>limit)prefix.setLength(Character.isHighSurrogate(prefix.charAt(limit-1))?limit-1:limit);
        return prefix.toString();
    }
    /** POI requires a local seekable file for its file-backed legacy model.
     * Spool the selected original once into this private reader lease,
     * verify its exact extent and canonical digest, and delete immediately
     * after model projection. It is not a permanent Library/offline copy. */
    public static NexusOfficeTextStream legacy(Context c,NexusSpreadsheetStream.StreamSource source,
            long expected,String expectedSha,String kind)throws Exception{
        NexusOfficeTextStream result=new NexusOfficeTextStream(c);
        boolean ok=false;
        try{
            File original=new File(result.scratch.directory,"legacy-original"),projection=new File(result.scratch.directory,"text.utf16");
            try{
                try(InputStream input=source.open();FileOutputStream copy=new FileOutputStream(original)){
                    if(input==null)throw new FileNotFoundException("Selected legacy Office original unavailable");
                    CountedInput verified=new CountedInput(input,MessageDigest.getInstance("SHA-256"),expected);
                    byte[] buf=new byte[65536];long since=0;
                    for(int n;(n=verified.read(buf))!=-1;){
                        since+=n;if(since>=(1L<<20)){NexusSpreadsheetStream.available(result.scratch.directory);since=0;}
                        copy.write(buf,0,n);
                    }
                    verified.verify(expectedSha);copy.getFD().sync();
                }
                try(FileOutputStream file=new FileOutputStream(projection);
                    DataOutputStream out=new DataOutputStream(new BufferedOutputStream(file,64*1024))){
                    LegacyOfficeReader.project(original,kind,value->result.append(out,value));
                    out.flush();file.getFD().sync();
                }
            }finally{
                if(original.exists()&&!original.delete())throw new IOException("Could not release temporary legacy original");
            }
            result.openProjection(projection);ok=true;return result;
        }finally{if(!ok)result.close();}
    }
    private void openProjection(File projection)throws IOException{openProjection(projection,false);}
    private void openProjection(File projection,boolean allowEmpty)throws IOException{
        if(chars<=0&&!allowEmpty)throw new IOException("No readable text in this document");
        long countLong=chars==0?1L:(chars-1)/NexusBookIndex.PLAIN_PAGE+1;
        if(countLong>Integer.MAX_VALUE||projection.length()!=Math.multiplyExact(chars,2L))
            throw new IOException("Text projection exceeds reader address space or is incomplete");
        pages=new RandomAccessFile(projection,"r");count=(int)countLong;
    }
    private static final class CountedInput extends FilterInputStream{
        private final MessageDigest digest;private final long expected;private long bytes;private boolean eof;
        CountedInput(InputStream original,MessageDigest digest,long expected){super(original);this.digest=digest;this.expected=expected;}
        private void record(int n)throws IOException{bytes=Math.addExact(bytes,n);if(expected>=0&&bytes>expected)throw new IOException("Selected original extent changed");}
        @Override public int read()throws IOException{NexusSpreadsheetStream.active();int b=in.read();if(b!=-1){record(1);digest.update((byte)b);}else eof=true;return b;}
        @Override public int read(byte[] b,int off,int len)throws IOException{NexusSpreadsheetStream.active();int n=in.read(b,off,len);if(n==0&&len>0)throw new IOException("Incomplete selected original");if(n>0){record(n);digest.update(b,off,n);}else if(n<0)eof=true;return n;}
        String verify(String sha)throws IOException{
            if(expected>=0&&bytes!=expected)throw new IOException("Selected original extent changed");
            // A verified compressed member certifies its CRC/extent at EOF,
            // not merely after a decoder happened to fill the last buffer.
            if(!eof&&read()!=-1)throw new IOException("Text projection did not consume the complete original");
            byte[] actual=digest.digest();
            if(sha!=null){
                if(sha.length()!=actual.length*2)throw new IOException("Invalid selected original digest");
                byte[] wanted=new byte[actual.length];
                for(int i=0;i<wanted.length;i++){
                    int hi=Character.digit(sha.charAt(i*2),16),lo=Character.digit(sha.charAt(i*2+1),16);
                    if(hi<0||lo<0)throw new IOException("Invalid selected original digest");
                    wanted[i]=(byte)(hi*16+lo);
                }
                if(!MessageDigest.isEqual(wanted,actual))throw new IOException("Selected original digest changed");
            }
            StringBuilder hex=new StringBuilder(actual.length*2);
            for(byte x:actual){int n=x&255;hex.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}
            return hex.toString();
        }
    }
    String rawSourceSha(){return rawSourceSha;}
    private static Reader memberReader(InputStream verified)throws IOException{
        PushbackInputStream input=new PushbackInputStream(verified,4);
        byte[] prefix=input.readNBytes(4);int start=0;
        Charset charset=StandardCharsets.UTF_8;
        if(prefix.length>=4&&((prefix[0]&255)==255&&(prefix[1]&255)==254&&prefix[2]==0&&prefix[3]==0||
            prefix[0]==0&&prefix[1]==0&&(prefix[2]&255)==254&&(prefix[3]&255)==255)){
            try{charset=Charset.forName((prefix[0]&255)==255?"UTF-32LE":"UTF-32BE");}
            catch(IllegalArgumentException unsupported){throw new IOException("Unsupported declared member text encoding",unsupported);}
            start=4;
        }else if(prefix.length>=3&&(prefix[0]&255)==239&&(prefix[1]&255)==187&&(prefix[2]&255)==191)start=3;
        else if(prefix.length>=2&&(prefix[0]&255)==255&&(prefix[1]&255)==254){charset=StandardCharsets.UTF_16LE;start=2;}
        else if(prefix.length>=2&&(prefix[0]&255)==254&&(prefix[1]&255)==255){charset=StandardCharsets.UTF_16BE;start=2;}
        input.unread(prefix,start,prefix.length-start);
        return new InputStreamReader(input,charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
    }
    private void append(DataOutputStream out,String value)throws IOException{
        if(value==null||value.isEmpty())return;
        for(int start=0;start<value.length();){
            NexusSpreadsheetStream.active();int end=Math.min(value.length(),start+8192);
            if(chars-checked>=512L*1024){NexusSpreadsheetStream.available(scratch.directory);checked=chars;}
            for(int i=start;i<end;i++)out.writeChar(value.charAt(i));
            chars=Math.addExact(chars,end-start);start=end;
        }
    }
    private void sourceText(DataOutputStream out,String value)throws IOException{
        if(firstSourceText<0&&value!=null){for(int i=0;i<value.length();i++)if(!Character.isWhitespace(value.charAt(i))){firstSourceText=chars+i;break;}}
        append(out,value);
    }
    public long firstSourceText(){return firstSourceText;}
    private static String attr(XmlPullParser p,String key){return p.getAttributeValue(null,key);}
    private static String slideTarget(String target)throws IOException{
        if(target==null)throw new IOException("Missing slide relationship target");String path=target.startsWith("/")?target.substring(1):"ppt/"+target;
        if(!path.startsWith("ppt/")||!path.endsWith(".xml")||path.contains("\\")||path.contains("%")||path.contains("?")||path.contains("#"))throw new IOException("Unsafe slide relationship target");
        for(String p:path.split("/",-1))if(p.isEmpty()||p.equals(".")||p.equals(".."))throw new IOException("Unsafe slide relationship target");return path;
    }
    private void slides(SeekableZip zip,DataOutputStream out)throws Exception{
        Map<String,String> ids=new HashMap<>();Set<String> seen=new HashSet<>();
        NexusSpreadsheetStream.parse(zip,"ppt/_rels/presentation.xml.rels",(p,event)->{
            if(event!=XmlPullParser.START_TAG||!"Relationship".equals(p.getName()))return;
            String id=attr(p,"Id"),type=attr(p,"Type");if(id==null||id.isEmpty()||!seen.add(id)||type==null)throw new IOException("Invalid slide relationship");
            if(!type.endsWith("/slide"))return;if("External".equalsIgnoreCase(attr(p,"TargetMode")))throw new IOException("External slide relationship prohibited");
            ids.put(id,slideTarget(attr(p,"Target")));
        });
        List<String> order=new ArrayList<>();Set<String> used=new HashSet<>();
        NexusSpreadsheetStream.parse(zip,"ppt/presentation.xml",(p,event)->{
            if(event!=XmlPullParser.START_TAG||!"sldId".equals(p.getName()))return;
            String id=p.getAttributeValue(REL,"id");if(id==null)id=p.getAttributeValue(STRICT_REL,"id");
            String path=ids.get(id);if(path==null||!used.add(path))throw new IOException("Unresolved or repeated slide");order.add(path);
        });
        if(order.isEmpty())throw new IOException("Presentation has no slide order");
        int slide=0;
        for(String path:order){
            NexusSpreadsheetStream.active();append(out,"\n\nSLIDE "+(++slide)+"\n\n");
            NexusSpreadsheetStream.parse(zip,path,new NexusSpreadsheetStream.Token(){
                boolean drawingText;
                @Override public void visit(XmlPullParser p,int event)throws Exception{
                    String ns=p.getNamespace(),name=p.getName();boolean drawing=ns!=null&&
                        (ns.equals("http://schemas.openxmlformats.org/drawingml/2006/main")||ns.equals("http://purl.oclc.org/ooxml/drawingml/main"));
                    if(event==XmlPullParser.START_TAG&&drawing){if("t".equals(name))drawingText=true;else if("br".equals(name))append(out,"\n");}
                    else if(NexusSpreadsheetStream.text(event)&&drawingText)sourceText(out,p.getText());
                    else if(event==XmlPullParser.END_TAG&&drawing){if("t".equals(name)){drawingText=false;append(out," ");}else if("p".equals(name))append(out,"\n");}
                }
            });
        }
    }
    private static long repetitions(String value)throws IOException{
        if(value==null)return 1L;try{long n=Long.parseLong(value);if(n<1)throw new NumberFormatException();return n;}
        catch(NumberFormatException e){throw new IOException("Invalid ODF repetition extent",e);}
    }
    private void spaces(DataOutputStream out,long n)throws IOException{
        char[] blanks=new char[4096];Arrays.fill(blanks,' ');String chunk=new String(blanks);while(n>0){int k=(int)Math.min(n,chunk.length());append(out,chunk.substring(0,k));n-=k;}
    }
    private void opendocument(SeekableZip zip,DataOutputStream out,String kind)throws Exception{
        boolean[] found={false};String body=kind.equals("odt")?"text":kind.equals("ods")?"spreadsheet":"presentation";
        NexusSpreadsheetStream.parse(zip,"content.xml",new NexusSpreadsheetStream.Token(){
            int officeBody=-1,content=-1,paragraphs,slides;long repeatedRow=1,repeatedCell=1,cellStart;
            String cellValue,cellFormula;
            @Override public void visit(XmlPullParser p,int event)throws Exception{
                String ns=p.getNamespace(),name=p.getName();int depth=p.getDepth();
                if(event==XmlPullParser.START_TAG){
                    if(ODF_OFFICE.equals(ns)&&"body".equals(name))officeBody=depth;
                    else if(officeBody>0&&depth==officeBody+1&&ODF_OFFICE.equals(ns)&&body.equals(name)){if(found[0])throw new IOException("Repeated ODF body");content=depth;found[0]=true;}
                    if(content<0||depth<=content)return;
                    if(ODF_TEXT.equals(ns)){
                        if("p".equals(name)||"h".equals(name))paragraphs++;
                        else if(paragraphs>0&&"s".equals(name))spaces(out,repetitions(p.getAttributeValue(ODF_TEXT,"c")));
                        else if(paragraphs>0&&"tab".equals(name))append(out,"\t");else if(paragraphs>0&&"line-break".equals(name))append(out,"\n");
                    }else if(ODF_DRAW.equals(ns)&&kind.equals("odp")&&"page".equals(name))append(out,"\n\nSLIDE "+(++slides)+"\n\n");
                    else if(ODF_TABLE.equals(ns)&&kind.equals("ods")){
                        if("table".equals(name)){String label=p.getAttributeValue(ODF_TABLE,"name");append(out,"\n\n"+(label==null?"Worksheet":label)+"\n\n");}
                        else if("table-row".equals(name))repeatedRow=repetitions(p.getAttributeValue(ODF_TABLE,"number-rows-repeated"));
                        else if("table-cell".equals(name)||"covered-table-cell".equals(name)){
                            repeatedCell=repetitions(p.getAttributeValue(ODF_TABLE,"number-columns-repeated"));cellStart=chars;
                            cellValue=null;for(String key:List.of("string-value","value","boolean-value","date-value","time-value")){
                                String raw=p.getAttributeValue(ODF_OFFICE,key);if(raw!=null){cellValue=raw;break;}}
                            cellFormula=p.getAttributeValue(ODF_TABLE,"formula");
                        }
                    }
                }else if(NexusSpreadsheetStream.text(event)&&content>=0&&paragraphs>0)sourceText(out,p.getText());
                else if(event==XmlPullParser.END_TAG&&content>=0){
                    if(depth==content){content=-1;return;}
                    if(ODF_TEXT.equals(ns)&&("p".equals(name)||"h".equals(name))){paragraphs--;append(out,"\n\n");}
                    else if(ODF_TABLE.equals(ns)){
                        if(kind.equals("ods")&&("table-cell".equals(name)||"covered-table-cell".equals(name))){
                            if(chars==cellStart&&cellValue!=null)sourceText(out,cellValue);
                            if(cellFormula!=null){append(out," [formula: ");sourceText(out,cellFormula);append(out,"]");}
                            if(repeatedCell>1)append(out," [cell repeats ×"+repeatedCell+"]");append(out,"\t");repeatedCell=1;cellValue=null;cellFormula=null;
                        }
                        else if("table-row".equals(name)){if(kind.equals("ods")&&repeatedRow>1)append(out," [row repeats ×"+repeatedRow+"]");append(out,"\n");repeatedRow=1;}
                    }
                }
            }
        });
        if(!found[0])throw new IOException("Selected document lacks its corresponding ODF body");
    }
    public int count(){return count;}
    private char at(long offset)throws IOException{pages.seek(Math.multiplyExact(offset,2L));return pages.readChar();}
    private long safe(long index)throws IOException{
        if(index>0&&index<chars&&Character.isLowSurrogate(at(index))&&Character.isHighSurrogate(at(index-1)))return index-1;
        return index;
    }
    public synchronized long[] bounds(int index)throws IOException{
        if(closed||pages==null||index<0||index>=count)throw new IOException("Document page unavailable");NexusSpreadsheetStream.active();
        return new long[]{safe(Math.multiplyExact((long)index,NexusBookIndex.PLAIN_PAGE)),
            safe(Math.min(chars,Math.multiplyExact(index+1L,NexusBookIndex.PLAIN_PAGE)))};
    }
    public synchronized String page(int index)throws IOException{
        long[] range=bounds(index);long start=range[0],end=range[1];
        int length=Math.toIntExact(end-start);byte[] bytes=new byte[Math.multiplyExact(length,2)];pages.seek(Math.multiplyExact(start,2L));pages.readFully(bytes);
        return new String(bytes,java.nio.charset.StandardCharsets.UTF_16BE);
    }
    boolean illustratedFictionBook(){return fb2Images!=null;}
    synchronized String fictionBookMarkup(int index,int generation,int[] mark)throws IOException{
        if(fb2Images==null)throw new IOException("FictionBook image session unavailable");
        long[] range=bounds(index);
        return fb2Images.markup(page(index),range[0],range[1],index==count-1,generation,mark);
    }
    synchronized android.webkit.WebResourceResponse fictionBookImage(int index,long reference)throws IOException{
        if(fb2Images==null)return null;long[] range=bounds(index);
        return fb2Images.response(reference,range[0],range[1],index==count-1);
    }
    @Override public synchronized void close()throws IOException{if(closed)return;closed=true;try{if(pages!=null)pages.close();}finally{
        try{if(fb2Images!=null)fb2Images.close();}finally{scratch.close();}
    }}
}
