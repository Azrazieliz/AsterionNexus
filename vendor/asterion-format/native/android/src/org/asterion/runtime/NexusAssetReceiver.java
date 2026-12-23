package org.asterion.runtime;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Asterion-side implementation of Nexus's existing selected-original v1
 * protocol. This library supplies no launcher, corpus enumeration endpoint,
 * canonical identifier allocator, remote worker, or additional media library.
 *
 * The embedding Application implements Host. Its current configuration is the
 * authority for caller pins, actual wired capabilities and construction grants.
 * A capability is advertised only when a host factory is present. The factory
 * supplies the existing File Creator's actual construction, not a template
 * assembled from the untrusted incoming request. */
public final class NexusAssetReceiver {
    public interface Host { Configuration asterionNexusReceiver(); }
    public interface Factory {
        /** Pure preparation: do not acquire, publish, mutate or open a worker.
         * Called again after interruption to recover the same immutable output.
         * Any source/signing authorities are host-owned, never payload fields. */
        Construction prepare(Context context, Request request) throws Exception;
    }
    public static final class Caller {
        public final String packageName, signer;
        public Caller(String packageName,String signer) {
            if(!packageName.matches(PACKAGE)||!signer.matches(HASH))throw new IllegalArgumentException("Nexus caller pin");
            this.packageName=packageName;this.signer=signer;
        }
    }
    public static final class Capability {
        public final String name, intent;
        public final List<String> mediaTypes;
        public final long maximumBytes, maximumOutputBytes;
        public Capability(String name,String intent,List<String> mediaTypes,long maximumBytes,long maximumOutputBytes) {
            if(!name.matches("[a-z][a-z0-9_.-]{0,79}")||!"asset.import".equals(intent)||
                    mediaTypes.isEmpty()||mediaTypes.size()>40||maximumBytes<=0||maximumBytes>MAX_ASSET||
                    maximumOutputBytes<=0||maximumOutputBytes>MAX_ASSET)throw new IllegalArgumentException("Nexus capability bounds");
            for(String mime:mediaTypes)if(!mime.matches("[a-z0-9.+-]+/([a-z0-9.+-]+|\\*)"))throw new IllegalArgumentException("Nexus media type");
            this.name=name;this.intent=intent;this.mediaTypes=Collections.unmodifiableList(new ArrayList<>(mediaTypes));
            this.maximumBytes=maximumBytes;this.maximumOutputBytes=maximumOutputBytes;
        }
        boolean admits(String mime) {
            for(String candidate:mediaTypes)if(candidate.equals(mime)||candidate.equals(mime.substring(0,mime.indexOf('/')+1)+"*"))return true;
            return false;
        }
    }
    public static final class Configuration {
        public final List<Caller> callers;
        public final List<Capability> capabilities;
        public final Factory factory;
        public final int jobId, maximumRecords, maximumPlanBytes;
        public final long maximumJournalBytes, maximumOperationMillis, outputLeaseMillis;
        /** jobId is reserved by the embedding host among its own Android jobs.
         * The journal contains bounded action/receipt metadata; original media
         * goes directly from the live Nexus descriptor into the native file. */
        public Configuration(List<Caller> callers,List<Capability> capabilities,Factory factory,int jobId,
                int maximumRecords,long maximumJournalBytes,int maximumPlanBytes,long maximumOperationMillis,long outputLeaseMillis) {
            if(factory==null||callers.isEmpty()||callers.size()>32||capabilities.isEmpty()||capabilities.size()>40||jobId<0||
                    maximumRecords<1||maximumJournalBytes<131072||maximumPlanBytes<4096||maximumPlanBytes>4*1024*1024||
                    maximumOperationMillis<1000||maximumOperationMillis>9*60*1000||outputLeaseMillis<1000||outputLeaseMillis>7*24*60*60*1000L)
                throw new IllegalArgumentException("Nexus receiver host limits");
            TreeSet<String> unique=new TreeSet<>();for(Capability capability:capabilities)
                if(!unique.add(capability.name))throw new IllegalArgumentException("Duplicate Nexus capability");
            unique.clear();for(Caller caller:callers)if(!unique.add(caller.packageName))throw new IllegalArgumentException("Duplicate Nexus caller");
            this.callers=Collections.unmodifiableList(new ArrayList<>(callers));this.capabilities=Collections.unmodifiableList(new ArrayList<>(capabilities));
            this.factory=factory;this.jobId=jobId;this.maximumRecords=maximumRecords;this.maximumJournalBytes=maximumJournalBytes;
            this.maximumPlanBytes=maximumPlanBytes;this.maximumOperationMillis=maximumOperationMillis;this.outputLeaseMillis=outputLeaseMillis;
        }
        Caller caller(String pkg) throws IOException {for(Caller caller:callers)if(caller.packageName.equals(pkg))return caller;throw failure("E_AUTHORITY");}
        Capability capability(String name) throws IOException {for(Capability capability:capabilities)if(capability.name.equals(name))return capability;throw failure("E_UNSUPPORTED");}
    }
    public static final class Construction {
        public final File runtimeFile;
        public final String hostOptionsJson,nativeRequestJson,evidenceObject;
        public Construction(File runtimeFile,String hostOptionsJson,String nativeRequestJson,String evidenceObject) {
            this.runtimeFile=runtimeFile;this.hostOptionsJson=hostOptionsJson;this.nativeRequestJson=nativeRequestJson;this.evidenceObject=evidenceObject;
        }
    }
    public static final class Request {
        public final String id,callerPackage,callerSigner,capability,sha256,mime,uri,payload;
        public final long bytes,expiresAt;
        private Request(String id,Caller caller,String capability,String sha256,String mime,String uri,long bytes,long expiresAt,String payload) {
            this.id=id;callerPackage=caller.packageName;callerSigner=caller.signer;this.capability=capability;this.sha256=sha256;
            this.mime=mime;this.uri=uri;this.bytes=bytes;this.expiresAt=expiresAt;this.payload=payload;
        }
        static Request parse(String payload,Caller caller,String action,String requestId,long now,boolean requireLive) throws Exception {
            require(payload!=null&&payload.getBytes(StandardCharsets.UTF_8).length<=4096,"E_LIMIT");
            JSONObject body=boundedAction(payload);
            exactKeys(body,"contract_version","request_id","caller","target_capability","owner_approval_scope","expires_at","idempotency_key","asset_refs","parameters","trace_id");
            String id=body.getString("request_id");require(id.matches(UUID)&&id.equals(requestId)&&
                "asterion.asset-action.v1".equals(body.getString("contract_version"))&&
                (caller.packageName+":"+caller.signer).equals(body.getString("caller"))&&action.equals(body.getString("target_capability"))&&
                id.equals(body.getString("owner_approval_scope"))&&id.equals(body.getString("trace_id"))&&id.equals(body.getString("idempotency_key")),"E_AUTHORITY");
            long expiry=Instant.parse(body.getString("expires_at")).toEpochMilli();
            require(expiry>0&&(!requireLive||(expiry>now&&expiry-now<=11*60*1000)),"E_EXPIRED");
            JSONArray refs=body.getJSONArray("asset_refs");require(refs.length()==1,"E_TYPE");JSONObject ref=refs.getJSONObject(0);
            exactKeys(ref,"nexus_id","content_sha256","source_kind","location_ref","media_kind");
            String sha=ref.getString("content_sha256"),mime=ref.getString("media_kind"),uri=ref.getString("location_ref");
            require(sha.matches(HASH)&&sha.equals(ref.getString("nexus_id"))&&"NEXUS".equals(ref.getString("source_kind"))&&
                mime.matches("[a-z0-9.+-]+/[a-z0-9.+-]+")&&uri.equals("content://"+caller.packageName+".library/grant/"+id),"E_EVIDENCE");
            JSONObject parameters=body.getJSONObject("parameters");exactKeys(parameters,"byte_length");Object rawExtent=parameters.get("byte_length");
            require(rawExtent instanceof Number,"E_TYPE");long bytes=parameters.getLong("byte_length");require(((Number)rawExtent).doubleValue()==(double)bytes,"E_TYPE");
            require(bytes>0&&bytes<=MAX_ASSET,"E_LIMIT");
            return new Request(id,caller,action,sha,mime,uri,bytes,expiry,canonical(body));
        }
    }

