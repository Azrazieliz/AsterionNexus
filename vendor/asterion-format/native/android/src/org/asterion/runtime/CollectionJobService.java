package org.asterion.runtime;

import android.app.job.JobParameters;
import android.app.job.JobService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Restartable library worker in the existing embedding application's
 * process. The opening host supplies exact native grants; Android owns when
 * a bounded slice may run. No separate application or remote compute exists. */
public final class CollectionJobService extends JobService {
    private static final class Work {final AtomicBoolean stopped=new AtomicBoolean();volatile NativePackage file;void stop(){stopped.set(true);NativePackage current=file;if(current!=null)current.cancel();}}
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ConcurrentHashMap<Integer,Work> active=new ConcurrentHashMap<>();
    @Override public boolean onStartJob(JobParameters parameters){
        Work work=new Work();if(active.putIfAbsent(parameters.getJobId(),work)!=null)return false;
        worker.execute(()->{
            boolean pending=false;String run=parameters.getExtras().getString("run");NativeCollection.Host host=null;
            try{
                NativeCollection.identifier(run);String namespace=parameters.getExtras().getString("namespace"),revision=parameters.getExtras().getString("revision");
                host=NativeCollection.host(this);NativeCollection.Plan plan=host.collectionPlan(namespace,revision,run);
                if(plan==null||plan.jobId!=parameters.getJobId())throw new java.io.IOException("E_PERMISSION: the host no longer grants this exact background collection");
                if(work.stopped.get())return;
                try(NativePackage file=host.openCollection(plan,namespace,revision,run)){
                    work.file=file;if(work.stopped.get())return;final NativeCollection.Host owner=host;
                    org.json.JSONObject actual=NativeCollection.request(file,revision,run,"inspect",null);
                    if(!namespace.equals(actual.optString("producer")))throw new java.io.IOException("E_AUTHORITY: background collection producer changed");
                    NativeCollection.Slice result=NativeCollection.advance(file,revision,run,plan.maximumSteps,plan.maximumMillis,work.stopped,
                        state->owner.collectionProgress(run,state));
                    pending=result.reschedule;if(!result.complete)owner.collectionPending(run,result.reason);
                }finally{work.file=null;}
            }catch(Exception error){if(host!=null&&!work.stopped.get())host.collectionPending(run,String.valueOf(error.getMessage()));}
            finally{active.remove(parameters.getJobId(),work);if(!work.stopped.get())jobFinished(parameters,pending);}
        });return true;
    }
    @Override public boolean onStopJob(JobParameters parameters){Work work=active.get(parameters.getJobId());if(work!=null)work.stop();return true;}
    @Override public void onDestroy(){for(Work work:active.values())work.stop();worker.shutdown();super.onDestroy();}
}
