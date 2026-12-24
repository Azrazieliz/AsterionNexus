package org.asterion.runtime;

import android.os.CancellationSignal;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** Actual Nexus-to-native acquisition handoff. The metadata index is paged and
 * signed by the native acquisition journal. Only the next required original
 * window is opened; live provider descriptors and exact grants surround the
 * real native preparation/learning phase. No partner endpoint is invented and
 * no media is copied into the corpus catalog. */
public final class NexusAcquisition {
    private final NexusCorpusClient client;
    private final NexusCorpusStore store;
    private final JSONObject corpusSnapshots;
    private JSONObject observedSelections=new JSONObject();
    private final int pageSize,maximumOpenOriginals;
    private final long maximumOriginalBytes;
    private final AtomicLong cancellations=new AtomicLong();
    private volatile CancellationSignal active;
    private JSONObject providerCapabilities;

    public NexusAcquisition(NexusCorpusClient client,NexusCorpusStore store,JSONObject corpusSnapshots,
            int pageSize,int maximumOpenOriginals,long maximumOriginalBytes)throws IOException {
        NexusCorpusClient.require(client!=null&&store!=null&&corpusSnapshots!=null&&corpusSnapshots.length()>0&&pageSize>0&&pageSize<=512&&maximumOpenOriginals>0&&maximumOriginalBytes>0,
            "E_RESOURCE: actual bounded Nexus corpus/window configuration required");
        this.client=client;this.store=store;this.pageSize=pageSize;this.maximumOpenOriginals=maximumOpenOriginals;this.maximumOriginalBytes=maximumOriginalBytes;
        try{this.corpusSnapshots=NexusCorpusClient.copy(corpusSnapshots);}catch(Exception error){throw new IOException("E_SCHEMA: immutable Nexus corpus bindings",error);}
    }
    /** Fill actual source pins from retained Nexus snapshots. Existing owner
     * rights, exclusions, preparation recipes and computation grants stay in
     * the supplied opening options; the phone performs the complete handoff.
     * A mixed snapshot may declare mimePreparations instead of preparations;
     * the signed native index chooses the route from the immutable asset MIME. */
    public static JSONObject openingOptions(JSONObject ownerOptions,NexusCorpusStore store,JSONObject corpusSnapshots,
            String providerPackage,String providerSigner,int pageSize,long sourceChunkBytes,long maximumCacheBytes,long maximumSourceWork)throws IOException {
        return openingOptions(ownerOptions,store,corpusSnapshots,providerPackage,providerSigner,pageSize,sourceChunkBytes,maximumCacheBytes,maximumSourceWork,false);
    }
    private static JSONObject openingOptions(JSONObject ownerOptions,NexusCorpusStore store,JSONObject corpusSnapshots,
            String providerPackage,String providerSigner,int pageSize,long sourceChunkBytes,long maximumCacheBytes,long maximumSourceWork,boolean embedded)throws IOException {
        try{NexusCorpusClient.require(pageSize>0&&pageSize<=512&&sourceChunkBytes>=4096&&maximumCacheBytes>0&&maximumSourceWork>0,"E_RESOURCE: finite actual original capture grants");
            NexusCorpusClient.digest(providerSigner);JSONObject options=NexusCorpusClient.copy(ownerOptions);
            JSONObject acquisition=options.getJSONObject("taskRuntime").getJSONObject("acquisition"),corpora=acquisition.getJSONObject("corpora");
            for(String corpus:keys(corpusSnapshots)){JSONObject snapshot=store.snapshot(corpusSnapshots.getString(corpus));JSONObject declaration=corpora.getJSONObject(corpus);
                boolean legacy=declaration.has("preparations"),byMime=declaration.has("mimePreparations");
                NexusCorpusClient.require(legacy!=byMime&&
                    (legacy?declaration.getJSONArray("preparations").length()>0:declaration.getJSONObject("mimePreparations").length()>0)&&
                    declaration.getLong("expires")>System.currentTimeMillis()/1000,
                    "E_PERMISSION: current owner acquisition rights and owned source-preparation recipe required");
                JSONObject source=new JSONObject().put("contract",NexusCorpusClient.CONTRACT).put("sourceKind","NEXUS").put("providerPackage",providerPackage).put("providerSigner",providerSigner)
                    .put("snapshotId",snapshot.getString("id")).put("snapshotRevision",snapshot.getString("revision")).put("taxonomyRevision",snapshot.getString("taxonomyRevision"))
                    .put("canonicalAuthority",snapshot.getString("canonicalAuthority")).put("authorityEpoch",snapshot.getString("authorityEpoch")).put("queryDigest",snapshot.getString("queryDigest"))
                    .put("assetCount",snapshot.getLong("assetCount")).put("claimsCanonicalTruth",false);
                if(embedded){
                    JSONArray granted=snapshot.getJSONArray("purposes");
                    NexusCorpusClient.require(granted.length()==1&&"library_read".equals(granted.getString(0)),"E_PERMISSION: embedded acquisition uses inherited Library read, never Nexus canonical or training authority");
                    source.put("transportPurpose","library_read").put("canonicalRole","legacy-read-only-migration-source");
                }
                declaration.put("kind","nexus-snapshot").put("source",source).put("count",snapshot.getLong("assetCount")).put("pageSize",pageSize).put("sourceChunkBytes",sourceChunkBytes);
            }
            acquisition.put("maximumOriginalCacheBytes",maximumCacheBytes).put("maximumOriginalReadWork",maximumSourceWork);return options;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: complete Nexus native acquisition opening contract",error);}
    }
    public static NativePackage open(File file,JSONObject ownerOptions,NexusCorpusClient client,NexusCorpusStore store,JSONObject corpusSnapshots,
            String providerPackage,String providerSigner,int pageSize,long sourceChunkBytes,long maximumCacheBytes,long maximumSourceWork,int maximumOpenOriginals)throws IOException {
        NexusCorpusClient.require(client!=null&&client.matchesProvider(providerPackage,providerSigner),"E_AUTHORITY: exact acquisition provider binding");
        NexusCorpusClient.require(!client.isEmbedded(),"E_PERMISSION: embedded acquisition requires an exact observed selection; ordinary Library reading is independent");
        JSONObject options=openingOptions(ownerOptions,store,corpusSnapshots,providerPackage,providerSigner,pageSize,sourceChunkBytes,maximumCacheBytes,maximumSourceWork,false);
        NativePackage runtime=new NativePackage(file,options.toString());
        try{runtime.bindNexusAcquisition(new NexusAcquisition(client,store,corpusSnapshots,pageSize,maximumOpenOriginals,maximumCacheBytes));return runtime;}
        catch(IOException failure){runtime.close();throw failure;}
    }
    /** Bridge completed host discovery/verification to a native open. The
     * caller persists these frontiers, not live descriptors. No learning or
     * media capture occurs at open; owner source/compute grants still apply. */
    public static NativePackage openPreparedEmbedded(File file,JSONObject ownerOptions,NexusCorpusClient client,NexusCorpusStore store,
            JSONObject completedFrontiers,String providerPackage,String providerSigner,int pageSize,long sourceChunkBytes,
            long maximumCacheBytes,long maximumSourceWork,int maximumOpenOriginals)throws IOException{
        try{
            NexusCorpusClient.require(completedFrontiers!=null&&completedFrontiers.length()>0,"E_EVIDENCE: exact prepared corpus frontiers");
            JSONObject bindings=new JSONObject();
            for(String corpus:keys(completedFrontiers))
                bindings.put(corpus,preparedBinding(completedFrontiers.getJSONObject(corpus)));
            return openObserved(file,ownerOptions,client,store,bindings,providerPackage,providerSigner,pageSize,sourceChunkBytes,
                maximumCacheBytes,maximumSourceWork,maximumOpenOriginals);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: completed observed acquisition frontiers",e);}
    }

    static JSONObject preparedBinding(JSONObject frontier)throws Exception{
        NexusCorpusClient.require("asterion.embedded-selection-frontier/1".equals(frontier.getString("protocol"))&&
            "selection-admitted".equals(frontier.getString("stage"))&&frontier.getBoolean("complete")&&!frontier.getBoolean("intelligenceExecuted"),
            "E_PENDING: observed acquisition selection not admitted");
        JSONObject inventory=frontier.getJSONObject("inventory"),admission=frontier.getJSONObject("admission");
        String id=NexusCorpusClient.nonempty(inventory,"inventoryId"),snapshot=NexusCorpusClient.nonempty(frontier,"snapshotId");
        NexusCorpusClient.require(id.equals(admission.getString("inventoryId"))&&snapshot.equals(admission.getString("snapshotId"))&&
            inventory.getBoolean("compatibleOriginalsVerified")&&admission.getBoolean("complete")&&
            !admission.getBoolean("claimsCanonicalTruth")&&admission.getLong("count")>0&&
            (admission.getLong("count")==inventory.getJSONObject("counts").getLong("verified")||
                (admission.optJSONObject("artworkPartition")!=null&&admission.getJSONObject("artworkPartition").getBoolean("complete")&&
                 "construction".equals(admission.getJSONObject("artworkPartition").getString("role"))&&
                 admission.getJSONObject("artworkPartition").getLong("population")==inventory.getJSONObject("counts").getLong("verified")))&&
            admission.getLong("nextObserved")==inventory.getLong("nextOrdinal"),
            "E_INTEGRITY: completed selection changed inventory, snapshot or observed population");
        String digest=NexusCorpusClient.nonempty(admission,"digest");NexusCorpusClient.digest(digest);
        return new JSONObject().put("inventoryId",id).put("snapshotId",snapshot)
            .put("selectionDigest",digest).put("selectionCount",admission.getLong("count"))
            .put("snapshotRevision",NexusCorpusClient.nonempty(admission,"revision"));
    }

    static void requirePreparedSelection(JSONObject requested,JSONObject admitted)throws Exception{
        if(requested.has("selectionDigest")||requested.has("selectionCount")||requested.has("snapshotRevision")){
            NexusCorpusClient.require(requested.getString("selectionDigest").equals(admitted.getString("digest"))&&
                requested.getLong("selectionCount")==admitted.getLong("count")&&
                requested.getString("snapshotRevision").equals(admitted.getString("revision")),
                "E_STALE: prepared selection differs from the durable observed admission");
        }
    }

    /** Admit the exact selected observed population, including arbitrary
     * combinations of MIME rules, without widening it to the full provider snapshot. */
    public static NativePackage openObserved(File file,JSONObject ownerOptions,NexusCorpusClient client,NexusCorpusStore store,JSONObject corpusBindings,
            String providerPackage,String providerSigner,int pageSize,long sourceChunkBytes,long maximumCacheBytes,long maximumSourceWork,int maximumOpenOriginals)throws IOException{
        try{
            NexusCorpusClient.require(client!=null&&client.isEmbedded()&&client.matchesProvider(providerPackage,providerSigner)&&store!=null&&
                corpusBindings!=null&&corpusBindings.length()>0&&maximumOpenOriginals>0,
                "E_PERMISSION: exact embedded observed corpus bindings");
            JSONObject declared=ownerOptions.getJSONObject("taskRuntime").getJSONObject("acquisition").getJSONObject("corpora");
            for(String corpus:keys(declared)){
                if("nexus-snapshot".equals(declared.getJSONObject(corpus).optString("kind"))){
                    NexusCorpusClient.require(corpusBindings.has(corpus),"E_PERMISSION: owner Nexus corpus missing its exact observed selection");
                }
            }
            JSONObject snapshots=new JSONObject(),selections=new JSONObject();
            for(String corpus:keys(corpusBindings)){
                JSONObject binding=corpusBindings.getJSONObject(corpus);
                String inventory=binding.getString("inventoryId"),snapshot=binding.getString("snapshotId");
                JSONObject admitted=store.requireObservedAdmission(client,inventory,snapshot);
                JSONObject partition=admitted.optJSONObject("artworkPartition");
                NexusCorpusClient.require(partition==null||"construction".equals(partition.getString("role")),"E_SCOPE: independent Artwork evaluator population cannot enter construction");
                requirePreparedSelection(binding,admitted);
                // Refresh the existing read lease before opening computation,
                // never by beginning a replacement or wider snapshot. The
                // client checks exact immutable revision/query/owner/purpose.
                JSONObject retained=store.snapshot(snapshot);
                if(needsReadLeaseRenewal(retained,System.currentTimeMillis()))store.retain(client.renew(retained));
                snapshots.put(corpus,snapshot);selections.put(corpus,admitted);
            }
            JSONObject options=openingOptions(ownerOptions,store,snapshots,providerPackage,providerSigner,pageSize,sourceChunkBytes,maximumCacheBytes,maximumSourceWork,true);
            JSONObject corpora=options.getJSONObject("taskRuntime").getJSONObject("acquisition").getJSONObject("corpora");
            for(String corpus:keys(selections)){
                JSONObject selected=selections.getJSONObject(corpus),declaration=corpora.getJSONObject(corpus),source=declaration.getJSONObject("source");
                source.put("snapshotAssetCount",source.getLong("assetCount")).put("assetCount",selected.getLong("count"))
                    .put("observedSelection",new JSONObject().put("inventoryId",selected.getString("inventoryId")).put("count",selected.getLong("count")).put("digest",selected.getString("digest")));
                declaration.put("count",selected.getLong("count"));
            }
            NativePackage runtime=NativePackage.openEmbedded(file,options.toString(),client);
            try{
                NexusAcquisition acquisition=new NexusAcquisition(client,store,snapshots,pageSize,maximumOpenOriginals,maximumCacheBytes);
                acquisition.observedSelections=selections;runtime.bindNexusAcquisition(acquisition);return runtime;
            }catch(IOException failure){runtime.close();throw failure;}
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: admitted observed acquisition opening",e);}
    }
    static boolean needsReadLeaseRenewal(JSONObject pin,long now)throws Exception{
        long expiry=pin.getLong("expiresAtEpochMs");
        NexusCorpusClient.require(now>=0&&expiry>0,"E_SCHEMA: exact embedded read lease time");
        return expiry<=now||expiry-now<=30000;
    }

    private static void validateEmbeddedWork(NexusCorpusClient client,NexusCorpusStore store,String collection,String inventoryKey,
            int pageSize,int maximumPages,int maximumVerifications)throws IOException{
        NexusCorpusClient.require(client!=null&&client.isEmbedded()&&store!=null&&collection!=null&&!collection.isEmpty()&&
            inventoryKey!=null&&!inventoryKey.isEmpty(),"E_PERMISSION: exact embedded collection and inventory key");
        NexusCorpusClient.require(pageSize>0&&pageSize<=256&&maximumPages>0&&maximumPages<=128&&
            maximumVerifications>0&&maximumVerifications<=64,"E_RESOURCE: bounded embedded discovery and verification activation");
    }
    static void validateSnapshotKey(String snapshotRequestId)throws IOException{
        NexusCorpusClient.require(snapshotRequestId!=null&&snapshotRequestId.matches(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
            "E_SCHEMA: exact embedded verified snapshot request");
    }

    /** One trusted, bounded activation for discovery and source verification.
     * This is not a grandfathered grant of training or canonical effects. The
     * operating host decides the acquisition policy once, not per image. */
    public static JSONObject prepareEmbeddedInventory(NexusCorpusClient client,NexusCorpusStore store,String collection,
            String inventoryKey,JSONArray mediaTypes,int pageSize,int maximumPages,int maximumVerifications,CancellationSignal signal)throws IOException{
        try{
            validateEmbeddedWork(client,store,collection,inventoryKey,pageSize,maximumPages,maximumVerifications);
            if(signal!=null)signal.throwIfCanceled();
            JSONObject run=store.retainObserved(client,collection,inventoryKey,mediaTypes);
            String inventory=run.getString("inventoryId");
            JSONObject enumerated=store.advanceObserved(client,inventory,pageSize,maximumPages,signal);
            if(enumerated.has("discoveryFailure"))return enumerated;
            JSONObject verified=store.verifyObserved(client,inventory,maximumVerifications,signal);
            return verified.put("awaitingMore",enumerated.optBoolean("awaitingMore"));
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: observed Nexus acquisition remains resumable",e);}
    }

    /** Host worker activation for an entire observed selection, including
     * independent verification, snapshot capture and bounded admission. The
     * host persists both keys unchanged across process death. No intelligence
     * task runs until admission is complete and owner learning rights exist. */
    public static JSONObject prepareEmbeddedSelection(NexusCorpusClient client,NexusCorpusStore store,String collection,String inventoryKey,
            JSONArray mediaTypes,String snapshotRequestId,int pageSize,int maximumPages,int maximumVerifications,CancellationSignal signal)throws IOException{
        try{
            validateSnapshotKey(snapshotRequestId);
            JSONObject inventory=prepareEmbeddedInventory(client,store,collection,inventoryKey,mediaTypes,pageSize,maximumPages,maximumVerifications,signal);
            JSONObject result=new JSONObject().put("protocol","asterion.embedded-selection-frontier/1").put("inventory",inventory)
                .put("snapshotRequestId",snapshotRequestId).put("complete",false).put("intelligenceExecuted",false);
            if(inventory.has("discoveryFailure"))return result.put("stage","inventory-discovery-blocked");
            if(!inventory.getBoolean("compatibleOriginalsVerified"))return result.put("stage",
                NexusCorpusStore.observedVerificationBlocked(inventory)?"inventory-blocked":"inventory-verification");
            NexusCorpusClient.require(inventory.getJSONObject("counts").optLong("verified")>0,"E_INCOMPLETE: no compatible verified originals");
            JSONObject snapshot;
            try{snapshot=retainEmbeddedVerifiedSnapshot(client,store,inventory.getString("inventoryId"),snapshotRequestId,null);}
            catch(IOException pending){
                if(pending.getMessage()!=null&&pending.getMessage().startsWith("E_PARTNER_PENDING:"))return result.put("stage","verified-snapshot-pending");
                throw pending;
            }
            JSONObject admission=store.admitObservedSnapshot(client,inventory.getString("inventoryId"),snapshot.getString("id"),pageSize,maximumPages,signal);
            return result.put("stage",admission.getBoolean("complete")?"selection-admitted":"selection-admission")
                .put("snapshotId",snapshot.getString("id")).put("admission",admission).put("complete",admission.getBoolean("complete"));
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: durable embedded selection remains resumable",e);}
    }

    /** Opens the future immutable verified view for the same source. The host
     * persists snapshotRequestId to repeat a pending request, rotating it only
     * when it wants another inventory of verified originals. */
    public static JSONObject retainEmbeddedVerifiedSnapshot(NexusCorpusClient client,NexusCorpusStore store,String inventory,
            String snapshotRequestId,String mime)throws IOException{
        try{
            NexusCorpusClient.require(client!=null&&client.isEmbedded(),"E_PERMISSION: embedded read-only snapshot required");
            validateSnapshotKey(snapshotRequestId);
            JSONObject current=store.observedProgress(inventory);
            NexusCorpusClient.require(current.getBoolean("compatibleOriginalsVerified"),"E_PENDING: selected discovery and verification must complete before retaining the verified snapshot");
            NexusCorpusClient.require(current.getString("authorityEpoch").equals(client.capabilities().getString("authorityEpoch")),
                "E_STALE: observed corpus authority changed");
            JSONObject query=new JSONObject().put("collectionId",current.getString("collectionId")).put("verifiedOnly",true)
                .put("snapshotRequestId",snapshotRequestId);
            if(mime!=null&&!mime.isEmpty())query.put("mime",mime);
            JSONObject pin=client.begin(query,new JSONArray().put("library_read"));
            store.retainObservedSnapshot(inventory,pin,query);return pin;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: immutable embedded verified snapshot",e);}
    }

    /** E01's optional owner-preference observer may reopen only an exact
     * construction member with retained explicit learning/retention rights.
     * Browsing alone is not training authority; independent evaluation
     * populations and deferred originals cannot enter this observation. */
    public static NexusCorpusClient.Original openArtworkPreferenceOriginal(NexusCorpusClient client,NexusCorpusStore store,
            String inventory,String snapshotId,long ordinal,CancellationSignal signal)throws IOException{
        try{
            JSONObject admission=store.requireObservedAdmission(client,inventory,snapshotId);
            JSONObject partition=admission.getJSONObject("artworkPartition");
            NexusCorpusClient.require("construction".equals(partition.getString("role"))&&ordinal>=0&&ordinal<admission.getLong("count"),
                "E_PERMISSION: owner-preference original must be an admitted Artwork construction member");
            JSONArray selected=store.selectedAssets(inventory,snapshotId,ordinal,1);
            NexusCorpusClient.require(selected.length()==1,"E_INTEGRITY: exact Artwork preference member");
            JSONObject asset=selected.getJSONObject(0),rights=asset.optJSONObject("memoryRights");
            NexusCorpusClient.require(rights!=null&&Boolean.TRUE.equals(rights.opt("remember"))&&Boolean.TRUE.equals(rights.opt("learn"))&&
                !rights.optString("rightsReceipt").isEmpty(),"E_PERMISSION: owner preference learning/retention is not granted for this original");
            JSONObject match=store.reconcileObservedOriginal(inventory,asset.getString("assetId"),snapshotId);
            JSONObject verified=match.getJSONObject("verifiedAsset"),pin=store.snapshot(snapshotId);
            for(String key:new String[]{"assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime"})
                NexusCorpusClient.require(asset.get(key).equals(verified.get(key)),"E_STALE: Artwork preference source changed");
            if(needsReadLeaseRenewal(pin,System.currentTimeMillis())){pin=client.renew(pin);store.retain(pin);}
            if(signal!=null)signal.throwIfCanceled();
            if("terabox".equals(asset.getJSONObject("metadata").getString("sourceKind")))
                return client.observedCloudOriginal(pin,asset,observedCloudBinding(inventory,asset,match),signal);
            return client.original(pin,asset,"library_read",signal);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: exact Artwork preference original",e);}
    }

    /** Capture an independently verified observed original into a private
     * native input of the already-bound session. The original is not copied by
     * Nexus, and must be released after this operation's native consumption. */
    public static JSONObject captureVerifiedObserved(NativePackage runtime,NexusCorpusStore store,String inventory,String assetId,
            String snapshotId,long maximumBytes,CancellationSignal signal)throws IOException{
        try{
            NexusCorpusClient client=runtime.nexusLibrary();
            JSONObject match=store.reconcileObservedOriginal(inventory,assetId,snapshotId);
            JSONObject pin=store.snapshot(snapshotId),asset=match.getJSONObject("verifiedAsset");
            if(needsReadLeaseRenewal(pin,System.currentTimeMillis())){pin=client.renew(pin);store.retain(pin);}
            if(signal!=null)signal.throwIfCanceled();
            synchronized(runtime){
                try(NexusCorpusClient.Original source=client.original(pin,asset,"library_read",signal)){
                    if(signal!=null)signal.setOnCancelListener(runtime::cancel);
                    JSONObject result=null;
                    try{
                        if(signal!=null)signal.throwIfCanceled();
                        result=source.prepareInput(runtime,maximumBytes);
                        if(signal!=null)signal.throwIfCanceled();
                        return result;
                    }catch(Exception failure){
                        if(result!=null)try{
                            runtime.requestDirect(new JSONObject().put("method","nativeReleaseInput").put("namespace",result.getString("namespace"))
                                .put("revision",result.getString("revision")).toString());
                        }catch(Exception cleanup){failure.addSuppressed(cleanup);}
                        throw failure;
                    }finally{if(signal!=null)signal.setOnCancelListener(null);}
                }
            }
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: native capture of exact verified observed original",e);}
    }

    private static List<String>keys(JSONObject value){List<String>keys=new ArrayList<>();Iterator<String>iterator=value.keys();while(iterator.hasNext())keys.add(iterator.next());Collections.sort(keys);return keys;}
    private void check(long token)throws IOException{NexusCorpusClient.require(token==cancellations.get()&&!Thread.currentThread().isInterrupted(),"E_CANCELLED: native Nexus acquisition stopped at its durable source frontier");}
    void cancel(){cancellations.incrementAndGet();CancellationSignal signal=active;if(signal!=null)signal.cancel();}
    private JSONObject invoke(NativePackage file,JSONObject request,String expected)throws Exception{
        if(expected!=null)request.put("expected",expected);
        return new JSONObject(file.requestDirect(request.put("method","nativeAcquisition").toString()));
    }
    private JSONObject renewed(String id)throws Exception{JSONObject pin=store.snapshot(id);if(needsReadLeaseRenewal(pin,System.currentTimeMillis())){pin=client.renew(pin);store.retain(pin);}return pin;}

    /** One bounded metadata activation; caller can also schedule this before
     * training. Native index status is authoritative after process death. */
    public synchronized JSONObject prepareIndexes(NativePackage file,int maximumPages,CancellationSignal cancelled)throws IOException{
        try{NexusCorpusClient.require(maximumPages>0,"E_RESOURCE: finite metadata activation");long token=cancellations.get();return prepare(file,keys(corpusSnapshots),maximumPages,cancelled,token,null);}
        catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_PENDING: exact metadata-index cursor remains durably resumable",error);}
    }
    static List<String> selectPhaseIndexes(JSONArray selected,JSONObject configured)throws Exception{
        NexusCorpusClient.require(selected.length()<=configured.length(),"E_AUTHORITY: native index plan exceeds the exact bound Nexus banks");
        java.util.TreeSet<String> names=new java.util.TreeSet<>();
        for(int i=0;i<selected.length();i++){
            Object name=selected.get(i);
            NexusCorpusClient.require(name instanceof String&&configured.has((String)name)&&names.add((String)name),
                "E_AUTHORITY: unbound or repeated Nexus bank in native phase plan");
        }
        return new ArrayList<>(names);
    }
    private JSONObject prepare(NativePackage file,List<String> corpora,int maximumPages,CancellationSignal signal,long token,String expected)throws Exception {
        int pages=0;boolean complete=true;JSONArray observations=new JSONArray();
        if(!corpora.isEmpty()&&providerCapabilities==null)providerCapabilities=client.capabilities();JSONObject capabilities=providerCapabilities;
        for(String corpus:corpora){
            check(token);if(signal!=null)signal.throwIfCanceled();String id=corpusSnapshots.getString(corpus);JSONObject pin=renewed(id);
            NexusCorpusClient.require(pin.getString("canonicalAuthority").equals(capabilities.getString("canonicalAuthority"))&&pin.getString("authorityEpoch").equals(capabilities.getString("authorityEpoch")),"E_AUTHORITY: renewed source owner changed");
            JSONObject selected=observedSelections.optJSONObject(corpus);
            long expectedCount=selected==null?pin.getLong("assetCount"):selected.getLong("count");
            if(selected!=null)store.requireObservedAdmission(client,selected.getString("inventoryId"),id);
            JSONObject state=invoke(file,new JSONObject().put("operation","index-start").put("corpus",corpus),expected);
            while(!state.getBoolean("complete")&&pages<maximumPages){check(token);if(signal!=null)signal.throwIfCanceled();long next=state.getLong("nextOrdinal"),count=state.getLong("count");
                NexusCorpusClient.require(count==expectedCount&&state.getInt("pageSize")==pageSize,"E_STALE: immutable corpus/count or page layout changed");
                if(next==count){state=invoke(file,new JSONObject().put("operation","index-seal").put("corpus",corpus),expected);pages++;continue;}
                int wanted=(int)Math.min(pageSize,count-next);
                if(selected==null&&store.progress(id).getLong("assetCount")<next+wanted){store.advance(client,id,pageSize,1,false,signal);pages++;continue;}
                NexusCorpusStore.AssetPageConsumer<JSONObject> stage=assets->{
                    NexusCorpusClient.require(assets.length()==wanted,"E_INTEGRITY: retained Nexus source metadata has a hole");
                    return invoke(file,new JSONObject().put("operation","index-page").put("corpus",corpus).put("first",next).put("assets",assets),expected);
                };
                state=selected==null?store.withAssets(id,next,wanted,stage):
                    store.withSelectedAssets(selected.getString("inventoryId"),id,next,wanted,stage);
                pages++;
            }
            complete&=state.getBoolean("complete");observations.put(state);
        }
        return new JSONObject().put("protocol","asterion.nexus-acquisition-index-frontier/1").put("complete",complete).put("pagesAdvanced",pages).put("indexes",observations).put("originalMediaCopied",false);
    }
    /** Reconcile the original against its durable inventory witness before
     * issuing a descriptor. The observed selection already sealed this row;
     * no new search, attempt, local pin or file transfer is produced here. */
    static JSONObject observedCloudBinding(String inventory,JSONObject asset,JSONObject reconciled)throws Exception{
        JSONObject observed=reconciled.getJSONObject("observed"),verification=reconciled.getJSONObject("verification");
        String assetId=asset.getString("assetId"),revision=observed.getString("sourceRevision");
        NexusCorpusClient.digest(revision);
        NexusCorpusClient.require(inventory.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")&&
            "terabox".equals(asset.getJSONObject("metadata").getString("sourceKind"))&&
            assetId.equals(observed.getString("assetId"))&&assetId.equals(verification.getString("assetId"))&&
            revision.equals(verification.getString("sourceRevision"))&&"READY".equals(verification.getString("state"))&&
            asset.getString("originalSha256").equals(verification.getString("originalSha256"))&&
            asset.getString("assetRevision").equals(reconciled.getJSONObject("verifiedAsset").getString("assetRevision"))&&
            asset.getString("metadataRevision").equals(reconciled.getJSONObject("verifiedAsset").getString("metadataRevision")),
            "E_STALE: native acquisition original differs from the verified observed cloud witness");
        Object modified=observed.opt("modified");
        NexusCorpusClient.require((modified instanceof Integer||modified instanceof Long)&&
            ((Number)modified).longValue()>0&&((Number)modified).longValue()<=Long.MAX_VALUE/1000L,
            "E_INCOMPLETE: observed TeraBox original has no exact revision clock");
        return new JSONObject().put("inventoryId",inventory).put("sourceRevision",revision);
    }

    /** Automatically called for an authorized nativeAcquisition/advance. All
     * changes remain private source/index/acquisition checkpoints until the
     * existing independent candidate publication path accepts the result. */
    synchronized String advance(NativePackage file,String encoded)throws IOException{
        long token=cancellations.get();CancellationSignal signal=new CancellationSignal();active=signal;List<NexusCorpusClient.Original>opened=new ArrayList<>();
        try{
            JSONObject request=new JSONObject(encoded);NexusCorpusClient.require("nativeAcquisition".equals(request.getString("method"))&&"advance".equals(request.getString("operation")),"E_TYPE: actual native acquisition continuation");
            String job=request.getString("job");
            String reuseFrom=request.optString("reuseFromJob","");
            request.remove("reuseFromJob");
            NexusCorpusClient.require(reuseFrom.isEmpty()||(!reuseFrom.equals(job)&&reuseFrom.matches("[A-Za-z0-9_-]{1,128}")),
                "E_SCOPE: exact separately authorized sibling acquisition job required");
            String expected=request.has("expected")?request.getString("expected"):null;
            check(token);signal.throwIfCanceled();
            JSONObject plan=invoke(file,new JSONObject().put("operation","index-plan").put("job",job),expected);
            NexusCorpusClient.require("asterion.nexus-acquisition-index-plan/1".equals(plan.getString("protocol"))&&job.equals(plan.getString("job")),
                "E_INTEGRITY: exact authenticated source acquisition bank plan changed");
            String status=plan.getString("status");
            if("paused".equals(status)||"complete".equals(status)||"cancelled".equals(status)||"rejected".equals(status)){
                JSONObject state=invoke(file,new JSONObject().put("operation","inspect").put("job",job),plan.getString("sourceRevision"));
                NexusCorpusClient.require("asterion.native-corpus-acquisition/1".equals(state.getString("protocol"))&&job.equals(state.getString("job")),
                    "E_INTEGRITY: exact authenticated retained source acquisition job changed");
                return state.put("nativeAcquisitionAdvanced",false).toString();
            }
            NexusCorpusClient.require("active".equals(status),"E_INTEGRITY: unknown native source acquisition lifecycle");
            // Metadata only, streamed in independently committed pages. The
            // total collection size is not a memory or activation-size cap.
            int maximumIndexPages=request.optInt("maximumIndexPages",4);
            NexusCorpusClient.require(maximumIndexPages>0&&maximumIndexPages<=32,"E_RESOURCE: finite automatic metadata activation");
            expected=plan.getString("sourceRevision");
            List<String> phaseIndexes=selectPhaseIndexes(plan.getJSONArray("indexCorpora"),corpusSnapshots);
            JSONObject frontier=prepare(file,phaseIndexes,maximumIndexPages,signal,token,expected);
            if(!frontier.getBoolean("complete")){
                return frontier.put("status","source-index-pending").put("job",job)
                    .put("sourceNamespace",plan.getString("sourceNamespace")).put("sourceRevision",expected)
                    .put("nativeAcquisitionAdvanced",false).toString();
            }
            request.remove("maximumIndexPages");request.put("expected",expected);
            check(token);signal.throwIfCanceled();
            JSONObject required=invoke(file,new JSONObject().put("operation","requirements").put("job",job),expected);
            NexusCorpusClient.require("asterion.nexus-acquisition-window/1".equals(required.getString("protocol"))&&required.getString("job").equals(request.getString("job")),"E_INTEGRITY: actual source-window job changed");
            NexusCorpusClient.require(plan.getString("phase").equals(required.getString("phase"))&&expected.equals(required.getString("sourceRevision")),
                "E_PENDING: acquisition phase changed while staging metadata; retry against the exact durable phase");
            JSONObject sources=required.getJSONObject("sources");NexusCorpusClient.require(sources.length()<=maximumOpenOriginals,"E_RESOURCE_EXHAUSTED: reduce the owned checkpoint window to fit the granted source descriptors");
            for(String key:keys(sources)){
                check(token);JSONObject source=sources.getJSONObject(key),frozen=source.getJSONObject("pin");String id=corpusSnapshots.getString(source.getString("corpus"));
                NexusCorpusClient.require(id.equals(frozen.getString("snapshotId")),"E_STALE: requested original belongs to another snapshot");
                JSONObject pin=renewed(id),asset;
                JSONObject selected=observedSelections.optJSONObject(source.getString("corpus"));
                if(selected==null){
                    asset=store.asset(id,frozen.getString("assetId"));
                }else{
                    asset=store.withSelectedAssets(selected.getString("inventoryId"),id,source.getLong("ordinal"),1,rows->{
                        NexusCorpusClient.require(rows.length()==1&&frozen.getString("assetId").equals(rows.getJSONObject(0).getString("assetId")),"E_INTEGRITY: acquisition source escaped the admitted observed selection");
                        return rows.getJSONObject(0);
                    });
                }
                for(String field:new String[]{"assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime"})NexusCorpusClient.require(asset.get(field).equals(frozen.get(field)),"E_STALE: current metadata differs from frozen acquisition source");
                NexusCorpusClient.require(pin.getString("revision").equals(frozen.getString("snapshotRevision"))&&pin.getString("taxonomyRevision").equals(frozen.getString("taxonomyRevision"))&&asset.getLong("originalBytes")<=maximumOriginalBytes,
                    "E_PERMISSION: source pin or actual byte grant changed");
                String transport=source.optString("transportPurpose","train_owned_candidate");
                NexusCorpusClient.require(transport.equals(client.isEmbedded()?"library_read":"train_owned_candidate"),"E_PERMISSION: source window cannot change the actual provider read purpose");
                NexusCorpusClient.Original original;
                if(selected!=null&&"terabox".equals(asset.getJSONObject("metadata").getString("sourceKind"))){
                    String inventory=selected.getString("inventoryId");
                    JSONObject witness=observedCloudBinding(inventory,asset,
                        store.reconcileObservedOriginal(inventory,asset.getString("assetId"),id));
                    NexusCorpusClient.require(client.isEmbedded()&&"library_read".equals(transport),
                        "E_PERMISSION: exact observed cloud original requires the embedded Library source");
                    original=client.observedCloudOriginal(pin,asset,witness,signal);
                }else original=client.original(pin,asset,transport,signal);
                opened.add(original);original.checkLive();
                JSONObject bind=new JSONObject().put("operation","bind-original").put("job",job).put("key",key)
                    .put("path","/proc/self/fd/"+original.descriptor()).put("sourceReceipt",original.receipt);
                if(!reuseFrom.isEmpty())bind.put("reuseFromJob",reuseFrom);
                JSONObject bound=invoke(file,bind,expected);
                NexusCorpusClient.require(key.equals(bound.getString("key"))&&bound.getString("job").equals(request.getString("job")),"E_INTEGRITY: native source binding changed");original.checkLive();
            }
            check(token);for(NexusCorpusClient.Original original:opened)original.checkLive();String result=file.requestDirect(request.toString());
            for(NexusCorpusClient.Original original:opened)original.checkLive();return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_PENDING: acquisition retains its exact source pins and authenticated numerical checkpoint",error);}
        finally{for(NexusCorpusClient.Original original:opened)try{original.close();}catch(IOException ignored){}active=null;}
    }
}