    /** The embedding APK can move the native asset endpoint away from an
     * existing Control endpoint. Resolve only this exact declared provider,
     * never another application's provider or a caller-supplied URI. Standalone
     * hosts keep their established default .asterion.bridge authority. */
    static String outputAuthority(Context context)throws IOException {
        try {
            android.content.pm.ProviderInfo provider=context.getPackageManager().getProviderInfo(
                new ComponentName(context,NexusAssetProvider.class),0);
            String base=context.getPackageName();
            require(base.equals(provider.packageName)&&NexusAssetProvider.class.getName().equals(provider.name)&&
                ( (base+".asterion.bridge").equals(provider.authority)||(base+".asterion.asset").equals(provider.authority) ),
                "E_AUTHORITY");
            return provider.authority;
        }catch(android.content.pm.PackageManager.NameNotFoundException failure){throw failure("E_AUTHORITY");}
    }
    static final String HASH="[0-9a-f]{64}",UUID="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    static final String PACKAGE="[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+";
    static final long MAX_ASSET=128L*1024*1024*1024;
    private static NexusAssetReceiver instance;
    private final Context context;
    private final Journal journal;
    private final AtomicBoolean draining=new AtomicBoolean();
    private final Map<String,Active> active=new HashMap<>();
    private final ScheduledExecutorService monitor=Executors.newSingleThreadScheduledExecutor();
    private NexusAssetReceiver(Context context) {this.context=context.getApplicationContext();journal=new Journal(this.context);}
    static synchronized NexusAssetReceiver get(Context context) {if(instance==null)instance=new NexusAssetReceiver(context);return instance;}
    /** Existing hosts may call this after their owner configuration is ready,
     * including after Android force-stop. It only resumes previously authorized
     * journal entries; it does not enumerate or acquire a new Nexus selection. */
    public static void resumePending(Context context) throws IOException {
        try{NexusAssetReceiver receiver=get(context);receiver.configuration();if(receiver.journal.next()!=null)receiver.schedule();}
        catch(IOException error){throw error;}catch(Exception error){throw failure(errorCode(error));}
    }
    private Configuration configuration() throws IOException {
        Context application=context.getApplicationContext();require(application instanceof Host,"E_UNAVAILABLE");
        Configuration config=((Host)application).asterionNexusReceiver();require(config!=null,"E_UNAVAILABLE");return config;
    }
    Caller authenticate(int uid) throws Exception {
        String[] packages=context.getPackageManager().getPackagesForUid(uid);require(packages!=null&&packages.length==1,"E_AUTHORITY");
        Caller caller=configuration().caller(packages[0]);require(caller.signer.equals(NexusOriginalImport.signer(context,caller.packageName)),"E_AUTHORITY");return caller;
    }
    private Capability authorize(Request request) throws Exception {
        Configuration config=configuration();Caller caller=config.caller(request.callerPackage);
        require(caller.signer.equals(request.callerSigner)&&caller.signer.equals(NexusOriginalImport.signer(context,caller.packageName)),"E_AUTHORITY");
        Capability capability=config.capability(request.capability);require(capability.admits(request.mime)&&request.bytes<=capability.maximumBytes,"E_PERMISSION");return capability;
    }
    JSONObject capabilities(Caller caller) throws Exception {
        configuration().caller(caller.packageName);JSONArray actions=new JSONArray();
        for(Capability capability:configuration().capabilities)actions.put(new JSONObject().put("name",capability.name).put("intent",capability.intent)
            .put("contract_version","asterion.asset-action.v1").put("read_only_uri_grant",true)
            .put("media_types",new JSONArray(capability.mediaTypes)).put("max_bytes",capability.maximumBytes));
        JSONObject result=new JSONObject().put("ok",true).put("pack_version",1).put("actions",actions);
        require(result.toString().getBytes(StandardCharsets.UTF_8).length<=8192,"E_LIMIT");return result;
    }
    JSONObject invoke(Caller caller,String action,String requestId,String payload) throws Exception {
        Request request=Request.parse(payload,caller,action,requestId,System.currentTimeMillis(),true);authorize(request);
        Row row=journal.admit(request,configuration());
        if(row.pending())schedule();return reply(row);
    }
    JSONObject status(Caller caller,String id) throws Exception {
        Row row=owned(caller,id);if(row.pending())schedule();return reply(row);
    }
    JSONObject cancel(Caller caller,String id) throws Exception {
        Row row=owned(caller,id);
        if(row.pending()) {
            journal.cancel(id,configuration());synchronized(active){Active operation=active.get(id);if(operation!=null)operation.cancel();}
            row=journal.get(id);if(row.pending())schedule();
        }
        return reply(row);
    }
    private Row owned(Caller caller,String id) throws Exception {
        require(id!=null&&id.matches(UUID),"E_TYPE");Row row=journal.get(id);require(row!=null,"E_UNAVAILABLE");
        require(caller.packageName.equals(row.caller)&&caller.signer.equals(row.signer),"E_AUTHORITY");return row;
    }
    private void schedule() throws Exception {
        JobScheduler scheduler=(JobScheduler)context.getSystemService(Context.JOB_SCHEDULER_SERVICE);require(scheduler!=null,"E_UNAVAILABLE");
        // Replacing an already running job would interrupt the operation that
        // a status poll is trying to observe.
        JobInfo existing=scheduler.getPendingJob(configuration().jobId);
        if(existing!=null){require(existing.getService().equals(new ComponentName(context,NexusAssetJobService.class)),"E_CONFLICT");return;}
        JobInfo job=new JobInfo.Builder(configuration().jobId,new ComponentName(context,NexusAssetJobService.class))
            .setPersisted(true).setMinimumLatency(1).setOverrideDeadline(1000).setBackoffCriteria(10000,JobInfo.BACKOFF_POLICY_LINEAR).build();
        require(scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS,"E_UNAVAILABLE");
    }
    private JSONObject reply(Row row) throws Exception {
        if("VERIFIED".equals(row.state))return new JSONObject(row.result);
        if("CANCELLED".equals(row.state))return new JSONObject().put("status","cancelled").put("request_id",row.id);
        if(row.cancel&&row.pending())return new JSONObject().put("status","cancel_requested").put("request_id",row.id);
        String state=("PREPARING".equals(row.state)||"RECOVER".equals(row.state))?"RUNNING":row.state;
        JSONObject result=resultBase(row.id,state);
        if(row.error!=null)result.put("error",new JSONObject().put("code",row.error).put("detail","The selected original operation did not complete; no uncertain write was replayed."));
        return result;
    }
    private JSONObject resultBase(String id,String state) throws Exception {
        return new JSONObject().put("contract_version","asterion.asset-result.v1").put("request_id",id).put("trace_id",id)
            .put("state",state).put("observed_at",Instant.now().toString()).put("source_application",context.getPackageName());
    }

    /** Android's system worker owns liveness. A stopped process resumes queued
     * work or verifies an already-started output; it never repeats an uncertain
     * native construction. Return true only if durable work remains pending. */
    boolean drain(AtomicBoolean stopped) {
        if(!draining.compareAndSet(false,true))return true;
        try {
            long deadline=System.currentTimeMillis()+9*60*1000;
            while(!stopped.get()&&System.currentTimeMillis()<deadline) {Row row=journal.next();if(row==null)return false;process(row,stopped);}
            return journal.next()!=null;
        } catch(Exception error){return true;} finally{draining.set(false);}
    }
    void stop() {synchronized(active){for(Active operation:active.values())operation.stop();}}
    private static final class Active {
        final AtomicBoolean interrupted=new AtomicBoolean();final AtomicReference<NativePackage> runtime=new AtomicReference<>();
        final AtomicBoolean stopped;
        Active(AtomicBoolean stopped){this.stopped=stopped;}
        void cancel(){interrupted.set(true);NativePackage file=runtime.get();if(file!=null)file.cancel();}
        void stop(){cancel();}
        void check() throws IOException {require(!interrupted.get()&&!stopped.get()&&!Thread.currentThread().isInterrupted(),"E_CANCELLED");}
    }
    private void process(Row row,AtomicBoolean stopped) throws Exception {
        Configuration config=configuration();Request request=Request.parse(row.payload,new Caller(row.caller,row.signer),row.capability(),row.id,0,false);
        Active operation=new Active(stopped);synchronized(active){active.put(row.id,operation);}
        boolean started=row.plan!=null;ScheduledFuture<?> watchdog=null;
        try {
            Capability capability=authorize(request);
            if(journal.get(row.id).cancel&&!started){journal.finish(row.id,"CANCELLED",null,null,null,config);return;}
            if(!started){require(request.expiresAt>System.currentTimeMillis(),"E_EXPIRED");journal.state(row.id,"PREPARING",config);}
            Construction construction=config.factory.prepare(context,request);Plan plan=new Plan(construction,config,capability,request);
            if(started)require(row.plan.equals(plan.binding.toString()),"E_STALE");
            else {
                operation.check();require(!plan.output.exists(),"E_CONFLICT");
                journal.begin(row.id,plan.binding.toString(),config);started=true;
            }
            final long deadline=System.currentTimeMillis()+config.maximumOperationMillis;
            final boolean recovering=row.plan!=null;
            final AtomicBoolean acquiring=new AtomicBoolean(!recovering);
            watchdog=monitor.scheduleAtFixedRate(()->{
                try {authorize(request);require(System.currentTimeMillis()<deadline&&(!acquiring.get()||System.currentTimeMillis()<request.expiresAt),"E_EXPIRED");}
                catch(Exception denied){operation.cancel();}
            },0,500,TimeUnit.MILLISECONDS);
            if(!recovering){
                operation.check();require(!journal.get(row.id).cancel,"E_CANCELLED");
                try(NativePackage runtime=new NativePackage(construction.runtimeFile,construction.hostOptionsJson)) {
                    operation.runtime.set(runtime);operation.check();
                    // This is the existing real bounded descriptor acquisition
                    // and signed native construction, not an external adapter.
                    String returned=runtime.requestNexusOriginal(context,construction.nativeRequestJson,request.callerPackage,
                        request.callerSigner,request.capability,request.payload,construction.evidenceObject);
                    require(returned.getBytes(StandardCharsets.UTF_8).length<=config.maximumPlanBytes,"E_LIMIT");
                    JSONObject nativeResult=new JSONObject(returned);
                    require(plan.namespace.equals(nativeResult.getString("namespace"))&&nativeResult.getBoolean("nativeProfileValid")&&
                        nativeResult.getBoolean("closureVerified"),"E_INTEGRITY");
                    acquiring.set(false);
                } finally{operation.runtime.set(null);}
            }
            // Restart recovery requires the actual output and its original
            // signed request/source evidence. Absence does not authorize replay.
            if(!plan.output.isFile()){journal.finish(row.id,"OUTCOME_UNKNOWN",null,null,"E_INTERRUPTED",config);return;}
            JSONObject proof=verify(plan,request,capability,operation);
            long leaseExpiry=System.currentTimeMillis()+config.outputLeaseMillis;proof.put("expiresAt",leaseExpiry);
            Uri uri=Uri.parse("content://"+outputAuthority(context)+"/output/"+row.id);
            JSONObject reference=new JSONObject().put("nexus_id",proof.getString("sha256")).put("content_sha256",proof.getString("sha256"))
                .put("source_kind","EXTERNAL_PARTNER").put("location_ref",uri.toString()).put("media_kind","application/x-asterion")
                .put("version_id",proof.getString("revision"));
            JSONObject result=resultBase(row.id,"VERIFIED").put("output_asset_refs",new JSONArray().put(reference))
                .put("output_receipt_ids",new JSONArray().put("sha256:"+digest(canonical(proof))));
            // VERIFIED certifies this original's byte/provenance transfer and
            // this native file's inspected bytes. It never certifies training,
            // canonical classifications, general competence or quality release.
            journal.finish(row.id,"VERIFIED",result.toString(),proof.toString(),null,config);
            context.grantUriPermission(request.callerPackage,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch(Exception error) {
            Row current=journal.get(row.id);if(current!=null&&"VERIFIED".equals(current.state))return;
            String state=started?"OUTCOME_UNKNOWN":"FAILED";
            if(current!=null&&current.cancel&&!started)state="CANCELLED";
            else if(stopped.get())state=started?"RECOVER":"RECEIVED";
            journal.finish(row.id,state,null,null,errorCode(error),config);
        } finally {
            if(watchdog!=null)watchdog.cancel(false);NativePackage runtime=operation.runtime.getAndSet(null);if(runtime!=null)runtime.close();
            synchronized(active){active.remove(row.id);}
        }
    }
    private static final class Plan {
        final File output;final String namespace,profile,evidenceObject,inspectionOptions;final JSONObject binding;
        Plan(Construction construction,Configuration config,Capability capability,Request request) throws Exception {
            require(construction!=null&&construction.runtimeFile!=null&&construction.hostOptionsJson!=null&&construction.nativeRequestJson!=null,"E_TYPE");
            require(construction.hostOptionsJson.getBytes(StandardCharsets.UTF_8).length<=config.maximumPlanBytes&&
                construction.nativeRequestJson.getBytes(StandardCharsets.UTF_8).length<=config.maximumPlanBytes,"E_LIMIT");
            JSONObject options=new JSONObject(construction.hostOptionsJson),nativeRequest=new JSONObject(construction.nativeRequestJson);
            require(options.optBoolean("edit")&&nativeRequest.getBoolean("edit")&&nativeRequest.getBoolean("construct")&&
                !nativeRequest.has("nexusOriginals"),"E_PERMISSION");
            String method=nativeRequest.getString("method");require("nativeConstruct".equals(method)||"nativeStageCandidate".equals(method),"E_PERMISSION");
            if("nativeConstruct".equals(method))require(!nativeRequest.has("expectedRevision"),"E_PERMISSION");
            namespace=nativeRequest.getString("namespace");profile=nativeRequest.getString("profile");evidenceObject=construction.evidenceObject;
            require(namespace.matches(UUID)&&evidenceObject!=null&&evidenceObject.startsWith(namespace+":"),"E_AUTHORITY");
            output=new File(nativeRequest.getString("nativeStageCandidate".equals(method)?"stagingPath":"path")).getCanonicalFile();
            require(output.isAbsolute()&&!output.equals(construction.runtimeFile.getCanonicalFile()),"E_PATH");
            // Native host budgets must be explicit and remain owned by the host.
            JSONObject budget=options.getJSONObject("budget");for(String name:new String[]{"work","read_bytes","output_bytes","memory_bytes","depth","branches"})
                require(budget.getLong(name)>0,"E_RESOURCE_EXHAUSTED");
            require(budget.getLong("read_bytes")>request.bytes,"E_RESOURCE_EXHAUSTED");
            long planBytes=(long)construction.hostOptionsJson.getBytes(StandardCharsets.UTF_8).length+construction.nativeRequestJson.getBytes(StandardCharsets.UTF_8).length;
            require(planBytes<=budget.getLong("memory_bytes")/64,"E_RESOURCE_EXHAUSTED");
            JSONObject inspect=new JSONObject().put("trustedKeys",nativeRequest.getJSONObject("trustedKeys")).put("budget",budget);
            for(String name:new String[]{"revokedKeys","minimumEpochs"})if(nativeRequest.has(name))inspect.put(name,nativeRequest.get(name));
            inspectionOptions=inspect.toString();
            binding=new JSONObject().put("namespace",namespace).put("profile",profile).put("evidenceObject",evidenceObject).put("output",output.getCanonicalPath())
                .put("planDigest",digest(canonical(new JSONObject().put("runtime",construction.runtimeFile.getCanonicalPath()).put("options",options)
                    .put("construction",nativeRequest).put("evidenceObject",evidenceObject))));
            // Only this binding is persisted. Host signing paths and construction
            // records remain in transient trusted memory and never cross Binder.
        }
    }
    private JSONObject verify(Plan plan,Request request,Capability capability,Active operation) throws Exception {
        operation.check();StructStat before=Os.lstat(plan.output.getCanonicalPath());
        require(OsConstants.S_ISREG(before.st_mode)&&before.st_size>0&&before.st_size<=capability.maximumOutputBytes,"E_LIMIT");
        JSONObject proof;
        try(NativePackage inspected=new NativePackage(plan.output,plan.inspectionOptions)) {
            operation.runtime.set(inspected);operation.check();
            proof=new JSONObject(inspected.request(new JSONObject().put("method","nativeNexusReceipt").put("id",plan.evidenceObject)
                .put("sourceSha256",request.sha256).put("sourceBytes",request.bytes).put("requestId",request.id).put("mime",request.mime)
                .put("callerPackage",request.callerPackage).put("callerSigner",request.callerSigner).put("maximumFileBytes",capability.maximumOutputBytes).toString()));
            require(plan.namespace.equals(proof.getString("namespace"))&&plan.profile.equals(proof.getString("profile"))&&
                request.id.equals(proof.getString("requestId"))&&request.sha256.equals(proof.getString("sourceSha256"))&&
                request.bytes==proof.getLong("sourceBytes")&&plan.evidenceObject.equals(proof.getString("evidenceObject")),"E_INTEGRITY");
        }finally{operation.runtime.set(null);}
        StructStat after=Os.lstat(plan.output.getCanonicalPath());require(proof.getLong("bytes")==before.st_size&&sameFile(before,after),"E_STALE");
        return proof.put("path",plan.output.getCanonicalPath()).put("device",after.st_dev).put("inode",after.st_ino).put("mtime",after.st_mtime).put("ctime",after.st_ctime);
    }
    static boolean sameFile(StructStat left,StructStat right) {return left.st_dev==right.st_dev&&left.st_ino==right.st_ino&&left.st_size==right.st_size&&left.st_mtime==right.st_mtime&&left.st_ctime==right.st_ctime;}
    JSONObject output(Caller caller,String id) throws Exception {
        Row row=owned(caller,id);require("VERIFIED".equals(row.state)&&row.output!=null,"E_UNAVAILABLE");JSONObject output=new JSONObject(row.output);
        authorize(Request.parse(row.payload,caller,row.capability(),row.id,0,false));
        require(System.currentTimeMillis()<output.getLong("expiresAt"),"E_EXPIRED");return output;
    }
    ParcelFileDescriptor openOutput(Caller caller,String id) throws Exception {
        JSONObject output=output(caller,id);File file=new File(output.getString("path"));
        require(file.getCanonicalPath().equals(file.getAbsolutePath()),"E_PATH");
        ParcelFileDescriptor descriptor=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);boolean valid=false;
        try {StructStat stat=Os.fstat(descriptor.getFileDescriptor());require(OsConstants.S_ISREG(stat.st_mode)&&stat.st_dev==output.getLong("device")&&
            stat.st_ino==output.getLong("inode")&&stat.st_size==output.getLong("bytes")&&stat.st_mtime==output.getLong("mtime")&&stat.st_ctime==output.getLong("ctime"),"E_STALE");
            valid=true;return descriptor;}finally{if(!valid)descriptor.close();}
    }

    static final class Row {
        final String id,digest,caller,signer,payload,state,plan,result,output,error;final boolean cancel;
        Row(Cursor row){id=row.getString(0);digest=row.getString(1);caller=row.getString(2);signer=row.getString(3);payload=row.getString(4);state=row.getString(5);
            cancel=row.getInt(6)!=0;plan=row.getString(7);result=row.getString(8);output=row.getString(9);error=row.getString(10);}
        boolean pending(){return "RECEIVED".equals(state)||"PREPARING".equals(state)||"RUNNING".equals(state)||"RECOVER".equals(state);}
        String capability() throws Exception {return new JSONObject(payload).getString("target_capability");}
    }
    private static final class Journal extends SQLiteOpenHelper {
        static final String[] COLUMNS={"id","digest","caller","signer","payload","state","cancel","plan","result","output","error"};
        final File file;
        Journal(Context context){super(context,"asterion-nexus-receiver-v1.sqlite",null,1);file=context.getDatabasePath("asterion-nexus-receiver-v1.sqlite");}
        @Override public void onConfigure(SQLiteDatabase db){db.disableWriteAheadLogging();db.execSQL("PRAGMA synchronous=FULL");db.execSQL("PRAGMA cache_size=-512");}
        @Override public void onCreate(SQLiteDatabase db){db.execSQL("CREATE TABLE actions(id TEXT PRIMARY KEY,digest TEXT NOT NULL,caller TEXT NOT NULL,signer TEXT NOT NULL,payload TEXT NOT NULL,state TEXT NOT NULL,cancel INTEGER NOT NULL DEFAULT 0,plan TEXT,result TEXT,output TEXT,error TEXT,updated INTEGER NOT NULL)");db.execSQL("CREATE INDEX action_state ON actions(state,updated)");}
        @Override public void onUpgrade(SQLiteDatabase db,int before,int after){throw new IllegalStateException("Unsupported Nexus receiver journal revision");}
        private void space(Configuration config) throws IOException {
            // Reserve rollback pages as well as the database and next bounded
            // row. No silent receipt eviction or weakened idempotence on full.
            long maximum=(config.maximumJournalBytes-65536)/3;
            require(file.length()<=maximum,"E_RESOURCE_EXHAUSTED");
            // SQLite enforces this during the write as well as our reservation
            // before it; a page split cannot silently overrun the host grant.
            long actual=getWritableDatabase().setMaximumSize(maximum);
            require(actual<=maximum+4096&&actual*3+53248<=config.maximumJournalBytes,"E_RESOURCE_EXHAUSTED");
        }
        synchronized Row get(String id){try(Cursor cursor=getReadableDatabase().query("actions",COLUMNS,"id=?",new String[]{id},null,null,null,"1")){return cursor.moveToFirst()?new Row(cursor):null;}}
        synchronized Row next(){try(Cursor cursor=getReadableDatabase().query("actions",COLUMNS,"state IN ('RECEIVED','PREPARING','RUNNING','RECOVER')",null,null,null,"updated,id","1")){return cursor.moveToFirst()?new Row(cursor):null;}}
        synchronized Row admit(Request request,Configuration config) throws Exception {
            SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
            try {Row prior=get(request.id);String fingerprint=digest(request.payload);
                if(prior!=null){require(prior.digest.equals(fingerprint)&&prior.caller.equals(request.callerPackage)&&prior.signer.equals(request.callerSigner),"E_CONFLICT");db.setTransactionSuccessful();return prior;}
                space(config);try(Cursor count=db.rawQuery("SELECT count(*) FROM actions",null)){require(count.moveToFirst()&&count.getLong(0)<config.maximumRecords,"E_RESOURCE_EXHAUSTED");}
                ContentValues row=new ContentValues();row.put("id",request.id);row.put("digest",fingerprint);row.put("caller",request.callerPackage);row.put("signer",request.callerSigner);
                row.put("payload",request.payload);row.put("state","RECEIVED");row.put("updated",System.currentTimeMillis());db.insertOrThrow("actions",null,row);db.setTransactionSuccessful();
            }finally{db.endTransaction();}return get(request.id);
        }
        synchronized void state(String id,String state,Configuration config) throws Exception {ContentValues values=new ContentValues();values.put("state",state);update(id,values,config);}
        synchronized void begin(String id,String plan,Configuration config) throws Exception {require(plan.getBytes(StandardCharsets.UTF_8).length<=8192,"E_LIMIT");Row row=get(id);require(row!=null&&!row.cancel&&row.plan==null,"E_CANCELLED");ContentValues values=new ContentValues();values.put("plan",plan);values.put("state","RUNNING");update(id,values,config);}
        synchronized void cancel(String id,Configuration config) throws Exception {Row row=get(id);ContentValues values=new ContentValues();values.put("cancel",1);if(row!=null&&row.plan==null)values.put("state","CANCELLED");update(id,values,config);}
        synchronized void finish(String id,String state,String result,String output,String error,Configuration config) throws Exception {
            require((result==null||result.getBytes(StandardCharsets.UTF_8).length<=8192)&&(output==null||output.getBytes(StandardCharsets.UTF_8).length<=8192),"E_LIMIT");
            ContentValues values=new ContentValues();values.put("state",state);values.put("result",result);values.put("output",output);values.put("error",error);update(id,values,config);
        }
        private void update(String id,ContentValues values,Configuration config) throws Exception {space(config);values.put("updated",System.currentTimeMillis());require(getWritableDatabase().update("actions",values,"id=?",new String[]{id})==1,"E_STALE");}
    }
    static void exactKeys(JSONObject object,String...names) throws Exception {
        TreeSet<String> allowed=new TreeSet<>();Collections.addAll(allowed,names);
        for(java.util.Iterator<String> keys=object.keys();keys.hasNext();)require(allowed.contains(keys.next()),"E_TYPE");
    }
    private static JSONObject boundedAction(String text) throws Exception {
        int depth=0;boolean quoted=false,escaped=false;
        for(int i=0;i<text.length();i++){
            char character=text.charAt(i);
            if(quoted){if(escaped)escaped=false;else if(character=='\\')escaped=true;else if(character=='"')quoted=false;}
            else if(character=='"')quoted=true;
            else if(character=='{'||character=='['){depth++;require(depth<=32,"E_LIMIT");}
            else if(character=='}'||character==']'){depth--;require(depth>=0,"E_TYPE");}
        }
        require(depth==0&&!quoted,"E_TYPE");return new JSONObject(text);
    }
    static String canonical(Object value) throws Exception {
        return canonical(value,0);
    }
    private static String canonical(Object value,int depth) throws Exception {
        require(depth<=128,"E_LIMIT");
        if(value instanceof JSONObject){JSONObject object=(JSONObject)value;TreeSet<String> keys=new TreeSet<>();for(java.util.Iterator<String> it=object.keys();it.hasNext();)keys.add(it.next());
            StringBuilder result=new StringBuilder("{");for(String key:keys){if(result.length()>1)result.append(',');result.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key),depth+1));}return result.append('}').toString();}
        if(value instanceof JSONArray){JSONArray array=(JSONArray)value;StringBuilder result=new StringBuilder("[");for(int i=0;i<array.length();i++){if(i>0)result.append(',');result.append(canonical(array.get(i),depth+1));}return result.append(']').toString();}
        if(value==null||value==JSONObject.NULL)return "null";if(value instanceof String)return JSONObject.quote((String)value);
        if(value instanceof Number)return JSONObject.numberToString((Number)value);if(value instanceof Boolean)return value.toString();throw failure("E_TYPE");
    }
    static String digest(String value) throws Exception {return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
    static String hex(byte[] bytes){char[] alphabet="0123456789abcdef".toCharArray(),out=new char[bytes.length*2];for(int i=0;i<bytes.length;i++){out[i*2]=alphabet[(bytes[i]&255)>>>4];out[i*2+1]=alphabet[bytes[i]&15];}return new String(out);}
    static void require(boolean valid,String code) throws IOException {if(!valid)throw failure(code);}
    static IOException failure(String code){return new IOException(code+": Nexus selected-original boundary");}
    static String errorCode(Exception error){String message=error.getMessage();if(message!=null&&message.matches("E_[A-Z_]+:.*"))return message.substring(0,message.indexOf(':'));return "E_UNAVAILABLE";}
}
