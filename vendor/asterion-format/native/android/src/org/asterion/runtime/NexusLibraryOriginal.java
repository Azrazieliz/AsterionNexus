package org.asterion.runtime;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.Closeable;
import java.io.IOException;
import java.security.MessageDigest;
import org.json.JSONObject;

/** Trusted host view of a live original. No materialization, pre-hash,
 * thumbnail, export right, or evidence publication is implicit. The caller
 * supplies a finite read grant; sequential providers remain usable. */
public final class NexusLibraryOriginal implements Closeable {
    interface LiveCheck {void check()throws IOException;}
    private final ParcelFileDescriptor fd;
    private final JSONObject descriptor;
    private final CancellationSignal signal;
    private final LiveCheck check;
    private static final int PIPE_POLL_MS=100;
    private final long extent;
    // Keep a single waiter per original; regular seekable media need no poll.
    private final StructPollfd[] pipeWait;
    private boolean closed,descriptorBorrowed;
    private long sequentialOffset;
    private boolean end;
    NexusLibraryOriginal(ParcelFileDescriptor fd,JSONObject descriptor,CancellationSignal signal,LiveCheck check)throws Exception {
        this.fd=fd;this.descriptor=NexusCorpusClient.copy(descriptor);this.signal=signal;this.check=check;
        extent=descriptor.isNull("originalBytes")?-1:descriptor.getLong("originalBytes");
        NexusCorpusClient.require(extent>=-1,"E_SCHEMA: original extent");
        int mode=Os.fstat(fd.getFileDescriptor()).st_mode;
        if(OsConstants.S_ISFIFO(mode)||OsConstants.S_ISSOCK(mode)){
            StructPollfd waiter=new StructPollfd();
            waiter.fd=fd.getFileDescriptor();
            waiter.events=(short)OsConstants.POLLIN;
            pipeWait=new StructPollfd[]{waiter};
        }else pipeWait=null;
        long stat=fd.getStatSize();
        NexusCorpusClient.require(stat<0||extent<0||stat==extent,"E_STALE: live original extent changed");
    }
    public synchronized JSONObject metadata()throws IOException {
        try{JSONObject out=NexusCorpusClient.copy(descriptor);out.remove("uri");return out;}
        catch(Exception e){throw new IOException("E_SCHEMA: original descriptor",e);}
    }
    private void liveLifetime()throws IOException {
        NexusCorpusClient.require(!closed&&descriptor.optLong("expiresAtEpochMs")>System.currentTimeMillis(),
            "E_EXPIRED: live original closed or expired");
        NexusCorpusClient.require(!Thread.currentThread().isInterrupted()&&(signal==null||!signal.isCanceled()),
            "E_CANCELLED: live original read cancelled");
    }
    private void live()throws IOException {liveLifetime();check.check();}
    /** Local/native decoder can consume the actual open descriptor. Ownership
     * stays here and the descriptor must not outlive this scope. */
    public synchronized int descriptor()throws IOException {live();NexusCorpusClient.require(sequentialOffset==0&&!end,"E_STATE: cannot borrow a partially consumed original");descriptorBorrowed=true;return fd.getFd();}
    public synchronized int readNext(byte[] target,int offset,int length)throws IOException {
        live();NexusCorpusClient.require(!descriptorBorrowed,"E_STATE: descriptor has been borrowed by a native reader");bounds(target,offset,length);if(length==0)return 0;if(end)return -1;
        if(extent>=0&&sequentialOffset==extent){
            byte[] extra=new byte[1];int n=readSequential(extra,0,1);
            NexusCorpusClient.require(n==0,"E_STALE: original exceeded declared extent");end=true;return -1;
        }
        int count=extent<0?length:(int)Math.min(length,extent-sequentialOffset);
        int n=readSequential(target,offset,count);
        if(n==0){NexusCorpusClient.require(extent<0||sequentialOffset==extent,"E_STALE: truncated original");end=true;return -1;}
        sequentialOffset+=n;live();return n;
    }
    private int readSequential(byte[] target,int offset,int length)throws IOException {
        try{
            if(pipeWait!=null){
                // CancellationSignal can stop provider open, not a blocking OS
                // read after a pipe is returned. Wait in bounded slices before
                // reading; this synchronized reader is the sole pipe consumer.
                while(true){
                    liveLifetime();
                    pipeWait[0].revents=0;
                    int ready;
                    try{ready=Os.poll(pipeWait,PIPE_POLL_MS);}
                    catch(ErrnoException interrupted){
                        if(interrupted.errno==OsConstants.EINTR)continue;
                        throw interrupted;
                    }
                    if(ready==0)continue;
                    int events=pipeWait[0].revents;
                    NexusCorpusClient.require((events&(OsConstants.POLLERR|OsConstants.POLLNVAL))==0,
                        "E_UNAVAILABLE: original pipe signalled an error");
                    NexusCorpusClient.require((events&(OsConstants.POLLIN|OsConstants.POLLHUP))!=0,
                        "E_UNAVAILABLE: original pipe did not signal readable bytes or EOF");
                    live();
                    break;
                }
            }
            int n=Os.read(fd.getFileDescriptor(),target,offset,length);
            if(n==0){
                // Android reliable pipes carry provider errors separately from
                // their data stream. A transport failure is never clean EOF.
                fd.checkError();
                live();
            }
            return n;
        }catch(ErrnoException e){throw new IOException("E_UNAVAILABLE: original stream",e);}
    }
    private static void bounds(byte[] target,int offset,int length)throws IOException {
        NexusCorpusClient.require(target!=null&&offset>=0&&length>=0&&offset<=target.length-length&&length<=2*1024*1024,"E_RESOURCE: bounded original read buffer");
    }
    /** A seekable provider exposes exact ranges. Nonseekable providers must
     * use readNext instead; there is no hidden full-file staging fallback. */
    public synchronized int readRange(long start,byte[] target,int offset,int length)throws IOException {
        live();NexusCorpusClient.require(!descriptorBorrowed,"E_STATE: descriptor has been borrowed by a native reader");bounds(target,offset,length);NexusCorpusClient.require(start>=0&&start<=Long.MAX_VALUE-length,"E_RESOURCE: original range");
        if(length==0)return 0;if(extent>=0){NexusCorpusClient.require(start<=extent,"E_BOUNDS: original range");length=(int)Math.min(length,extent-start);if(length==0)return -1;}
        try{int n=Os.pread(fd.getFileDescriptor(),target,offset,length,start);live();return n==0?-1:n;}
        catch(ErrnoException e){throw new IOException("E_UNAVAILABLE: range read; sequential providers use readNext",e);}
    }
    /** Stream and hash the exact opened bytes, with a separate finite work
     * bound. Result is a content observation, not an authority receipt.
     * Call on a fresh descriptor; a partial/failed read cannot become proof. */
    public synchronized JSONObject verifyContent(long maximumBytes)throws IOException {
        live();NexusCorpusClient.require(!descriptorBorrowed&&sequentialOffset==0&&!end&&maximumBytes>0&&(extent<0||extent<=maximumBytes),"E_RESOURCE: fresh bounded original verification");
        try{MessageDigest sha=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[65536];long count=0;
            while(true){long remaining=maximumBytes-count;
                int n=readNext(buffer,0,(int)Math.min(buffer.length,remaining==0?1:remaining));
                if(n<0)break;NexusCorpusClient.require(n<=remaining,"E_RESOURCE: original exceeded verification budget");
                sha.update(buffer,0,n);count+=n;}
            live();StringBuilder text=new StringBuilder(64);
            for(byte b:sha.digest())text.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
            String digest=text.toString();if(!descriptor.isNull("originalSha256"))
                NexusCorpusClient.require(digest.equals(descriptor.getString("originalSha256")),"E_INTEGRITY: retained original digest mismatch");
            JSONObject out=metadata().put("observedSha256",digest).put("observedBytes",count)
                .put("contentReadComplete",true).put("evidenceSealed",false).put("claimsCanonicalTruth",false);
            return out;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_INTEGRITY: original verification",e);}
    }
    @Override public synchronized void close()throws IOException{if(!closed){closed=true;fd.close();}}
}
