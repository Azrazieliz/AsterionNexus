package org.asterion.runtime;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/** Actual owner-authorized Internet source transport. MediaWiki's public
 * revision and image APIs are used only at explicitly enrolled HTTPS
 * endpoints. An owner may also enroll a bounded catalog of exact independent
 * HTTPS documents with known SHA-256, revision and lineage. Discovery
 * enumerates those frozen pins; selected acquisition retrieves actual bytes.
 * Both routes verify the exact remote digest and extent and never treat network
 * accessibility, filenames or source metadata as canonical facts or rights. */
final class WebResearch {
    static final String CONTRACT="asterion.web-original/1";
    private final JSONArray providers;
    private final long maximumOriginalBytes,maximumApiBytes,maximumReceiptBytes;
    private final int pageSize,timeoutMs;
    private final File cache;
    private final String userAgent;

    WebResearch(JSONObject grant,long maximumOriginalBytes,int pageSize,long maximumReceiptBytes)throws Exception {
        this.maximumOriginalBytes=maximumOriginalBytes;this.pageSize=Math.min(pageSize,50);this.maximumReceiptBytes=maximumReceiptBytes;
        maximumApiBytes=grant.getLong("maximumApiBytes");timeoutMs=grant.getInt("timeoutMs");
        userAgent=grant.getString("userAgent");
        NexusCorpusClient.require(maximumApiBytes>=4096&&maximumApiBytes<=64L*1024*1024&&timeoutMs>=1000&&timeoutMs<=60000&&
            !userAgent.trim().isEmpty()&&userAgent.length()<=512,"E_RESOURCE: bounded real web request policy");
        cache=new File(grant.getString("cacheDirectory"));
        NexusCorpusClient.require(cache.isAbsolute()&&cache.isDirectory()&&cache.getCanonicalFile().equals(cache.getAbsoluteFile()),
            "E_PERMISSION: existing owner-selected private web source cache required");
        providers=new JSONArray(grant.getJSONArray("providers").toString());
        NexusCorpusClient.require(providers.length()>0&&providers.length()<=64,"E_PERMISSION: explicit authorized web source endpoints");
        Set<String> ids=new HashSet<>();
        for(int i=0;i<providers.length();i++){
            JSONObject p=providers.getJSONObject(i);
            String id=p.getString("id"),api=p.getString("api");
            URI address=uri(api);String kind=p.optString("kind","mediawiki");
            NexusCorpusClient.require(ids.add(id)&&label(id,512)&&p.getBoolean("researchAuthorized")&&
                label(p.getString("researchRightsReference"),4096)&&label(p.getString("lineageGroup"),512)&&
                p.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"E_PERMISSION: actual authorized HTTPS source and current research rights required");
            if(p.optBoolean("constructionAuthorized",false))NexusCorpusClient.require(label(p.getString("constructionRightsReference"),4096),
                "E_PERMISSION: explicit separate construction-use rights reference required");
            if("pinned-https".equals(kind)){
                JSONArray docs=p.getJSONArray("documents");
                NexusCorpusClient.require(docs.length()>0&&docs.length()<=4096,"E_RESOURCE: bounded owner-pinned HTTPS catalog");
                Set<String> pins=new HashSet<>();
                for(int j=0;j<docs.length();j++){
                    JSONObject pin=docs.getJSONObject(j);validatePinned(p,pin);
                    NexusCorpusClient.require(pins.add(NexusCorpusClient.sha256(pin)),"E_EVIDENCE: duplicate pinned HTTPS document");
                }
                continue;
            }
            NexusCorpusClient.require("mediawiki".equals(kind)&&address.getRawQuery()==null&&address.getPath()!=null&&address.getPath().endsWith("/api.php"),
                "E_PERMISSION: actual authorized MediaWiki API required");
            JSONArray origins=p.getJSONArray("imageOrigins");
            NexusCorpusClient.require(origins.length()<=64,"E_RESOURCE: bounded approved image origins");
            for(int j=0;j<origins.length();j++){
                String origin=origins.getString(j);URI u=uri(origin);
                NexusCorpusClient.require(origin.equals(origin(u)),"E_PERMISSION: exact HTTPS image origin without path or query required");
            }
        }
    }
    private static boolean label(String text,int maximum){
        if(text==null||text.trim().isEmpty()||text.getBytes(StandardCharsets.UTF_8).length>maximum)return false;
        for(int i=0;i<text.length();i++)if(Character.isISOControl(text.charAt(i)))return false;
        return true;
    }
    private static URI uri(String address)throws Exception{
        URI u=new URI(address);
        NexusCorpusClient.require("https".equals(u.getScheme())&&u.getHost()!=null&&u.getRawUserInfo()==null&&
            u.getRawFragment()==null&&(u.getPort()==-1||u.getPort()==443),"E_PERMISSION: exact HTTPS source address");
        return u;
    }
    private static String origin(URI u){return "https://"+u.getHost()+(u.getPort()==443?":443":"");}
    private static String encode(String v)throws Exception{return URLEncoder.encode(v,"UTF-8");}
    private static String url(String api,Map<String,String> params)throws Exception{
        StringBuilder result=new StringBuilder(api);boolean first=true;
        for(Map.Entry<String,String> e:params.entrySet()){
            result.append(first?'?':'&').append(encode(e.getKey())).append('=').append(encode(e.getValue()));first=false;
        }return result.toString();
    }
    private static void check(CancellationSignal signal)throws IOException{
        NexusCorpusClient.require(!Thread.currentThread().isInterrupted()&&!signal.isCanceled(),"E_CANCELLED: authorized web research paused");
    }
    private static void live(JSONObject provider)throws Exception{
        NexusCorpusClient.require(provider.getLong("expiresAtEpochMs")>System.currentTimeMillis(),"E_REVOKED: web research owner grant expired");
    }
    private HttpsURLConnection connect(String address,CancellationSignal signal)throws Exception{
        check(signal);URI u=uri(address);
        HttpsURLConnection connection=(HttpsURLConnection)u.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(timeoutMs);connection.setReadTimeout(timeoutMs);
        connection.setUseCaches(false);connection.setRequestProperty("User-Agent",userAgent);connection.setRequestProperty("Accept-Encoding","identity");
        try{
            int status=connection.getResponseCode();check(signal);
            NexusCorpusClient.require(status==200,"E_PENDING: authorized source returned HTTP "+status+"; exact research frontier retained");
            String encoding=connection.getContentEncoding();
            NexusCorpusClient.require(encoding==null||"identity".equalsIgnoreCase(encoding),"E_INTEGRITY: exact received byte representation required");
            return connection;
        }catch(Exception e){connection.disconnect();throw e;}
    }
    private JSONObject api(JSONObject provider,Map<String,String> parameters,CancellationSignal signal)throws Exception{
        live(provider);parameters.put("format","json");parameters.put("formatversion","2");parameters.put("maxlag","5");
        HttpsURLConnection connection=connect(url(provider.getString("api"),parameters),signal);
        try(InputStream input=connection.getInputStream();ByteArrayOutputStream output=new ByteArrayOutputStream()){
            byte[] buffer=new byte[32768];long total=0;int n;
            while((n=input.read(buffer))!=-1){check(signal);live(provider);total=Math.addExact(total,n);
                NexusCorpusClient.require(total<=maximumApiBytes,"E_RESOURCE: actual API reply exceeds owner byte grant");output.write(buffer,0,n);}
            JSONObject result=new JSONObject(new String(output.toByteArray(),StandardCharsets.UTF_8));
            NexusCorpusClient.require(!result.has("error"),"E_PENDING: actual MediaWiki source error; retry exact request");
            return result;
        }finally{connection.disconnect();}
    }
    // MediaWiki serializes SHA-1 either as 40 hexadecimal digits or in
    // base-36 (31 digits). Preserve the exact numeric digest, not a title.
    private static String sha1(String value)throws Exception{
        NexusCorpusClient.require(value.matches("[0-9a-fA-F]{40}")||value.matches("[0-9a-z]{1,31}"),"E_EVIDENCE: actual remote content hash required");
        BigInteger number=new BigInteger(value,value.length()==40?16:36);
        NexusCorpusClient.require(number.signum()>=0&&number.bitLength()<=160,"E_INTEGRITY: remote SHA-1 extent");
        return String.format(java.util.Locale.ROOT,"%040x",number);
    }
    private static String hex(byte[] value){
        StringBuilder result=new StringBuilder(value.length*2);
        for(byte v:value){result.append(Character.forDigit((v&255)>>>4,16)).append(Character.forDigit(v&15,16));}return result.toString();
    }
    private static boolean imageMime(String mime){
        return java.util.Arrays.asList("image/png","image/apng","image/jpeg","image/webp","image/gif","image/tiff").contains(mime);
    }
    static boolean textMime(String mime){
        return java.util.Arrays.asList("text/plain","text/markdown","text/csv","text/tab-separated-values",
            "application/json","application/x-ndjson","text/html","application/xhtml+xml","application/xml","text/xml").contains(mime);
    }
    private void validatePinned(JSONObject provider,JSONObject pin)throws Exception{
        String sha=pin.getString("remoteSha256"),mime=pin.getString("mime"),locator=pin.getString("locator");
        NexusCorpusClient.digest(sha);uri(locator);
        NexusCorpusClient.require(pin.length()==13&&CONTRACT.equals(pin.getString("contract"))&&"HTTPS-PINNED".equals(pin.getString("sourceKind"))&&
            provider.getString("id").equals(pin.getString("providerId"))&&provider.getString("api").equals(pin.getString("api"))&&
            label(pin.getString("assetId"),8192)&&label(pin.getString("assetRevision"),8192)&&label(locator,2048)&&
            pin.getLong("originalBytes")>0&&pin.getLong("originalBytes")<=maximumOriginalBytes&&
            (imageMime(mime)||textMime(mime))&&!pin.getBoolean("claimsCanonicalTruth")&&!pin.has("originalSha256")&&
            label(pin.getJSONObject("metadata").getString("title"),8192),
            "E_PERMISSION: exact bounded independently pinned HTTPS document");
        JSONArray groups=pin.getJSONArray("sourceGroups");boolean providerGroup=false,contentGroup=false;Set<String> distinct=new HashSet<>();
        NexusCorpusClient.require(groups.length()>0&&groups.length()<=4096,"E_EVIDENCE: source lineage required");
        for(int i=0;i<groups.length();i++){
            String group=groups.getString(i);
            NexusCorpusClient.require(label(group,4096)&&distinct.add(group),"E_EVIDENCE: exact source lineage groups");
            providerGroup|=provider.getString("lineageGroup").equals(group);contentGroup|=("content-sha256:"+sha).equals(group);
        }
        NexusCorpusClient.require(providerGroup&&contentGroup,"E_EVIDENCE: owner and content lineage must be retained");
    }
    private boolean pinnedAllowed(JSONObject provider,JSONObject pin)throws Exception{
        validatePinned(provider,pin);String exact=NexusCorpusClient.canonicalJson(pin);JSONArray docs=provider.getJSONArray("documents");
        for(int i=0;i<docs.length();i++)if(exact.equals(NexusCorpusClient.canonicalJson(docs.getJSONObject(i))))return true;
        return false;
    }
    private boolean imageAllowed(JSONObject provider,String locator)throws Exception{
        URI u=uri(locator);JSONArray allowed=provider.getJSONArray("imageOrigins");
        for(int i=0;i<allowed.length();i++)if(origin(u).equals(allowed.getString(i)))return true;return false;
    }
    private JSONObject provider(JSONObject pin)throws Exception{
        for(int i=0;i<providers.length();i++){
            JSONObject p=providers.getJSONObject(i);
            if(p.getString("id").equals(pin.getString("providerId"))&&p.getString("api").equals(pin.getString("api"))){live(p);return p;}
        }throw new IOException("E_PERMISSION: source is not an actual approved web endpoint");
    }
    private JSONObject hit(JSONObject provider,JSONObject page,String media)throws Exception{
        long pageId=page.getLong("pageid");String title=page.getString("title");
        if(pageId<=0||!label(title,4096)||page.optBoolean("missing"))return null;
        final boolean image="image".equals(media);
        JSONArray observations=page.optJSONArray(image?"imageinfo":"revisions");
        if(observations==null||observations.length()!=1)return null;
        JSONObject row=observations.getJSONObject(0);
        if(!row.has("sha1")||!row.has("size")||row.isNull("sha1"))return null;
        long bytes=row.getLong("size");if(bytes<=0||bytes>maximumOriginalBytes)return null;
        String hash=sha1(row.getString("sha1")),revision,locator,mime;
        if(image){
            if(!row.has("url")||!row.has("mime")||!row.has("timestamp"))return null;
            mime=row.getString("mime");if(!imageMime(mime))return null;
            locator=row.getString("url");if(!label(locator,2048)||!imageAllowed(provider,locator))return null;
            revision=row.getString("timestamp");
        }else{
            long revisionId=row.getLong("revid");if(revisionId<=0)return null;
            revision=Long.toString(revisionId);mime="text/plain";
            Map<String,String> query=new LinkedHashMap<>();query.put("action","query");query.put("prop","revisions");query.put("revids",revision);
            query.put("rvprop","ids|sha1|size|content");query.put("rvslots","main");query.put("format","json");query.put("formatversion","2");
            locator=url(provider.getString("api"),query);
        }
        String group=provider.getString("lineageGroup");
        JSONObject pin=new JSONObject().put("contract",CONTRACT).put("sourceKind","HTTPS-MEDIAWIKI").put("providerId",provider.getString("id"))
            .put("api",provider.getString("api")).put("assetId",Long.toString(pageId)).put("assetRevision",revision).put("remoteSha1",hash)
            .put("originalBytes",bytes).put("mime",mime).put("locator",locator)
            .put("sourceGroups",new JSONArray().put(group).put("content-sha1:"+hash))
            .put("metadata",new JSONObject().put("title",title).put("remotePageId",pageId).put("sourceAttribution","remote revision metadata; not identity verification"))
            .put("claimsCanonicalTruth",false);
        return new JSONObject().put("id",NexusCorpusClient.sha256(pin)).put("title",title).put("locator",locator).put("sourceGroup",group).put("originalPin",pin);
    }
    private JSONObject discoverPinned(JSONObject provider,int providerIndex,String media,String queryDigest,JSONObject cursor,CancellationSignal signal)throws Exception{
        JSONArray docs=provider.getJSONArray("documents"),hits=new JSONArray();
        JSONObject continuation=cursor==null?null:cursor.optJSONObject("webContinue");
        int ordinal=continuation==null?0:continuation.getInt("ordinal"),scanned=0;long extent=512;
        NexusCorpusClient.require(ordinal>=0&&ordinal<=docs.length()&&(continuation==null||continuation.length()==1),"E_STALE: exact pinned HTTPS catalog cursor");
        while(ordinal<docs.length()&&scanned<pageSize){
            check(signal);live(provider);JSONObject pin=docs.getJSONObject(ordinal);
            String mime=pin.getString("mime");
            if(("image".equals(media)&&imageMime(mime))||("text".equals(media)&&textMime(mime))){
                JSONObject hit=new JSONObject().put("id",NexusCorpusClient.sha256(pin)).put("title",pin.getJSONObject("metadata").getString("title"))
                    .put("locator",pin.getString("locator")).put("sourceGroup",provider.getString("lineageGroup")).put("originalPin",pin);
                long next=Math.addExact(extent,hit.toString().getBytes(StandardCharsets.UTF_8).length+32L);
                if(next>maximumReceiptBytes){NexusCorpusClient.require(hits.length()>0,"E_RESOURCE: one exact document pin exceeds receipt extent");break;}
                extent=next;hits.put(hit);
            }
            ordinal++;scanned++;
        }
        // Enumeration retains actual enrolled sources; native research
        // selects and interprets their evidence. Metadata is never truth.
        JSONObject next=ordinal<docs.length()?new JSONObject().put("ordinal",ordinal):null;
        if(next==null)providerIndex++;
        Object retained=providerIndex>=providers.length()?JSONObject.NULL:new JSONObject().put("queryDigest",queryDigest)
            .put("transport","web").put("webProviderIndex",providerIndex).put("webContinue",next==null?JSONObject.NULL:next).toString();
        long expires=Math.min(System.currentTimeMillis()/1000+60,provider.getLong("expiresAtEpochMs")/1000);
        NexusCorpusClient.require(expires>System.currentTimeMillis()/1000,"E_REVOKED: pinned HTTPS discovery rights expired");
        return new JSONObject().put("status","ok").put("hits",hits).put("continuation",retained).put("expires",expires);
    }
    JSONObject discover(JSONObject action,String queryDigest,JSONObject cursor,CancellationSignal signal)throws Exception{
        int providerIndex=cursor==null?0:cursor.getInt("webProviderIndex");
        NexusCorpusClient.require(providerIndex>=0&&providerIndex<providers.length(),"E_STALE: exact web discovery continuation");
        JSONObject provider=providers.getJSONObject(providerIndex);live(provider);
        String media=action.getString("media"),query=action.getString("query");
        NexusCorpusClient.require(label(query,4096)&&("text".equals(media)||"image".equals(media)),"E_TYPE: actual bounded web research query");
        if("pinned-https".equals(provider.optString("kind")))return discoverPinned(provider,providerIndex,media,queryDigest,cursor,signal);
        Map<String,String> params=new LinkedHashMap<>();
        params.put("action","query");params.put("generator","search");params.put("gsrsearch",query);
        params.put("gsrnamespace","image".equals(media)?"6":"0");params.put("gsrlimit",Integer.toString(pageSize));
        if("image".equals(media)){params.put("prop","imageinfo");params.put("iiprop","url|size|sha1|mime|timestamp");params.put("iilimit","1");}
        else{params.put("prop","revisions");params.put("rvprop","ids|sha1|size|timestamp");params.put("rvlimit","1");}
        JSONObject continuation=cursor==null?null:cursor.optJSONObject("webContinue");
        if(continuation!=null)for(java.util.Iterator<String> it=continuation.keys();it.hasNext();){
            String key=it.next();Object token=continuation.get(key);
            NexusCorpusClient.require(java.util.Arrays.asList("continue","gsroffset","rvcontinue","iicontinue").contains(key)&&label(String.valueOf(token),1024),
                "E_SCOPE: exact bounded MediaWiki continuation token");params.put(key,String.valueOf(token));
        }
        JSONObject reply=api(provider,params,signal),result=reply.optJSONObject("query");
        JSONArray pages=result==null?null:result.optJSONArray("pages"),hits=new JSONArray();
        long extent=512;Set<String> seen=new HashSet<>();
        if(pages!=null){
            NexusCorpusClient.require(pages.length()<=pageSize,"E_RESOURCE: actual web result page exceeds admitted frontier");
            for(int i=0;i<pages.length();i++){
                check(signal);JSONObject hit=hit(provider,pages.getJSONObject(i),media);
                if(hit==null||!seen.add(hit.getString("id")))continue;
                extent=Math.addExact(extent,hit.toString().getBytes(StandardCharsets.UTF_8).length+32L);
                NexusCorpusClient.require(extent<=maximumReceiptBytes,"E_RESOURCE: exact web discovery receipt exceeds admitted extent");hits.put(hit);
            }
        }
        JSONObject next=reply.optJSONObject("continue");
        if(next==null||next.length()==0){providerIndex++;next=null;}
        Object retained=providerIndex>=providers.length()?JSONObject.NULL:new JSONObject().put("queryDigest",queryDigest)
            .put("transport","web").put("webProviderIndex",providerIndex).put("webContinue",next==null?JSONObject.NULL:next).toString();
        long expires=Math.min(System.currentTimeMillis()/1000+60,provider.getLong("expiresAtEpochMs")/1000);
        NexusCorpusClient.require(expires>System.currentTimeMillis()/1000,"E_REVOKED: web discovery rights expired");
        return new JSONObject().put("status","ok").put("hits",hits).put("continuation",retained).put("expires",expires);
    }
    static final class Original implements Closeable {
        final File file;final ParcelFileDescriptor fd;final JSONObject receipt,construction;
        Original(File file,ParcelFileDescriptor fd,JSONObject receipt,JSONObject construction){this.file=file;this.fd=fd;this.receipt=receipt;this.construction=construction;}
        int descriptor(){return fd.getFd();}
        @Override public void close()throws IOException{try{fd.close();}finally{if(!file.delete()&&file.exists())throw new IOException("E_STORAGE: cannot remove temporary original");}}
    }
    Original acquire(JSONObject pin,boolean constructionAllowed,CancellationSignal signal)throws Exception{
        JSONObject provider=provider(pin);long expected=pin.getLong("originalBytes");
        NexusCorpusClient.require(expected>0&&expected<=maximumOriginalBytes&&CONTRACT.equals(pin.getString("contract")),
            "E_RESOURCE: exact selected source extent");
        String mime=pin.getString("mime");boolean direct="pinned-https".equals(provider.optString("kind")),text="text/plain".equals(mime);
        if(direct)NexusCorpusClient.require(pinnedAllowed(provider,pin),"E_PERMISSION: exact selected HTTPS document is no longer granted");
        else{
            NexusCorpusClient.require("HTTPS-MEDIAWIKI".equals(pin.getString("sourceKind")),"E_SCOPE: MediaWiki source kind");
            if(!text)NexusCorpusClient.require(imageMime(mime)&&imageAllowed(provider,pin.getString("locator")),"E_PERMISSION: actual selected image origin");
        }
        File temporary=File.createTempFile("asterion-web-original-",".tmp",cache);
        boolean retained=false;
        try{
            NexusCorpusClient.require(temporary.setReadable(false,false)&&temporary.setWritable(false,false)&&temporary.setReadable(true,true)&&temporary.setWritable(true,true),
                "E_PERMISSION: private source spool permissions");
            MessageDigest remote=MessageDigest.getInstance("SHA-1"),nativeDigest=MessageDigest.getInstance("SHA-256");long size=0;
            try(FileOutputStream output=new FileOutputStream(temporary)){
                if(text&&!direct){
                    Map<String,String> request=new LinkedHashMap<>();request.put("action","query");request.put("prop","revisions");request.put("revids",pin.getString("assetRevision"));
                    request.put("rvprop","ids|sha1|size|content");request.put("rvslots","main");
                    JSONObject response=api(provider,request,signal);
                    JSONArray pages=response.getJSONObject("query").getJSONArray("pages");
                    NexusCorpusClient.require(pages.length()==1,"E_INTEGRITY: exact selected remote text revision");
                    JSONObject page=pages.getJSONObject(0);JSONArray revisions=page.getJSONArray("revisions");
                    NexusCorpusClient.require(Long.toString(page.getLong("pageid")).equals(pin.getString("assetId"))&&revisions.length()==1,
                        "E_INTEGRITY: remote page identity changed");
                    JSONObject revision=revisions.getJSONObject(0);
                    NexusCorpusClient.require(Long.toString(revision.getLong("revid")).equals(pin.getString("assetRevision"))&&
                        sha1(revision.getString("sha1")).equals(pin.getString("remoteSha1"))&&revision.getLong("size")==expected,
                        "E_INTEGRITY: selected remote revision changed");
                    byte[] content=revision.getJSONObject("slots").getJSONObject("main").getString("content").getBytes(StandardCharsets.UTF_8);
                    size=content.length;NexusCorpusClient.require(size==expected,"E_INTEGRITY: exact remote text extent");
                    check(signal);live(provider);output.write(content);remote.update(content);nativeDigest.update(content);
                }else{
                    HttpsURLConnection connection=connect(pin.getString("locator"),signal);
                    try(InputStream input=connection.getInputStream()){
                        String type=connection.getContentType();NexusCorpusClient.require(type!=null&&mime.equalsIgnoreCase(type.split(";")[0].trim()),
                            "E_INTEGRITY: actual original media type changed");
                        byte[] buffer=new byte[65536];int n;
                        while((n=input.read(buffer))!=-1){check(signal);live(provider);size=Math.addExact(size,n);
                            NexusCorpusClient.require(size<=expected,"E_INTEGRITY: remote original exceeds exact frozen extent");
                            output.write(buffer,0,n);remote.update(buffer,0,n);nativeDigest.update(buffer,0,n);}
                    }finally{connection.disconnect();}
                }
                check(signal);live(provider);output.getFD().sync();
            }
            String actualSha256=hex(nativeDigest.digest());
            NexusCorpusClient.require(size==expected&&(direct?actualSha256.equals(pin.getString("remoteSha256")):hex(remote.digest()).equals(pin.getString("remoteSha1"))),
                "E_INTEGRITY: actual source bytes no longer match frozen remote revision");
            JSONObject receipt=NexusCorpusClient.copy(pin).put("originalSha256",actualSha256).put("purpose","research")
                .put("rightsReference",provider.getString("researchRightsReference")).put("expiresAtEpochMs",provider.getLong("expiresAtEpochMs"));
            JSONObject construction=null;
            if(constructionAllowed){
                NexusCorpusClient.require(provider.optBoolean("constructionAuthorized",false),"E_PERMISSION: actual separate construction authorization required");
                construction=NexusCorpusClient.copy(receipt).put("purpose","construct_owned_file").put("rightsReference",provider.getString("constructionRightsReference"));
            }
            ParcelFileDescriptor fd=ParcelFileDescriptor.open(temporary,ParcelFileDescriptor.MODE_READ_ONLY);
            retained=true;return new Original(temporary,fd,receipt,construction);
        }finally{if(!retained&&!temporary.delete()&&temporary.exists())throw new IOException("E_STORAGE: cannot discard incomplete web original");}
    }
}
