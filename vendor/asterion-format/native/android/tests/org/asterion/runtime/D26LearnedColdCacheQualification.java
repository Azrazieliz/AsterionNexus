package org.asterion.runtime;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future independently authorized D26 ordinary E01/E03/E04/E05/E06/E07 private-fixture cache test.
 * No acquisition, installer, production cache, or package mutation. */
public final class D26LearnedColdCacheQualification {
    private static final String[] CACHE_BACKENDS={"vulkan","qnn-htp"};
    private D26LearnedColdCacheQualification(){}
    // Exported only by the explicit qualification build; never by the D29 runtime.
    private static native int discardIdle0() throws IOException;
    private static final class LiveWorker extends IOException {
        LiveWorker(){super("E_RESOURCE_EXHAUSTED: private D26 worker did not stop; terminate its dedicated process");}
    }

    private static void require(boolean value,String detail)throws IOException{
        if(!value)throw new IOException("E_EVIDENCE: D26 "+detail);
    }
    private static String hex(byte[] bytes){
        StringBuilder out=new StringBuilder();
        for(byte v:bytes)out.append(String.format(Locale.ROOT,"%02x",v&255));
        return out.toString();
    }
    private static JSONObject actualCache(File file,long maximum)throws Exception{
        long length=file.length();
        require(file.isFile()&&length>32&&length<=maximum+32,"actual private compiled cache extent");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] declared=new byte[32],block=new byte[65536];
        long reads=0;
        try(DataInputStream source=new DataInputStream(new FileInputStream(file))){
            source.readFully(declared);
            for(int n;(n=source.read(block))!=-1;){
                reads+=n;
                require(reads<=maximum,"private cache changed extent mid-read");
                digest.update(block,0,n);
            }
        }
        byte[] actual=digest.digest();
        require(reads==length-32&&MessageDigest.isEqual(actual,declared),"real newly generated compiler cache digest");
        return new JSONObject().put("sha256",hex(actual)).put("bytes",reads);
    }
    private static void checkPin(JSONObject receipt,JSONObject owner)throws Exception{
        JSONObject report=receipt.getJSONObject("report");
        for(String k:new String[]{"namespace","revision","signedManifestChunk","profile"})
            require(owner.getString(k).equals(report.getString(k)),"source pin "+k);
        require("authorized-for-observation".equals(report.getString("authority"))
            &&owner.getString("closureDigest").equals(receipt.getJSONObject("closure").getString("closureDigest")),
            "full source program/weight closure changed");
    }
    private static JSONObject conventional(JSONObject result,String profile,long limit)throws Exception{
        JSONArray artifacts=result.getJSONObject("result").getJSONArray("artifacts");
        boolean sound="E05".equals(profile),voice="E06".equals(profile),writing="E07".equals(profile);
        require(artifacts.length()>=1&&artifacts.length()<=(sound?66:16),"whole native ordinary production artifact population");
        String mime=(sound||voice)?"audio/wav":writing?"text/plain":
            "E01".equals(profile)?"image/png":"E03".equals(profile)?"model/gltf-binary":"image/apng";
        JSONObject selected=null;
        for(int i=0;i<artifacts.length();i++){
            JSONObject item=artifacts.getJSONObject(i);
            // E05 always emits the complete master first, then FLAC and WAV stems.
            // Never select a stem even when its type or duration matches the master.
            if(mime.equals(item.optString("mime"))&&(!sound||i==0)){
                require(selected==null,"unambiguous selected conventional production payload");
                selected=item;
            }
        }
        require(selected!=null,"ordinary actual whole conventional artifact missing");
        JSONArray octets=selected.getJSONObject("bytes").getJSONArray("nativeBytes");
        require(octets.length()>20&&octets.length()<=limit,"ordinary result exceeds native fixture byte extent");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        for(int i=0;i<octets.length();i++){
            Object value=octets.get(i);
            require(value instanceof Integer||value instanceof Long,"inline native bytes are exact octets");
            long n=((Number)value).longValue();
            require(n>=0&&n<=255,"inline native octet escaped its admitted extent");
            digest.update((byte)n);
        }
        if("E01".equals(profile)){
            int[] png={137,80,78,71,13,10,26,10};
            for(int i=0;i<png.length;i++)require(octets.getInt(i)==png[i],"invalid PNG signature");
            require(octets.getInt(octets.length()-8)==73&&octets.getInt(octets.length()-7)==69
                    &&octets.getInt(octets.length()-6)==78&&octets.getInt(octets.length()-5)==68,"missing PNG end");
        }
        if(sound||voice){
            int[] riff={82,73,70,70},wave={87,65,86,69};
            for(int i=0;i<4;i++)require(octets.getInt(i)==riff[i]&&octets.getInt(8+i)==wave[i],"invalid WAV master");
        }
        String actual=hex(digest.digest());
        require(actual.equals(selected.getString("sha256")),"ordinary conventional output bytes do not match actual native identity");
        return new JSONObject().put("mediaType",mime).put("sha256",actual).put("bytes",octets.length());
    }
    // Snapshot the isolated process's real, accepted numerical dispatches.
    // The outer native request budget only contains generic work and I/O.
    private static native long accepted0(int slot)throws IOException;
    private static long[] acceptedBackend(String backend)throws IOException{
        int slot="vulkan".equals(backend)?0:2;
        return new long[]{accepted0(slot),accepted0(slot+1)};
    }
    private static JSONObject once(File source,JSONObject options,JSONObject owner,JSONObject request,String backend,
            boolean persist,long limit,long milliseconds)throws Exception{
        AtomicReference<NativePackage>live=new AtomicReference<>();
        FutureTask<JSONObject>job=new FutureTask<>(()->{
            try(NativePackage nativeFile=new NativePackage(source,options.toString())){
                live.set(nativeFile);
                JSONObject inspect=new JSONObject().put("method","verifyClosure").put("budget",request.getJSONObject("budget"));
                checkPin(new JSONObject(nativeFile.request(inspect.toString())),owner);
                long[] before=acceptedBackend(backend);
                JSONObject response=new JSONObject(nativeFile.request(request.toString()));
                long[] after=acceptedBackend(backend);
                require(owner.getString("revision").equals(response.getString("revision"))
                        &&owner.getString("namespace").equals(response.getString("namespace"))
                        &&owner.getString("mechanism").equals(response.getString("mechanism")),
                        "ordinary signed production went through a different source");
                JSONObject bytes=conventional(response,owner.getString("profile"),limit);
                long[] dispatch={Math.subtractExact(after[0],before[0]),Math.subtractExact(after[1],before[1])};
                require(dispatch[0]>0&&dispatch[1]>=0,"ordinary production used no accepted dispatch on the selected backend");
                if(persist)nativeFile.retainCompiledMechanisms();
                checkPin(new JSONObject(nativeFile.request(inspect.toString())),owner);
                return new JSONObject().put("actualOutput",bytes).put("actualAcceleratorCalls",dispatch[0])
                    .put("reportedCacheHits",dispatch[1]).put("sourceRevision",response.getString("revision"));
            }finally{live.set(null);}
        });
        Thread worker=new Thread(job,"asterion-d26-private-fresh-worker");
        worker.setDaemon(true);
        worker.start();
        try{return job.get(milliseconds,TimeUnit.MILLISECONDS);}
        catch(TimeoutException error){
            NativePackage active=live.get();
            if(active!=null)active.cancel();
            job.cancel(true);
            throw new IOException("E_RESOURCE_EXHAUSTED: D26 private worker deadline",error);
        }finally{
            worker.join(milliseconds);
            if(worker.isAlive())throw new LiveWorker();
        }
    }

    /** Enroll this exact ordinary request before the device run. No host paths,
     * opening options, private key or original pixels enter the signed receipt. */
    public static String requestDigest(JSONObject plan)throws Exception{
        return hex(MessageDigest.getInstance("SHA-256").digest(
            plan.getJSONObject("request").toString().getBytes(StandardCharsets.UTF_8)));
    }
    public static byte[] runSigned(Context isolated,File producer,JSONObject frozen,PrivateKey evaluator)throws Exception{
        JSONObject plan=new JSONObject(frozen.toString());
        String nonce=plan.getString("caseNonce"),request=requestDigest(plan);
        require(nonce.matches("[a-f0-9]{64}")&&request.equals(plan.getString("requestSha256")),
            "independently frozen case nonce and ordinary native request");
        Signature signature=Signature.getInstance("Ed25519");
        signature.initSign(evaluator);
        JSONObject observed=run(isolated,producer,plan);
        JSONObject selected=new JSONObject(),owner=observed.getJSONObject("signedSource");
        for(String k:new String[]{"namespace","profile","revision","operation","mechanism","signedManifestChunk","closureDigest"})
            selected.put(k,owner.getString(k));
        byte[] raw=observed.put("signedSource",selected).put("caseNonce",nonce).put("requestSha256",request)
            .toString().getBytes(StandardCharsets.UTF_8);
        require(raw.length<=65536,"signed observation extent");
        signature.update("ASTERION/d26-phone-cache/v1\0".getBytes(StandardCharsets.US_ASCII));
        signature.update(raw);
        byte[] signed=signature.sign();
        require(signed.length==64,"exact independent Ed25519 signature extent");
        byte[] envelope=new byte[64+raw.length];
        System.arraycopy(signed,0,envelope,0,64);
        System.arraycopy(raw,0,envelope,64,raw.length);
        return envelope;
    }

    /** Called only from a separately provisioned standalone instrumentation worker process. */
    public static synchronized JSONObject run(Context isolated,File producer,JSONObject plan)throws Exception{
        require("asterion.wp04.d26-phone-cold-cache/1".equals(plan.getString("schema"))
            &&plan.getBoolean("executionAuthorized")&&plan.getBoolean("independentEvaluationAuthorized"),
            "later explicit independent product execution grant");
        String process=Application.getProcessName();
        require(process!=null&&process.equals(isolated.getPackageName()+":asterion_qualification")
                &&process.equals(plan.getString("qualificationProcess")),
                "standalone qualification process only; never a production worker or live app cache");
        JSONObject owner=plan.getJSONObject("source"),request=plan.getJSONObject("request"),
                options=new JSONObject(plan.getJSONObject("openingOptions").toString());
        String profile=owner.getString("profile"),backend=plan.getString("backend");
        require(("E01".equals(profile)||"E03".equals(profile)||"E04".equals(profile)
                ||"E05".equals(profile)||"E06".equals(profile)||"E07".equals(profile))&&("vulkan".equals(backend)||"qnn-htp".equals(backend)),
                "independently enrolled ordinary production and phone accelerator");
        require("nativeInvoke".equals(request.getString("method"))&&request.getString("operation").equals(owner.getString("operation"))
            &&request.getString("operation").matches("E04".equals(profile)?"produce/spatial/[a-zA-Z0-9._-]+":"produce/[a-zA-Z0-9._-]+")
            &&owner.getString("revision").equals(request.getJSONObject("inputs").getString("revision")),
            "exact original distinct ordinary native request and owner revision");
        JSONObject input=request.getJSONObject("inputs");
        if("E05".equals(profile)){
            require(("music".equals(input.optString("soundMode"))||"acoustic".equals(input.optString("soundMode")))
                    &&input.isNull("nativeScore")&&input.isNull("producer")&&input.isNull("voiceProvider"),
                    "standalone learned composition");
        }
        if("E06".equals(profile)){
            require(("speech".equals(input.optString("deliveryMode"))||"singing".equals(input.optString("deliveryMode")))
                    &&input.optJSONObject("voiceIdentity")!=null,"actual Character vocal identity");
        }
        if("E07".equals(profile)){
            require("txt".equals(input.optString("outputFormat","txt"))&&"learned".equals(input.optString("realizationMode","learned"))
                    &&input.isNull("originalText")&&input.isNull("documentSource")&&input.isNull("documentPlan"),
                    "ordinary learned Writer, not a supplied document");
        }
        for(String k:new String[]{"nativeScene","nativeDynamics","nativeSurfaceCorrection","nativeSpatialCorrection","nativeDepthReconstruction",
                "nativeCharacterScene","nativeEditableCharacterScene","nativeConstruction","nativeEdit","motionSources","nativeInputs"}){
            Object value=input.opt(k);
            require(value==null||value==JSONObject.NULL||value instanceof JSONArray&&((JSONArray)value).length()==0
                    ||value instanceof JSONObject&&((JSONObject)value).length()==0,
                    "cold comparison must actually use the ordinary owned learned graph, not caller-supplied "+k);
        }
        require(options.has("trustedKeys")&&!options.optBoolean("inspectUntrusted")&&!options.optBoolean("edit")&&!options.has("create"),
            "read-only exact granted source package");
        options.put("revision",owner.getString("revision")).put("compute",true);
        long cap=plan.getLong("maximumCompiledCacheBytes"),artifactLimit=plan.getLong("maximumArtifactBytes"),
            wait=plan.getLong("maximumWorkerMilliseconds");
        require(cap>0&&cap<=64L<<20&&artifactLimit>0&&artifactLimit<=64L<<20&&wait>0&&wait<=600000,"finite authorized artifact, cache and worker budgets");
        Path root=Files.createTempDirectory(isolated.getCodeCacheDir().getCanonicalFile().toPath(),"wp04-d26-");
        Context privateCache=new ContextWrapper(isolated){
            @Override public Context getApplicationContext(){return this;}
            @Override public File getCodeCacheDir(){return root.toFile();}
        };
        File cacheRoot=root.resolve("asterion-numerical").toFile();
        boolean cleanup=true;
        try{
            NativeAcceleration.initialize(privateCache);
            File realCache=new File(cacheRoot,backend+".cache");
            require(!realCache.exists(),"new private compiler cache directory already contains cache bytes");
            require(discardIdle0()==1,"prior process backend state still active");
            JSONObject built=once(producer,options,owner,request,backend,true,artifactLimit,wait);
            JSONObject actualFile=actualCache(realCache,cap);
            require(discardIdle0()==1,"new worker would reuse process pipelines instead of the retained file");
            JSONObject warm=once(producer,options,owner,request,backend,false,artifactLimit,wait);
            require(actualFile.toString().equals(actualCache(realCache,cap).toString()),"warm source's actual cache changed before deletion");
            for(String available:CACHE_BACKENDS){
                File old=new File(cacheRoot,available+".cache");
                if(old.exists())require(old.delete(),"could not remove an actual private compiled cache before cold reopen");
                require(!old.exists(),"compiled cache remains physically available before the cold worker");
            }
            require(discardIdle0()==1,"process backend caches still available after disk deletion");
            JSONObject cold=once(producer,options,owner,request,backend,false,artifactLimit,wait);
            require(built.getJSONObject("actualOutput").toString().equals(warm.getJSONObject("actualOutput").toString())
                    &&warm.getJSONObject("actualOutput").toString().equals(cold.getJSONObject("actualOutput").toString()),
                    "cold ordinary production changed actual conventional output after deleting compiled acceleration state");
            return new JSONObject().put("schema","asterion.wp04.d26-phone-cold-cache-observation/1").put("actualRemovedCache",actualFile)
                .put("backend",backend).put("signedSource",owner).put("built",built).put("warm",warm).put("cold",cold)
                .put("processCachesDiscarded",true).put("cacheScope","app-owned Vulkan pipelines and HTP contexts; not opaque vendor caches")
                .put("persistentCacheRequired",false).put("artisticAcceptanceEstablished",false);
        }catch(LiveWorker unfinished){
            // Do not race a native worker with fixture cache cleanup. The
            // standalone qualification host must terminate, preserving its
            // private partial evidence without touching the production cache.
            cleanup=false;
            throw unfinished;
        }finally{
            if(cleanup){
                File[] entries=cacheRoot.listFiles();
                if(entries!=null)for(File entry:entries)Files.deleteIfExists(entry.toPath());
                Files.deleteIfExists(cacheRoot.toPath());
                Files.deleteIfExists(root);
            }
        }
    }
}
