package com.asterion.nexus;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single durable book-index queue. Each invocation has its own cancellation
 * token; a stopped job cannot finish or reschedule a newer invocation. */
public final class NexusBookIndexJob extends JobService {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private static final class Run {
        final JobParameters params;
        final AtomicBoolean stop=new AtomicBoolean();
        Future<?> future;
        Run(JobParameters params){this.params=params;}
    }
    private static final NexusBookWake WAKE=NexusBookWake.INDEX;
    // A replacement service may arrive before the previous OCR invocation
    // has unwound. A late write must land before the successor claims a page.
    private static final java.util.concurrent.locks.ReentrantLock INDEX_WRITER=
        new java.util.concurrent.locks.ReentrantLock(true);
    private Run active;
    @Override public boolean onStartJob(JobParameters params){
        if(active!=null){active.stop.set(true);if(active.future!=null)active.future.cancel(true);}
        Run run=new Run(params);active=run;WAKE.begin(params);
        run.future=worker.submit(()->{
            boolean more=false,failed=false;
            try{
                INDEX_WRITER.lockInterruptibly();
                long until=android.os.SystemClock.elapsedRealtime()+180000L;
                NexusBookIndex index=new NexusBookIndex(this,until);
                do{
                    if(run.stop.get()||Thread.currentThread().isInterrupted())break;
                    more=index.indexNext(run.stop);
                }while(more&&android.os.SystemClock.elapsedRealtime()<until);
            }catch(Exception e){failed=true;}
            finally{if(INDEX_WRITER.isHeldByCurrentThread())INDEX_WRITER.unlock();}
            final boolean again=more,error=failed;
            main.post(()->{
                if(active!=run||run.stop.get())return;
                active=null;
                WAKE.finish(this,params,again,error);
            });
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){
        Run run=active;
        // A late stop for a retired ID must not interrupt its successor.
        if(run==null)return true;
        if(!WAKE.matches(run.params,params))return false;
        active=null;run.stop.set(true);WAKE.stop(run.params);
        if(run.future!=null)run.future.cancel(true);
        return true;
    }
    @Override public void onDestroy(){
        Run run=active;active=null;
        if(run!=null){WAKE.stop(run.params);run.stop.set(true);if(run.future!=null)run.future.cancel(true);}
        worker.shutdownNow();super.onDestroy();
    }
}
