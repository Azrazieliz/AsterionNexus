package org.asterion.runtime;

import android.content.Context;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/** Private, disposable Droid filesystem staging for the shared native host.
 * Admission is based on actual retained file lengths and a trusted local
 * filesystem allowance, never a provider's unchecked size declaration. */
final class HostStaging {
    private static final int BUFFER=64<<10;
    private static final int MAX_INVENTORY=4096;
    private static final Map<File,Long> LIMITS=new HashMap<>();
    private HostStaging(){}

    private static File root(Context context)throws IOException{
        File folder=new File(context.getCacheDir(),"asterion-host-staging-v1").getCanonicalFile();
        if(!folder.isDirectory()&&!folder.mkdirs()&&!folder.isDirectory())
            throw new IOException("E_UNAVAILABLE: private host staging directory");
        return folder;
    }
    private static long inventory(File folder)throws IOException{
        int files=0;long retained=0;
        try(DirectoryStream<Path> paths=Files.newDirectoryStream(folder.toPath())){
            for(Path path:paths){
                if(++files>MAX_INVENTORY)throw new IOException("E_RESOURCE_EXHAUSTED: host staging inventory");
                String name=path.getFileName().toString();
                if(".writer-lock".equals(name))continue;
                if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)){
                    if(Files.notExists(path,LinkOption.NOFOLLOW_LINKS))continue; // a completed scope closed
                    throw new IOException("E_INTEGRITY: unexpected private staging entry");
                }
                // All partial files are created and published under the
                // same OS lock. Finding one here proves its writer left.
                if(name.endsWith(".pending")&&Files.deleteIfExists(path))continue;
                try{retained=Math.addExact(retained,Files.size(path));}
                catch(java.nio.file.NoSuchFileException closed){/* completed scope released concurrently */}
                catch(ArithmeticException problem){throw new IOException("E_LIMIT: retained host staging extent",problem);}
            }
        }
        return retained;
    }
    static long permissible(long logicalCap,long retained,long free,long operation)throws IOException{
        if(logicalCap<0||retained<0||free<=0||operation<=0||retained>=logicalCap)
            throw new IOException("E_RESOURCE_EXHAUSTED: shared host staging storage");
        return Math.min(operation,Math.min(logicalCap-retained,free/2));
    }
    static synchronized File copy(Context context,InputStream input,long maximum,String suffix,Runnable poll)throws IOException{
        if(input==null)throw new FileNotFoundException("E_UNAVAILABLE: staged input stream");
        if(!".pkg".equals(suffix)&&!".input".equals(suffix))throw new IOException("E_TYPE: private host staging kind");
        File folder=root(context);
        try(FileChannel lock=FileChannel.open(new File(folder,".writer-lock").toPath(),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                FileLock owner=lock.tryLock();ForeignMemory.Lease workspace=ForeignMemory.reserve(128L<<10)){
            if(owner==null)throw new IOException("E_PENDING: another process owns the host staging writer");
            long retained=inventory(folder),free=folder.getUsableSpace();
            Long current=LIMITS.get(folder);
            if(current==null){
                try{current=Math.addExact(retained,free/2);}
                catch(ArithmeticException problem){throw new IOException("E_LIMIT: host staging capacity",problem);}
                if(LIMITS.size()>=16)throw new IOException("E_RESOURCE_EXHAUSTED: private staging root capacity");
                LIMITS.put(folder,current);
            }
            long allowed=permissible(current,retained,free,maximum);
            if(allowed<=0)throw new IOException("E_RESOURCE_EXHAUSTED: host staging has no usable slice");
            File pending=File.createTempFile("asterion-stage-",".pending",folder);
            try{
                long total=0;
                try(FileOutputStream output=new FileOutputStream(pending)){
                    byte[] buffer=new byte[BUFFER];
                    for(;;){
                        if(poll!=null)poll.run();
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("E_CANCELLED: host staging copy");
                        long remaining=allowed-total;
                        // At zero, admit only the single EOF sentinel, never a
                        // further writable block or an unbounded copy.
                        int target=(int)(remaining>=BUFFER?BUFFER:remaining+1);
                        int count=input.read(buffer,0,target);
                        if(count<0)break;
                        if(count==0)throw new IOException("E_UNAVAILABLE: provider stream made no progress");
                        if(count>remaining)throw new IOException("E_RESOURCE_EXHAUSTED: aggregate host staging extent");
                        output.write(buffer,0,count);total+=count;
                    }
                    output.getFD().sync();
                }
                if(poll!=null)poll.run();
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("E_CANCELLED: host staging publication");
                if(pending.length()!=total)throw new IOException("E_INTEGRITY: staged extent changed");
                String name=pending.getName();
                File target=new File(folder,name.substring(0,name.length()-".pending".length())+suffix);
                if(target.exists())throw new IOException("E_CONFLICT: staging destination already exists");
                Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
                return target;
            }finally{if(pending.exists())pending.delete();}
        }catch(java.nio.channels.OverlappingFileLockException busy){
            throw new IOException("E_PENDING: another local operation owns the host staging writer",busy);
        }
    }
}
