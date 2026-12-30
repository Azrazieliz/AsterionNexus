package com.asterion.nexus;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import java.util.Objects;
import java.util.UUID;

/** The two existing persisted workers keep their own IDs and source ledgers.
 * getPendingJob() can describe the invocation that's about to finish. A book
 * added after its last DB read must not be stranded behind that invocation. */
final class NexusBookWake {
    static final NexusBookWake INDEX=new NexusBookWake(NexusBookIndex.JOB_ID,
        NexusBookIndexJob.class,"book_index_generation",1000L);
    static final NexusBookWake TRANSLATION=new NexusBookWake(NexusTranslationQueue.JOB_ID,
        NexusTranslationJob.class,"translation_generation",5000L);

    private final int id;
    private final Class<? extends JobService> service;
    private final String key;
    private final long delay;
    private final State state=new State();

    private NexusBookWake(int id,Class<? extends JobService> service,String key,long delay){
        this.id=id;this.service=service;this.key=key;this.delay=delay;
    }

    // Access only under this wake's monitor. The DB owns in-progress work;
    // this is just a coalesced handoff between a writer and JobService.
    static final class State {
        private Object active;
        private String drained;
        private boolean again;
        void begin(Object owner){active=owner;again=false;drained=null;}
        boolean defer(){
            if(active==null)return false;
            again=true;
            return true;
        }
        boolean running(){return active!=null;}
        boolean current(String generation){return generation!=null&&!generation.equals(drained);}
        boolean owns(Object owner){return owner!=null&&active==owner;}
        boolean finish(Object owner,String generation,boolean more,boolean failed){
            if(!owns(owner))return false;
            boolean follow=!failed&&(more||again);
            // Do not mistake a completed wake for future work while Android
            // processes jobFinished. A failed wake retains Android backoff.
            drained=failed?null:generation;
            active=null;again=false;
            return follow;
        }
        void stop(Object owner){
            if(owns(owner)){active=null;again=false;}
        }
    }

    private String generation(PersistableBundle extras){
        // The pre-upgrade index and older persisted translation jobs have no generation.
        return extras.getString(key,"");
    }
    boolean matches(JobParameters current,JobParameters stopped){
        return current.getJobId()==stopped.getJobId()&&
            Objects.equals(generation(current.getExtras()),generation(stopped.getExtras()));
    }
    synchronized void begin(JobParameters params){state.begin(params);}
    synchronized void stop(JobParameters params){state.stop(params);}
    private boolean pending(JobScheduler scheduler){
        JobInfo job=scheduler.getPendingJob(id);
        return job!=null&&job.getNetworkType()==JobInfo.NETWORK_TYPE_NONE&&state.current(generation(job.getExtras()));
    }
    synchronized boolean scheduled(Context context){
        if(state.running())return true;
        try{
            JobScheduler scheduler=context.getSystemService(JobScheduler.class);
            return scheduler!=null&&pending(scheduler);
        }catch(RuntimeException unavailable){return false;}
    }
    synchronized boolean request(Context context){
        if(state.defer())return true;
        try{
            JobScheduler scheduler=context.getSystemService(JobScheduler.class);
            if(scheduler==null)return false;
            if(pending(scheduler))return true;
            PersistableBundle extras=new PersistableBundle();
            extras.putString(key,UUID.randomUUID().toString());
            JobInfo job=new JobInfo.Builder(id,new ComponentName(context,service))
                .setExtras(extras).setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setMinimumLatency(delay).build();
            return scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS;
        }catch(RuntimeException unavailable){return false;}
    }
    synchronized void finish(JobService owner,JobParameters params,boolean more,boolean error){
        if(!state.owns(params))return;
        boolean follow=state.finish(params,generation(params.getExtras()),more,error);
        // Keep the OS retry if the new persisted wake is refused, or if the
        // process exits between these calls. Never defeat failure backoff.
        owner.jobFinished(params,error||follow);
        if(follow&&!request(owner))state.drained=null;
    }
}
