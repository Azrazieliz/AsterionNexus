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
 * renderer. Only the current paragraph/table DOM and small page window are
 * resident. A private leased disk projection contains generated safe HTML
 * and a fixed-size ordinal index; the exact original descriptor stays open
 * solely for selected image members. No fixed total paragraph/size ceiling. */
public final class PagedDocxPreview implements WordFlow {
    private static final String W="http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final long IDX_BYTES=12;
    private final ParcelFileDescriptor descriptor;
    private final SeekableZip zip;
    private final Closeable workspace;
    private final AtomicBoolean cancelled;
    private final File directory;
    private RandomAccessFile body,index;
    private int count;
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
            private void charge(long bytes)throws IOException{
                estimate=Math.addExact(estimate,bytes);
                // A single real paragraph/table is the structural unit. Its
                // actual DOM/render working set, not total document length,
                // determines admission. No text is silently truncated.
                if(estimate>allowance)throw new IOException("A single Word body block exceeds available reader memory");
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
            @Override public void visit(XmlPullParser p,int event)throws Exception{
                active();String ns=p.getNamespace(),name=p.getName();int depth=p.getDepth();
                if(event==XmlPullParser.START_TAG){
                    if(rootDepth>=0){Element child=element(p);at.appendChild(child);at=child;return;}
                    if(W.equals(ns)&&"body".equals(name)){if(foundBody)throw new IOException("Multiple Word document bodies");foundBody=true;bodyDepth=depth;return;}
                    if(bodyDepth<0||depth<=bodyDepth||!(depth==bodyDepth+1||wrappers.contains(depth-1))||!W.equals(ns))return;
                    if("p".equals(name)||"tbl".equals(name)){
                        doc=builder.newDocument();estimate=0;allowance=Math.max(1,heap()/3);rootDepth=depth;at=element(p);doc.appendChild(at);
                    }else if(Set.of("sdt","sdtContent","customXml","ins").contains(name))wrappers.add(depth);
                }else if(SeekableXml.text(event)&&rootDepth>=0){String text=p.getText();if(text!=null){charge(64L+2L*text.length());at.appendChild(doc.createTextNode(text));}}
                else if(event==XmlPullParser.END_TAG){
                    if(rootDepth>=0){
                        if(depth==rootDepth){writeBlock(renderer.streamBlock(doc.getDocumentElement(),counters));doc=null;at=null;rootDepth=-1;}
                        else at=(Element)at.getParentNode();
                    }else{wrappers.remove(depth);if(depth==bodyDepth)bodyDepth=-1;}
                }
            }
        });
        if(count<=0)throw new IOException("No supported Word body blocks");
        if(index.length()!=Math.multiplyExact(count,IDX_BYTES))throw new EOFException("Word block index incomplete");
        body.getFD().sync();index.getFD().sync();room();
    }
    private void writeBlock(String html)throws IOException{
        if(count==Integer.MAX_VALUE)throw new IOException("Word body exceeds reader ordinal address space");
        if((count&63)==0)room();byte[] raw=html.getBytes(StandardCharsets.UTF_8);long offset=body.length();
        long free=directory.getUsableSpace();if(raw.length>free-Math.max(64L<<20,free/20))throw new IOException("Not enough temporary phone space to inspect this document");
        body.seek(offset);body.write(raw);index.seek(Math.multiplyExact(count,IDX_BYTES));index.writeLong(offset);index.writeInt(raw.length);count++;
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
            active();index.seek(Math.multiplyExact(i,IDX_BYTES));long offset=index.readLong();int n=index.readInt();
            if(n<0||offset<0||offset>body.length()||n>body.length()-offset||12L*n+json.length()*2L>budget)throw new IOException("Word reading window exceeds available memory");
            byte[] raw=new byte[n];body.seek(offset);body.readFully(raw);if(i>from)json.append(',');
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
        finally{try{if(index!=null)index.close();}finally{try{zip.close();}finally{try{descriptor.close();}finally{workspace.close();}}}}
    }
}
