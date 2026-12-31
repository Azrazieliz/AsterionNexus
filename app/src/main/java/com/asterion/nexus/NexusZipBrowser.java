package com.asterion.nexus;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import com.openlocal.office.core.SeekableZip;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;

/** Ordinary ZIP/CBZ native reader. Holds the exact selected seekable
 * original plus a private leased metadata-only ordinal index. No full
 * archive extraction, member array, or whole directory JSON. */
final class NexusZipBrowser implements Closeable {
    private final NexusSpreadsheetStream.Scratch scratch;
    private final NexusSpreadsheetStream.SelectedArchive original;
    private final SeekableZip zip;
    private final long files,images,relevant;
    private boolean closed;
    private NexusZipBrowser(NexusSpreadsheetStream.Scratch scratch,NexusSpreadsheetStream.SelectedArchive original,SeekableZip zip)throws IOException{
        this.scratch=scratch;this.original=original;this.zip=zip;
        files=zip.fileCount();images=zip.imageCount();relevant=zip.relevantCount();
    }
    static NexusZipBrowser open(Context c,ParcelFileDescriptor descriptor,long expected,NexusSpreadsheetStream.StreamSource fallback)throws Exception{
        NexusSpreadsheetStream.Scratch scratch;
        try{scratch=new NexusSpreadsheetStream.Scratch(c,"zip-directory-sessions");}
        catch(Exception e){if(descriptor!=null)descriptor.close();throw e;}
        NexusSpreadsheetStream.SelectedArchive selected=null;
        SeekableZip zip=null;boolean success=false;
        try{
            selected=NexusSpreadsheetStream.seekableArchive(scratch,descriptor,expected,fallback);
            zip=new SeekableZip(selected.descriptor(),new File(scratch.directory,"directory.sqlite"));
            if(selected.expected()>=0&&zip.size()!=selected.expected())throw new EOFException("Selected archive extent changed");
            NexusZipBrowser result=new NexusZipBrowser(scratch,selected,zip);success=true;return result;
        }finally{
            if(!success){
                try{if(zip!=null)zip.close();}finally{try{if(selected!=null)selected.descriptor().close();}finally{scratch.close();}}
            }
        }
    }
    long files(){return files;}
    long images(){return images;}
    boolean comicLike(){return images>0&&(images==files||images>=2&&relevant>=2&&images>=Math.ceil(relevant*0.8d));}
    synchronized List<ZipEntry> files(long start,int count)throws IOException{
        if(closed)throw new IOException("Archive directory closed");return zip.filePage(start,count);
    }
    synchronized List<SeekableZip.PathHit> find(String query,long after,int limit,android.os.CancellationSignal signal)throws IOException{
        if(closed)throw new IOException("Archive directory closed");return zip.findFiles(query,after,limit,signal);
    }
    synchronized List<SeekableZip.DirectoryHit> directory(String prefix,String after,int limit)throws IOException{
        if(closed)throw new IOException("Archive directory closed");return zip.directoryPage(prefix,after,limit);
    }
    synchronized ZipEntry entry(long ordinal)throws IOException{return fileAt(ordinal);}
    private ZipEntry fileAt(long ordinal)throws IOException{
        if(closed||ordinal<1||ordinal>files)throw new IOException("Archive member unavailable");
        List<ZipEntry> rows=zip.filePage(ordinal-1,1);
        if(rows.size()!=1)throw new IOException("Archive member no longer exists");
        return rows.get(0);
    }
    synchronized NexusArchiveMemberText.Selection textMember(long ordinal)throws IOException{
        return NexusArchiveMemberText.selection(ordinal,fileAt(ordinal));
    }
    synchronized InputStream textStream(NexusArchiveMemberText.Selection selected)throws IOException{
        ZipEntry entry=fileAt(selected.ordinal());
        if(!selected.equals(NexusArchiveMemberText.selection(selected.ordinal(),entry)))
            throw new IOException("Archive member identity changed");
        return zip.verifiedMember(entry);
    }
    synchronized InputStream verifiedStream(long ordinal,String expected)throws IOException{
        ZipEntry entry=fileAt(ordinal);
        if(expected==null||!expected.equals(NexusArchiveMemberProvider.witness(ordinal,entry)))
            throw new IOException("Archive member identity changed");
        return zip.verifiedMember(entry);
    }
    private ZipEntry image(int index)throws IOException{
        if(closed||index<0||index>=images)throw new IOException("Selected image unavailable");
        ZipEntry entry=zip.imageAt(index);if(entry.getSize()<=0)throw new IOException("Empty archive image");return entry;
    }
    synchronized long imageLength(int index)throws IOException{return image(index).getSize();}
    synchronized InputStream imageStream(int index)throws IOException{return zip.verifiedMember(image(index));}
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;try{zip.close();}finally{try{original.descriptor().close();}finally{scratch.close();}}
    }
}
