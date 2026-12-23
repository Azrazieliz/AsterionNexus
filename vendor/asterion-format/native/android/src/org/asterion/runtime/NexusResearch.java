package org.asterion.runtime;

import android.os.CancellationSignal;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** Phone-host adapter for one bounded E09 research activation. Only explicit
 * owner-granted immutable Nexus snapshots may be searched. Native E09 owns
 * the cursor, selected evidence, inference, and review; this adapter supplies
 * authenticated provider observations and actual original descriptors. */
public final class NexusResearch {
    private final NexusCorpusClient client;
    private final NexusCorpusStore store;
    private final WebResearch web;
    private final String issuer, publicKey, networkScope, providerPackage, providerSigner;
    private final PrivateKey signingKey;
    private final JSONArray snapshots;
    private final int pageSize;
    private final long maximumOriginalBytes, maximumReceiptBytes;
    private final AtomicLong cancellations=new AtomicLong();
    private volatile CancellationSignal active;
    private CalibrationGrant calibration;
    /** Separately supplied, trusted original-use authorization and two
     * independent idempotent sinks. The blind-review sink receives neither
     * the prediction package nor a proposed label. These are owner host
     * capabilities, not capabilities supplied by a native intelligence. */
    public interface CalibrationGrant{
        JSONObject authorize(JSONObject exactRequirements)throws Exception;
        void retainPrediction(JSONObject prediction)throws Exception;
        void retainBlindReview(JSONObject blindReview)throws Exception;
    }
    boolean hasCalibrationGrant(){return calibration!=null;}
    synchronized void bindCalibrationGrant(CalibrationGrant grant)throws IOException{
        NexusCorpusClient.require(calibration==null&&grant!=null,"E_PERMISSION: one separate calibration transfer grant");
        calibration=grant;
    }

    private NexusResearch(JSONObject options,NexusCorpusClient client,NexusCorpusStore store,
            String publicKey,PrivateKey signingKey,int pageSize,long maximumReceiptBytes)throws Exception {
        JSONObject c=options.getJSONObject("taskRuntime").getJSONObject("research");
        JSONObject grant=c.optJSONObject("nexusOriginalCapture"),webGrant=c.optJSONObject("webOriginalCapture");
        NexusCorpusClient.require((grant!=null||webGrant!=null)&&c.getBoolean("executionAuthorized")&&c.getBoolean("researchGrant")&&
            (grant==null||(client!=null&&store!=null)),"E_PERMISSION: explicit authorized research transport required");
        if(client!=null&&client.isEmbedded()){
            NexusCorpusClient.require(grant!=null&&!options.getJSONObject("taskRuntime").has("canonicalAuthority"),
                "E_PERMISSION: embedded research cannot delegate canonical effects");
            NexusCorpusClient.require(!c.has("externalCanonicalAuthority")&&!c.has("canonicalAuthority"),
                "E_PERMISSION: embedded research uses native K07, never external delegation");
        }
        issuer=NexusCorpusClient.nonempty(c,"hostIssuer");networkScope=NexusCorpusClient.nonempty(c,"networkScope");
        providerPackage=grant==null?null:NexusCorpusClient.nonempty(grant,"providerPackage");providerSigner=grant==null?null:NexusCorpusClient.nonempty(grant,"providerSigner");
        if(grant!=null)NexusCorpusClient.digest(providerSigner);NexusCorpusClient.digest(publicKey);
        NexusCorpusClient.require((grant==null||client.matchesProvider(providerPackage,providerSigner))&&signingKey!=null,
            "E_AUTHORITY: exact authorized research provider and opening host signer required");
        maximumOriginalBytes=c.getLong("maximumOriginalBytes");
        NexusCorpusClient.require(maximumOriginalBytes>0&&maximumOriginalBytes<=(1L<<34)&&pageSize>0&&pageSize<=256&&pageSize<=c.getInt("maximumHits")&&
            maximumReceiptBytes>=4096&&maximumReceiptBytes<=16L*1024*1024,"E_RESOURCE: bounded research page and receipt");
        this.client=client;this.store=store;this.publicKey=publicKey;this.signingKey=signingKey;
        this.pageSize=pageSize;this.maximumReceiptBytes=maximumReceiptBytes;
        web=webGrant==null?null:new WebResearch(webGrant,maximumOriginalBytes,pageSize,maximumReceiptBytes);
        snapshots=grant==null?new JSONArray():new JSONArray(grant.getJSONArray("snapshots").toString());
        NexusCorpusClient.require((grant==null||snapshots.length()>0)&&snapshots.length()<=4096,"E_PERMISSION: exact approved snapshot set required");
        JSONObject capabilities=grant==null?null:client.capabilities();Set<String> ids=new HashSet<>();
        for(int i=0;i<snapshots.length();i++){
            JSONObject approved=snapshots.getJSONObject(i);String id=approved.getString("id");
            NexusCorpusClient.require(ids.add(id),"E_CONFLICT: repeated research snapshot");
            validateSnapshot(approved,store.snapshot(id),capabilities);
        }
    }

