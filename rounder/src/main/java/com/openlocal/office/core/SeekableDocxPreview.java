package com.openlocal.office.core;

import android.os.ParcelFileDescriptor;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

/** Read-only Word flow. The session keeps its exact selected descriptor;
 * there is no conversion, editable package, rewritten source or image cache.
 * Only the body, numbering and (for display) image relationships enter the
 * DOM. A large collection of illustrations need not enter the Java heap. */
public final class SeekableDocxPreview implements Closeable {
    private final ParcelFileDescriptor descriptor;
    private final SeekableZip zip;
    private final RichDocxPreview preview;
    private final AtomicBoolean cancelled;
    private volatile boolean closed;
    private final String key=UUID.randomUUID().toString()+"/";
    private final Map<String,String> tokens=new HashMap<>();
    private final Map<String,Image> images=new HashMap<>();
    private record Image(ZipEntry entry,String mime){}
    private static final int IMAGE_LIMIT=2_000_000; // RichDocxPreview raster allowance

    /** Takes ownership of the descriptor on both success and failure. */
    public static SeekableDocxPreview open(ParcelFileDescriptor selected,long expectedBytes,
            boolean display,AtomicBoolean stop)throws Exception{
        if(selected==null)throw new FileNotFoundException("Cannot read the selected document");
        boolean retained=false;
        try{
            SeekableDocxPreview result=new SeekableDocxPreview(selected,expectedBytes,display,stop);
            retained=true;
            return result;
        }finally{
            if(!retained)selected.close();
        }
    }

    private SeekableDocxPreview(ParcelFileDescriptor selected,long expected,boolean display,AtomicBoolean stop)throws Exception{
        descriptor=selected;
        cancelled=Objects.requireNonNull(stop);
        checkOpen();
        if(expected<=0)throw new IOException("Missing selected document extent");
        zip=new SeekableZip(selected,ZipPackage.MAX_ENTRIES,ZipPackage.DEFAULT_MAX_UNCOMPRESSED_BYTES);
        if(zip.size()!=expected)throw new EOFException("Selected document extent changed");
        Enumeration<? extends ZipEntry> entries=zip.entries();
        while(entries.hasMoreElements()){
            checkOpen();
            ZipEntry e=entries.nextElement();
            ZipPackage.validateName(e.getName());
            if(e.isDirectory()&&e.getSize()!=0)throw new IOException("Word folder contains bytes");
        }
        preview=new RichDocxPreview(new RichDocxPreview.Projection(){
            private long remaining=ZipPackage.DEFAULT_MAX_UNCOMPRESSED_BYTES;
            @Override public byte[] xml(String name)throws IOException{
                checkOpen();
                if(!display&&name.equals("word/_rels/document.xml.rels"))return null;
                ZipEntry entry=zip.getEntry(name);
                if(entry==null)return null;
                Runtime vm=Runtime.getRuntime();
                long available=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
                // Keep room for the decoded characters, DOM, output and
                // other simultaneous Reader/index work.
                long limit=Math.min(remaining,Math.min(XmlUtil.MAX_XML_BYTES,available/8));
                byte[] data=read(entry,limit);
                remaining-=data.length;
                return data;
            }
            @Override public String imageToken(String path,String mime){
                return display?token(path,mime):null;
            }
        });
        checkOpen();
    }

    private void checkOpen()throws InterruptedIOException{
        if(closed||cancelled.get()||Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Document preview interrupted");
    }

    private byte[] read(ZipEntry entry,long limit)throws IOException{
        checkOpen();
        long size=entry.getSize();
        if(size<1||size>limit||entry.getCompressedSize()<=0||
                entry.getCompressedSize()>limit+65536||entry.getCrc()<0)
            throw new IOException("Word member exceeds the available preview budget");
        try(InputStream in=zip.officeMember(entry)){
            byte[] bytes=new byte[Math.toIntExact(size)];
            CRC32 crc=new CRC32();
            for(int offset=0;offset<bytes.length;){
                checkOpen();
                int count=in.read(bytes,offset,Math.min(65536,bytes.length-offset));
                if(count<=0)throw new EOFException("Word member was truncated");
                crc.update(bytes,offset,count);
                offset+=count;
            }
            checkOpen();
            if(in.read()!=-1||crc.getValue()!=entry.getCrc())throw new IOException("Word member changed");
            checkOpen();
            return bytes;
        }
    }

    private synchronized String token(String path,String mime){
        if(closed||cancelled.get())return null;
        String existing=tokens.get(path);
        if(existing!=null)return existing;
        ZipEntry entry=zip.getEntry(path);
        if(entry==null||entry.getSize()<1||entry.getSize()>IMAGE_LIMIT)return null;
        String id=key+images.size();
        tokens.put(path,id);
        images.put("/word/"+id,new Image(entry,mime));
        return id;
    }

    public int blockCount(){return preview.blockCount();}

    public String window(int start,int count)throws IOException{
        checkOpen();
        String rendered=preview.window(start,count);
        checkOpen();
        return rendered;
    }

    /** Never interpret the supplied URL as a ZIP member or a network URL. */
    public WebResourceResponse response(String encodedPath)throws IOException{
        Image asset;
        synchronized(this){asset=images.get(encodedPath);}
        if(asset==null)return null;
        byte[] bytes=read(asset.entry(),IMAGE_LIMIT);
        return new WebResourceResponse(asset.mime(),null,200,"OK",
            Collections.singletonMap("Cache-Control","no-store"),new ByteArrayInputStream(bytes));
    }

    @Override public synchronized void close()throws IOException{
        if(closed)return;
        closed=true;
        tokens.clear();images.clear();
        try{zip.close();}finally{descriptor.close();}
    }
}
