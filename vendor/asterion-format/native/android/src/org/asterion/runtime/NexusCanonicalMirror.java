package org.asterion.runtime;

import android.os.CancellationSignal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONArray;
import org.json.JSONObject;

/** Paged publication of an authenticated complete canonical snapshot into the
 * existing K07. Metadata stays in the disposable Nexus store; K07 receives
 * operational indexes. The signed native progress is authoritative after a
 * crash, so retries cannot reset a cursor or replace a half-imported taxonomy. */
public final class NexusCanonicalMirror {
    private final NexusCorpusStore store;
    private final String providerPackage,providerSigner,authority,epoch;
    public NexusCanonicalMirror(NexusCorpusStore store,String providerPackage,String providerSigner,String authority,String epoch)throws IOException {
        NexusCorpusClient.require(store!=null&&providerPackage!=null&&!providerPackage.isEmpty()&&providerSigner!=null&&!providerSigner.isEmpty()&&
            authority!=null&&!authority.isEmpty()&&epoch!=null&&!epoch.isEmpty(),"E_AUTHORITY: exact canonical mirror provider binding");
        this.store=store;this.providerPackage=providerPackage;this.providerSigner=providerSigner;this.authority=authority;this.epoch=epoch;
    }
    private static JSONObject invoke(NativePackage file,JSONObject request)throws Exception {
        request.put("method","nativeCanonicalSync");return new JSONObject(file.request(request.toString()));
    }
    private static String hash(String bytes)throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes.getBytes(StandardCharsets.UTF_8));StringBuilder text=new StringBuilder();
        for(byte value:digest)text.append(String.format(java.util.Locale.ROOT,"%02x",value&255));return text.toString();
    }
    /** One activation has an explicit page/work frontier. A caller may invoke
     * repeatedly after renewal or process recovery; no collection ceiling and
     * no repeated full-corpus import is imposed. No original media is copied. */
    public synchronized JSONObject advance(NativePackage file,String snapshotId,int pageSize,int maximumPages,CancellationSignal cancelled)throws IOException {
        try{
            NexusCorpusClient.require(!file.hasEmbeddedLibrary(),"E_PERMISSION: embedded canonical migration uses the native K07 authority, not a mirror");
            NexusCorpusClient.require(pageSize>0&&pageSize<=512&&maximumPages>0,"E_RESOURCE: native canonical page activation");
            JSONObject progress=store.progress(snapshotId);NexusCorpusClient.require(progress.getBoolean("taxonomyComplete"),"E_PENDING: enumerate the complete immutable authoritative taxonomy first");
            JSONObject first=store.taxonomy(snapshotId,0,1),source=NexusCorpusClient.copy(first.getJSONObject("snapshot"));
            NexusCorpusClient.require(authority.equals(source.getString("canonicalAuthority"))&&epoch.equals(source.getString("authorityEpoch")),"E_AUTHORITY: canonical mirror provider authority changed");
            // Only immutable identity fields enter the native stage. Renewable
            // grants/timestamps are transport capabilities, not snapshot IDs.
            JSONObject pin=new JSONObject();for(String key:new String[]{"id","revision","taxonomyRevision","canonicalAuthority","authorityEpoch"})pin.put(key,source.get(key));
            pin.put("contract",NexusCorpusClient.CONTRACT).put("providerPackage",providerPackage).put("providerSigner",providerSigner)
                .put("completeEnumeration",true).put("entryCount",progress.getLong("taxonomyCount"));
            JSONObject state=invoke(file,new JSONObject().put("operation","status"));
            JSONObject active=state.optJSONObject("authority");
            if(active!=null&&active.optBoolean("completeSnapshot")&&source.getString("taxonomyRevision").equals(active.optString("revision")))return state.put("complete",true);
            for(int step=0;step<maximumPages;step++){
                if(cancelled!=null)cancelled.throwIfCanceled();String revision=state.getString("revision");JSONObject pending=state.optJSONObject("pending");JSONObject request=new JSONObject().put("expected",revision).put("source",pin);
                if(pending==null){
                    // Store accepts the provider's taxonomySemantics under
                    // that exact contract, then maps it to the native
                    // snapshot header's taxonomy key. Never infer semantics
                    // from the separate family ID enumeration.
                    JSONObject semantics=first.getJSONObject("taxonomySemantics");
                    NexusCorpusClient.require("asterion.canonical-taxonomy-semantics/1".equals(semantics.getString("schema")),
                        "E_SCHEMA: retained provider taxonomy semantics");
                    JSONObject header=new JSONObject().put("namespaces",first.getJSONArray("namespaces")).put("taxonomy",semantics)
                        .put("recognitionOrder",first.getJSONArray("recognitionOrder"));request.put("operation","begin").put("header",header);
                }else{
                    NexusCorpusClient.require(NexusCorpusClient.canonicalJson(pin).equals(NexusCorpusClient.canonicalJson(pending.getJSONObject("source"))),"E_CONFLICT: a different canonical snapshot is already staged; preserve or explicitly abort it");
                    long next=pending.getLong("nextOrdinal");
                    if(next<pin.getLong("entryCount")){
                        JSONArray entries=store.taxonomy(snapshotId,next,pageSize).getJSONArray("entries");NexusCorpusClient.require(entries.length()>0,"E_INTEGRITY: cached complete canonical population has a hole");
                        String json=entries.toString();request.put("operation","page").put("ordinal",next).put("pageJson",json).put("sha256",hash(json));
                    }else request.put("operation","verify").put("pageSize",pageSize);
                }
                JSONObject result=invoke(file,request);
                if("awaiting-joint-publication".equals(result.optString("status")))return result.put("complete",false).put("snapshotRetained",true);
                if("reopen-required".equals(result.optString("sessionState")))return result.put("complete",false).put("snapshotRetained",true);
                state=invoke(file,new JSONObject().put("operation","status"));active=state.optJSONObject("authority");
                if(active!=null&&active.optBoolean("completeSnapshot")&&pin.getString("taxonomyRevision").equals(active.optString("revision")))return state.put("complete",true);
            }
            return state.put("complete",false).put("snapshotRetained",true);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_PENDING: canonical synchronization retained its exact signed progress",error);}
    }
    public synchronized JSONObject abort(NativePackage file,JSONObject exactStagedSource)throws IOException {
        try{NexusCorpusClient.require(!file.hasEmbeddedLibrary(),"E_PERMISSION: embedded canonical mirror disabled");
            JSONObject state=invoke(file,new JSONObject().put("operation","status"));return invoke(file,new JSONObject().put("operation","abort").put("expected",state.getString("revision")).put("source",exactStagedSource));}
        catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_CONFLICT: canonical snapshot abort did not complete",error);}
    }
}
