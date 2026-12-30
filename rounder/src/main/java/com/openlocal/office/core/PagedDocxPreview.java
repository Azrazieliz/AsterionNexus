package com.openlocal.office.core;

import android.os.ParcelFileDescriptor;
import android.webkit.WebResourceResponse;
import org.w3c.dom.*;
import org.xmlpull.v1.XmlPullParser;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

/** Complete, ordered Word-body block streaming using the existing rich
 * renderer. Only the current paragraph DOM and small page window are
 * resident; entire table wrappers and their rendered rows are disk streams. A private leased disk projection contains generated safe HTML
 * and a fixed-size ordinal index; the exact original descriptor stays open
 * solely for selected image members. No fixed total paragraph/size ceiling. */
public final class PagedDocxPreview implements WordFlow {
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final long IDX_BYTES=32,FRAGMENT_BYTES=16;
    private final ParcelFileDescriptor descriptor;
    private final SeekableZip zip;
    private final Closeable workspace;
    private final AtomicBoolean cancelled;
    private final File directory;
    private RandomAccessFile body,index,fragments;
    private int count;
    private long blockStart=-1,blockFirstFragment,fragmentCount,writeGrant;
    private volatile boolean closed;
    private final String key=UUID.randomUUID()+"/";
    private record Image(ZipEntry entry,String mime){}
    private final Map<String,String> tokens=new HashMap<>();
    private final Map<String,Image> images=new HashMap<>();

