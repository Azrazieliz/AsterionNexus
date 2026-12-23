package org.asterion.runtime;

import android.os.CancellationSignal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import org.json.JSONArray;
import org.json.JSONObject;

/** Optional, independently scoped legacy research/association interoperability.
 * Explicit signed host preflights bind retained partner effects. Ordinary
 * K07 conversation never delegates native canonical writes to this bridge. */
public final class NexusCanonicalActions {
    private final NexusCorpusClient client;
    private final NexusCorpusStore store;
    private final String nativeNamespace,providerPackage,providerSigner,authority,epoch,authorization;
    private final String researchIssuer,researchPublicKey;
    private final PrivateKey researchSigningKey;
    private volatile ResearchSnapshotBinding researchSnapshot;
    public NexusCanonicalActions(NexusCorpusClient client,NexusCorpusStore store,String nativeNamespace,String providerPackage,
            String providerSigner,String authority,String epoch,String ownerAuthorization)throws IOException {
        this(client,store,nativeNamespace,providerPackage,providerSigner,authority,epoch,ownerAuthorization,null,null,null);
    }
    /** The optional receipt key belongs to the authorized opening research host.
     * It is never passed into a file-owned mechanism or written into the outbox. */
    public NexusCanonicalActions(NexusCorpusClient client,NexusCorpusStore store,String nativeNamespace,String providerPackage,
            String providerSigner,String authority,String epoch,String ownerAuthorization,String researchIssuer,
            String researchPublicKey,PrivateKey researchSigningKey)throws IOException {
        NexusCorpusClient.require(client!=null&&store!=null&&nativeNamespace!=null&&!nativeNamespace.isEmpty()&&
            providerPackage!=null&&providerSigner!=null&&authority!=null&&!authority.isEmpty()&&epoch!=null&&!epoch.isEmpty()&&
            ownerAuthorization!=null&&!ownerAuthorization.isEmpty(),"E_PERMISSION: actual host canonical writeback grant required");
        this.client=client;this.store=store;this.nativeNamespace=nativeNamespace;this.providerPackage=providerPackage;this.providerSigner=providerSigner;
        this.authority=authority;this.epoch=epoch;this.authorization=ownerAuthorization;
        NexusCorpusClient.require((researchIssuer==null&&researchPublicKey==null&&researchSigningKey==null)||
            (researchIssuer!=null&&!researchIssuer.isEmpty()&&researchPublicKey!=null&&researchPublicKey.matches("[0-9a-f]{64}")&&researchSigningKey!=null),
            "E_PERMISSION: complete exact research receipt signing binding required");
        this.researchIssuer=researchIssuer;this.researchPublicKey=researchPublicKey;this.researchSigningKey=researchSigningKey;
    }
    private static final class ResearchSnapshotBinding {
        final NativePackage file;final JSONObject query;final JSONArray purposes;
        final int pageSize,maximumPages;final CancellationSignal cancellation;
        ResearchSnapshotBinding(NativePackage file,JSONObject query,JSONArray purposes,int pageSize,int maximumPages,CancellationSignal cancellation){
            this.file=file;this.query=query;this.purposes=purposes;this.pageSize=pageSize;this.maximumPages=maximumPages;this.cancellation=cancellation;
        }
    }
    /** Optional opening-host capability for actual snapshot reconciliation.
     * The caller supplies the authorized K07 session, exact provider query and
     * purposes. A reopened mirror session may be rebound after a durable page.
     * Neither a research proposal nor a file-owned mechanism may choose them. */
    public void bindResearchSnapshot(NativePackage taxonomy,JSONObject query,JSONArray purposes,int pageSize,int maximumPages,
            CancellationSignal cancellation)throws IOException {
        try{
            NexusCorpusClient.require(researchSigningKey!=null&&taxonomy!=null&&!taxonomy.hasEmbeddedLibrary()&&
                query!=null&&purposes!=null&&purposes.length()>0&&pageSize>0&&pageSize<=512&&maximumPages>0,
                "E_PERMISSION: separate actual external canonical snapshot capability required");
            researchSnapshot=new ResearchSnapshotBinding(taxonomy,NexusCorpusClient.copy(query),new JSONArray(purposes.toString()),
                pageSize,maximumPages,cancellation);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: research snapshot capability",error);}
    }
    private String reconcileResearchSnapshot(JSONObject report,String returned)throws Exception {
        ResearchSnapshotBinding binding=researchSnapshot;
        if(binding==null)return returned;
        JSONObject admission=report.optJSONObject("admission");
        JSONObject pending=admission==null?null:admission.optJSONObject("pending");
        JSONObject handoff=pending==null?null:pending.optJSONObject("externalReceipt");
        if(handoff==null)return returned;
        return reconcileExternalReceipt(report,returned,handoff);
    }
    private String reconcileExternalReceipt(JSONObject report,String returned,JSONObject handoff)throws Exception{
        ResearchSnapshotBinding binding=researchSnapshot;
        if(binding==null)return returned;
        JSONObject body=handoff.getJSONObject("body"),receipt=body.getJSONObject("receipt");
        String state=receipt.getString("state");
        if(!"committed".equals(state)&&!"unchanged".equals(state))return returned;
        NexusCorpusClient.require(nativeNamespace.equals(body.getString("nativeNamespace"))&&authority.equals(body.getString("canonicalAuthority"))&&
            epoch.equals(body.getString("authorityEpoch"))&&providerPackage.equals(body.getString("providerPackage"))&&providerSigner.equals(body.getString("providerSigner")),
            "E_AUTHORITY: retained research receipt refers to another authority");
        if(binding.cancellation!=null)binding.cancellation.throwIfCanceled();
        String revision=receipt.getString("revision");
        JSONObject status=new JSONObject(binding.file.request(new JSONObject().put("method","nativeCanonicalSync").put("operation","status").toString()));
        NexusCorpusClient.require(nativeNamespace.equals(status.getString("namespace")),"E_AUTHORITY: actual mirror belongs to another K07");
        JSONObject active=status.optJSONObject("authority");
        if(active!=null&&active.optBoolean("completeSnapshot")&&revision.equals(active.optString("revision"))&&
            authority.equals(active.optString("canonicalAuthority"))&&epoch.equals(active.optString("authorityEpoch"))&&
            providerPackage.equals(active.optString("providerPackage"))&&providerSigner.equals(active.optString("providerSigner"))){
            return report.put("snapshotReconciliation",status.put("complete",true)).toString();
        }
        // Mark the current view stale before importing the authenticated
        // new snapshot. Previously admitted data remain historical only.
        binding.file.request(new JSONObject().put("method","nativeCanonicalObserved").put("canonicalAuthority",authority)
            .put("authorityEpoch",epoch).put("revision",revision).toString());
        String queryDigest=NexusCorpusClient.sha256(binding.query);
        JSONObject staged=status.optJSONObject("pending"),pin;
        if(staged!=null){
            JSONObject source=staged.getJSONObject("source");
            NexusCorpusClient.require(revision.equals(source.getString("taxonomyRevision"))&&authority.equals(source.getString("canonicalAuthority"))&&
                epoch.equals(source.getString("authorityEpoch"))&&providerPackage.equals(source.getString("providerPackage"))&&providerSigner.equals(source.getString("providerSigner")),
                "E_CONFLICT: preserve the different signed staged mirror; explicit reconciliation required");
            pin=store.snapshot(source.getString("id"));
        }else{
            pin=store.canonicalSnapshot(queryDigest,binding.purposes,authority,epoch,revision);
            if(pin==null){
                pin=client.begin(binding.query,binding.purposes);
                if(!revision.equals(pin.getString("taxonomyRevision"))){
                    // begin() may return a capability shared with another retained
                    // source or snapshot. A mismatched revision does not authorize
                    // revoking that capability; its provider lifetime remains intact.
                    throw new IOException("E_REBASE_REQUIRED: provider did not grant the exact committed canonical revision");
                }
                store.retain(pin);
            }
        }
        NexusCorpusClient.require(revision.equals(pin.getString("taxonomyRevision"))&&queryDigest.equals(pin.getString("queryDigest"))&&
            authority.equals(pin.getString("canonicalAuthority"))&&epoch.equals(pin.getString("authorityEpoch"))&&
            NexusCorpusClient.canonicalJson(binding.purposes).equals(NexusCorpusClient.canonicalJson(pin.getJSONArray("purposes"))),
            "E_AUTHORITY: retained snapshot differs from the exact authorized query and committed revision");
        String snapshotId=pin.getString("id");
        JSONObject progress=store.progress(snapshotId);
        if(!progress.getBoolean("taxonomyComplete")){
            progress=store.advance(client,snapshotId,binding.pageSize,binding.maximumPages,true,binding.cancellation);
            return report.put("snapshotReconciliation",new JSONObject().put("state","enumerating-authority-snapshot")
                .put("snapshot",snapshotId).put("revision",revision).put("progress",progress).put("complete",false)).toString();
        }
        JSONObject mirror=new NexusCanonicalMirror(store,providerPackage,providerSigner,authority,epoch)
            .advance(binding.file,snapshotId,binding.pageSize,binding.maximumPages,binding.cancellation);
        return report.put("snapshotReconciliation",mirror).toString();
    }
    /** Explicit read-only refresh for a stopped association conflict. Reuse
     * the authorized K07 snapshot path and existing metadata journal. A
     * current snapshot is not permission to resend the refused transaction. */
    JSONObject refreshAssociationSnapshot()throws IOException {
        ResearchSnapshotBinding binding=researchSnapshot;
        if(binding==null)throw new IOException("E_PERMISSION: current authorized canonical snapshot capability is absent");
        try {
            if(binding.cancellation!=null)binding.cancellation.throwIfCanceled();
            JSONObject status=new JSONObject(binding.file.request(new JSONObject().put("method","nativeCanonicalSync").put("operation","status").toString()));
            NexusCorpusClient.require(nativeNamespace.equals(status.getString("namespace")),"E_AUTHORITY: exact K07 mirror required");
            String queryDigest=NexusCorpusClient.sha256(binding.query);
            JSONObject staged=status.optJSONObject("pending"),pin;
            if(staged!=null){
                JSONObject source=staged.getJSONObject("source");
                NexusCorpusClient.require(authority.equals(source.getString("canonicalAuthority"))&&epoch.equals(source.getString("authorityEpoch"))&&
                    providerPackage.equals(source.getString("providerPackage"))&&providerSigner.equals(source.getString("providerSigner")),
                    "E_CONFLICT: preserve the different authority's staged snapshot");
                pin=store.snapshot(source.getString("id"));
                NexusCorpusClient.require(source.getString("taxonomyRevision").equals(pin.getString("taxonomyRevision"))&&
                    source.getString("revision").equals(pin.getString("revision")),"E_STALE: staged source and retained provider snapshot differ");
            }else{
                JSONObject observed=client.begin(binding.query,binding.purposes);
                String revision=observed.getString("taxonomyRevision");
                JSONObject active=status.optJSONObject("authority");
                if(active!=null&&active.optBoolean("completeSnapshot")&&revision.equals(active.optString("revision"))&&
                    authority.equals(active.optString("canonicalAuthority"))&&epoch.equals(active.optString("authorityEpoch"))&&
                    providerPackage.equals(active.optString("providerPackage"))&&providerSigner.equals(active.optString("providerSigner"))){
                    // begin() can return an already retained grant; never
                    // revoke a shared original/snapshot capability here.
                    // Let the provider's existing grant lifetime govern it.
                    return status.put("complete",true);
                }
                pin=store.canonicalSnapshot(queryDigest,binding.purposes,authority,epoch,revision);
                if(pin==null||pin.getString("id").equals(observed.getString("id"))){store.retain(observed);pin=observed;}
                // The provider may have reused an existing grant. Do not
                // revoke it merely because this mirror already retained a pin.
            }
            NexusCorpusClient.require(queryDigest.equals(pin.getString("queryDigest"))&&authority.equals(pin.getString("canonicalAuthority"))&&
                epoch.equals(pin.getString("authorityEpoch"))&&NexusCorpusClient.canonicalJson(binding.purposes).equals(NexusCorpusClient.canonicalJson(pin.getJSONArray("purposes"))),
                "E_AUTHORITY: refresh must use the exact opening host's snapshot grant");
            String snapshot=pin.getString("id"),revision=pin.getString("taxonomyRevision");
            binding.file.request(new JSONObject().put("method","nativeCanonicalObserved").put("canonicalAuthority",authority)
                .put("authorityEpoch",epoch).put("revision",revision).toString());
            JSONObject progress=store.progress(snapshot);
            if(!progress.getBoolean("taxonomyComplete")){
                progress=store.advance(client,snapshot,binding.pageSize,binding.maximumPages,true,binding.cancellation);
                return new JSONObject().put("state","enumerating-authority-snapshot").put("snapshot",snapshot).put("revision",revision)
                    .put("progress",progress).put("complete",false);
            }
            return new NexusCanonicalMirror(store,providerPackage,providerSigner,authority,epoch)
                .advance(binding.file,snapshot,binding.pageSize,binding.maximumPages,binding.cancellation);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_PENDING: exact authority snapshot refresh retained at durable boundary",error);}
    }
    private JSONObject approvedMutation(JSONObject action)throws Exception {
        NexusCorpusClient.require(NexusCorpusClient.CONTRACT.equals(action.getString("contract"))&&providerPackage.equals(action.getString("providerPackage"))&&
            providerSigner.equals(action.getString("providerSigner")),"E_AUTHORITY: actual provider binding differs from the native canonical mirror");
        JSONObject mutation=NexusCorpusClient.copy(action.getJSONObject("mutation"));
        NexusCorpusClient.require(authority.equals(mutation.getString("canonicalAuthority"))&&epoch.equals(mutation.getString("authorityEpoch")),
            "E_AUTHORITY: external canonical authority changed");
        mutation.put("ownerAuthorization",authorization);return mutation;
    }
    private static String hex(byte[] value){
        StringBuilder text=new StringBuilder(value.length*2);
        for(byte b:value)text.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));
        return text.toString();
    }
    private String completeResearch(NativePackage file,JSONObject request,JSONObject result,String returned)throws Exception {
        if(!"admit".equals(request.optString("operation"))||!"asterion.native-research/1".equals(result.optString("protocol"))||
            !"admitting".equals(result.optString("phase")))return returned;
        JSONObject admission=result.optJSONObject("admission");
        JSONObject pending=admission==null?null:admission.optJSONObject("pending");
        JSONObject action=pending==null?null:pending.optJSONObject("externalRequest");
        if(action==null||researchSigningKey==null)return returned;
        JSONObject retained=pending.optJSONObject("externalReceipt");
        if(retained!=null&&!"pending".equals(retained.getJSONObject("body").getJSONObject("receipt").getString("state")))return reconcileResearchSnapshot(result,returned);
        NexusCorpusClient.require(request.getString("run").equals(result.getString("run"))&&nativeNamespace.equals(pending.getString("externalNamespace")),
            "E_AUTHORITY: exact pending research run and K07 binding required");
        JSONObject mutation=approvedMutation(action);
        NexusCorpusClient.require(admission.getString("submission").equals(mutation.getString("ownerContext")),
            "E_AUTHORITY: external mutation is not bound to the reviewed roster");
        // Prove possession of the actual trusted, non-revoked opening
        // host key before the transaction. No synthetic receipt is produced.
        JSONObject challengeRequest=new JSONObject().put("method","nativeResearch").put("operation","canonicalHostPreflight")
            .put("run",result.getString("run")).put("expectedSequence",result.getLong("sequence"));
        JSONObject preflight=new JSONObject(file.requestDirect(challengeRequest.toString()));
        NexusCorpusClient.require(researchIssuer.equals(preflight.getString("issuer"))&&nativeNamespace.equals(preflight.getJSONObject("body").getString("nativeNamespace")),
            "E_AUTHORITY: research receipt signer differs from the actual opening host");
        Signature signer=Signature.getInstance("Ed25519");signer.initSign(researchSigningKey);
        signer.update(preflight.getString("digest").getBytes(StandardCharsets.US_ASCII));
        challengeRequest.put("proof",new JSONObject().put("publicKey",researchPublicKey).put("signature",hex(signer.sign())));
        JSONObject verified=new JSONObject(file.requestDirect(challengeRequest.toString()));
        NexusCorpusClient.require(verified.getBoolean("verifiedHostKey")&&preflight.getString("digest").equals(verified.getString("digest")),
            "E_AUTHORITY: native research host did not authorize this exact pending effect");
        JSONObject digestRequest=new JSONObject().put("method","nativeResearch").put("operation","canonicalReceiptDigest")
            .put("run",result.getString("run")).put("expectedSequence",result.getLong("sequence"));
        // Durable outbox performs the authenticated provider call or resumes
        // the exact previously submitted mutation; no local allocator exists.
        JSONObject receipt=store.mutate(client,mutation);
        JSONObject signed=new JSONObject(file.requestDirect(digestRequest.put("receipt",receipt).toString()));
        NexusCorpusClient.require(researchIssuer.equals(signed.getString("issuer"))&&nativeNamespace.equals(signed.getJSONObject("body").getString("nativeNamespace")),
            "E_AUTHORITY: actual receipt signer binding changed");
        signer.initSign(researchSigningKey);signer.update(signed.getString("digest").getBytes(StandardCharsets.US_ASCII));
        JSONObject handoff=new JSONObject().put("body",signed.getJSONObject("body"))
            .put("proof",new JSONObject().put("publicKey",researchPublicKey).put("signature",hex(signer.sign())));
        JSONObject accept=new JSONObject().put("method","nativeResearch").put("operation","canonicalHandoff")
            .put("run",result.getString("run")).put("expectedSequence",result.getLong("sequence")).put("receipt",handoff);
        // The native journal checks the host signature and records the
        // receipt before returning a snapshot-reconciliation obligation.
        String accepted=file.requestDirect(accept.toString());
        return reconcileResearchSnapshot(new JSONObject(accepted),accepted);
    }
    private JSONObject signChallenge(JSONObject challenge)throws Exception{
        NexusCorpusClient.require(researchIssuer.equals(challenge.getString("issuer")),"E_AUTHORITY: exact association signer differs");
        String digest=challenge.getString("digest");NexusCorpusClient.digest(digest);
        Signature signer=Signature.getInstance("Ed25519");signer.initSign(researchSigningKey);
        signer.update(digest.getBytes(StandardCharsets.US_ASCII));
        return new JSONObject().put("publicKey",researchPublicKey).put("signature",hex(signer.sign()));
    }
    private String completeCollection(NativePackage file,JSONObject request,JSONObject result,String returned)throws Exception{
        if(!"advance".equals(request.optString("operation"))||!"association".equals(result.optString("phase"))||
            result.isNull("externalAssociation")||researchSigningKey==null)return returned;
        JSONObject intent=result.getJSONObject("externalAssociation").getJSONObject("body");
        NexusCorpusClient.require(request.getString("run").equals(intent.getString("run"))&&
            result.getString("task").equals(intent.getString("task"))&&nativeNamespace.equals(intent.getString("nativeNamespace"))&&
            researchIssuer.equals(intent.getString("issuer")),"E_AUTHORITY: exact independent association task required");
        JSONObject retained=result.optJSONObject("externalReceipt");
        if(retained!=null&&!"pending".equals(retained.getJSONObject("body").getJSONObject("receipt").getString("state")))
            return reconcileExternalReceipt(result,returned,retained);
        JSONObject mutation=approvedMutation(intent.getJSONObject("externalRequest"));
        JSONArray effects=mutation.getJSONArray("operations");
        NexusCorpusClient.require(effects.length()==1&&"associate-character-knowledge".equals(effects.getJSONObject(0).getString("operation"))&&
            intent.getString("identity").equals(effects.getJSONObject(0).getJSONObject("arguments").getString("canonicalId"))&&
            intent.getString("requestDigest").equals(mutation.getString("ownerContext")),"E_AUTHORITY: collection may only associate its exact independently admitted Character");
        JSONObject base=new JSONObject().put("method","nativeCollection").put("run",intent.getString("run")).put("task",intent.getString("task"));
        JSONObject preflight=NexusCorpusClient.copy(base).put("operation","externalAssociationPreflight");
        JSONObject challenge=new JSONObject(file.requestDirect(preflight.toString()));
        preflight.put("proof",signChallenge(challenge));
        JSONObject verified=new JSONObject(file.requestDirect(preflight.toString()));
        NexusCorpusClient.require(verified.getBoolean("verifiedHostKey")&&verified.getString("digest").equals(challenge.getString("digest")),
            "E_AUTHORITY: native association preflight did not verify actual host key");
        JSONObject receipt=store.mutate(client,mutation);
        JSONObject digestRequest=NexusCorpusClient.copy(base).put("operation","externalAssociationReceiptDigest").put("receipt",receipt);
        JSONObject digest=new JSONObject(file.requestDirect(digestRequest.toString()));
        JSONObject handoff=new JSONObject().put("body",digest.getJSONObject("body")).put("proof",signChallenge(digest));
        String accepted=file.requestDirect(NexusCorpusClient.copy(base).put("operation","externalAssociationHandoff").put("receipt",handoff).toString());
        return reconcileExternalReceipt(new JSONObject(accepted),accepted,handoff);
    }
    String complete(NativePackage file,String request,String returned)throws IOException {
        try{JSONObject result=new JSONObject(returned);JSONObject envelope=new JSONObject(request);
            String method=envelope.getString("method");
            if("nativeResearch".equals(method))return completeResearch(file,envelope,result,returned);
            if("nativeCollection".equals(method))return completeCollection(file,envelope,result,returned);
            if("external-canonical-required".equals(result.optString("status"))){
                // Defensive mixed-version handling: ordinary K07 requests
                // never get authority to commit an external legacy effect.
                throw new IOException("E_PERMISSION: ordinary K07 requests cannot execute external canonical mutations");
            }
            return returned;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_PENDING: canonical operation remains bound to its retained authority transaction",error);}
    }
}
