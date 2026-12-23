package org.asterion.runtime;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Debug;
import android.os.PowerManager;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.security.MessageDigest;
import java.util.List;

/** Future device qualification, authored but never executed in the code-only
 * phase. Runs real authorized native requests, original-source streaming and
 * actual Android decode. It writes observations, not acceptance assertions.
 * Numerical qualification signatures belong to an independent host evaluator.
 */
public final class PhonePerformanceQualification {
    public static final class Original {
        public final String assetId,revision,sha256,mime;public final Uri original;
        public final long maximumBytes,maximumPixels;
        public Original(String assetId,String revision,String sha256,String mime,Uri original,long maximumBytes,long maximumPixels){
            this.assetId=assetId;this.revision=revision;this.sha256=sha256;this.mime=mime;this.original=original;this.maximumBytes=maximumBytes;this.maximumPixels=maximumPixels;
        }
    }
    public static final class Case {
        public final String identity,phase;public final JSONObject request,convergence;public final long units;
        /** phase is forward, backward, update, acquisition, or complete-pipeline. */
        public Case(String identity,String phase,JSONObject request,long units){this(identity,phase,request,units,null);}
        /** A convergence target supplies maximumLoss, minimumSteps,
         * minimumSamples and consecutiveObservations. It does not assert that
         * a numerical loss establishes artistic or analytical competence. */
        public Case(String identity,String phase,JSONObject request,long units,JSONObject convergence){this.identity=identity;this.phase=phase;this.request=request;this.units=units;this.convergence=convergence;}
    }
    private static final class Progress {JSONObject request;long lastStep=-1,samples=-1,qualifying=0;boolean complete=false,converged=false;double bestLoss=Double.POSITIVE_INFINITY;}
    /** A separately governed probe derives quality/invariants from actual output
     * bytes/state. Returning a descriptive "passed" field is not a signature. */
    public interface IndependentProbe {
        JSONObject inspect(Case operation,JSONObject actualResult)throws Exception;
    }
    private static void write(Writer output,JSONObject row)throws Exception{output.write(row.toString());output.write('\n');output.flush();}
    private static JSONObject state(Context context)throws Exception{
        ActivityManager.MemoryInfo memory=new ActivityManager.MemoryInfo();((ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(memory);
        JSONObject state=new JSONObject().put("elapsedRealtimeNanoseconds",SystemClock.elapsedRealtimeNanos()).put("availableBytes",memory.availMem)
            .put("totalBytes",memory.totalMem).put("lowMemory",memory.lowMemory).put("nativeHeapAllocatedBytes",Debug.getNativeHeapAllocatedSize())
            .put("processPssKilobytes",Debug.getPss());
        if(android.os.Build.VERSION.SDK_INT>=29){PowerManager power=(PowerManager)context.getSystemService(Context.POWER_SERVICE);state.put("thermalStatus",power.getCurrentThermalStatus());
            if(android.os.Build.VERSION.SDK_INT>=30){float headroom=power.getThermalHeadroom(0);state.put("thermalHeadroom",Float.isFinite(headroom)?headroom:JSONObject.NULL);}}
        return state;
    }
    private static JSONObject source(Context context,Original original)throws Exception{
        if(original.original==null||!"content".equals(original.original.getScheme())||original.maximumBytes<=0||original.maximumBytes>Integer.MAX_VALUE||original.maximumPixels<=0)
            throw new IOException("E_PERMISSION: bounded actual granted Nexus original required");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");long start=SystemClock.elapsedRealtimeNanos();byte[] raw;
        try(InputStream input=context.getContentResolver().openInputStream(original.original);ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            if(input==null)throw new IOException("E_UNAVAILABLE: actual original stream");byte[] block=new byte[65536];int count;long total=0;
            while((count=input.read(block))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("E_CANCELLED: source qualification");if(count==0)continue;
                if(total>original.maximumBytes-count)throw new IOException("E_RESOURCE_EXHAUSTED: original probe byte grant");digest.update(block,0,count);bytes.write(block,0,count);total+=count;}raw=bytes.toByteArray();}
        long stream=SystemClock.elapsedRealtimeNanos()-start;StringBuilder hash=new StringBuilder();for(byte value:digest.digest())hash.append(String.format(java.util.Locale.ROOT,"%02x",value&255));
        if(!hash.toString().equals(original.sha256))throw new IOException("E_INTEGRITY: original changed during qualification");
        JSONObject result=new JSONObject().put("kind","original-stream").put("assetId",original.assetId).put("revision",original.revision).put("sha256",hash.toString())
            .put("originalBytes",raw.length).put("streamNanoseconds",stream).put("mediaDuplicatedPersistently",false);
        if(original.mime.startsWith("image/")){
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(raw,0,raw.length,bounds);
            if(bounds.outWidth<=0||bounds.outHeight<=0||(long)bounds.outWidth*bounds.outHeight>original.maximumPixels)throw new IOException("E_RESOURCE_EXHAUSTED: decoded source image extent");
            BitmapFactory.Options options=new BitmapFactory.Options();options.inScaled=false;options.inPreferredConfig=Bitmap.Config.ARGB_8888;
            start=SystemClock.elapsedRealtimeNanos();Bitmap bitmap=BitmapFactory.decodeByteArray(raw,0,raw.length,options);long decode=SystemClock.elapsedRealtimeNanos()-start;
            if(bitmap==null)throw new IOException("E_MEDIA: actual source decode failed");try{result.put("androidDecodeNanoseconds",decode).put("decodedWidth",bitmap.getWidth()).put("decodedHeight",bitmap.getHeight()).put("decodedAllocationBytes",bitmap.getAllocationByteCount());}finally{bitmap.recycle();}
        }else result.put("androidDecodeNanoseconds",JSONObject.NULL).put("decodeScope","use the native media acquisition case for this format");
        return result;
    }
    /** The caller grants the duration, invocation count and output file. The
     * run never estimates training duration from an inference result. Original
     * probes and all complete-pipeline cases are repeated across the sustained
     * interval, exposing thermal, storage and decoding costs in the same run. */
    public static JSONObject run(Context context,NativePackage file,List<Original> originals,List<Case> cases,
            IndependentProbe verifier,long minimumDurationMilliseconds,long maximumInvocations,File observations)throws Exception{
        if(cases.isEmpty()||maximumInvocations<=0||minimumDurationMilliseconds<=0||verifier==null)
            throw new IOException("E_PERMISSION: explicit independent bounded qualification plan required");
        NativeAcceleration.initialize(context);long started=SystemClock.elapsedRealtimeNanos(),calls=0,samples=0;boolean durationReached=false;
        java.util.Map<String,Progress>progress=new java.util.LinkedHashMap<>();
        for(Case operation:cases){Progress state=new Progress();state.request=new JSONObject(operation.request.toString());if(progress.put(operation.identity,state)!=null)throw new IOException("E_IDENTITY: duplicate qualification case");
            if(operation.convergence!=null){JSONObject goal=operation.convergence;double loss=goal.getDouble("maximumLoss");if(!Double.isFinite(loss)||goal.getLong("minimumSteps")<0||goal.getLong("minimumSamples")<0||goal.getLong("consecutiveObservations")<=0)throw new IOException("E_TYPE: explicit independently selected convergence target");}}
        try(FileOutputStream stream=new FileOutputStream(observations);Writer output=new BufferedWriter(new OutputStreamWriter(stream,java.nio.charset.StandardCharsets.UTF_8))){
            write(output,new JSONObject().put("schema","asterion.phone-qualification-observations/1").put("device",android.os.Build.MANUFACTURER+" "+android.os.Build.MODEL)
                .put("sdk",android.os.Build.VERSION.SDK_INT).put("fingerprint",android.os.Build.FINGERPRINT).put("initialState",state(context)).put("acceptanceEstablished",false));
            while(calls<maximumInvocations){
                for(Original original:originals){write(output,source(context,original).put("state",state(context)));samples++;}
                boolean active=false;
                for(Case operation:cases){if(calls>=maximumInvocations)break;Progress trajectory=progress.get(operation.identity);if(trajectory.complete)continue;active=true;if(Thread.currentThread().isInterrupted()){file.cancel();throw new InterruptedIOException("E_CANCELLED: actual sustained qualification");}
                    if(!operation.phase.matches("forward|backward|update|acquisition|complete-pipeline")||operation.units<=0)throw new IOException("E_TYPE: actual measured operation phase/units");
                    long begin=SystemClock.elapsedRealtimeNanos();JSONObject before=state(context);JSONObject result=new JSONObject(file.request(trajectory.request.toString()));long elapsed=SystemClock.elapsedRealtimeNanos()-begin;
                    JSONObject quality=verifier.inspect(operation,result);JSONArray dispatch=new JSONArray();collectDispatch(result,dispatch);
                    JSONObject convergence=advance(operation,trajectory,result,quality);
                    write(output,new JSONObject().put("kind","native-operation").put("identity",operation.identity).put("phase",operation.phase).put("ordinal",calls)
                        .put("units",operation.units).put("wallNanoseconds",elapsed).put("unitsPerSecond",operation.units*1e9/Math.max(1,elapsed)).put("before",before).put("after",state(context))
                        .put("actualDispatch",dispatch).put("qualityAndExactInvariants",quality).put("observedLoss",find(result,"loss")).put("observedAcquisitionStep",find(result,"step"))
                        .put("sourceRevision",find(result,"sourceRevision")).put("convergence",convergence).put("sampleEfficiencyEstablished",trajectory.converged));calls++;
                }
                durationReached=(SystemClock.elapsedRealtimeNanos()-started)/1000000>=minimumDurationMilliseconds;if(durationReached)break;
                if(!active)break;
            }
            JSONArray trajectories=new JSONArray();for(java.util.Map.Entry<String,Progress>entry:progress.entrySet()){Progress p=entry.getValue();trajectories.put(new JSONObject().put("identity",entry.getKey()).put("lastActualStep",p.lastStep).put("actualSamplesConsumed",p.samples).put("bestObservedLoss",Double.isFinite(p.bestLoss)?p.bestLoss:JSONObject.NULL).put("convergenceTargetReached",p.converged).put("lifecycleComplete",p.complete));}
            file.retainCompiledMechanisms();JSONObject summary=new JSONObject().put("kind","summary").put("actualInvocations",calls).put("sourceWindows",samples)
                .put("durationNanoseconds",SystemClock.elapsedRealtimeNanos()-started).put("sustainedDurationReached",durationReached).put("complete",durationReached)
                .put("acquisitionTrajectories",trajectories).put("acceptanceEstablished",false).put("trainingDurationExtrapolated",false);write(output,summary);stream.getFD().sync();return summary;
        }
    }
    private static void scaleBind(MessageDigest hash,Object tuple)throws Exception{
        hash.update(NexusCorpusClient.canonicalJson(tuple).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        hash.update((byte)'\n');
    }
    private static String scaleDigest(MessageDigest hash){
        StringBuilder hex=new StringBuilder(64);
        for(byte value:hash.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",value&255));
        return hex.toString();
    }
    private static JSONObject throughput(long units,long nanoseconds)throws Exception{
        NexusCorpusClient.require(units>0&&nanoseconds>0,"E_EVIDENCE: actual timed Core workload required");
        return new JSONObject().put("units",units).put("wallNanoseconds",nanoseconds).put("unitsPerSecond",units*1e9/nanoseconds);
    }
    private static void scaleGrant(long calls,long maximum)throws IOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("E_CANCELLED: Core scale qualification");
        NexusCorpusClient.require(calls<maximum,"E_RESOURCE_EXHAUSTED: Core scale call budget");
    }
    /** Checkpoint 19 §5.7. The independent host freezes a signed K07 namespace/revision,
     * one held-out E08 {identity,observations} and a read-only Library snapshot before
     * measuring. Bind observationSha256 to that subject object. For charactersSha256
     * and assetsSha256 hash canonicalJson(tuple) + LF in traversal order: respectively
     * [namespace,revision] then [CH] per active entry; [revision,queryDigest,assetCount]
     * then [assetId,assetRevision,metadataRevision,originalSha256,mime,originalBytes]
     * per Library row (including nonimages). Do not retain grants, subjects or bytes.
     * Rates time actual JNI / provider calls including transport, not reviewer hashing.
     * Exact posting equivalence and throughput are not recognition accuracy. */
    public static JSONObject measureCoreScale(NativePackage file,JSONObject frozen,JSONObject heldOut,
            JSONObject librarySnapshot,int pageSize,long maximumCalls,int maximumIndexRows)throws Exception{
        JSONObject pins=NexusCorpusClient.copy(frozen),subject=NexusCorpusClient.copy(heldOut);
        JSONObject snapshot=NexusCorpusClient.copy(librarySnapshot);
        String namespace=NexusCorpusClient.nonempty(pins,"namespace"),revision=NexusCorpusClient.nonempty(pins,"revision");
        for(String key:new String[]{"observationSha256","charactersSha256","assetsSha256"})NexusCorpusClient.digest(pins.getString(key));
        NexusCorpusClient.require(!subject.isNull("identity")&&subject.getJSONObject("observations").length()>0&&
            NexusCorpusClient.sha256(subject).equals(pins.getString("observationSha256")),"E_EVIDENCE: frozen E08 subject observations");
        NexusCorpusClient library=file.nexusLibrary();
        long total=snapshot.getLong("assetCount");
        JSONArray purposes=snapshot.getJSONArray("purposes");
        NexusCorpusClient.require(library.isEmbedded()&&purposes.length()==1&&"library_read".equals(purposes.getString(0))&&
            snapshot.isNull("researchAuthorization"),"E_PERMISSION: read-only embedded Library fixture");
        // Fewer than 53 candidates per page also preserves every bitmap word
        // across the Android JSON number boundary.
        NexusCorpusClient.require(pageSize>0&&pageSize<=48&&maximumCalls>0&&total>=300_000&&total<=maximumIndexRows&&
            maximumIndexRows<=1_000_000,"E_RESOURCE: bounded Core scale fixture");
        MessageDigest characters=MessageDigest.getInstance("SHA-256"),assets=MessageDigest.getInstance("SHA-256");
        scaleBind(characters,new JSONArray().put(namespace).put(revision));
        scaleBind(assets,new JSONArray().put(snapshot.getString("revision")).put(snapshot.getString("queryDigest")).put(total));
        long calls=0,roster=0,previous=-1,catalogNs=0,indexedNs=0,scanNs=0,libraryNs=0;
        Object cursor=JSONObject.NULL;
        do{
            JSONObject inputs=new JSONObject().put("revision",revision).put("cursor",cursor).put("limit",pageSize);
            String request=new JSONObject().put("method","nativeInvoke").put("operation","taxonomy.page")
                .put("revision",revision).put("inputs",inputs).toString();
            scaleGrant(calls++,maximumCalls);
            long start=SystemClock.elapsedRealtimeNanos();
            String response=file.request(request);
            catalogNs+=SystemClock.elapsedRealtimeNanos()-start;
            JSONObject invocation=new JSONObject(response),page=invocation.getJSONObject("result");
            JSONArray entries=page.getJSONArray("entries"),order=new JSONArray();
            NexusCorpusClient.require(namespace.equals(invocation.getString("namespace"))&&revision.equals(invocation.getString("revision"))&&
                revision.equals(page.getString("revision"))&&page.getBoolean("canonical_order")&&entries.length()<=pageSize&&
                page.getBoolean("complete")==page.isNull("next_cursor"),"E_STALE: exact signed K07 page");
            for(int i=0;i<entries.length();i++){
                JSONObject entry=entries.getJSONObject(i);String id=entry.getString("identity");
                NexusCorpusClient.require(id.matches("CH[0-9]{1,18}")&&"active".equals(entry.optString("lifecycle","active"))&&
                    Long.parseLong(id.substring(2))>previous,"E_IDENTITY: strictly ordered active Character roster");
                previous=Long.parseLong(id.substring(2));order.put(id);roster++;
                scaleBind(characters,new JSONArray().put(id));
            }
            Object next=page.get("next_cursor");
            if(next!=JSONObject.NULL)NexusCorpusClient.require(!NexusCorpusClient.canonicalJson(next).equals(NexusCorpusClient.canonicalJson(cursor)),
                "E_INTEGRITY: stalled Character cursor");
            cursor=next;
            if(entries.length()==0)continue; // A page can consist exclusively of retired records.
            JSONObject query=new JSONObject().put("method","nativeQuery").put("operation","candidatePostings")
                .put("revision",revision).put("candidates",entries).put("subject",subject.get("identity"))
                .put("observations",subject.getJSONObject("observations"));
            String indexed=null;
            for(String mode:new String[]{"indexed","sequential"}){
                request=query.put("mode",mode).toString();scaleGrant(calls++,maximumCalls);
                start=SystemClock.elapsedRealtimeNanos();response=file.request(request);
                long elapsed=SystemClock.elapsedRealtimeNanos()-start;
                JSONObject result=new JSONObject(response);
                NexusCorpusClient.require(revision.equals(result.getString("revision"))&&"pinned-signed-K07".equals(result.getString("canonicalAuthority"))&&
                    result.getJSONArray("families").length()>0&&NexusCorpusClient.canonicalJson(order).equals(NexusCorpusClient.canonicalJson(result.getJSONArray("candidateOrder"))),
                    "E_INTEGRITY: real family postings over the complete page required");
                String observed=NexusCorpusClient.canonicalJson(new JSONArray().put(result.getJSONArray("frontier")).put(result.getJSONArray("eliminated"))
                    .put(result.getJSONArray("families")).put(result.getJSONObject("rangeSupport")));
                if("indexed".equals(mode)){indexed=observed;indexedNs+=elapsed;}
                else{scanNs+=elapsed;NexusCorpusClient.require(observed.equals(indexed),"E_INTEGRITY: K07 postings disagree with exhaustive scan");}
            }
        }while(cursor!=JSONObject.NULL);
        NexusCorpusClient.require(roster>=25_000&&scaleDigest(characters).equals(pins.getString("charactersSha256")),
            "E_EVIDENCE: frozen 25,000+ Character roster required");
        // Retain one fixed-width ID hash per bounded row, never an asset payload or original.
        java.util.Set<java.nio.ByteBuffer> seen=new java.util.HashSet<>();
        MessageDigest identity=MessageDigest.getInstance("SHA-256");
        long rows=0,images=0;
        cursor=JSONObject.NULL;
        do{
            scaleGrant(calls++,maximumCalls);
            long start=SystemClock.elapsedRealtimeNanos();JSONObject page=library.page(snapshot,cursor,pageSize);
            libraryNs+=SystemClock.elapsedRealtimeNanos()-start;
            NexusCorpusClient.require(page.getLong("first")==rows,"E_INTEGRITY: noncontiguous imagery index");
            JSONArray entries=page.getJSONArray("assets");
            for(int i=0;i<entries.length();i++){
                JSONObject asset=entries.getJSONObject(i);String id=asset.getString("assetId"),mime=asset.getString("mime");
                NexusCorpusClient.require(seen.add(java.nio.ByteBuffer.wrap(identity.digest(id.getBytes(java.nio.charset.StandardCharsets.UTF_8)))),
                    "E_IDENTITY: repeated Library asset");
                scaleBind(assets,new JSONArray().put(id).put(asset.getString("assetRevision")).put(asset.getString("metadataRevision"))
                    .put(asset.getString("originalSha256")).put(mime).put(asset.getLong("originalBytes")));
                rows++;if(mime.regionMatches(true,0,"image/",0,6))images++;
            }
            cursor=page.isNull("next")?JSONObject.NULL:page.get("next");
        }while(cursor!=JSONObject.NULL);
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("E_CANCELLED: Core scale qualification");
        NexusCorpusClient.require(rows==total&&images>=300_000&&scaleDigest(assets).equals(pins.getString("assetsSha256"))&&
            snapshot.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"E_EVIDENCE: frozen 300,000+ image index required");
        return new JSONObject().put("schema","asterion.core-scale-observations/1").put("namespace",namespace).put("revision",revision)
            .put("charactersSha256",pins.getString("charactersSha256")).put("observationSha256",pins.getString("observationSha256"))
            .put("assetsSha256",pins.getString("assetsSha256")).put("libraryRevision",snapshot.getString("revision"))
            .put("queryDigest",snapshot.getString("queryDigest")).put("calls",calls).put("pageSize",pageSize)
            .put("canonicalEntries",throughput(roster,catalogNs)).put("indexed",throughput(roster,indexedNs))
            .put("exhaustive",throughput(roster,scanNs)).put("indexedAndExhaustiveAgree",true)
            .put("allLibraryRows",rows).put("imageryIndex",throughput(images,libraryNs))
            .put("recognitionAccuracyMeasured",false).put("originalMediaRead",false).put("trainingExecuted",false).put("acceptanceEstablished",false);
    }
    private static JSONObject advance(Case operation,Progress trajectory,JSONObject result,JSONObject quality)throws Exception{
        JSONObject observation=new JSONObject().put("targetDeclared",operation.convergence!=null).put("competenceAcceptanceEstablished",false);
        if(!"nativeAcquisition".equals(trajectory.request.optString("method")))return observation.put("actualContinuationObserved",false);
        if(!"asterion.native-corpus-acquisition/1".equals(result.optString("protocol"))||!result.getString("job").equals(trajectory.request.getString("job")))throw new IOException("E_INTEGRITY: native acquisition trajectory identity");
        String phase=result.getString("phase");JSONObject progress=result.optJSONObject("progress");long step=progress==null?-1:progress.optLong("step",-1);long samples=0;boolean observedSamples=false;
        if(progress!=null){JSONObject cursors=progress.optJSONObject("sampleCursors");if(cursors!=null){observedSamples=true;java.util.Iterator<String>names=cursors.keys();while(names.hasNext()){long cursor=cursors.getLong(names.next());if(cursor<0||samples>Long.MAX_VALUE-cursor)throw new IOException("E_INTEGRITY: actual sample cursor extent");samples+=cursor;}}}
        if(step>=0&&step<trajectory.lastStep||observedSamples&&samples<trajectory.samples)throw new IOException("E_INTEGRITY: acquisition checkpoint moved backwards");
        Object raw=progress==null?JSONObject.NULL:find(progress.opt("last"),"loss");double loss=raw instanceof Number?((Number)raw).doubleValue():Double.NaN;
        if(step>trajectory.lastStep&&Double.isFinite(loss)){
            trajectory.bestLoss=Math.min(trajectory.bestLoss,loss);
            if(operation.convergence!=null){JSONObject target=operation.convergence;boolean qualifies=loss<=target.getDouble("maximumLoss")&&step>=target.getLong("minimumSteps")&&observedSamples&&samples>=target.getLong("minimumSamples")&&quality.optBoolean("exactInvariantsSatisfied",false);
                trajectory.qualifying=qualifies?trajectory.qualifying+1:0;trajectory.converged=trajectory.qualifying>=target.getLong("consecutiveObservations");}
        }
        trajectory.lastStep=Math.max(trajectory.lastStep,step);if(observedSamples)trajectory.samples=samples;
        trajectory.complete="complete".equals(phase)||"cancelled".equals(phase)||"rejected".equals(phase);
        if(!trajectory.complete){trajectory.request.put("operation","advance");trajectory.request.remove("request");}
        return observation.put("actualContinuationObserved",true).put("phase",phase).put("step",step).put("samplesConsumed",observedSamples?samples:JSONObject.NULL)
            .put("actualLoss",Double.isFinite(loss)?loss:JSONObject.NULL).put("convergenceTargetReached",trajectory.converged).put("consecutiveQualifyingObservations",trajectory.qualifying);
    }
    private static void collectDispatch(Object value,JSONArray result)throws Exception{
        if(value instanceof JSONObject){JSONObject object=(JSONObject)value;if("asterion.actual-dispatch-receipt/1".equals(object.optString("schema")))result.put(object);
            java.util.Iterator<String>keys=object.keys();while(keys.hasNext())collectDispatch(object.get(keys.next()),result);}
        else if(value instanceof JSONArray){JSONArray array=(JSONArray)value;for(int i=0;i<array.length();i++)collectDispatch(array.get(i),result);}
    }
    private static Object find(Object value,String key)throws Exception{
        if(value instanceof JSONObject){JSONObject object=(JSONObject)value;if(object.has(key))return object.get(key);java.util.Iterator<String>keys=object.keys();while(keys.hasNext()){Object found=find(object.get(keys.next()),key);if(found!=JSONObject.NULL)return found;}}
        else if(value instanceof JSONArray){JSONArray array=(JSONArray)value;for(int i=0;i<array.length();i++){Object found=find(array.get(i),key);if(found!=JSONObject.NULL)return found;}}
        return JSONObject.NULL;
    }
}
