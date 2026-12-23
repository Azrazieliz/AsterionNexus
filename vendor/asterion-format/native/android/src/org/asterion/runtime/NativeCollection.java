package org.asterion.runtime;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.os.PersistableBundle;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Bounded continuation of an already authorized native collection. This
 * library has no launcher, corpus database, remote worker or authority of its
 * own. An embedding host can reopen its exact native file and grants after
 * Android kills the process; only public work identifiers enter JobScheduler. */
public final class NativeCollection {
    private NativeCollection() {}
    public interface Host {
        Plan collectionPlan(String namespace,String revision,String run) throws IOException;
        /** Reopen exactly the authorized plan, including live original and
         * canonical handoff adapters where granted by the application.
         * The default is the native local-only owner configuration. */
        default NativePackage openCollection(Plan plan,String namespace,String revision,String run)throws Exception{
            return new NativePackage(plan.file,plan.options);
        }
        default void collectionProgress(String run,JSONObject actualState) {}
        default void collectionPending(String run,String reason) {}
    }
    public static final class Plan {
        public final File file;
        public final String options;
        public final int jobId,maximumSteps;
        public final long maximumMillis;
        public final boolean requiresCharging;
        public Plan(File file,String hostOptions,int jobId,int maximumSteps,long maximumMillis,boolean requiresCharging) throws IOException {
            if(file==null||hostOptions==null||jobId<0||maximumSteps<4||maximumSteps>1024||maximumMillis<1||maximumMillis>480000)
                throw new IOException("E_RESOURCE: bounded opening-host collection plan required");
            this.file=file;this.options=hostOptions;this.jobId=jobId;this.maximumSteps=maximumSteps;this.maximumMillis=maximumMillis;this.requiresCharging=requiresCharging;
        }
    }
    public interface Observer { void state(JSONObject actualState); }
    public static final class Slice {
        public final boolean reschedule,complete;
        public final String reason;
        public final JSONObject state;
        Slice(boolean reschedule,boolean complete,String reason,JSONObject state){this.reschedule=reschedule;this.complete=complete;this.reason=reason;this.state=state;}
    }
    public static boolean backgroundAvailable(Context context){return context.getApplicationContext() instanceof Host;}
    static Host host(Context context)throws IOException{
        if(!(context.getApplicationContext() instanceof Host))throw new IOException("E_PERMISSION: the opening application has not supplied restartable native collection grants");
        return (Host)context.getApplicationContext();
    }
    static void identifier(String value)throws IOException{
        if(value==null||!value.matches("[A-Za-z0-9._-]{1,128}"))throw new IOException("E_SCHEMA: native collection work identifier");
    }
    public static JSONObject request(NativePackage file,String revision,String run,String operation,JSONObject fields)throws Exception{
        identifier(run);JSONObject query=fields==null?new JSONObject():new JSONObject(fields.toString());
        query.put("method","nativeCollection").put("operation",operation).put("run",run).put("consumerRevision",revision);
        JSONObject value=new JSONObject(file.request(query.toString()));
        if(!"asterion.native-collection/1".equals(value.optString("protocol"))||!run.equals(value.optString("run"))||
                value.has("producerRevision")&&!revision.equals(value.optString("producerRevision")))throw new IOException("E_INTEGRITY: actual native collection response scope changed");
        return value;
    }
    enum Completion { NONE, APPROVED_SUBSET, POPULATION }
    static Completion completion(JSONObject exactNativeResult){
        if(exactNativeResult==null)return Completion.NONE;
        boolean whole=exactNativeResult.optBoolean("populationComplete"),subset=exactNativeResult.optBoolean("approvedSubsetComplete");
        if(whole==subset)return Completion.NONE; // neither, or a contradictory report
        return whole?Completion.POPULATION:Completion.APPROVED_SUBSET;
    }
    static String completionReason(Completion result){
        if(result==Completion.APPROVED_SUBSET)
            return "The owner-approved roster passed its exact independent and current canonical association checks.";
        return "The current population passed its exact independent and canonical association checks.";
    }
    /** Called only after an actual native start/inspection, never with a
     * generated path, owner key, policy, evidence list or publication grant. */
    public static void schedule(Context context,String namespace,String revision,String run)throws Exception{
        scheduleIfIncomplete(context,namespace,revision,run);
    }
    static boolean scheduleIfIncomplete(Context context,String namespace,String revision,String run)throws Exception{
        identifier(run);Host owner=host(context);Plan plan=owner.collectionPlan(namespace,revision,run);
        if(plan==null)throw new IOException("E_PERMISSION: no background authority for this exact native collection");
        try(NativePackage file=owner.openCollection(plan,namespace,revision,run)){
            JSONObject actual=request(file,revision,run,"inspect",null);
            if(!namespace.equals(actual.optString("producer")))
                throw new IOException("E_AUTHORITY: background collection producer changed");
            if(completion(actual)!=Completion.NONE)return false;
            if(!"active".equals(actual.optString("status")))
                throw new IOException("E_STATE: only this already active, exact-owner collection can continue in the background");
        }
        JobScheduler scheduler=(JobScheduler)context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if(scheduler==null)throw new IOException("E_UNAVAILABLE: Android JobScheduler");
        JobInfo existing=scheduler.getPendingJob(plan.jobId);
        if(existing!=null){PersistableBundle data=existing.getExtras();
            if(!existing.getService().equals(new ComponentName(context,CollectionJobService.class))||!run.equals(data.getString("run"))||
                    !namespace.equals(data.getString("namespace"))||!revision.equals(data.getString("revision")))throw new IOException("E_CONFLICT: the host's Android job ID belongs to different work");
        }
        PersistableBundle extras=new PersistableBundle();extras.putString("run",run);extras.putString("namespace",namespace);extras.putString("revision",revision);
        JobInfo job=new JobInfo.Builder(plan.jobId,new ComponentName(context,CollectionJobService.class)).setExtras(extras)
            .setPersisted(true).setRequiresBatteryNotLow(true).setRequiresCharging(plan.requiresCharging)
            .setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
        if(scheduler.schedule(job)!=JobScheduler.RESULT_SUCCESS)throw new IOException("E_RESOURCE: Android did not admit the collection continuation");
        return true;
    }
    /** One bounded activation. Every original, canonical page, candidate and
     * publication is inspected by the native coordinator, never by UI labels.
     * Recovery scans only active work, not all previously completed identities. */
    public static Slice advance(NativePackage file,String revision,String run,int maximumSteps,long maximumMillis,AtomicBoolean stopped,Observer observer)throws Exception{
        if(maximumSteps<4||maximumSteps>1024||maximumMillis<1||maximumMillis>480000)throw new IOException("E_RESOURCE: bounded collection activation");
        long start=android.os.SystemClock.elapsedRealtime();int calls=0;JSONObject latest=request(file,revision,run,"inspect",null);calls++;observer.state(latest);
        Completion existing=completion(latest);
        if(existing!=Completion.NONE)return new Slice(false,true,completionReason(existing),latest);
        if(!"active".equals(latest.optString("status")))return new Slice(false,false,"The collection is "+latest.optString("status")+".",latest);
        boolean recovered=false,enumerated=latest.optBoolean("enumerated"),drained=false;Object after=JSONObject.NULL;
        while(!stopped.get()&&calls<maximumSteps&&android.os.SystemClock.elapsedRealtime()-start<maximumMillis){
            if(!recovered){
                latest=request(file,revision,run,"retry",new JSONObject().put("after",after).put("limit",16));calls++;observer.state(latest);
                JSONArray rows=latest.optJSONArray("recovery");if(rows!=null)for(int i=0;i<rows.length();i++)if("retry-limit".equals(rows.getJSONObject(i).optString("status")))
                    return new Slice(false,false,"An interrupted item reached the opening host's retry limit; its durable evidence is retained.",latest);
                recovered=latest.optBoolean("complete");after=latest.opt("after");if(after==null)after=JSONObject.NULL;continue;
            }
            if(!enumerated){latest=request(file,revision,run,"enumerate",null);calls++;observer.state(latest);enumerated=latest.optBoolean("enumerated");continue;}
            if(!drained){
                latest=request(file,revision,run,"advance",null);calls++;observer.state(latest);if(latest.optBoolean("advanced"))continue;
                JSONObject counts=latest.optJSONObject("counts");
                if(counts==null)return new Slice(true,false,latest.optString("reason","A stopped native stage awaits authenticated recovery."),latest);
                if(counts.optLong("active")>0)return new Slice(true,false,latest.optString("reason","Active native work awaits recovery or its resource grant."),latest);
                if(counts.optLong("pending")>0)return new Slice(false,false,latest.optString("reason","The remaining work requires an additional granted resource or evidence handoff."),latest);
                drained=true;continue;
            }
            latest=request(file,revision,run,"sweep",null);calls++;observer.state(latest);
            Completion result=completion(latest);
            if(result!=Completion.NONE)return new Slice(false,true,completionReason(result),latest);
            JSONObject sweep=latest.optJSONObject("sweep");if(sweep!=null&&sweep.optBoolean("traversed")&&sweep.optBoolean("current"))
                return new Slice(false,false,"This collection remains incomplete; inspect the actual missing, uncertain, rejected or unavailable entries.",latest);
        }
        return new Slice(!stopped.get(),false,stopped.get()?"Stopped at the last durable native boundary.":"The bounded activation ended; remaining work is preserved.",latest);
    }
}
