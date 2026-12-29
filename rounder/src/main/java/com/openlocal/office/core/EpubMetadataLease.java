package com.openlocal.office.core;

import android.content.Context;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.UUID;

/** Private metadata-only reader lease. Stale process directories are
 * reclaimed under their own file lock; live readers never lose their index. */
final class EpubMetadataLease implements Closeable {
    final File directory;private final File marker;private final RandomAccessFile handle;private final FileLock lock;
    EpubMetadataLease(Context c)throws IOException{
        File root=new File(c.getCacheDir(),"epub-metadata-sessions").getCanonicalFile();
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("Cannot create private EPUB metadata workspace");
        sweep(root);String id="epub-"+UUID.randomUUID();
        directory=new File(root,id);marker=new File(root,id+".hold");
        RandomAccessFile file=null;FileLock held=null;
        try{
            if(!marker.createNewFile())throw new IOException("Cannot enroll EPUB metadata lease");
            file=new RandomAccessFile(marker,"rw");held=file.getChannel().lock();
            if(!directory.mkdir())throw new IOException("Cannot create EPUB metadata session");
            available(directory);
        }catch(IOException|RuntimeException failure){
            if(held!=null)held.release();if(file!=null)file.close();discard(directory);marker.delete();throw failure;
        }
        handle=file;lock=held;
    }
    static void active()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("EPUB opening cancelled");}
    static void available(File directory)throws IOException{
        active();long free=directory.getUsableSpace();
        if(free<=Math.max(64L*1024*1024,free/20))throw new IOException("Not enough temporary phone space for EPUB metadata");
    }
    private static void sweep(File root){
        File[] entries=root.listFiles();if(entries==null)return;
        for(File d:entries){
            if(!d.getName().matches("epub-[0-9a-f-]{36}")||!Files.isDirectory(d.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
            File marker=new File(root,d.getName()+".hold");
            if(!Files.isRegularFile(marker.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
            try(RandomAccessFile h=new RandomAccessFile(marker,"rw");FileLock held=h.getChannel().tryLock()){
                if(held!=null){discard(d);if(!d.exists())marker.delete();}
            }catch(IOException|OverlappingFileLockException ignored){}
        }
    }
    private static void discard(File d){
        File[] entries=d.listFiles();if(entries!=null)for(File f:entries)
            if(Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS))f.delete();
        d.delete();
    }
    @Override public void close()throws IOException{
        try{discard(directory);if(!directory.exists())marker.delete();}
        finally{try{lock.release();}finally{handle.close();}}
    }
}