    /** Caller supplies the already-authorized E09 host options and its
     * existing private signer. The adapter never creates its own trust root. */
    public static NativePackage open(File file,JSONObject ownerOptions,NexusCorpusClient client,NexusCorpusStore store,
            String publicKey,PrivateKey signingKey,int pageSize,long maximumReceiptBytes)throws IOException {
        try{
            JSONObject frozen=NexusCorpusClient.copy(ownerOptions);
            NexusResearch research=new NexusResearch(frozen,client,store,publicKey,signingKey,pageSize,maximumReceiptBytes);
            NativePackage runtime=client!=null&&client.isEmbedded()
                ?NativePackage.openEmbedded(file,frozen.toString(),client):new NativePackage(file,frozen.toString());
            try{runtime.bindNexusResearch(research);return runtime;}
            catch(IOException|RuntimeException error){runtime.close();throw error;}
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_AUTHORITY: exact E09 Nexus research host opening",error);}
    }

    public static NativePackage openWeb(File file,JSONObject ownerOptions,String publicKey,PrivateKey signingKey,int pageSize,long maximumReceiptBytes)throws IOException {
        return open(file,ownerOptions,null,null,publicKey,signingKey,pageSize,maximumReceiptBytes);
    }

    /** Ephemeral owner-provided opening capability. Neither an Intent nor an
     * Android persisted work ID supplies credentials or source authority. */
    public static final class WorkspaceGrant {
        private final File exactFile;
        private final JSONObject options;
        private final NexusCorpusClient client;
        private final NexusCorpusStore store;
        private final String publicKey;
        private final PrivateKey key;
        private final int pageSize;
        private final long receiptBytes;
        private final NexusCanonicalActions canonical;
        private final CalibrationGrant calibration;
        public WorkspaceGrant(File file,JSONObject options,NexusCorpusClient client,NexusCorpusStore store,
                String publicKey,PrivateKey key,int pageSize,long receiptBytes,NexusCanonicalActions canonical)throws Exception{
            this(file,options,client,store,publicKey,key,pageSize,receiptBytes,canonical,null);
        }
        public WorkspaceGrant(File file,JSONObject options,NexusCorpusClient client,NexusCorpusStore store,
                String publicKey,PrivateKey key,int pageSize,long receiptBytes,NexusCanonicalActions canonical,CalibrationGrant calibration)throws Exception{
            this.exactFile=file.getCanonicalFile();
            this.options=NexusCorpusClient.copy(options);
            NexusCorpusClient.require(exactFile.isFile()&&!this.options.has("create"),"E_PERMISSION: existing exact native research file required");
            this.client=client;this.store=store;this.publicKey=publicKey;this.key=key;
            this.pageSize=pageSize;this.receiptBytes=receiptBytes;this.canonical=canonical;this.calibration=calibration;
            NexusCorpusClient.require(client==null||!client.isEmbedded()||canonical==null,
                "E_PERMISSION: embedded research cannot delegate canonical writes");
            if(calibration!=null)NexusCorpusClient.require(this.options.getJSONObject("taskRuntime").getJSONObject("research")
                .getJSONObject("portraitCalibrationCapture").getBoolean("enabled"),"E_PERMISSION: native calibration transfer must be separately authorized");
        }
        public NativePackage open(File file,boolean componentAllowed)throws Exception{
            NexusCorpusClient.require(exactFile.equals(file.getCanonicalFile()),"E_AUTHORITY: research opening cannot retarget another file");
            JSONObject actual=NexusCorpusClient.copy(options);
            if(!componentAllowed)actual.remove("wasm");
            NativePackage result=NexusResearch.open(file,actual,client,store,publicKey,key,pageSize,receiptBytes);
            try{if(canonical!=null)result.bindCanonicalAuthority(canonical);if(calibration!=null)result.bindResearchCalibration(calibration);return result;}
            catch(Exception failure){result.close();throw failure;}
        }
    }

    boolean bindsLibrary(NexusCorpusClient library){
        return client!=null&&client.isEmbedded()?client==library:library==null;
    }
    private void validateSnapshot(JSONObject approved,JSONObject actual,JSONObject capabilities)throws Exception{
        for(String key:new String[]{"id","revision","taxonomyRevision","queryDigest"})
            NexusCorpusClient.require(approved.getString(key).equals(actual.getString(key)),"E_STALE: immutable research snapshot "+key+" changed");
        NexusCorpusClient.require(actual.getString("canonicalAuthority").equals(capabilities.getString("canonicalAuthority"))&&
            actual.getString("authorityEpoch").equals(capabilities.getString("authorityEpoch")),"E_AUTHORITY: source provider epoch changed");
        JSONArray purposes=actual.getJSONArray("purposes");boolean allowed=false,construction=false;
        for(int i=0;i<purposes.length();i++){allowed|="research".equals(purposes.getString(i));construction|="construct_owned_file".equals(purposes.getString(i));}
        NexusCorpusClient.require(!approved.optBoolean("constructionAuthorized",false)||construction,"E_PERMISSION: owner-approved construction use requires actual separate snapshot authority");
        NexusCorpusClient.require(allowed&&actual.getLong("assetCount")>=0,"E_PERMISSION: existing research purpose grant required");
        if(client.isEmbedded()){
            NexusCorpusClient.require(construction==approved.getBoolean("constructionAuthorized"),
                "E_PERMISSION: exact separately approved construction scope required");
            NexusCorpusClient.validateResearchAuthorization(actual,approved.getString("authorizationId"),construction);
        }
    }
    private JSONObject approved(String id)throws Exception{
        for(int i=0;i<snapshots.length();i++){JSONObject row=snapshots.getJSONObject(i);if(id.equals(row.getString("id")))return row;}
        throw new IOException("E_SCOPE: original is outside the opening research snapshot set");
    }
    private JSONObject live(JSONObject approved)throws Exception{
        JSONObject snapshot=store.snapshot(approved.getString("id")),capabilities=client.capabilities();
        validateSnapshot(approved,snapshot,capabilities);
        if(snapshot.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30000){
            snapshot=client.renew(snapshot);validateSnapshot(approved,snapshot,capabilities);store.retain(snapshot);
        }
        NexusCorpusClient.require(snapshot.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"E_REVOKED: current research snapshot grant");
        if(client.isEmbedded())client.checkResearchSnapshot(snapshot);
        return snapshot;
    }
    private static String hex(byte[] bytes){
        StringBuilder out=new StringBuilder(bytes.length*2);
        for(byte v:bytes){int n=v&255;out.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}
        return out.toString();
    }
    private JSONObject proof(JSONObject challenge)throws Exception{
        NexusCorpusClient.require(issuer.equals(challenge.getString("issuer")),"E_AUTHORITY: native challenge signer differs from owner grant");
        String digest=challenge.getString("digest");NexusCorpusClient.digest(digest);
        Signature signer=Signature.getInstance("Ed25519");signer.initSign(signingKey);
        signer.update(digest.getBytes(StandardCharsets.US_ASCII));
        return new JSONObject().put("publicKey",publicKey).put("signature",hex(signer.sign()));
    }
    private JSONObject invoke(NativePackage runtime,JSONObject request)throws Exception{
        return new JSONObject(runtime.requestDirect(request.put("method","nativeResearch").toString()));
    }
    private JSONObject request(String operation,String run,long sequence)throws Exception{
        return new JSONObject().put("operation",operation).put("run",run).put("expectedSequence",sequence);
    }
    private JSONObject verified(NativePackage runtime,JSONObject request)throws Exception{
        JSONObject challenge=invoke(runtime,request);
        request.put("proof",proof(challenge));JSONObject answer=invoke(runtime,request);
        NexusCorpusClient.require(answer.getBoolean("verifiedHostKey")&&challenge.getString("digest").equals(answer.getString("digest"))&&
            issuer.equals(answer.getString("issuer")),"E_AUTHORITY: native research preflight changed");
        return answer;
    }
    private void check(long token,CancellationSignal signal)throws IOException{
        NexusCorpusClient.require(token==cancellations.get()&&!Thread.currentThread().isInterrupted()&&!signal.isCanceled(),
            "E_CANCELLED: research paused at its signed native frontier");
    }
    void cancel(){cancellations.incrementAndGet();CancellationSignal signal=active;if(signal!=null)signal.cancel();}

    private JSONObject pin(JSONObject snapshot,JSONObject asset)throws Exception{
        NexusCorpusClient.validateAsset(asset);
        JSONObject p=new JSONObject().put("contract",NexusCorpusClient.CONTRACT).put("sourceKind","NEXUS")
            .put("providerPackage",providerPackage).put("providerSigner",providerSigner)
            .put("snapshotId",snapshot.getString("id")).put("snapshotRevision",snapshot.getString("revision"))
            .put("taxonomyRevision",snapshot.getString("taxonomyRevision")).put("claimsCanonicalTruth",false);
        for(String key:new String[]{"assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime","metadata",
                "canonicalAssociations","observations","ratings","corrections","sourceGroups"})p.put(key,asset.get(key));
        for(String key:new String[]{"provenance","groups","memoryRights"})if(asset.has(key)&&!asset.isNull(key))p.put(key,asset.get(key));
        return p;
    }
    private static boolean same(JSONObject a,JSONObject b)throws Exception{return NexusCorpusClient.canonicalJson(a).equals(NexusCorpusClient.canonicalJson(b));}
    private static boolean validLabel(String value,int maximum){
        if(value==null||value.trim().isEmpty()||value.getBytes(StandardCharsets.UTF_8).length>maximum)return false;
        for(int i=0;i<value.length();i++)if(Character.isISOControl(value.charAt(i)))return false;
        return true;
    }
    private static String label(JSONObject source,String key,int maximum){
        if(source==null||source.isNull(key))return null;
        Object actual=source.opt(key);return actual instanceof String&&validLabel((String)actual,maximum)?(String)actual:null;
    }
    private static boolean media(String requested,String mime){
        if("text".equals(requested))return WebResearch.textMime(mime);
        if(!"image".equals(requested))return false;
        return "image/png".equals(mime)||"image/apng".equals(mime)||"image/jpeg".equals(mime)||"image/webp".equals(mime)||
            "image/gif".equals(mime)||"image/tiff".equals(mime);
    }
    private JSONObject hit(JSONObject snapshot,JSONObject asset,String requested)throws Exception{
        if(!media(requested,asset.getString("mime"))||asset.getLong("originalBytes")<=0||asset.getLong("originalBytes")>maximumOriginalBytes)return null;
        JSONObject frozen=pin(snapshot,asset);
        // Nexus sourceGroups are structural collection/location witnesses,
        // not independent work identities. Preserve the full objects in the
        // pin; choose a label only from actual asserted work/subject lineage.
        String group=researchGroup(frozen,client.isEmbedded());
        if(group==null)return null; // No research admission; ordinary Library reading remains available.
        String identity=NexusCorpusClient.sha256(frozen);
        JSONObject metadata=asset.getJSONObject("metadata"),provenance=asset.optJSONObject("provenance");
        String locator=label(provenance,"originalLocator",2048);
        if(locator==null)locator=label(provenance,"originalUrl",2048);
        if(locator==null)locator=label(metadata,"originalLocator",2048);
        if(locator==null)locator="nexus:"+identity;
        JSONObject h=new JSONObject().put("id",identity).put("locator",locator).put("sourceGroup",group).put("originalPin",frozen);
        String title=label(metadata,"title",8192),snippet=label(metadata,"description",8192);
        if(title!=null)h.put("title",title);if(snippet!=null)h.put("snippet",snippet);
        return h;
    }
    static String researchGroup(JSONObject pin,boolean embedded)throws Exception{
        String group=label(pin.optJSONObject("provenance"),"sourceWork",512);
        JSONArray groups=pin.optJSONArray("groups");
        if(groups!=null)for(int i=0;i<groups.length();i++){
            Object value=groups.get(i);
            NexusCorpusClient.require(value instanceof String&&validLabel((String)value,4096),
                "E_EVIDENCE: actual source grouping malformed");
            if(group==null&&validLabel((String)value,512))group=(String)value;
        }
        if(!embedded&&group==null){
            JSONArray legacy=pin.getJSONArray("sourceGroups");
            for(int i=0;i<legacy.length();i++){
                Object value=legacy.get(i);
                if(value instanceof String&&validLabel((String)value,512)){group=(String)value;break;}
            }
        }
        return group;
    }
    private static long now(){return System.currentTimeMillis()/1000;}
    // The host's signed native handoff keeps the whole mixed token. Neither
    // side shares or derives the other's cursor or receives the other's grant.
    static final class MixedDiscovery {
        final String digest,active;
        final JSONObject nexus,web;
        private MixedDiscovery(String digest,String active,JSONObject nexus,JSONObject web){
            this.digest=digest;this.active=active;this.nexus=nexus;this.web=web;
        }
        static MixedDiscovery open(String digest,JSONObject cursor)throws Exception{
            if(cursor!=null&&"mixed".equals(cursor.optString("transport"))){
                NexusCorpusClient.require(cursor.length()==5&&cursor.has("nexus")&&cursor.has("web")&&
                    digest.equals(cursor.getString("queryDigest")),"E_SCOPE: exact mixed discovery cursor");
                JSONObject n=side(cursor,"nexus",digest),w=side(cursor,"web",digest);
                String active=cursor.getString("next");
                NexusCorpusClient.require(("nexus".equals(active)&&n!=null)||("web".equals(active)&&w!=null),
                    "E_SCOPE: exhausted mixed discovery side cannot restart");
                return new MixedDiscovery(digest,active,n,w);
            }
            JSONObject n=cursor==null?new JSONObject().put("queryDigest",digest).put("snapshotIndex",0).put("ordinal",0):cursor;
            checkSide(n,"nexus",digest);
            JSONObject w=new JSONObject().put("queryDigest",digest).put("transport","web").put("webProviderIndex",0);
            // Give independently authorized web evidence a bounded chance
            // even before a huge unclassified local roster is enumerated.
            return new MixedDiscovery(digest,"web",n,w);
        }
        private static JSONObject side(JSONObject cursor,String side,String digest)throws Exception{
            if(cursor.isNull(side))return null;
            JSONObject c=cursor.getJSONObject(side);checkSide(c,side,digest);return c;
        }
        private static void checkSide(JSONObject c,String side,String digest)throws Exception{
            boolean isWeb="web".equals(side);
            NexusCorpusClient.require(digest.equals(c.getString("queryDigest"))&&
                (isWeb?("web".equals(c.optString("transport"))&&c.getInt("webProviderIndex")>=0&&
                    (c.length()==3||(c.length()==4&&c.has("webContinue")))):
                    (!c.has("transport")&&c.length()==3&&c.getInt("snapshotIndex")>=0&&c.getLong("ordinal")>=0)),
                "E_SCOPE: source-specific discovery cursor changed transport or query");
        }
        MixedDiscovery peer(){
            if("web".equals(active))return nexus==null?null:new MixedDiscovery(digest,"nexus",nexus,web);
            return web==null?null:new MixedDiscovery(digest,"web",nexus,web);
        }
        Object advance(JSONObject successor)throws Exception{
            boolean usedWeb="web".equals(active);
            JSONObject old=usedWeb?web:nexus;
            if(successor!=null){
                checkSide(successor,active,digest);
                NexusCorpusClient.require(!NexusCorpusClient.canonicalJson(old).equals(NexusCorpusClient.canonicalJson(successor)),
                    "E_EVIDENCE: selected discovery side repeated its cursor");
            }
            JSONObject n=usedWeb?nexus:successor,w=usedWeb?successor:web;
            if(n==null&&w==null)return JSONObject.NULL;
            String next=usedWeb?(n==null?"web":"nexus"):(w==null?"nexus":"web");
            String encoded=new JSONObject().put("queryDigest",digest).put("transport","mixed").put("next",next)
                .put("nexus",n==null?JSONObject.NULL:n).put("web",w==null?JSONObject.NULL:w).toString();
            NexusCorpusClient.require(encoded.getBytes(StandardCharsets.UTF_8).length<=4096,"E_LIMIT: exact mixed discovery continuation");
            return encoded;
        }
    }
    private JSONObject discover(JSONObject action,CancellationSignal signal,long token)throws Exception{
        // The signed native cursor binds the query, modality and goal. Search
        // is enumeration of real approved sources, not fabricated web hits.
        JSONObject query=new JSONObject().put("goal",action.getString("goal")).put("query",action.getString("query"))
            .put("media",action.getString("media")).put("locale",action.getString("locale")).put("networkScope",networkScope);
        String queryDigest=NexusCorpusClient.sha256(query);
        JSONObject cursor=action.isNull("continuation")?null:new JSONObject(action.getString("continuation"));
        if(cursor!=null)NexusCorpusClient.require(queryDigest.equals(cursor.getString("queryDigest")),"E_SCOPE: discovery continuation changed query");
        // Legacy web cursors are retained only after exhausting Nexus, so
        // replays may proceed without restarting the completed local side.
        if((cursor!=null&&"web".equals(cursor.optString("transport")))||snapshots.length()==0){
            NexusCorpusClient.require(web!=null&&(cursor==null||"web".equals(cursor.optString("transport"))),
                "E_PERMISSION: actual authorized web transport required");
            return web.discover(action,queryDigest,cursor,signal);
        }
        if(web==null){
            NexusCorpusClient.require(cursor==null||!cursor.has("transport"),"E_PERMISSION: retained web discovery grant unavailable");
            return discoverNexus(action,queryDigest,cursor,signal,token);
        }
        return discoverAuthorizedPage(MixedDiscovery.open(queryDigest,cursor),
            side->discoverMixedPage(action,queryDigest,side,signal,token));
    }
    @FunctionalInterface interface DiscoveryPage{JSONObject fetch(MixedDiscovery side)throws Exception;}
    static JSONObject discoverAuthorizedPage(MixedDiscovery mixed,DiscoveryPage page)throws Exception{
        try{return page.fetch(mixed);}
        catch(Exception unavailable){
            // Integrity, scope, cancellation and malformed results must not
            // activate the peer. Each actual fetch rechecks cancellation.
            if(!sourceTransportCanBeDeferred(unavailable))throw unavailable;
            MixedDiscovery peer=mixed.peer();
            if(peer==null)throw unavailable;
            // The peer advances only its own cursor. Use the existing signed
            // receipt field: extra host keys are rejected by receiptDigest.
            try{return page.fetch(peer).put("reason","deferred-discovery:"+mixed.active);}
            catch(Exception alsoUnavailable){
                if(alsoUnavailable!=unavailable)alsoUnavailable.addSuppressed(unavailable);
                throw alsoUnavailable;
            }
        }
    }
    private JSONObject discoverMixedPage(JSONObject action,String queryDigest,MixedDiscovery mixed,CancellationSignal signal,long token)throws Exception{
        check(token,signal);
        JSONObject actual="web".equals(mixed.active)?web.discover(action,queryDigest,mixed.web,signal):
            discoverNexus(action,queryDigest,mixed.nexus,signal,token);
        JSONObject successor=actual.isNull("continuation")?null:new JSONObject(actual.getString("continuation"));
        return actual.put("continuation",mixed.advance(successor));
    }
    private JSONObject discoverNexus(JSONObject action,String queryDigest,JSONObject cursor,CancellationSignal signal,long token)throws Exception{
        int index=0;long ordinal=0;
        if(cursor!=null){index=cursor.getInt("snapshotIndex");ordinal=cursor.getLong("ordinal");}
        NexusCorpusClient.require(index>=0&&index<snapshots.length()&&ordinal>=0,"E_STALE: bounded discovery cursor");
        check(token,signal);JSONObject snapshot=live(snapshots.getJSONObject(index));String id=snapshot.getString("id");long count=snapshot.getLong("assetCount");
        NexusCorpusClient.require(ordinal<=count,"E_STALE: discovery cursor outside exact immutable population");
        JSONArray hits=new JSONArray();
        if(ordinal<count){
            JSONObject progress=store.progress(id);
            if(progress.getLong("assetCount")<=ordinal){
                NexusCorpusClient.require(!progress.getBoolean("assetComplete"),"E_INTEGRITY: retained snapshot ended before its immutable count");
                progress=store.advance(client,id,pageSize,1,false,signal);
            }
            check(token,signal);
            int wanted=(int)Math.min(pageSize,Math.min(count-ordinal,progress.getLong("assetCount")-ordinal));
            NexusCorpusClient.require(wanted>0,"E_PENDING: retained metadata cursor has not reached the requested page");
            JSONArray rows=store.assets(id,ordinal,wanted);
            NexusCorpusClient.require(rows.length()==wanted,"E_INTEGRITY: exact retained discovery metadata has a hole");
            long receiptBytes=512;
            for(int i=0;i<rows.length();i++){
                check(token,signal);JSONObject h=hit(snapshot,rows.getJSONObject(i),action.getString("media"));
                if(h!=null){
                    long bytes=h.toString().getBytes(StandardCharsets.UTF_8).length+32L;
                    if(receiptBytes+bytes>maximumReceiptBytes){
                        NexusCorpusClient.require(i>0,"E_RESOURCE: one original pin exceeds the granted discovery receipt extent");break;
                    }
                    receiptBytes+=bytes;hits.put(h);
                }
                ordinal++;
            }
        }
        if(ordinal==count){index++;ordinal=0;}
        Object next=index>=snapshots.length()?JSONObject.NULL:
            new JSONObject().put("queryDigest",queryDigest).put("snapshotIndex",index).put("ordinal",ordinal).toString();
        long expires=Math.min(now()+60,snapshot.getLong("expiresAtEpochMs")/1000);
        NexusCorpusClient.require(expires>now(),"E_REVOKED: discovery grant expired");
        return new JSONObject().put("status","ok").put("hits",hits).put("continuation",next).put("expires",expires);
    }
    @FunctionalInterface private interface LiveSource<T>{T run()throws Exception;}
    private static final class SourceTransportBlocked extends IOException {
        SourceTransportBlocked(Exception cause){super(cause.getMessage(),cause);}
    }
    static boolean sourceTransportCanBeDeferred(Throwable error){
        java.util.ArrayDeque<Throwable> pending=new java.util.ArrayDeque<>();
        java.util.Set<Throwable> seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        pending.add(error);boolean recoverable=false;
        while(!pending.isEmpty()){
            Throwable item=pending.remove();
            if(!seen.add(item))continue;
            if(seen.size()>16||item instanceof SecurityException||item instanceof javax.net.ssl.SSLException||
                item instanceof org.json.JSONException||item instanceof android.os.OperationCanceledException)return false;
            String message=item.getMessage();
            if(message!=null&&message.startsWith("E_")){
                boolean allowed=message.startsWith("E_UNAVAILABLE:")||message.startsWith("E_PENDING:")||
                    message.startsWith("E_EXPIRED:")||message.startsWith("E_REVOKED:");
                if(!allowed)return false;
                // A generic pending wrapper is not itself proof of a
                // provider/original transport issue.
                if(item.getCause()==null||!message.startsWith("E_PENDING:"))recoverable=true;
            }
            if(item instanceof java.net.ConnectException||item instanceof java.net.UnknownHostException||
                item instanceof java.net.NoRouteToHostException||item instanceof java.net.SocketTimeoutException)recoverable=true;
            if(item.getCause()!=null)pending.add(item.getCause());
            for(Throwable alternative:item.getSuppressed())pending.add(alternative);
        }
        return recoverable;
    }
    private static <T> T liveSource(LiveSource<T> call)throws Exception{
        try{return call.run();}
        catch(Exception failure){
            if(sourceTransportCanBeDeferred(failure))throw new SourceTransportBlocked(failure);
            throw failure;
        }
    }
    private JSONObject recover(NativePackage runtime,String run,long sequence,JSONObject required,
            CancellationSignal signal,long token)throws Exception{
        String key=required.getString("key");
        JSONObject preflight=verified(runtime,request("sourceHostPreflight",run,sequence).put("captureKey",key));
        JSONObject body=preflight.getJSONObject("body"),frozen=required.getJSONObject("pin");
        NexusCorpusClient.require(key.equals(body.getString("captureKey"))&&same(frozen,body.getJSONObject("pin"))&&
            same(required.getJSONObject("nativeIdentity"),body.getJSONObject("nativeIdentity")),"E_INTEGRITY: source retrieval preflight changed the reserved source");
        check(token,signal);
        if(WebResearch.CONTRACT.equals(frozen.optString("contract"))){
            NexusCorpusClient.require(web!=null,"E_PERMISSION: selected web original has no actual authorized transport");
            try(WebResearch.Original original=liveSource(()->web.acquire(frozen,body.getBoolean("constructionAuthorized"),signal))){
                check(token,signal);
                JSONObject capture=request("captureDigest",run,sequence).put("captureKey",key).put("sourceReceipt",original.receipt);
                if(original.construction!=null)capture.put("constructionReceipt",original.construction);
                JSONObject challenge=invoke(runtime,capture);
                NexusCorpusClient.require(key.equals(challenge.getJSONObject("body").getString("captureKey"))&&
                    same(frozen,challenge.getJSONObject("body").getJSONObject("pin")),"E_INTEGRITY: native web capture changed source pin");
                capture.put("operation","captureOriginal").put("path","/proc/self/fd/"+original.descriptor()).put("proof",proof(challenge));
                JSONObject captured=invoke(runtime,capture);check(token,signal);
                NexusCorpusClient.require(key.equals(captured.getString("captureKey"))&&run.equals(captured.getString("run"))&&
                    original.receipt.getString("originalSha256").equals(captured.getJSONObject("source").getString("sha256")),
                    "E_INTEGRITY: native capture changed actual web original bytes");
                return captured;
            }
        }
        JSONObject snapshot=liveSource(()->live(approved(frozen.getString("snapshotId"))));
        JSONObject asset=liveSource(()->store.asset(snapshot.getString("id"),frozen.getString("assetId")));
        NexusCorpusClient.require(same(frozen,pin(snapshot,asset)),"E_INTEGRITY: exact selected source pin changed");
        try(NexusCorpusClient.Original original=liveSource(()->client.original(snapshot,asset,"research",signal));
            NexusCorpusClient.Original construction=body.getBoolean("constructionAuthorized")?
                liveSource(()->client.original(snapshot,asset,"construct_owned_file",signal)):null){
            check(token,signal);original.checkLive();
            JSONObject capture=request("captureDigest",run,sequence).put("captureKey",key).put("sourceReceipt",original.receipt);
            if(construction!=null){construction.checkLive();capture.put("constructionReceipt",construction.receipt);}
            JSONObject challenge=invoke(runtime,capture);
            NexusCorpusClient.require(key.equals(challenge.getJSONObject("body").getString("captureKey"))&&
                same(frozen,challenge.getJSONObject("body").getJSONObject("pin")),"E_INTEGRITY: original capture challenge changed source");
            capture.put("operation","captureOriginal").put("path","/proc/self/fd/"+original.descriptor()).put("proof",proof(challenge));
            JSONObject captured=invoke(runtime,capture);original.checkLive();if(construction!=null)construction.checkLive();check(token,signal);
            NexusCorpusClient.require(key.equals(captured.getString("captureKey"))&&run.equals(captured.getString("run"))&&
                frozen.getString("originalSha256").equals(captured.getJSONObject("source").getString("sha256")),
                "E_INTEGRITY: native capture changed the original identity");
            return captured;
        }
    }
    private JSONArray requirements(NativePackage runtime,String run,long sequence)throws Exception{
        JSONObject response=invoke(runtime,request("sourceRequirements",run,sequence));
        NexusCorpusClient.require(run.equals(response.getString("run"))&&sequence==response.getLong("sequence"),"E_CONFLICT: research frontier changed");
        return response.getJSONArray("sources");
    }
    private String handoff(NativePackage runtime,String run,long sequence,String pending,JSONObject result,
            CancellationSignal signal,long token)throws Exception{
        check(token,signal);
        JSONObject challenge=invoke(runtime,request("receiptDigest",run,sequence).put("result",result));
        JSONObject body=challenge.getJSONObject("body");
        NexusCorpusClient.require(pending.equals(body.getString("requestDigest"))&&run.equals(body.getString("run"))&&
            networkScope.equals(body.getString("scope")),"E_SCOPE: exact pending transport receipt changed");
        JSONObject receipt=new JSONObject().put("body",body).put("proof",proof(challenge));
        check(token,signal);return runtime.requestDirect(request("handoff",run,sequence).put("method","nativeResearch").put("receipt",receipt).toString());
    }

    synchronized JSONObject calibrationCases(NativePackage runtime,JSONObject selected)throws Exception{
        NexusCorpusClient.require(calibration!=null,"E_PERMISSION: separate calibration transfer capability");
        JSONObject q=NexusCorpusClient.copy(selected).put("operation","portraitCalibrationCases");
        JSONObject result=invoke(runtime,q);
        NexusCorpusClient.require("asterion.research-portrait-calibration-cases/1".equals(result.getString("protocol"))&&
            selected.getString("run").equals(result.getString("run"))&&selected.getLong("expectedSequence")==result.getLong("sequence")&&
            !result.getBoolean("predictionScoresSupplied")&&!result.getBoolean("canonicalWrite"),"E_INTEGRITY: exact retained comparison case list");
        return result;
    }
    synchronized JSONObject transferCalibration(NativePackage runtime,JSONObject selected)throws Exception{
        CalibrationGrant grant=calibration;
        NexusCorpusClient.require(grant!=null,"E_PERMISSION: separate calibration transfer capability");
        long token=cancellations.get();CancellationSignal signal=new CancellationSignal();active=signal;
        try{
            check(token,signal);
            JSONObject requirements=invoke(runtime,NexusCorpusClient.copy(selected).put("operation","portraitCalibrationRequirements"));
            NexusCorpusClient.require("asterion.research-portrait-calibration-requirements/1".equals(requirements.getString("protocol"))&&
                selected.getString("run").equals(requirements.getString("run"))&&selected.getLong("expectedSequence")==requirements.getLong("sequence")&&
                issuer.equals(requirements.getString("issuer"))&&requirements.getBoolean("requiresSeparateSourceRights")&&
                !requirements.getBoolean("predictionScoresSupplied")&&!requirements.getBoolean("labelSupplied")&&!requirements.getBoolean("canonicalWrite"),
                "E_INTEGRITY: exact score-free original-use requirements");
            JSONObject rights=grant.authorize(NexusCorpusClient.copy(requirements));
            NexusCorpusClient.require(rights!=null,"E_PERMISSION: owner did not authorize independent calibration source use");
            check(token,signal);
            JSONObject captured=invoke(runtime,NexusCorpusClient.copy(selected).put("operation","capturePortraitPrediction").put("rights",rights));
            NexusCorpusClient.require("asterion.research-portrait-calibration-prediction/1".equals(captured.getString("protocol"))&&
                selected.getString("run").equals(captured.getString("run"))&&captured.getBoolean("independentReferenceRequired")&&
                !captured.getBoolean("labelSupplied")&&!captured.getBoolean("calibrationAccepted")&&!captured.getBoolean("canonicalWrite"),
                "E_INTEGRITY: actual unadjudicated retained prediction");
            JSONObject blind=captured.getJSONObject("blindReviewMaterial");
            NexusCorpusClient.require(!blind.getBoolean("predictionScoresSupplied"),"E_AUTHORITY: no prediction in independent reference material");
            JSONObject prediction=NexusCorpusClient.copy(captured);prediction.remove("blindReviewMaterial");
            check(token,signal);
            // The producer and independent reviewer have distinct sinks.
            // Repeating after interruption retains the same native package
            // and requires the sink to deduplicate exact original pair.
            grant.retainPrediction(prediction);
            check(token,signal);
            grant.retainBlindReview(NexusCorpusClient.copy(blind));
            return new JSONObject().put("capture",captured.getString("capture")).put("independentReferenceRequired",true)
                .put("calibrationAccepted",false).put("canonicalWrite",false);
        }finally{active=null;}
    }

    /** Reuse one existing signed transport step for the exact pending
     * per-series child chosen by the native population journal. The parent
     * cannot invent provider URLs, labels or permissions. */
    static boolean stillTransportBlocked(JSONObject actual){
        JSONObject decisions=actual.optJSONObject("decisions");
        if(decisions!=null)for(java.util.Iterator<String> it=decisions.keys();it.hasNext();){
            String decision=decisions.optString(it.next());
            if("include".equals(decision)||"exclude".equals(decision))return false;
        }
        String phase=actual.optString("phase");
        if("awaiting-host".equals(phase)){
            JSONObject pending=actual.optJSONObject("pending");return pending!=null&&!pending.optString("digest").isEmpty();
        }
        JSONArray recovery=actual.optJSONArray("sourceRecovery");
        return "investigating".equals(phase)&&recovery!=null&&recovery.length()>0;
    }
    private JSONObject preserveBlockedPopulationChild(NativePackage runtime,JSONObject parent,JSONObject dispatched,
            SourceTransportBlocked failure,long token)throws Exception{
        CancellationSignal signal=new CancellationSignal();
        check(token,signal);
        String run=dispatched.getString("run");
        JSONObject actual=invoke(runtime,request("inspect",run,dispatched.getLong("expectedSequence"))
            .put("namespace",parent.getString("producer")).put("consumerRevision",parent.getString("producerRevision")));
        check(token,signal);
        JSONObject objective=actual.getJSONObject("objective"),selected=parent.getJSONObject("active");
        NexusCorpusClient.require("asterion.native-research/1".equals(actual.getString("protocol"))&&run.equals(actual.getString("run"))&&
            parent.getString("producer").equals(actual.getString("producer"))&&parent.getString("producerRevision").equals(actual.getString("producerRevision"))&&
            "update-characters".equals(objective.getString("mode"))&&selected.getString("series").equals(objective.getString("seriesScope"))&&
            actual.getLong("sequence")>=dispatched.getLong("expectedSequence"),"E_INTEGRITY: blocked transport child differs from the signed population selection");
        if(!stillTransportBlocked(actual))throw failure;
        check(token,signal);
        JSONObject updated=invoke(runtime,request("populationDefer",parent.getString("run"),parent.getLong("sequence"))
            .put("namespace",parent.getString("producer")).put("consumerRevision",parent.getString("producerRevision"))
            .put("childRun",run).put("expectedChildSequence",actual.getLong("sequence")).put("deferReason","transport-blocked"));
        NexusCorpusClient.require("asterion.native-research-population/1".equals(updated.getString("protocol"))&&
            parent.getString("run").equals(updated.getString("run"))&&parent.getString("producer").equals(updated.getString("producer"))&&
            parent.getString("producerRevision").equals(updated.getString("producerRevision"))&&updated.getLong("sequence")>parent.getLong("sequence")&&
            updated.isNull("active")&&updated.getLong("deferredCount")==parent.getLong("deferredCount")+1,
            "E_INTEGRITY: exact signed population deferral did not persist");
        return updated;
    }
    synchronized String advancePopulation(NativePackage runtime,String encoded)throws IOException{
        long token=cancellations.get();
        try{
            JSONObject request=new JSONObject(encoded);
            JSONObject report=new JSONObject(runtime.requestDirect(encoded));
            NexusCorpusClient.require("asterion.native-research-population/1".equals(report.getString("protocol"))&&
                request.getString("run").equals(report.getString("run")),"E_INTEGRITY: exact population journal");
            JSONObject child=report.optJSONObject("nextHostStep");
            if(child==null)return report.toString();
            NexusCorpusClient.require("nativeResearch".equals(child.getString("method"))&&"advance".equals(child.getString("operation"))&&
                child.getString("run").equals(report.getJSONObject("active").getString("run")),
                "E_SCOPE: population transport is restricted to its active child");
            JSONObject actual;
            try{actual=new JSONObject(advance(runtime,child.toString()));}
            catch(SourceTransportBlocked unavailable){
                // Only an actual provider failure can take this path. Native
                // preview/admission/reconciliation errors cannot be deferred.
                return preserveBlockedPopulationChild(runtime,report,child,unavailable,token).toString();
            }
            NexusCorpusClient.require(child.getString("run").equals(actual.getString("run")),"E_INTEGRITY: population child's transport receipt");
            report.put("transportChild",new JSONObject().put("run",actual.getString("run"))
                .put("sequence",actual.getLong("sequence")).put("phase",actual.getString("phase")));
            return report.toString();
        }catch(IOException error){throw error;}catch(Exception error){
            throw new IOException("E_PENDING: inspect the durable population frontier before retrying",error);
        }
    }

    /** No unbounded background work: one native step and at most one source
     * page or one original restoration/acquisition per activation. A failed
     * transport never pretends that the source is definitively unavailable. */
    synchronized String advance(NativePackage runtime,String encoded)throws IOException{
        long token=cancellations.get();CancellationSignal signal=new CancellationSignal();active=signal;
        try{
            JSONObject envelope=new JSONObject(encoded);String run=envelope.getString("run");
            check(token,signal);String returned=runtime.requestDirect(encoded);
            JSONObject report=new JSONObject(returned);
            NexusCorpusClient.require("asterion.native-research/1".equals(report.getString("protocol"))&&run.equals(report.getString("run")),"E_INTEGRITY: native research run changed");
            String phase=report.getString("phase");long sequence=report.getLong("sequence");
            if("awaiting-host".equals(phase)){
                String pending=report.getJSONObject("pending").getString("digest");
                JSONObject verified=verified(runtime,request("hostPreflight",run,sequence));
                JSONObject body=verified.getJSONObject("body");
                NexusCorpusClient.require(networkScope.equals(body.getString("networkScope"))&&pending.equals(body.getString("requestDigest")),
                    "E_SCOPE: pending effect is outside the opening Nexus research grant");
                JSONObject action=verified.getJSONObject("request").getJSONObject("action");
                if("discover".equals(action.getString("kind")))return handoff(runtime,run,sequence,pending,
                    liveSource(()->discover(action,signal,token)),signal,token);
                NexusCorpusClient.require("acquire".equals(action.getString("kind")),"E_OPERATION: unsupported research transport effect");
                JSONArray requirements=requirements(runtime,run,sequence);JSONObject selected=null;
                for(int i=0;i<requirements.length();i++){
                    JSONObject row=requirements.getJSONObject(i);if(pending.equals(row.getString("key"))){selected=row;break;}
                }
                JSONObject source;
                if(selected!=null){
                    JSONObject captured=recover(runtime,run,sequence,selected,signal,token);sequence=captured.getLong("sequence");source=captured.getJSONObject("source");
                }else{
                    JSONObject status=invoke(runtime,request("captureStatus",run,sequence).put("captureKey",pending));
                    source=status.getJSONObject("source");
                }
                long expires=Math.min(now()+60,source.getLong("expires"));
                NexusCorpusClient.require(expires>now(),"E_REVOKED: captured original authority expired before handoff");
                return handoff(runtime,run,sequence,pending,new JSONObject().put("status","ok").put("source",source).put("expires",expires),signal,token);
            }
            if("investigating".equals(phase)||"review".equals(phase)||"approved".equals(phase)||"admitting".equals(phase)||"admitted".equals(phase)){
                JSONArray required=requirements(runtime,run,sequence);
                if(required.length()>0){
                    JSONObject captured=recover(runtime,run,sequence,required.getJSONObject(0),signal,token);
                    return invoke(runtime,request("inspect",run,captured.getLong("sequence"))).toString();
                }
                if("admitted".equals(phase)&&report.optBoolean("constructionQueueRenewalRequired",false))
                    return invoke(runtime,request("renewConstructionQueue",run,sequence)).toString();
            }
            return returned;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_PENDING: exact native research frontier remains resumable",error);}
        finally{active=null;}
    }
}
