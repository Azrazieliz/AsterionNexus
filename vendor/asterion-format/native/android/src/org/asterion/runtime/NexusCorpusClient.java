package org.asterion.runtime;

import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Asterion's consumer of the explicitly versioned Nexus corpus contract.
 * This is a REQUIRED PARTNER contract, not a claim that the selected-original
 * Nexus provider already implements these calls. The embedding owner supplies
 * the installed provider URI and certificate. No endpoint is guessed.
 *
 * Android transport semantics: developer.android.com/reference/android/content/
 * ContentProviderClient. Originals remain at the provider; each bounded native
 * evidence operation holds one actual read descriptor until it completes. */
public final class NexusCorpusClient implements Closeable {
    public static final String CONTRACT="asterion.nexus-corpus/1";
    private static final String PREFIX="asterion.corpus.v1.";
    private final Context context;
    private final String providerPackage,certificate;
    private final Uri endpoint;
    private final ContentProviderClient client;
    private final int maximumReplyBytes;
    private final boolean embedded;
    private boolean closed;
    private JSONObject capabilities;

    public NexusCorpusClient(Context context,Uri endpoint,String providerPackage,String certificate,int maximumReplyBytes) throws IOException {
        this(context,endpoint,providerPackage,certificate,maximumReplyBytes,false);
    }
    /** Same-APK source binding: existing Android Library permissions, never a new collection grant. */
    public static NexusCorpusClient embedded(Context context) throws IOException {
        require(context!=null,"E_AUTHORITY: Nexus application context required");
        String pkg=context.getPackageName();
        try{return new NexusCorpusClient(context,Uri.parse("content://"+pkg+".corpus"),pkg,NexusOriginalImport.signer(context,pkg),256*1024,true);}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_AUTHORITY: embedded Nexus host identity",e);}
    }
    private NexusCorpusClient(Context context,Uri endpoint,String providerPackage,String certificate,int maximumReplyBytes,boolean embedded) throws IOException {
        require(context!=null&&endpoint!=null&&"content".equals(endpoint.getScheme())&&endpoint.getAuthority()!=null&&
            endpoint.getQuery()==null&&endpoint.getFragment()==null,"E_AUTHORITY: explicit installed corpus endpoint required");
        require(providerPackage!=null&&providerPackage.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")&&
            certificate!=null&&certificate.matches("[0-9a-f]{64}"),"E_AUTHORITY: pinned Nexus application certificate required");
        require(maximumReplyBytes>=4096&&maximumReplyBytes<=512*1024,"E_RESOURCE: bounded Android Binder metadata reply required");
        this.context=context.getApplicationContext();this.endpoint=endpoint;this.providerPackage=providerPackage;
        this.certificate=certificate;this.maximumReplyBytes=maximumReplyBytes;this.embedded=embedded;
        require(!embedded||this.context.getPackageName().equals(providerPackage),"E_AUTHORITY: embedded Nexus must share the host application");
        checkProvider(endpoint);client=this.context.getContentResolver().acquireUnstableContentProviderClient(endpoint);
        require(client!=null,"E_UNAVAILABLE: configured Nexus corpus provider unavailable");
    }
    static void require(boolean value,String reason) throws IOException {if(!value)throw new IOException(reason);}
    static String nonempty(JSONObject object,String key) throws Exception {
        String text=object.getString(key);require(!text.isEmpty()&&text.length()<=8192,"E_SCHEMA: bounded "+key);return text;
    }
    static void digest(String value)throws IOException {require(value!=null&&value.matches("[0-9a-f]{64}"),"E_INTEGRITY: SHA-256 required");}
    static JSONObject copy(JSONObject value)throws Exception {return new JSONObject(value.toString());}
    static String canonicalJson(Object value)throws Exception {
        if(value==null||value==JSONObject.NULL)return "null";
        if(value instanceof JSONObject){JSONObject object=(JSONObject)value;List<String> keys=new ArrayList<>();
            Iterator<String> iterator=object.keys();while(iterator.hasNext())keys.add(iterator.next());Collections.sort(keys);
            StringBuilder result=new StringBuilder("{");for(String key:keys){if(result.length()>1)result.append(',');
                result.append(JSONObject.quote(key)).append(':').append(canonicalJson(object.get(key)));}return result.append('}').toString();}
        if(value instanceof JSONArray){JSONArray array=(JSONArray)value;StringBuilder result=new StringBuilder("[");
            for(int i=0;i<array.length();i++){if(i>0)result.append(',');result.append(canonicalJson(array.get(i)));}return result.append(']').toString();}
        if(value instanceof String)return JSONObject.quote((String)value);
        if(value instanceof Number)return JSONObject.numberToString((Number)value);
        if(value instanceof Boolean)return value.toString();throw new IOException("E_SCHEMA: native JSON value required");
    }
    static String sha256(JSONObject value)throws Exception {return sha256Text(canonicalJson(value));}
    static String sha256Text(String value)throws Exception {
        byte[] bytes=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder text=new StringBuilder(64);for(byte b:bytes)text.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return text.toString();
    }
    private void checkProvider(Uri uri)throws IOException {
        try{require(!closed&&"content".equals(uri.getScheme())&&endpoint.getAuthority().equals(uri.getAuthority())&&
                uri.getFragment()==null,"E_AUTHORITY: corpus URI escaped configured provider");
            ProviderInfo info=context.getPackageManager().resolveContentProvider(uri.getAuthority(),0);
            require(info!=null&&providerPackage.equals(info.packageName)&&certificate.equals(NexusOriginalImport.signer(context,providerPackage))&&
                (!embedded||(!info.exported&&info.applicationInfo.uid==android.os.Process.myUid())),
                "E_AUTHORITY: Nexus provider ownership or signing certificate changed");
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_AUTHORITY: cannot verify corpus provider",error);}
    }
    private JSONObject call(String operation,JSONObject request)throws IOException {
        return call(operation,request,maximumReplyBytes);
    }
    private synchronized JSONObject call(String operation,JSONObject request,int replyBytes)throws IOException {
        try{require(replyBytes>=4096&&replyBytes<=maximumReplyBytes,"E_RESOURCE: admitted Nexus reply budget");
            checkProvider(endpoint);require(!Thread.currentThread().isInterrupted(),"E_CANCELLED: corpus operation interrupted");
            JSONObject body=copy(request).put("contract",CONTRACT);String text=body.toString();
            require(text.getBytes(StandardCharsets.UTF_8).length<=replyBytes,"E_RESOURCE: corpus request exceeds admitted metadata slice");
            Bundle extras=new Bundle();extras.putInt("protocol_version",1);extras.putString("request_json",text);
            extras.putInt("maximum_reply_bytes",replyBytes);
            Bundle reply=client.call(PREFIX+operation,null,extras);
            require(reply!=null,"E_UNAVAILABLE: Nexus corpus contract not implemented");String encoded=reply.getString("result_json");
            require(encoded!=null&&encoded.getBytes(StandardCharsets.UTF_8).length<=replyBytes,"E_RESOURCE: Nexus corpus reply extent");
            JSONObject result=new JSONObject(encoded);require(CONTRACT.equals(result.optString("contract")),"E_UNSUPPORTED: Nexus corpus contract version");
            require(operation.equals(result.optString("operation"))&&body.getString("requestId").equals(result.optString("requestId")),
                "E_INTEGRITY: corpus reply is not bound to the exact request");
            checkProvider(endpoint);
            if(!result.optBoolean("ok"))throw new IOException("E_PARTNER_"+result.optString("code","UNAVAILABLE")+": "+result.optString("reason","Nexus corpus operation incomplete"));
            return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_UNAVAILABLE: Nexus corpus transport failed; retain the exact cursor/idempotency key",error);}
    }
    private static JSONObject request()throws Exception {return new JSONObject().put("requestId",UUID.randomUUID().toString());}
    public synchronized JSONObject capabilities()throws IOException {
        try{JSONObject result=call("capabilities",request());JSONArray operations=result.getJSONArray("operations");
            Set<String> supported=new HashSet<>();for(int i=0;i<operations.length();i++)supported.add(operations.getString(i));
            String[] required=embedded?new String[]{"collections","libraryChildren","libraryMetadata","libraryOriginal","libraryRetainedSearch","begin","page","original","renew","changes","release","inventoryBegin","inventoryStatus","inventoryPage","inventoryMetadata","inventoryOriginal","inventoryVerify","inventoryResume","inventoryCancel","migration"}:
                new String[]{"begin","page","original","renew","taxonomy","canonical","mutationStatus","changes","release"};
            for(String op:required)require(supported.contains(op),"E_UNSUPPORTED: Nexus corpus partner lacks "+op);
            if(embedded){
                require(result.getBoolean("embeddedHost")&&"inherited-full-library".equals(result.getString("libraryRead"))&&
                    !result.getBoolean("requiresCollectionApproval")&&"migration-source-only".equals(result.getString("canonicalMode"))&&
                    !result.getBoolean("idempotentCanonicalTransactions")&&result.getJSONArray("canonicalOperations").length()==0,
                    "E_AUTHORITY: embedded Nexus is a read-only source, not a canonical writer");
            }else require("single-authority".equals(result.getString("canonicalMode"))&&result.getBoolean("immutableSnapshots")&&
                result.getBoolean("idempotentCanonicalTransactions"),"E_INCOMPATIBLE: immutable corpus and one canonical authority required");
            nonempty(result,"canonicalAuthority");nonempty(result,"authorityEpoch");capabilities=copy(result);return copy(result);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: Nexus capability contract",error);}
    }
    /** The external canonical delegation API is never usable with an embedded host. */
    public boolean isEmbedded(){return embedded;}
    public boolean matchesProvider(String pkg,String signer){return providerPackage.equals(pkg)&&certificate.equals(signer);}
    private void requireEmbedded()throws IOException {
        require(embedded,"E_PERMISSION: same-APK Nexus Library binding required");
        if(capabilities==null)capabilities();
        checkProvider(endpoint);
    }
    public JSONObject collections()throws IOException {return collections(maximumReplyBytes);}
    private synchronized JSONObject collections(int replyBytes)throws IOException {
        try{requireEmbedded();JSONObject result=call("collections",request(),replyBytes);result.getJSONArray("collections");return result;}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: Library collections",e);}
    }
    public JSONObject libraryChildren(String collectionId,String folderToken,String cursor,int limit)throws IOException {
        return libraryChildren(collectionId,folderToken,cursor,limit,maximumReplyBytes);
    }
    private synchronized JSONObject libraryChildren(String collectionId,String folderToken,String cursor,int limit,int replyBytes)throws IOException {
        try{requireEmbedded();require(collectionId!=null&&!collectionId.isEmpty()&&limit>=1&&limit<=100,"E_RESOURCE: bounded Library page");
            JSONObject result=call("libraryChildren",request().put("collectionId",collectionId)
                .put("folderToken",folderToken==null?JSONObject.NULL:folderToken).put("cursor",cursor==null?JSONObject.NULL:cursor).put("limit",limit),replyBytes);
            require(collectionId.equals(result.getString("collectionId")),"E_INTEGRITY: Library page changed source");
            JSONArray entries=result.getJSONArray("entries");require(entries.length()<=limit,"E_RESOURCE: Library page extent");
            for(int i=0;i<entries.length();i++){JSONObject row=entries.getJSONObject(i);
                String kind=row.getString("kind");require("folder".equals(kind)||"file".equals(kind),"E_SCHEMA: Library entry kind");
                String token=row.getString("folder".equals(kind)?"folderToken":"assetToken");
                require(!token.isEmpty(),"E_SCHEMA: opaque Library locator required");
                if("file".equals(kind)){nonempty(row,"assetId");if(!row.isNull("originalSha256"))digest(row.getString("originalSha256"));}
            }
            boolean complete=result.getBoolean("complete");require(complete==result.isNull("next"),"E_INTEGRITY: Library page termination");
            if(!complete)require(!result.getString("next").isEmpty()&&!result.getString("next").equals(cursor),"E_INTEGRITY: Library cursor did not advance");
            nonempty(result,"consistency");return result;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: Library children",e);}
    }
    /** Candidate retrieval over retained source metadata; neither a semantic
     * classifier nor an acquisition/preparation request. Continuation pins
     * the same exact observation vector and literal filter. */
    public JSONObject libraryRetainedSearch(JSONObject filter,String queryDigest,String cursor,int limit)throws IOException {
        return libraryRetainedSearch(filter,queryDigest,cursor,limit,maximumReplyBytes);
    }
    private synchronized JSONObject libraryRetainedSearch(JSONObject filter,String queryDigest,String cursor,int limit,int replyBytes)throws IOException {
        try{
            requireEmbedded();
            require(filter!=null&&limit>=1&&limit<=100&&(cursor==null)==(queryDigest==null),
                "E_SCHEMA: bounded retained Library filter and continuation");
            if(queryDigest!=null){digest(queryDigest);require(!cursor.isEmpty()&&cursor.length()<=32833,"E_RESOURCE: retained Library cursor extent");}
            JSONObject normalized=new JSONObject();
            Iterator<String> fields=filter.keys();
            while(fields.hasNext()){String k=fields.next();require(k.equals("name")||k.equals("mimePrefix")||k.equals("collection")||k.equals("minimumBytes")||k.equals("maximumBytes"),
                "E_SCHEMA: unsupported retained Library filter");}
            for(String key:new String[]{"name","mimePrefix","collection"}){
                Object value=filter.has(key)?filter.get(key):"";
                require(value instanceof String,"E_SCHEMA: retained Library text filter");normalized.put(key,value);
            }
            for(String key:new String[]{"minimumBytes","maximumBytes"}){
                Object value=filter.has(key)?filter.get(key):JSONObject.NULL;
                require(value==JSONObject.NULL||value instanceof Number&&((Number)value).longValue()>=0&&
                    ((Number)value).doubleValue()==(double)((Number)value).longValue(),"E_SCHEMA: retained Library extent filter");
                normalized.put(key,value);
            }
            JSONObject raw=call("libraryRetainedSearch",request().put("filter",normalized)
                .put("queryDigest",queryDigest==null?JSONObject.NULL:queryDigest).put("cursor",cursor==null?JSONObject.NULL:cursor)
                .put("limit",limit),replyBytes);
            String actual=raw.getString("queryDigest");digest(actual);
            require((queryDigest==null||queryDigest.equals(actual))&&canonicalJson(normalized).equals(canonicalJson(raw.getJSONObject("filter"))),
                "E_STALE: retained Library filter or observation vector changed");
            int sources=raw.getInt("sourceCount"),completeSources=raw.getInt("completeSourceCount");
            require(sources>=0&&sources<=256&&completeSources>=0&&completeSources<=sources&&
                raw.getBoolean("populationComplete")== (completeSources==sources)&&
                !raw.getBoolean("semanticRelevanceComputed")&&"retained-observed-population".equals(raw.getString("consistency")),
                "E_INTEGRITY: retained Library coverage changed");
            JSONArray entries=raw.getJSONArray("entries");require(entries.length()<=limit,"E_RESOURCE: retained Library page extent");
            for(int i=0;i<entries.length();i++){
                JSONObject row=entries.getJSONObject(i);
                nonempty(row,"collectionId");nonempty(row,"assetId");digest(row.getString("contentPin"));nonempty(row,"mime");
                String token=row.getString("assetToken");require(!token.isEmpty()&&token.length()<=32833,"E_SCHEMA: retained original locator extent");
                require(row.isNull("originalBytes")||row.getLong("originalBytes")>=0,"E_SCHEMA: observed original extent");
                String collection=normalized.getString("collection");
                require(collection.isEmpty()||collection.equals(row.getString("collectionId")),"E_INTEGRITY: candidate outside selected source");
            }
            boolean complete=raw.getBoolean("complete");require(complete==raw.isNull("next"),"E_INTEGRITY: retained query termination");
            if(!complete){String next=raw.getString("next");require(!next.isEmpty()&&next.length()<=32833&&!next.equals(cursor)&&entries.length()>0,
                "E_INTEGRITY: retained query did not advance");}
            JSONObject result=new JSONObject();
            for(String key:new String[]{"queryDigest","filter","sourceCount","completeSourceCount","populationComplete","entries","next","complete","consistency","semanticRelevanceComputed"})
                result.put(key,raw.get(key));
            return result;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: retained Library search",e);}
    }
    public JSONObject libraryMetadata(String assetToken,boolean resolveContentRating)throws IOException {
        return libraryMetadata(assetToken,resolveContentRating,maximumReplyBytes);
    }
    private synchronized JSONObject libraryMetadata(String assetToken,boolean resolveContentRating,int replyBytes)throws IOException {
        try{requireEmbedded();require(assetToken!=null&&!assetToken.isEmpty(),"E_SCHEMA: exact Library asset locator");
            JSONObject asset=call("libraryMetadata",request().put("assetToken",assetToken).put("resolveContentRating",resolveContentRating),replyBytes).getJSONObject("asset");
            // Preserve exact metadata and rating epistemic states; never coerce null to zero.
            validateOwnerMetadata(asset,null,null,resolveContentRating);
            return asset;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: Library metadata",e);}
    }
    /** Exact live original, before any digest registration. This is a read
     * capability, not a sealed evidence receipt or authorization to learn/export. */
    public synchronized NexusLibraryOriginal libraryOriginal(String assetToken,CancellationSignal cancelled)throws IOException {
        try{requireEmbedded();require(assetToken!=null&&!assetToken.isEmpty(),"E_SCHEMA: exact Library asset locator");
            JSONObject original=call("libraryOriginal",request().put("assetToken",assetToken)).getJSONObject("original");
            return openObserved(original,cancelled);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_UNAVAILABLE: Library original",e);}
    }
    /** JNI-only owned-operation adapter. Never forwards an arbitrary method
     * name, URI, canonical edit, file path, verification, or learning request. */
    @SuppressWarnings("unused")
    String dispatchLibraryRead(String encoded,int maxReply)throws IOException {
        try{
            requireEmbedded();
            require(encoded!=null&&encoded.length()<=65536&&maxReply>=4096&&maxReply<=256*1024,
                "E_RESOURCE: native Library call extent");
            JSONObject request=new JSONObject(encoded),result;
            String operation=request.getString("operation");
            switch(operation){
                case "collections":
                    result=new JSONObject().put("collections",collections(maxReply).getJSONArray("collections"));break;
                case "children":{
                    JSONObject page=libraryChildren(nonempty(request,"collectionId"),request.isNull("folderToken")?null:request.getString("folderToken"),
                        request.isNull("cursor")?null:request.getString("cursor"),request.getInt("limit"),maxReply);
                    result=new JSONObject().put("collectionId",page.getString("collectionId")).put("entries",page.getJSONArray("entries"))
                        .put("next",page.get("next")).put("complete",page.getBoolean("complete")).put("consistency",page.getString("consistency"));break;
                }
                case "retainedSearch":
                    result=libraryRetainedSearch(request.getJSONObject("filter"),request.isNull("queryDigest")?null:request.getString("queryDigest"),
                        request.isNull("cursor")?null:request.getString("cursor"),request.getInt("limit"),maxReply);break;
                case "metadata":
                    // Do not hash the original as an unnoticed side effect of
                    // a metadata query. Nexus reports actual ratings as stored.
                    result=libraryMetadata(request.getString("assetToken"),false,maxReply);
                    if(request.has("assetId")||request.has("contentPin")){
                        String pin=result.isNull("sourceRevision")?nonempty(result,"originalSha256"):nonempty(result,"sourceRevision");
                        require(pin.equals(nonempty(request,"contentPin"))&&result.getString("assetId").equals(nonempty(request,"assetId")),
                            "E_STALE: Library metadata retargeted");
                    }
                    break;
                case "originalRange":{
                    long offset=request.getLong("offset");int length=request.getInt("length");
                    require(length>0&&length<=32768&&offset>=0&&offset<=Long.MAX_VALUE-length&&length*2L<=maxReply/2,
                        "E_RESOURCE: bounded native original range");
                    try(NexusLibraryOriginal original=libraryOriginal(request.getString("assetToken"),null)){
                        JSONObject info=original.metadata();
                        String pin=info.isNull("sourceRevision")?nonempty(info,"originalSha256"):nonempty(info,"sourceRevision");
                        require(pin.equals(request.getString("contentPin"))&&info.getString("assetId").equals(request.getString("assetId")),
                            "E_STALE: Library original retargeted");
                        byte[] bytes=new byte[length];int count=0;boolean end=false;
                        while(count<length){
                            int n=original.readRange(offset+count,bytes,count,length-count);
                            if(n<0){end=true;break;}
                            require(n>0,"E_UNAVAILABLE: Library original range made no progress");count+=n;
                        }
                        if(!info.isNull("originalBytes")&&offset+count==info.getLong("originalBytes"))end=true;
                        byte[] exact=count==bytes.length?bytes:java.util.Arrays.copyOf(bytes,count);
                        result=new JSONObject().put("assetId",info.getString("assetId")).put("contentPin",pin).put("mime",info.getString("mime"))
                            .put("originalSha256",info.opt("originalSha256")).put("offset",offset).put("bytes",count).put("end",end)
                            .put("encoding","base64").put("data",android.util.Base64.encodeToString(exact,android.util.Base64.NO_WRAP))
                            .put("wholeOriginalVerifiedByRead",false);
                    }
                    break;
                }
                default:throw new IOException("E_PERMISSION: operation is not an embedded Library read");
            }
            String reply=new JSONObject().put("operation",operation).put("data",result)
                .put("claimsCanonicalTruth",false).put("authorityWrite",false).toString();
            require(reply.getBytes(StandardCharsets.UTF_8).length<=maxReply,"E_RESOURCE: native Library reply; use a smaller page or range");
            return reply;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: bounded native Nexus Library request",error);}
    }

    private NexusLibraryOriginal openObserved(JSONObject original,CancellationSignal cancelled)throws Exception {
        require(original.getBoolean("readOnly")&&original.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"E_PERMISSION: live read-only original descriptor");
        nonempty(original,"assetId");nonempty(original,"mime");
        if(!original.isNull("originalSha256"))digest(original.getString("originalSha256"));
        Uri uri=Uri.parse(original.getString("uri"));checkProvider(uri);
        if(cancelled!=null)cancelled.throwIfCanceled();
        ParcelFileDescriptor fd=client.openFile(uri,"r",cancelled);require(fd!=null,"E_UNAVAILABLE: actual Library original missing");
        try{return new NexusLibraryOriginal(fd,original,cancelled,()->checkProvider(uri));}
        catch(Exception e){fd.close();throw e;}
    }
    public synchronized JSONObject inventoryBegin(String collectionId,String purpose,String inventoryKey)throws IOException {
        try{requireEmbedded();return call("inventoryBegin",request().put("collectionId",collectionId).put("purpose",purpose).put("inventoryKey",inventoryKey)).getJSONObject("inventory");}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: inventory begin",e);}
    }
    public synchronized JSONObject inventoryStatus(String inventoryId)throws IOException {
        try{requireEmbedded();return call("inventoryStatus",request().put("inventoryId",inventoryId)).getJSONObject("inventory");}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: inventory status",e);}
    }
    public synchronized JSONObject inventoryPage(String inventoryId,String cursor,int limit)throws IOException {
        try{requireEmbedded();require(limit>0&&limit<=capabilities.getInt("maximumPageRows"),"E_RESOURCE: bounded inventory page");
            JSONObject result=call("inventoryPage",request().put("inventoryId",inventoryId).put("cursor",cursor==null?JSONObject.NULL:cursor).put("limit",limit));
            JSONArray rows=result.getJSONArray("assets");require(rows.length()<=limit&&result.getLong("first")>=0,"E_INTEGRITY: inventory page extent");
            String collection=nonempty(result.getJSONObject("inventory"),"collectionId");
            for(int i=0;i<rows.length();i++)validateObservedInventoryAsset(rows.getJSONObject(i),collection);
            validateInventoryPageFrontier(result,rows.length());
            return result;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: observed inventory page",e);}
    }
    /** A registered location carries a retained SHA as an identity pin,
     * not as a new inventory verification. Never infer registry membership
     * from the donor label (a registered donor can itself be cloud-backed).
     * Discovery and descriptor admission use the same exact binding. */
    static boolean validateObservedInventoryAsset(JSONObject row,String expectedCollection)throws Exception{
        String id=nonempty(row,"assetId"),revision=nonempty(row,"sourceRevision");
        if(row.isNull("originalSha256")) {
            require(!id.startsWith("registry-location:")&&!row.has("digestEvidence"),
                "E_INTEGRITY: registered identity must retain its exact historical proof");
            return false;
        }
        String sha=nonempty(row,"originalSha256");digest(sha);
        String collection=nonempty(row,"collectionId"),location=nonempty(row,"providerIdentity");
        require((expectedCollection==null||expectedCollection.equals(collection))&&
            location.matches("[1-9][0-9]{0,18}")&&id.equals("registry-location:"+location)&&
            row.getLong("originalBytes")>0&&row.isNull("providerMd5")&&row.isNull("relativePath")&&row.isNull("modified")&&
            "retained-registry-byte-proof".equals(row.getString("digestEvidence"))&&
            "not-verified-by-this-inventory".equals(row.getString("verificationStatus"))&&
            !row.optBoolean("contentDigestVerified",false)&&
            ("captured-with-inventory".equals(row.optString("donorKindStatus"))||
                "resolved-current-location".equals(row.optString("donorKindStatus")))&&
            !"cloud-verified".equals(nonempty(row,"sourceKind"))&&
            revision.equals(row.getString("assetRevision"))&&
            revision.equals(sha256Text(id+":"+sha+":"+row.getLong("originalBytes")+":")),
            "E_INTEGRITY: registered discovery proof does not bind the exact location/content revision");
        require(Long.parseLong(location)>0,"E_INTEGRITY: invalid registered location");
        JSONArray groups=row.getJSONArray("sourceGroups");
        boolean witnessed=false;
        for(int i=0;i<groups.length();i++){
            JSONObject group=groups.getJSONObject(i);
            if(collection.equals(group.optString("collectionId"))&&id.equals(group.optString("sourceIdentity"))&&
                "registry-all".equals(group.optString("kind")))witnessed=true;
        }
        require(witnessed,"E_INTEGRITY: exact registry-all source group required");
        return true;
    }
    static void validateInventoryPageFrontier(JSONObject page,int rows)throws Exception{
        JSONObject summary=page.getJSONObject("inventory");
        String state=summary.getString("state");
        long count=summary.getLong("observedAssetCount"),first=page.getLong("first");
        boolean complete=page.getBoolean("complete"),awaiting=page.getBoolean("awaitingMore");
        boolean running="PENDING".equals(state)||"SCANNING".equals(state);
        boolean ready="READY".equals(state),failed="FAILED".equals(state);
        require((running||ready||failed)&&first>=0&&first<=count&&rows>=0&&rows<=count-first,
            "E_INTEGRITY: inventory page bounds or provider state");
        boolean atTail=rows==count-first;
        require(complete==page.isNull("next")&&complete==(ready&&atTail)&&awaiting==(running&&atTail)
            &&(rows>0||complete||awaiting||(failed&&atTail)),
            "E_INTEGRITY: inventory frontier");
        if(failed)nonempty(summary,"errorCode");
    }

    /** At a failed provider's retained tail, discovery cannot progress without
     * an explicit resume or a new inventory. Partial rows remain observable.
     * Provider completion must never be inferred from similar empty pages. */
    static JSONObject inventoryDiscoveryFailure(JSONObject page,int rows)throws Exception{
        JSONObject summary=page.getJSONObject("inventory");
        if(!"FAILED".equals(summary.getString("state"))||
                rows!=summary.getLong("observedAssetCount")-page.getLong("first"))return null;
        String code=nonempty(summary,"errorCode");
        return new JSONObject().put("errorCode",code).put("resumeAvailable","UNAVAILABLE".equals(code)||"RESOURCE".equals(code));
    }
    private JSONObject observedRequest(String inventoryId,String assetId,String sourceRevision)throws Exception {
        return request().put("inventoryId",inventoryId).put("assetId",assetId).put("sourceRevision",sourceRevision);
    }
    public synchronized JSONObject inventoryMetadata(String inventoryId,String assetId,String sourceRevision,boolean resolveContentRating)throws IOException {
        try{requireEmbedded();JSONObject asset=call("inventoryMetadata",observedRequest(inventoryId,assetId,sourceRevision)
                .put("resolveContentRating",resolveContentRating)).getJSONObject("asset");
            validateOwnerMetadata(asset,assetId,sourceRevision,resolveContentRating);
            return asset;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: observed metadata",e);}
    }
    /** Nexus derives the metadata revision by hashing this exact shape without
     * the revision field. An effective rating is never fabricated from a
     * status, interpreted from a different revision, or confused with zero. */
    static void validateOwnerMetadata(JSONObject asset,String expectedAsset,String expectedSource,boolean permitContentResolution)throws Exception{
        String id=nonempty(asset,"assetId");
        require((expectedAsset==null||expectedAsset.equals(id))&&
            (expectedSource==null||expectedSource.equals(nonempty(asset,"sourceRevision"))),
            "E_STALE: metadata retargeted to another original identity or source revision");
        if(!asset.isNull("originalSha256"))digest(asset.getString("originalSha256"));
        String revision=nonempty(asset,"metadataRevision");digest(revision);
        JSONObject observed=copy(asset);observed.remove("metadataRevision");
        require(revision.equals(sha256(observed)),"E_INTEGRITY: owner metadata revision does not bind this payload");
        require(permitContentResolution||!"content-identity-resolved".equals(asset.optString("verificationStatus")),
            "E_SCOPE: ordinary metadata must not resolve content by hashing the original");
        JSONArray ratings=asset.getJSONArray("ratings");
        String status=nonempty(asset,"ratingStatus");
        boolean rated="owner-rated".equals(status),resolved=!asset.isNull("originalSha256");
        require(asset.has("effectiveOwnerRating")&&rated!=asset.isNull("effectiveOwnerRating")&&
            (!rated||resolved)&&(!"content-identity-unresolved".equals(status)||!resolved),
            "E_INTEGRITY: inconsistent owner-rating evidence state");
        if(rated){
            Object score=asset.get("effectiveOwnerRating");
            require(score instanceof Number&&((Number)score).doubleValue()==((Number)score).intValue()&&
                ((Number)score).intValue()>=-100&&((Number)score).intValue()<=100&&"asterion.personal-rating.signed/1".equals(asset.optString("ratingScale")),"E_SCHEMA: exact owner rating");
            boolean witnessed=false;
            for(int i=0;i<ratings.length();i++){
                JSONObject rating=ratings.getJSONObject(i);
                Object raw=rating.get("score");
                if("owner".equals(rating.optString("kind"))&&"asterion.personal-rating.signed/1".equals(rating.optString("ratingScale"))&&raw instanceof Number&&
                    ((Number)raw).doubleValue()==((Number)score).doubleValue())witnessed=true;
            }
            require(witnessed,"E_EVIDENCE: effective owner rating not present on its exact content");
        }
    }

    public synchronized NexusLibraryOriginal inventoryOriginal(String inventoryId,String assetId,String sourceRevision,CancellationSignal cancelled)throws IOException {
        try{requireEmbedded();JSONObject original=call("inventoryOriginal",observedRequest(inventoryId,assetId,sourceRevision)).getJSONObject("original");
            require(assetId.equals(original.getString("assetId"))&&sourceRevision.equals(original.getString("sourceRevision"))&&
                original.has("contentDigestVerified")&&!original.getBoolean("contentDigestVerified"),
                "E_STALE: observed original changed identity/revision or asserted a fresh verification");
            validateObservedInventoryAsset(original,null);
            return openObserved(original,cancelled);
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_UNAVAILABLE: observed original",e);}
    }
    public synchronized JSONObject inventoryVerify(String inventoryId,String assetId,String sourceRevision,boolean retry)throws IOException {
        try{requireEmbedded();return call("inventoryVerify",observedRequest(inventoryId,assetId,sourceRevision).put("retry",retry)).getJSONObject("verification");}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: observed verification",e);}
    }
    public synchronized JSONObject inventoryResume(String inventoryId)throws IOException {
        try{requireEmbedded();return call("inventoryResume",request().put("inventoryId",inventoryId)).getJSONObject("inventory");}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: inventory resume",e);}
    }
    public synchronized JSONObject inventoryCancel(String inventoryId)throws IOException {
        try{requireEmbedded();return call("inventoryCancel",request().put("inventoryId",inventoryId));}
        catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: inventory cancellation",e);}
    }
    /** Retained raw legacy records are migration evidence only. */
    public synchronized JSONObject migration(JSONObject snapshot,Object cursor,int limit)throws IOException {
        try{requireEmbedded();require(limit>0&&limit<=capabilities.getInt("maximumPageRows"),"E_RESOURCE: bounded migration page");
            JSONObject result=call("migration",scoped(snapshot).put("cursor",cursor==null?JSONObject.NULL:cursor).put("limit",limit));
            sameSnapshot(snapshot,result.getJSONObject("snapshot"));require(!result.getBoolean("authorityTransfer")&&result.getJSONArray("entries").length()<=limit&&
                result.getBoolean("complete")==result.isNull("next"),"E_INTEGRITY: legacy migration is not authority activation");
            digest(result.getString("migrationRevision"));return result;
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: legacy migration evidence",e);}
    }
    public synchronized JSONObject begin(JSONObject query,JSONArray purposes)throws IOException {
        try{if(capabilities==null)capabilities();require(purposes.length()>0,"E_PERMISSION: explicit acquisition purposes required");
            if(embedded)require(purposes.length()==1&&"library_read".equals(purposes.getString(0)),"E_PERMISSION: embedded Nexus grants inherited Library read only");
            JSONObject result=call("begin",request().put("query",query).put("purposes",purposes));
            JSONObject snapshot=result.getJSONObject("snapshot");validateSnapshot(snapshot);
            require(sha256(query).equals(snapshot.getString("queryDigest"))&&canonicalJson(purposes).equals(canonicalJson(snapshot.getJSONArray("purposes"))),
                "E_PERMISSION: granted corpus query or purpose changed");return copy(snapshot);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: immutable Nexus snapshot",error);}
    }
    /** Explicit owner-host research authority, distinct from inherited
     * Library read. The Nexus provider independently checks its persisted
     * authorization record, exact query, purpose set and expiry. */
    public synchronized JSONObject beginEmbeddedResearch(JSONObject query,JSONArray purposes,String authorizationId)throws IOException{
        try{
            requireEmbedded();if(capabilities==null)capabilities();
            require(capabilities.optBoolean("separateResearchAuthorization"),"E_UNSUPPORTED: explicit embedded research authority unavailable");
            require(authorizationId!=null&&authorizationId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
                "E_PERMISSION: exact owner research authorization");
            require(purposes.length()>=1&&purposes.length()<=2&&"research".equals(purposes.getString(0))&&
                (purposes.length()==1||"construct_owned_file".equals(purposes.getString(1))),"E_PERMISSION: distinct research and construction uses");
            JSONObject result=call("researchBegin",request().put("query",query).put("purposes",purposes).put("authorizationId",authorizationId));
            JSONObject snapshot=result.getJSONObject("snapshot");validateSnapshot(snapshot);
            require(sha256(query).equals(snapshot.getString("queryDigest"))&&canonicalJson(purposes).equals(canonicalJson(snapshot.getJSONArray("purposes"))),
                "E_PERMISSION: research query or purpose changed");
            validateResearchAuthorization(snapshot,authorizationId,purposes.length()==2);
            return copy(snapshot);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: explicit embedded research snapshot",error);}
    }
    static void validateResearchAuthorization(JSONObject snapshot,String id,boolean construction)throws Exception{
        JSONObject authority=snapshot.getJSONObject("researchAuthorization");
        long expiry=authority.getLong("expiresAtEpochMs");
        require(id.equals(authority.getString("id"))&&snapshot.getString("queryDigest").equals(authority.getString("queryDigest"))&&
            expiry>System.currentTimeMillis()&&snapshot.getLong("expiresAtEpochMs")<=expiry&&
            !nonempty(authority,"researchRightsReceipt").isEmpty()&&
            authority.getBoolean("constructionAuthorized")==construction,
            "E_PERMISSION: exact current research rights and purpose required");
        if(construction)nonempty(authority,"constructionRightsReceipt");
        else require(authority.isNull("constructionRightsReceipt"),"E_PERMISSION: unapproved construction rights");
    }
    private void validateSnapshot(JSONObject snapshot)throws Exception {
        nonempty(snapshot,"id");nonempty(snapshot,"revision");nonempty(snapshot,"taxonomyRevision");nonempty(snapshot,"grant");digest(snapshot.getString("queryDigest"));
        require(snapshot.getLong("assetCount")>=0&&snapshot.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"E_EXPIRED: exact corpus snapshot requires renewal");
        require(capabilities!=null&&capabilities.getString("canonicalAuthority").equals(snapshot.getString("canonicalAuthority"))&&
            capabilities.getString("authorityEpoch").equals(snapshot.getString("authorityEpoch")),"E_AUTHORITY: canonical owner or epoch changed");
    }
    private JSONObject scoped(JSONObject snapshot)throws Exception {validateSnapshot(snapshot);return request().put("snapshot",snapshot);}
    static void validateAsset(JSONObject asset)throws Exception {
        nonempty(asset,"assetId");nonempty(asset,"assetRevision");nonempty(asset,"metadataRevision");digest(asset.getString("originalSha256"));
        require(asset.getLong("originalBytes")>=0&&asset.getString("mime").matches("[A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+"),"E_SCHEMA: actual original extent and media type");
        asset.getJSONObject("metadata");asset.getJSONArray("canonicalAssociations");asset.getJSONArray("observations");
        asset.getJSONArray("ratings");asset.getJSONArray("corrections");asset.getJSONArray("sourceGroups");
        require(asset.getJSONArray("sourceGroups").length()>0,"E_EVIDENCE: original source grouping required");
        require(!asset.optBoolean("generatedCanonicalTruth"),"E_EVIDENCE: metadata is not generated canonical truth");
    }
    private static void sameSnapshot(JSONObject expected,JSONObject actual)throws Exception {
        for(String key:new String[]{"id","revision","taxonomyRevision","queryDigest","canonicalAuthority","authorityEpoch","assetCount"})
            require(expected.get(key).equals(actual.get(key)),"E_STALE: immutable corpus "+key+" changed");
        require(canonicalJson(expected.getJSONArray("purposes")).equals(canonicalJson(actual.getJSONArray("purposes")))&&
            canonicalJson(expected.opt("researchAuthorization")).equals(canonicalJson(actual.opt("researchAuthorization"))),
            "E_STALE: immutable source use authority changed");
    }
    public synchronized JSONObject page(JSONObject snapshot,Object cursor,int limit)throws IOException {
        try{require(limit>0,"E_RESOURCE: positive corpus page slice required");JSONObject result=call("page",scoped(snapshot).put("cursor",cursor==null?JSONObject.NULL:cursor).put("limit",limit));
            sameSnapshot(snapshot,result.getJSONObject("snapshot"));JSONArray rows=result.getJSONArray("assets");
            require(rows.length()<=limit&&result.getLong("first")>=0&&result.getLong("first")<=snapshot.getLong("assetCount")-rows.length(),"E_INTEGRITY: corpus page ordinal extent");
            Set<String> ids=new HashSet<>();for(int i=0;i<rows.length();i++){JSONObject asset=rows.getJSONObject(i);validateAsset(asset);require(ids.add(asset.getString("assetId")),"E_IDENTITY: duplicate asset in corpus page");}
            require(result.getBoolean("complete")==result.isNull("next")&&(!result.getBoolean("complete")||result.getLong("first")+rows.length()==snapshot.getLong("assetCount"))&&
                (result.getBoolean("complete")||rows.length()>0),"E_INTEGRITY: incomplete corpus page masquerades as enumeration");return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: Nexus corpus page",error);}
    }
    public synchronized JSONObject taxonomy(JSONObject snapshot,Object cursor,int limit)throws IOException {
        try{require(!embedded,"E_AUTHORITY: embedded legacy taxonomy must enter through migration evidence, not an external canonical mirror");require(limit>0,"E_RESOURCE: positive taxonomy page slice required");JSONObject result=call("taxonomy",scoped(snapshot).put("cursor",cursor==null?JSONObject.NULL:cursor).put("limit",limit));
            sameSnapshot(snapshot,result.getJSONObject("snapshot"));require(snapshot.getString("taxonomyRevision").equals(result.getString("taxonomyRevision")),"E_STALE: authoritative taxonomy revision changed");
            JSONArray entries=result.getJSONArray("entries");require(entries.length()<=limit,"E_RESOURCE: taxonomy page extent");
            for(int i=0;i<entries.length();i++){JSONObject entry=entries.getJSONObject(i);nonempty(entry,"canonicalNamespace");nonempty(entry,"canonicalId");
                nonempty(entry,"revision");entry.getJSONObject("payload");entry.getJSONArray("aliases");entry.getJSONArray("relationships");
                if("CH".equals(entry.getString("canonicalNamespace")))require(entry.getString("canonicalId").matches("CH[0-9]{6,}"),"E_IDENTITY: preserve actual CH identity");
                if("SE".equals(entry.getString("canonicalNamespace")))require(entry.getString("canonicalId").matches("SE[0-9]{4,}(-[1-9][0-9]*)?"),"E_IDENTITY: preserve actual SE identity");}
            require(result.getBoolean("complete")==result.isNull("next")&&(result.getBoolean("complete")||entries.length()>0),"E_INTEGRITY: canonical cursor termination");
            // Namespace definitions, family semantics, scopes and complete
            // precedence are supplied by authority, never invented here.
            if(result.getLong("first")==0){result.getJSONArray("namespaces");JSONArray familyList=result.getJSONArray("families");result.getJSONArray("recognitionOrder");
                JSONObject semantics=result.getJSONObject("taxonomySemantics");require("asterion.canonical-taxonomy-semantics/1".equals(semantics.getString("schema")),"E_UNSUPPORTED: canonical semantics interchange");
                JSONObject families=semantics.getJSONObject("families");Set<String> declared=new HashSet<>();
                for(int i=0;i<familyList.length();i++){String family=familyList.getString(i);
                    require(!family.isEmpty()&&declared.add(family)&&families.has(family)&&families.get(family) instanceof JSONObject,
                        "E_IDENTITY: unique canonical family IDs must have actual authority semantics");}
                require(declared.size()==families.length(),"E_INCOMPLETE: canonical family enumeration and semantics disagree");
                require(semantics.getJSONObject("terms").length()==0,"E_SCHEMA: canonical terms arrive only through exact entry pages");}
            return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: authoritative taxonomy page",error);}
    }
    public synchronized JSONObject renew(JSONObject snapshot)throws IOException {
        try{JSONObject result=call("renew",request().put("snapshot",snapshot));JSONObject renewed=result.getJSONObject("snapshot");
            sameSnapshot(snapshot,renewed);require(snapshot.getLong("assetCount")==renewed.getLong("assetCount")&&
                canonicalJson(snapshot.getJSONArray("purposes")).equals(canonicalJson(renewed.getJSONArray("purposes"))),"E_PERMISSION: renewal widened or retargeted acquisition");
            validateSnapshot(renewed);return copy(renewed);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: Nexus corpus renewal",error);}
    }
    public synchronized JSONObject changes(JSONObject snapshot,Object cursor,int limit)throws IOException {
        try{JSONObject result=call("changes",scoped(snapshot).put("cursor",cursor==null?JSONObject.NULL:cursor).put("limit",limit));
            require(limit>0&&result.getJSONArray("changes").length()<=limit,"E_RESOURCE: bounded source changes");
            sameSnapshot(snapshot,result.getJSONObject("snapshot"));return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: Nexus change stream",error);}
    }
    /** A cached snapshot or an already-open regular descriptor cannot
     * convert revoked owner research rights into a continuing read grant. */
    public synchronized void checkResearchSnapshot(JSONObject snapshot)throws IOException{
        try{
            require(embedded&&snapshot.has("researchAuthorization"),"E_PERMISSION: embedded research snapshot required");
            JSONObject actual=call("researchCheck",scoped(snapshot));
            require(actual.getBoolean("live")&&snapshot.getString("id").equals(actual.getString("snapshotId"))&&
                snapshot.getString("revision").equals(actual.getString("revision")),"E_REVOKED: exact research snapshot no longer live");
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: research grant revalidation",error);}
    }
    private synchronized void checkResearchOriginal(JSONObject snapshot,JSONObject receipt)throws IOException{
        try{
            JSONObject request=scoped(snapshot);
            for(String key:new String[]{"assetId","assetRevision","originalSha256","purpose"})request.put(key,receipt.get(key));
            JSONObject actual=call("researchCheck",request);
            require(actual.getBoolean("live")&&snapshot.getString("id").equals(actual.getString("snapshotId")),
                "E_REVOKED: exact research original no longer live");
            for(String key:new String[]{"assetId","assetRevision","originalSha256","purpose"})
                require(receipt.get(key).equals(actual.get(key)),"E_STALE: research original changed "+key);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: research original revalidation",error);}
    }
    private JSONObject originalRequest(JSONObject snapshot,JSONObject asset,String purpose)throws Exception{
        return scoped(snapshot).put("assetId",asset.getString("assetId")).put("assetRevision",asset.getString("assetRevision"))
            .put("originalSha256",asset.getString("originalSha256")).put("purpose",purpose);
    }

    /** Recheck the retained observed witness without opening another file or
     * moving the immutable snapshot's read lease. */
    private synchronized void checkObservedOriginal(JSONObject snapshot,JSONObject receipt,JSONObject observed)throws IOException{
        try{
            JSONObject current=call("original",originalRequest(snapshot,receipt,receipt.getString("purpose"))
                .put("observedSource",observed)).getJSONObject("original");
            requireObservedOriginalGrant(current,observed);
            for(String key:new String[]{"uri","assetId","assetRevision","metadataRevision","originalSha256","mime","originalBytes","purpose","expiresAtEpochMs"})
                require(receipt.get(key).equals(current.get(key)),"E_STALE: observed cloud original changed "+key);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: observed cloud read revalidation",error);}
    }

    private static void requireObservedOriginalGrant(JSONObject grant,JSONObject observed)throws Exception{
        requireObservedOriginalGrant(grant,observed,Uri.parse(grant.getString("uri")).getPathSegments());
    }
    static void requireObservedOriginalGrant(JSONObject grant,JSONObject observed,List<String> path)throws Exception{
        String inventory=observed.getString("inventoryId"),revision=observed.getString("sourceRevision");
        require(canonicalJson(observed).equals(canonicalJson(grant.opt("observedSource"))),
            "E_STALE: observed cloud binding missing or replaced");
        require(path.size()==8&&"original".equals(path.get(0))&&"library_read".equals(path.get(3))&&
            inventory.equals(path.get(5))&&revision.equals(path.get(6)),
            "E_PERMISSION: original descriptor is not bound to the exact observed cloud witness");
    }

    public final class Original implements Closeable {
        private final ParcelFileDescriptor descriptor;public final JSONObject receipt;private boolean finished;
        private final JSONObject researchSnapshot,observedSnapshot,observedSource;
        private Original(ParcelFileDescriptor descriptor,JSONObject receipt,JSONObject researchSnapshot,
                JSONObject observedSnapshot,JSONObject observedSource){
            this.descriptor=descriptor;this.receipt=receipt;this.researchSnapshot=researchSnapshot;
            this.observedSnapshot=observedSnapshot;this.observedSource=observedSource;
        }
        public int descriptor()throws IOException {require(!finished,"E_STATE: original descriptor closed");return descriptor.getFd();}
        public void checkLive()throws IOException {try{checkProvider(Uri.parse(receipt.getString("uri")));
            require(!finished&&receipt.getLong("expiresAtEpochMs")>System.currentTimeMillis()&&!Thread.currentThread().isInterrupted(),"E_EXPIRED: original read grant expired or cancelled");
            if(researchSnapshot!=null)checkResearchOriginal(researchSnapshot,receipt);
            if(observedSnapshot!=null)checkObservedOriginal(observedSnapshot,receipt,observedSource);
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: original read grant",error);}}
        /** Imports only this working sample into a temporary native evidence
         * closure. The corpus catalog never accumulates duplicate media. */
        public JSONObject prepareInput(NativePackage runtime,long maximumBytes)throws IOException {
            try{checkLive();require(receipt.getLong("originalBytes")<=maximumBytes,"E_RESOURCE: original exceeds admitted preparation slice");
                JSONObject query=new JSONObject().put("method","nativeImport").put("path","/proc/self/fd/"+descriptor())
                    .put("mime",receipt.getString("mime")).put("filename",receipt.getString("assetId"))
                    .put("maximumBytes",maximumBytes).put("expectedBytes",receipt.getLong("originalBytes"))
                    .put("expectedSha256",receipt.getString("originalSha256")).put("sourceReceipt",receipt)
                    .put("purpose","Nexus original preparation");
                JSONObject result=new JSONObject(runtime.request(query.toString()));checkLive();
                require(receipt.getString("originalSha256").equals(result.getString("sha256"))&&receipt.getLong("originalBytes")==result.getLong("size"),
                    "E_INTEGRITY: prepared native input differs from actual Nexus bytes");return result;
            }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_EVIDENCE: native original preparation failed",error);}
        }
        @Override public void close()throws IOException {if(!finished){finished=true;descriptor.close();}}
    }
    public synchronized Original original(JSONObject snapshot,JSONObject asset,String purpose,CancellationSignal cancelled)throws IOException {
        return openOriginal(snapshot,asset,purpose,cancelled,null);
    }

    /** Only the native observed acquisition handoff uses this stricter read
     * request. Ordinary Library and external corpus transports do not. */
    synchronized Original observedCloudOriginal(JSONObject snapshot,JSONObject asset,JSONObject observed,CancellationSignal cancelled)throws IOException{
        requireEmbedded();
        require(observed!=null,"E_PERMISSION: verified observed cloud witness required");
        return openOriginal(snapshot,asset,"library_read",cancelled,observed);
    }

    private Original openOriginal(JSONObject snapshot,JSONObject asset,String purpose,CancellationSignal cancelled,JSONObject observed)throws IOException{
        try{validateAsset(asset);boolean allowed=false;JSONArray purposes=snapshot.getJSONArray("purposes");
            for(int i=0;i<purposes.length();i++)allowed|=purpose.equals(purposes.getString(i));require(allowed,"E_PERMISSION: original purpose is outside snapshot grant");
            JSONObject request=originalRequest(snapshot,asset,purpose);
            if(observed!=null)request.put("observedSource",observed);
            JSONObject grant=call("original",request).getJSONObject("original");
            if(observed!=null)requireObservedOriginalGrant(grant,observed);for(String key:new String[]{"assetId","assetRevision","metadataRevision","originalSha256","mime","originalBytes"})
                require(asset.get(key).equals(grant.get(key)),"E_STALE: original grant retargeted "+key);
            require(grant.getLong("expiresAtEpochMs")<=snapshot.getLong("expiresAtEpochMs")&&grant.getLong("expiresAtEpochMs")>System.currentTimeMillis()&&
                purpose.equals(grant.getString("purpose")),"E_PERMISSION: original read grant extent");
            Uri uri=Uri.parse(grant.getString("uri"));checkProvider(uri);ParcelFileDescriptor descriptor=client.openFile(uri,"r",cancelled);
            require(descriptor!=null,"E_UNAVAILABLE: Nexus original cannot be opened");
            try{require(descriptor.getStatSize()<0||descriptor.getStatSize()==asset.getLong("originalBytes"),"E_INTEGRITY: original descriptor extent changed");
                JSONObject receipt=copy(grant).put("contract",CONTRACT).put("sourceKind","NEXUS").put("providerPackage",providerPackage)
                    .put("providerSigner",certificate).put("snapshotId",snapshot.getString("id")).put("snapshotRevision",snapshot.getString("revision"))
                    .put("taxonomyRevision",snapshot.getString("taxonomyRevision")).put("metadata",asset.getJSONObject("metadata"))
                    .put("canonicalAssociations",asset.getJSONArray("canonicalAssociations")).put("observations",asset.getJSONArray("observations"))
                    .put("ratings",asset.getJSONArray("ratings")).put("corrections",asset.getJSONArray("corrections"))
                    .put("sourceGroups",asset.getJSONArray("sourceGroups")).put("claimsCanonicalTruth",false);
                for(String key:new String[]{"provenance","groups","memoryRights"})if(asset.has(key)&&!asset.isNull(key)){
                    Object actual=asset.get(key);
                    require("groups".equals(key)?actual instanceof JSONArray:actual instanceof JSONObject,"E_TYPE: actual Nexus "+key);
                    receipt.put(key,actual instanceof JSONArray?new JSONArray(actual.toString()):new JSONObject(actual.toString()));
                }
                // Host-only tightening; the upstream signed acquisition
                // receipt and native byte verification keep their exact ABI.
                receipt.remove("observedSource");
                Original original=new Original(descriptor,receipt,embedded&&snapshot.has("researchAuthorization")?copy(snapshot):null,
                    observed==null?null:copy(snapshot),observed==null?null:copy(observed));
                original.checkLive();return original;
            }catch(Exception error){descriptor.close();throw error;}
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_UNAVAILABLE: Nexus original descriptor",error);}
    }
    /** The authority allocates IDs and commits all relationships in one CAS.
     * Asterion supplies resolved semantics and an idempotency key, not guessed
     * counters or a second editable canonical database. */
    public synchronized JSONObject canonical(JSONObject mutation)throws IOException {
        try{require(!embedded,"E_AUTHORITY: embedded canonical writes belong to native K07");if(capabilities==null)capabilities();validateMutation(mutation);
            require(capabilities.getString("canonicalAuthority").equals(mutation.getString("canonicalAuthority"))&&
                capabilities.getString("authorityEpoch").equals(mutation.getString("authorityEpoch")),"E_AUTHORITY: canonical transaction owner changed");
            JSONObject result=call("canonical",request().put("mutation",mutation));
            validateMutationResult(mutation,result);return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: canonical transaction",error);}
    }
    static void validateMutation(JSONObject mutation)throws Exception {
        require(mutation.getString("idempotencyKey").matches("[A-Za-z0-9._:-]{1,256}"),"E_IDENTITY: exact canonical transaction identity");
        nonempty(mutation,"canonicalAuthority");nonempty(mutation,"authorityEpoch");nonempty(mutation,"expectedRevision");
        nonempty(mutation,"ownerAuthorization");JSONArray operations=mutation.getJSONArray("operations");require(operations.length()>0,"E_SCHEMA: concrete canonical operations required");
        for(int i=0;i<operations.length();i++){JSONObject operation=operations.getJSONObject(i);String kind=operation.getString("operation");
            require(java.util.Arrays.asList("add-series","add-tag","add-character","correct-character-attribute","add-artist","associate-song","associate-character-knowledge","add-entity","update-entity","retire-entity").contains(kind),
                "E_UNSUPPORTED: exact canonical operation required");operation.getJSONObject("arguments");
            require(!operation.optBoolean("allocateLocally"),"E_AUTHORITY: canonical identifiers are allocated by the admitted authority");}
    }
    private void validateMutationResult(JSONObject mutation,JSONObject result)throws Exception {
        require(capabilities.getString("canonicalAuthority").equals(mutation.getString("canonicalAuthority"))&&
            capabilities.getString("authorityEpoch").equals(mutation.getString("authorityEpoch")),"E_AUTHORITY: canonical transaction owner changed");
        require(mutation.getString("idempotencyKey").equals(result.getString("idempotencyKey"))&&sha256(mutation).equals(result.getString("mutationDigest")),"E_INTEGRITY: canonical receipt binds different effects");
        String state=result.getString("state");require(java.util.Arrays.asList("committed","unchanged","conflict","pending","rejected").contains(state),"E_SCHEMA: canonical transaction state");
        if("committed".equals(state)||"unchanged".equals(state)){
            require(mutation.getString("expectedRevision").equals(result.getString("previousRevision"))&&result.getBoolean("atomic")&&
                result.getBoolean("duplicateDetectionPerformed")&&result.getBoolean("relationshipsResolved"),"E_INTEGRITY: incomplete authoritative canonical transaction");
            nonempty(result,"revision");nonempty(result,"receiptId");JSONArray effects=result.getJSONArray("effects");
            require(effects.length()==mutation.getJSONArray("operations").length(),"E_INCOMPLETE: canonical operation omitted");
            for(int i=0;i<effects.length();i++){JSONObject effect=effects.getJSONObject(i);nonempty(effect,"canonicalNamespace");nonempty(effect,"canonicalId");nonempty(effect,"entryRevision");}
            result.put("needsSnapshotRefresh",true).put("localCanonicalAuthority",false);
        }
    }
    public synchronized JSONObject mutationStatus(JSONObject mutation)throws IOException {
        try{require(!embedded,"E_AUTHORITY: embedded canonical writes belong to native K07");if(capabilities==null)capabilities();validateMutation(mutation);JSONObject result=call("mutationStatus",request().put("idempotencyKey",mutation.getString("idempotencyKey"))
                .put("canonicalAuthority",mutation.getString("canonicalAuthority")).put("authorityEpoch",mutation.getString("authorityEpoch")).put("mutationDigest",sha256(mutation)));
            validateMutationResult(mutation,result);return result;
        }catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: canonical recovery receipt",error);}
    }
    public synchronized void release(JSONObject snapshot)throws IOException {
        try{JSONObject result=call("release",request().put("snapshot",snapshot));require(snapshot.getString("id").equals(result.getString("snapshotId")),"E_INTEGRITY: release refers to another grant");}
        catch(IOException error){throw error;}catch(Exception error){throw new IOException("E_SCHEMA: corpus release",error);}
    }
    @Override public synchronized void close(){if(!closed){closed=true;client.close();}}
}
