package com.openlocal.office.core;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/** Shared, durable metadata admission gate for TeraBox.
 * The catalogue, viewer metadata and account clients use the same provider
 * cooldown across account scopes and the main/:terabox processes. No token,
 * URL, path, or original bytes are written by this gate.
 */
public final class FgProviderRateGate {
    private FgProviderRateGate(){}
    private static final Object MONITOR=new Object();
    private static final int VERSION=1;
    private static final long QUIET_MS=15L*60*1000;
    private static final long BASE_SPACING_MS=350L;
    private static final long FALLBACK_MS=30_000L;

    public static final class RateLimitedException extends IOException {
        public final long retryAtMs;
        RateLimitedException(long retryAtMs){
            super("TeraBox rate limited; retry at epoch ms "+retryAtMs);
            this.retryAtMs=retryAtMs;
        }
    }

    private static final class State {
        long retryAt,nextAt,lastThrottle;
        int strikes;
    }

    private interface Operation<T>{T run(AtomicFile file,State state)throws IOException;}

    private static long plus(long a,long b){
        return b>Long.MAX_VALUE-a?Long.MAX_VALUE:a+b;
    }

    public static long fallbackMillis(int strikes){
        return Math.min(900_000L,FALLBACK_MS*(1L<<Math.max(0,Math.min(5,strikes-1))));
    }
    public static long spacingMillis(int strikes){
        return Math.min(5_600L,BASE_SPACING_MS*(1L<<Math.max(0,Math.min(4,strikes))));
    }
    /** Numeric seconds or HTTP IMF-fixdate. Invalid headers never remove a
     * conservative fallback. Do not retry before a valid long provider delay. */
    public static long retryDelayMillis(String header,long now,int strikes){
        long fallback=fallbackMillis(strikes);
        if(header==null)return fallback;
        String raw=header.trim();
        try{
            if(raw.matches("[0-9]{1,19}")){
                long seconds=Long.parseLong(raw);
                long millis=seconds>Long.MAX_VALUE/1000L?Long.MAX_VALUE:seconds*1000L;
                return Math.max(fallback,millis);
            }
            SimpleDateFormat parser=new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz",Locale.US);
            parser.setLenient(false);
            java.text.ParsePosition position=new java.text.ParsePosition(0);
            Date date=parser.parse(raw,position);
            if(date!=null&&position.getIndex()==raw.length())
                return Math.max(fallback,Math.max(0L,date.getTime()-now));
        }catch(NumberFormatException ignored){}
        return fallback;
    }

    private static State read(AtomicFile file)throws IOException{
        State state=new State();
        if(!file.getBaseFile().exists()&&!new File(file.getBaseFile().getPath()+".bak").exists())
            return state;
        try(DataInputStream input=new DataInputStream(file.openRead())){
            if(input.readInt()!=VERSION)throw new IOException("Unknown provider rate state");
            state.retryAt=input.readLong();state.nextAt=input.readLong();
            state.lastThrottle=input.readLong();state.strikes=input.readInt();
            if(state.retryAt<0||state.nextAt<0||state.lastThrottle<0||state.strikes<0||state.strikes>30)
                throw new IOException("Invalid provider rate state");
            return state;
        }catch(IOException corrupt){
            // A damaged persisted gate is not permission to flood a provider.
            long now=System.currentTimeMillis();
            state.retryAt=plus(now,60_000L);state.nextAt=state.retryAt;
            state.lastThrottle=now;state.strikes=1;
            write(file,state);
            return state;
        }
    }
    private static void write(AtomicFile file,State state)throws IOException{
        FileOutputStream stream=file.startWrite();
        try{
            DataOutputStream output=new DataOutputStream(stream);
            output.writeInt(VERSION);output.writeLong(state.retryAt);output.writeLong(state.nextAt);
            output.writeLong(state.lastThrottle);output.writeInt(state.strikes);output.flush();
            file.finishWrite(stream);
        }catch(IOException error){
            file.failWrite(stream);throw error;
        }
    }
    private static <T>T locked(Context context,Operation<T> operation)throws IOException{
        File root=new File(context.getApplicationContext().getFilesDir(),"terabox-provider-control-v1");
        if(!root.isDirectory()&&!root.mkdirs()&&!root.isDirectory())
            throw new IOException("Provider rate state unavailable");
        synchronized(MONITOR){
            try(RandomAccessFile file=new RandomAccessFile(new File(root,"admission.lock"),"rw");
                FileChannel channel=file.getChannel();FileLock ignored=channel.lock()){
                AtomicFile state=new AtomicFile(new File(root,"rate.bin"));
                return operation.run(state,read(state));
            }
        }
    }
    /** Admit one request without holding a filesystem lock over network I/O.
     * A reported cooldown fails immediately with a precise resumable deadline. */
    public static void admit(Context context)throws IOException{
        for(;;){
            if(Thread.currentThread().isInterrupted())
                throw new InterruptedIOException("Provider request cancelled");
            long delay=locked(context,(file,state)->{
                long now=System.currentTimeMillis();
                if(state.retryAt>now)throw new RateLimitedException(state.retryAt);
                if(state.lastThrottle>0&&now>=state.lastThrottle&&now-state.lastThrottle>=QUIET_MS)
                    state.strikes=0;
                long wait=Math.max(0L,state.nextAt-now);
                // Admission spacing is short. A system clock rollback should
                // not create a giant artificial sleep (actual cooldown above
                // remains fail-closed).
                if(wait>10_000L)wait=BASE_SPACING_MS;
                if(wait==0L||state.nextAt-now>10_000L){
                    state.nextAt=plus(now,spacingMillis(state.strikes));
                    write(file,state);return 0L;
                }
                return wait;
            });
            if(delay==0L)return;
            try{Thread.sleep(Math.min(delay,250L));}
            catch(InterruptedException cancelled){
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Provider request cancelled");
            }
        }
    }
    public static RateLimitedException throttle(Context context,String retryAfter)throws IOException{
        long deadline=locked(context,(file,state)->{
            long now=System.currentTimeMillis();
            if(state.lastThrottle<=0||now>=state.lastThrottle&&now-state.lastThrottle>=QUIET_MS)
                state.strikes=0;
            state.strikes=Math.min(30,state.strikes+1);
            state.lastThrottle=now;
            long delay=retryDelayMillis(retryAfter,now,state.strikes);
            // Jitter only adds delay; it never violates the provider header.
            if(delay<Long.MAX_VALUE-1000L)delay+=ThreadLocalRandom.current().nextLong(250L,1001L);
            state.retryAt=Math.max(state.retryAt,plus(now,delay));
            state.nextAt=Math.max(state.nextAt,state.retryAt);
            write(file,state);
            return state.retryAt;
        });
        return new RateLimitedException(deadline);
    }
}