    /** Takes ownership of descriptor and workspace, also on failure. */
    public static PagedDocxPreview open(ParcelFileDescriptor original,long expected,File directory,Closeable workspace,AtomicBoolean stop)throws Exception{
        Objects.requireNonNull(workspace);PagedDocxPreview result=null;
        try{result=new PagedDocxPreview(original,expected,directory,workspace,stop);result.build();return result;}
        catch(Exception|OutOfMemoryError error){if(result!=null)result.close();else{try{if(original!=null)original.close();}finally{workspace.close();}}throw error;}
    }
    private PagedDocxPreview(ParcelFileDescriptor original,long expected,File directory,Closeable workspace,AtomicBoolean stop)throws IOException{
        if(original==null)throw new FileNotFoundException("Selected Word original unavailable");
        if(!directory.isDirectory()||!directory.getCanonicalFile().equals(directory))throw new IOException("Invalid private Word reader workspace");
        descriptor=original;this.workspace=workspace;this.directory=directory;cancelled=Objects.requireNonNull(stop);
        zip=new SeekableZip(original);
        if(expected>=0&&zip.size()!=expected)throw new EOFException("Selected Word extent changed");
    }
    private void active()throws InterruptedIOException{if(closed||cancelled.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Word reading stopped");}
    private void room()throws IOException{active();long free=directory.getUsableSpace();if(free<=Math.max(64L<<20,free/20))throw new IOException("Not enough temporary phone space to inspect this document");}
    private static long heap(){Runtime vm=Runtime.getRuntime();return Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));}
    private static String attr(XmlPullParser p,String key){return p.getAttributeValue(null,key);}
    private static String w(XmlPullParser p,String key){return p.getAttributeValue(W,key);}
    private void parse(String path,SeekableXml.Token token)throws Exception{SeekableXml.parse(zip,path,()->closed||cancelled.get(),token);}
    private void build()throws Exception{
        active();room();body=new RandomAccessFile(new File(directory,"word-body.bin"),"rw");index=new RandomAccessFile(new File(directory,"word-index.bin"),"rw");
        fragments=new RandomAccessFile(new File(directory,"word-fragments.bin"),"rw");
        body.setLength(0);index.setLength(0);fragments.setLength(0);
        Map<String,String> paths=new HashMap<>(),formats=new HashMap<>();
        if(zip.getEntry("word/_rels/document.xml.rels")!=null)parse("word/_rels/document.xml.rels",(p,event)->{
            if(event!=XmlPullParser.START_TAG||!"Relationship".equals(p.getName()))return;
            if("External".equalsIgnoreCase(attr(p,"TargetMode")))return;
            String id=attr(p,"Id"),target=attr(p,"Target");if(id==null||target==null||id.isEmpty()||target.isEmpty())return;
            String path=target.startsWith("/")?target.substring(1):"word/"+target;
            path=path.replace("word/../","").replace("word/./","word/");
            if(path.startsWith("word/media/")&&!path.contains("..")&&!path.contains("\\")&&!path.contains("%")){
                if(paths.put(id,path)!=null)throw new IOException("Duplicate document image relationship");
            }
        });
        if(zip.getEntry("word/numbering.xml")!=null){
            Map<String,String> abstractFormats=new HashMap<>(),numAbstract=new HashMap<>();
            parse("word/numbering.xml",new SeekableXml.Token(){
                String abstractId,numId,level;
                @Override public void visit(XmlPullParser p,int event)throws Exception{
                    if(!W.equals(p.getNamespace()))return;String name=p.getName();
                    if(event==XmlPullParser.START_TAG){
                        if("abstractNum".equals(name))abstractId=w(p,"abstractNumId");else if("lvl".equals(name))level=w(p,"ilvl");
                        else if("numFmt".equals(name)&&abstractId!=null&&level!=null&&w(p,"val")!=null)abstractFormats.put(abstractId+":"+level,w(p,"val"));
                        else if("num".equals(name))numId=w(p,"numId");else if("abstractNumId".equals(name)&&numId!=null&&w(p,"val")!=null)numAbstract.put(numId,w(p,"val"));
                    }else if(event==XmlPullParser.END_TAG){if("abstractNum".equals(name))abstractId=null;else if("lvl".equals(name))level=null;else if("num".equals(name))numId=null;}
                }
            });
            for(var n:numAbstract.entrySet())for(int level=0;level<9;level++)formats.put(n.getKey()+":"+level,abstractFormats.getOrDefault(n.getValue()+":"+level,"bullet"));
        }
        RichDocxPreview renderer=new RichDocxPreview(new RichDocxPreview.Projection(){
            @Override public byte[] xml(String name){return null;}
            @Override public String imageToken(String path,String mime){return token(path,mime);}
        },paths,formats);
        Map<String,Integer> counters=new HashMap<>();DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
        final var builder=factory.newDocumentBuilder();
        parse("word/document.xml",new SeekableXml.Token(){
            int bodyDepth=-1,rootDepth=-1;boolean foundBody;long estimate,allowance;
            final Set<Integer> wrappers=new HashSet<>();Document doc;Element at;
            boolean inCell;
            final Deque<TableFrame> tables=new ArrayDeque<>();
            final class TableFrame{
                final String kind;final int depth,level;
                boolean opened,any,seenProperties;int propertiesDepth=-1,colspan=1;
                TableFrame(String kind,int depth,int level){this.kind=kind;this.depth=depth;this.level=level;}
            }
            private void charge(long bytes)throws IOException{
                estimate=Math.addExact(estimate,bytes);
                if(estimate>allowance)throw new IOException("A single Word paragraph exceeds available reader memory");
            }
            private Element element(XmlPullParser p)throws IOException{
                String ns=p.getNamespace(),prefix=p.getPrefix();String name=prefix==null||prefix.isEmpty()?p.getName():prefix+":"+p.getName();
                Element e=doc.createElementNS(ns==null||ns.isEmpty()?null:ns,name);charge(320L+2L*name.length());
                for(int i=0;i<p.getAttributeCount();i++){
                    String aNs=p.getAttributeNamespace(i),aPrefix=p.getAttributePrefix(i),local=p.getAttributeName(i),value=p.getAttributeValue(i);
                    String q=aPrefix==null||aPrefix.isEmpty()?local:aPrefix+":"+local;
                    e.setAttributeNS(aNs==null||aNs.isEmpty()?null:aNs,q,value);charge(128L+2L*(q.length()+value.length()));
                }
                return e;
            }
            private void paragraph(XmlPullParser p,boolean cell)throws IOException{
                doc=builder.newDocument();estimate=0;allowance=Math.max(1,heap()/3);
                rootDepth=p.getDepth();inCell=cell;at=element(p);doc.appendChild(at);
            }
            private void table(int depth,int level)throws IOException{
                appendHtml("<div class=\"fg-docx-table-scroll\"><table class=\"fg-docx-table\"><tbody>");
                tables.push(new TableFrame("tbl",depth,level));
            }
            private void cellOpen(TableFrame cell)throws IOException{
                if(cell.opened)return;
                appendHtml(cell.colspan>1?"<td colspan=\""+cell.colspan+"\">":"<td>");cell.opened=true;
            }
            private void tableEvent(XmlPullParser p,int event)throws Exception{
                TableFrame f=tables.peek();if(f==null)return;
                int depth=p.getDepth();String name=p.getName();boolean word=W.equals(p.getNamespace());
                if(event==XmlPullParser.START_TAG&&word){
                    // Direct children only, exactly as RichDocxPreview.table.
                    if(f.kind.equals("tbl")&&depth==f.depth+1&&name.equals("tr")){
                        appendHtml("<tr>");tables.push(new TableFrame("tr",depth,f.level));
                    }else if(f.kind.equals("tr")&&depth==f.depth+1&&name.equals("tc")){
                        tables.push(new TableFrame("tc",depth,f.level));
                    }else if(f.kind.equals("tc")){
                        if(depth==f.depth+1&&name.equals("tcPr")&&!f.seenProperties){
                            f.seenProperties=true;f.propertiesDepth=depth;
                        }else if(f.propertiesDepth>=0&&depth==f.propertiesDepth+1&&name.equals("gridSpan")){
                            int span=1;try{span=Integer.parseInt(w(p,"val"));}catch(Exception ignored){}
                            span=Math.max(1,span);
                            if(span>1000)throw new IOException("Word cell span exceeds HTML table representation");
                            // A valid Word cell puts properties before visible
                            // content. A conflicting late span is not silently
                            // substituted for an already emitted table layout.
                            if(f.opened&&span!=f.colspan)throw new IOException("Word cell properties follow visible content");
                            f.colspan=span;f.propertiesDepth=-1;
                        }else if(depth==f.depth+1&&name.equals("p")){
                            cellOpen(f);f.any=true;paragraph(p,true);
                        }else if(depth==f.depth+1&&name.equals("tbl")){
                            cellOpen(f);f.any=true;
                            if(RichDocxPreview.streamTableDepthAllowed(f.level+1))table(depth,f.level+1);
                            else appendHtml("<p>[Nested table exceeds preview depth]</p>");
                        }
                    }
                }else if(event==XmlPullParser.END_TAG){
                    if(f.propertiesDepth==depth)f.propertiesDepth=-1;
                    if(depth!=f.depth)return;
                    switch(f.kind){
                        case "tc" -> {cellOpen(f);if(!f.any)appendHtml("&nbsp;");appendHtml("</td>");}
                        case "tr" -> appendHtml("</tr>");
                        case "tbl" -> appendHtml("</tbody></table></div>");
                        default -> throw new IOException("Unexpected Word table wrapper");
                    }
                    tables.pop();if(tables.isEmpty())finishBlock();
                }
            }
            @Override public void visit(XmlPullParser p,int event)throws Exception{
                active();String ns=p.getNamespace(),name=p.getName();int depth=p.getDepth();
                if(rootDepth>=0){
                    if(event==XmlPullParser.START_TAG){Element child=element(p);at.appendChild(child);at=child;}
                    else if(SeekableXml.text(event)){String value=p.getText();if(value!=null){charge(64L+2L*value.length());at.appendChild(doc.createTextNode(value));}}
                    else if(event==XmlPullParser.END_TAG){
                        if(depth==rootDepth){
                            writeFragment(inCell?renderer.streamCellParagraph(doc.getDocumentElement()):renderer.streamBlock(doc.getDocumentElement(),counters));
                            if(!inCell)finishBlock();
                            doc=null;at=null;rootDepth=-1;inCell=false;
                        }else at=(Element)at.getParentNode();
                    }
                    return;
                }
                if(!tables.isEmpty()){tableEvent(p,event);return;}
                if(event==XmlPullParser.START_TAG){
                    if(W.equals(ns)&&"body".equals(name)){if(foundBody)throw new IOException("Multiple Word document bodies");foundBody=true;bodyDepth=depth;return;}
                    if(bodyDepth<0||depth<=bodyDepth||!(depth==bodyDepth+1||wrappers.contains(depth-1))||!W.equals(ns))return;
                    if("p".equals(name)){beginBlock();paragraph(p,false);}
                    else if("tbl".equals(name)){beginBlock();table(depth,0);}
                    else if(Set.of("sdt","sdtContent","customXml","ins").contains(name))wrappers.add(depth);
                }else if(event==XmlPullParser.END_TAG){wrappers.remove(depth);if(depth==bodyDepth)bodyDepth=-1;}
            }
        });
        if(count<=0)throw new IOException("No supported Word body blocks");
        if(blockStart>=0||index.length()!=Math.multiplyExact(count,IDX_BYTES)||
            fragments.length()!=Math.multiplyExact(fragmentCount,FRAGMENT_BYTES))throw new EOFException("Word block index incomplete");
        body.getFD().sync();index.getFD().sync();fragments.getFD().sync();room();
    }
    private void beginBlock()throws IOException{
        if(blockStart>=0||count==Integer.MAX_VALUE)throw new IOException("Invalid Word block ordinal");
        room();blockStart=body.length();blockFirstFragment=fragmentCount;
    }
    private void appendHtml(String html)throws IOException{writeSlice(html,false);}
    private void writeFragment(String html)throws IOException{writeSlice(html,true);}
    /** Record every emitted wrapper and paragraph in original read order,
     * not merely the ranges of paragraph strings. Standalone prose can
     * therefore project the exact same visible table structure without
     * joining a complete table or relying on another renderer. */
    private void writeSlice(String html,boolean paragraph)throws IOException{
        active();if(blockStart<0)throw new IOException("Word block is not open");
        long offset=body.length();
        byte[] raw=html.getBytes(StandardCharsets.UTF_8);
        long charge=raw.length+64L;
        if(charge>writeGrant){
            long free=directory.getUsableSpace();writeGrant=Math.min(Math.max(charge,1L<<20),free-Math.max(64L<<20,free/20));
            if(charge>writeGrant)throw new IOException("Not enough temporary phone space to inspect this document");
        }
        writeGrant-=charge;body.write(raw);
        long length=body.length()-offset;
        if(length<=0||length>Integer.MAX_VALUE)throw new IOException("Word markup exceeds fragment address space");
        fragments.seek(Math.multiplyExact(fragmentCount,FRAGMENT_BYTES));
        fragments.writeLong(offset);fragments.writeInt((int)length);fragments.writeInt(paragraph?1:0);
        fragmentCount=Math.incrementExact(fragmentCount);
    }
    private void finishBlock()throws IOException{
        if(blockStart<0||body.length()<=blockStart)throw new IOException("Empty Word block projection");
        index.seek(Math.multiplyExact(count,IDX_BYTES));index.writeLong(blockStart);index.writeLong(body.length()-blockStart);
        index.writeLong(blockFirstFragment);index.writeLong(fragmentCount-blockFirstFragment);count++;blockStart=-1;
    }
    /** Translation's independent readback visits the actual Reader-rendered
     * paragraph fragments of the requested original logical block, including
     * all visible table cells/nested tables, without materializing a giant
     * HTML row/table or changing any existing block ordinal. */
    @FunctionalInterface public interface FragmentVisitor {void visit(String html)throws IOException;}
    public synchronized void visitBlockFragments(int ordinal,FragmentVisitor visitor)throws IOException{
        visitBlockMarkup(ordinal,(paragraph,html)->{if(paragraph)visitor.visit(html);});
    }
    @FunctionalInterface public interface MarkupVisitor {void visit(boolean paragraph,String html)throws IOException;}
    public synchronized void visitBlockMarkup(int ordinal,MarkupVisitor visitor)throws IOException{
        active();if(ordinal<0||ordinal>=count)throw new IndexOutOfBoundsException();
        index.seek(Math.multiplyExact(ordinal,IDX_BYTES));long block=index.readLong(),length=index.readLong();
        long first=index.readLong(),number=index.readLong();
        if(block<0||length<=0||block>body.length()||length>body.length()-block||
            first<0||number<0||first>fragmentCount||number>fragmentCount-first)throw new EOFException("Word fragment inventory changed");
        long cursor=block;
        for(long i=0;i<number;i++){
            active();fragments.seek(Math.multiplyExact(first+i,FRAGMENT_BYTES));
            long offset=fragments.readLong();int n=fragments.readInt(),kind=fragments.readInt();
            if(n<=0||offset!=cursor||offset>block+length||n>block+length-offset||12L*n>heap()/4||(kind!=0&&kind!=1))
                throw new IOException("Word markup fragment exceeds available reading memory or changed");
            byte[] raw=new byte[n];body.seek(offset);body.readFully(raw);visitor.visit(kind==1,new String(raw,StandardCharsets.UTF_8));cursor=offset+n;
        }
        if(cursor!=block+length)throw new EOFException("Word markup fragment coverage incomplete");
    }
    /** Private synthetic URL for this exact Reader projection, page and
     * generation. It carries no file path, account or source credential. */
    public String pagePath(int start,int requested,int focus,int generation){
        return "/word-page/"+key+generation+"/"+start+"/"+requested+"/"+focus;
    }
    private record PageSlice(byte[] literal,long offset,long length){}
    private static PageSlice literal(String value){
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);return new PageSlice(bytes,0,bytes.length);
    }
    /** Existing Word page visual layout, now streamed from the same private
     * projection. Complete giant tables no longer become a single Java
     * String/JSONArray before the WebView's actual layout engine sees them. */
    public synchronized WebResourceResponse pageResponse(String path,int start,int requested,int focus,int generation,
                                                          java.util.function.BooleanSupplier current)throws IOException{
        active();if(!pagePath(start,requested,focus,generation).equals(path)||!current.getAsBoolean()||
            start<0||start>=count||requested<1||requested>RichDocxPreview.BLOCKS_PER_PAGE)return null;
        int end=(int)Math.min(count,(long)start+requested);
        ArrayList<PageSlice> slices=new ArrayList<>();
        slices.add(literal("<html><meta name='viewport' content='width=device-width, initial-scale=1'><style>body{background:#f4f2ed;color:#151721;font:17px/1.6 sans-serif;padding:18px}img{max-width:100%}table{max-width:100%;overflow:auto}</style>"));
        if(focus>=start&&focus<end)slices.add(literal("<a href='#word-review'>Go to review block "+(focus+1)+"</a>"));
        for(int i=start;i<end;i++){
            active();index.seek(Math.multiplyExact(i,IDX_BYTES));long offset=index.readLong(),length=index.readLong();
            if(offset<0||length<=0||offset>body.length()||length>body.length()-offset)throw new EOFException("Word streamed block extent changed");
            if(i==focus)slices.add(literal("<section id='word-review' style='background:#f6e7bd;border-left:4px solid #85520f;padding:0.2em 0.65em'>"));
            slices.add(new PageSlice(null,offset,length));
            if(i==focus)slices.add(literal("</section>"));
        }
        slices.add(literal("</html>"));
        final RandomAccessFile file=new RandomAccessFile(new File(directory,"word-body.bin"),"r");
        InputStream stream=new InputStream(){
            int part=0;long consumed=0;boolean ended;
            @Override public int read()throws IOException{byte[] one=new byte[1];int n=read(one,0,1);return n<0?-1:one[0]&255;}
            @Override public int read(byte[] buffer,int off,int length)throws IOException{
                if(off<0||length<0||off>buffer.length-length)throw new IndexOutOfBoundsException();
                if(length==0)return 0;
                if(ended)return -1;
                try{
                    active();if(!current.getAsBoolean())throw new InterruptedIOException("Word reading generation changed");
                    while(part<slices.size()){
                        PageSlice value=slices.get(part);
                        if(consumed==value.length()){part++;consumed=0;continue;}
                        int n=(int)Math.min(length,value.length()-consumed);
                        if(value.literal()!=null)System.arraycopy(value.literal(),(int)consumed,buffer,off,n);
                        else{
                            file.seek(value.offset()+consumed);n=file.read(buffer,off,n);
                            if(n<=0)throw new EOFException("Word body projection truncated");
                        }
                        consumed+=n;return n;
                    }
                    close();return -1;
                }catch(IOException error){try{close();}catch(IOException close){error.addSuppressed(close);}throw error;}
            }
            @Override public void close()throws IOException{if(!ended){ended=true;file.close();}}
        };
        return new WebResourceResponse("text/html","UTF-8",200,"OK",Collections.singletonMap("Cache-Control","no-store"),stream);
    }
    private synchronized String token(String path,String mime){
        if(closed||cancelled.get())return null;String existing=tokens.get(path);if(existing!=null)return existing;
        ZipEntry entry=zip.getEntry(path);if(entry==null||entry.getSize()<1||entry.getCrc()<0)return null;
        String id=key+images.size();tokens.put(path,id);images.put("/word/"+id,new Image(entry,mime));return id;
    }
    @Override public int blockCount(){return count;}
    @Override public synchronized String window(int start,int requested)throws IOException{
        active();int from=Math.min(count,Math.max(0,start)),end=(int)Math.min(count,from+(long)Math.max(0,Math.min(RichDocxPreview.BLOCKS_PER_PAGE,requested)));
        StringBuilder json=new StringBuilder("[");long budget=Math.max(1,heap()/4);
        for(int i=from;i<end;i++){
            active();index.seek(Math.multiplyExact(i,IDX_BYTES));long offset=index.readLong(),length=index.readLong();
            if(length<0||length>Integer.MAX_VALUE||offset<0||offset>body.length()||length>body.length()-offset||
                12L*length+json.length()*2L>budget)throw new IOException("Word reading window exceeds available memory; use logical fragments");
            int n=(int)length;byte[] raw=new byte[n];body.seek(offset);body.readFully(raw);if(i>from)json.append(',');
            json.append('[').append(i).append(',').append(UniversalReader.quote(new String(raw,StandardCharsets.UTF_8))).append(']');
        }
        return json.append(']').toString();
    }
    @Override public WebResourceResponse response(String path)throws IOException{
        active();Image asset;synchronized(this){asset=images.get(path);}if(asset==null)return null;
        long length=asset.entry.getSize();if(length<1||length>Integer.MAX_VALUE||length>heap()/8)throw new IOException("Embedded image exceeds available reader memory");
        byte[] raw=new byte[(int)length];CRC32 crc=new CRC32();
        try(InputStream input=zip.officeMember(asset.entry)){
            for(int offset=0;offset<raw.length;){active();int n=input.read(raw,offset,Math.min(65536,raw.length-offset));if(n<=0)throw new EOFException("Document image truncated");crc.update(raw,offset,n);offset+=n;}
            if(input.read()!=-1||crc.getValue()!=asset.entry.getCrc())throw new IOException("Document image changed");
        }
        active();return new WebResourceResponse(asset.mime,null,200,"OK",Collections.singletonMap("Cache-Control","no-store"),new ByteArrayInputStream(raw));
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;tokens.clear();images.clear();try{if(body!=null)body.close();}
        finally{try{if(index!=null)index.close();}finally{try{if(fragments!=null)fragments.close();}finally{try{zip.close();}finally{try{descriptor.close();}finally{workspace.close();}}}}}
    }
}
