package com.asterion.nexus;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import com.openlocal.office.core.SeekableZip;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;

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
    private int count;
    private boolean closed;
    private NexusOfficeTextStream(Context c)throws IOException{scratch=new NexusSpreadsheetStream.Scratch(c,"office-text-sessions");}
    public static boolean supported(String kind){return kind!=null&&Set.of("pptx","odt","ods","odp").contains(kind);}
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
                    if(kind.equals("pptx"))result.slides(zip,out);else result.opendocument(zip,out,kind);
                    out.flush();file.getFD().sync();
                }
            });
            if(result.chars<=0)throw new IOException("No readable text in this document");
            long pages=(result.chars-1)/NexusBookIndex.PLAIN_PAGE+1;
            if(pages>Integer.MAX_VALUE||projection.length()!=Math.multiplyExact(result.chars,2L))throw new IOException("Document projection exceeds reader address space or is incomplete");
            result.pages=new RandomAccessFile(projection,"r");result.count=(int)pages;ok=true;return result;
        }finally{if(!ok)result.close();}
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
                    else if(NexusSpreadsheetStream.text(event)&&drawingText)append(out,p.getText());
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
                }else if(NexusSpreadsheetStream.text(event)&&content>=0&&paragraphs>0)append(out,p.getText());
                else if(event==XmlPullParser.END_TAG&&content>=0){
                    if(depth==content){content=-1;return;}
                    if(ODF_TEXT.equals(ns)&&("p".equals(name)||"h".equals(name))){paragraphs--;append(out,"\n\n");}
                    else if(ODF_TABLE.equals(ns)){
                        if(kind.equals("ods")&&("table-cell".equals(name)||"covered-table-cell".equals(name))){
                            if(chars==cellStart&&cellValue!=null)append(out,cellValue);
                            if(cellFormula!=null)append(out," [formula: "+cellFormula+"]");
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
    public synchronized String page(int index)throws IOException{
        if(closed||pages==null||index<0||index>=count)throw new IOException("Document page unavailable");NexusSpreadsheetStream.active();
        long start=safe(Math.multiplyExact((long)index,NexusBookIndex.PLAIN_PAGE));
        long end=safe(Math.min(chars,Math.multiplyExact(index+1L,NexusBookIndex.PLAIN_PAGE)));
        int length=Math.toIntExact(end-start);byte[] bytes=new byte[Math.multiplyExact(length,2)];pages.seek(Math.multiplyExact(start,2L));pages.readFully(bytes);
        return new String(bytes,java.nio.charset.StandardCharsets.UTF_16BE);
    }
    @Override public synchronized void close()throws IOException{if(closed)return;closed=true;try{if(pages!=null)pages.close();}finally{scratch.close();}}
}
