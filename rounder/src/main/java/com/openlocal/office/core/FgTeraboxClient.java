package com.openlocal.office.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Native TeraBox cloud access, independent of PC connectivity.
 * Portable client intended for reuse by AsterionCore. The supplied ndus
 * session cookie is encrypted using Android Keystore, never sent to logs, JS,
 * third-party providers or file URLs. First-page responses are independent of
 * whole-folder enumeration; callers advance pages in the background.
 */
public final class FgTeraboxClient {
    private static final String KEY_ALIAS="fg_terabox_ndus_v1";
    private static final String API="https://www.terabox.com";
    private static final String READ_AGENT=
        "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36";
    private static final int PAGE=100;
    private final Context app;
    private final SharedPreferences prefs;
    private final String fixedScope;
    private final FgCloudReaderAuthority.Slot readerLease;
    private static final String DEFAULT_PREFS="fg_terabox_secure";
    private static final Object SLOT_CHANGES=new Object();
    private static final class ThumbnailHint {
        final String scope,url,path,id;
        final long size,modified;
        ThumbnailHint(String scope,JSONObject row){
            this.scope=scope;
            path=row.optString("path","");
            id=Long.toString(FgCloudRevision.number(row,"fs_id",0));
            size=FgCloudRevision.number(row,"size",-1);
            modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0));
            url=bestThumbnail(row.optJSONObject("thumbs"));
        }
        boolean versioned(){return modified>0&&size>=0;}
        String revision(){
            return versioned()?FgDerivedPreviewCache.identity("0".equals(id)?"":id,
                Long.toString(size),Long.toString(modified)):"";
        }
        boolean matches(String expected){
            return expected==null||expected.isEmpty()||expected.equals(revision())||
                (versioned()&&expected.equals(FgDerivedPreviewCache.identity("",
                    Long.toString(size),Long.toString(modified))));
        }
    }
    private final Map<String,ThumbnailHint> thumbUrls=Collections.synchronizedMap(
        new LinkedHashMap<String,ThumbnailHint>(1200,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,ThumbnailHint> oldest){
                return size()>1600;
            }
        });
    // Keep at most 32 nearby pages, but evict sooner when the provider
    // returns heavy thumbnail metadata. The encoded-size charge is a proxy
    // for retention, not a decoded heap measurement. Disk and live browsing
    // still support every page independently of this optional hot cache.
    private static final int DIRECTORY_PAGE_CACHE_LIMIT=1024*1024;
    private static final int HOT_CACHE_BUDGET=4*DIRECTORY_PAGE_CACHE_LIMIT;
    private static final int HOT_PAGE_MIN_COST=HOT_CACHE_BUDGET/32;
    private static final class HotPage {
        final JSONArray rows;
        final long fetchedAt;
        final int cost;
        HotPage(JSONArray rows,long fetchedAt,int encodedBytes){
            this.rows=rows;this.fetchedAt=fetchedAt;
            // Keep a very large latest page on its own until another page
            // needs the cache. Persisted page limits remain unchanged.
            this.cost=Math.min(HOT_CACHE_BUDGET,Math.max(HOT_PAGE_MIN_COST,encodedBytes));
        }
    }
    private final android.util.LruCache<String,HotPage> hotPages=
        new android.util.LruCache<String,HotPage>(HOT_CACHE_BUDGET){
            @Override protected int sizeOf(String key,HotPage page){return page.cost;}
        };
    private void cacheHotPage(String key,JSONArray rows,long fetchedAt,int encodedBytes){
        hotPages.put(key,new HotPage(rows,fetchedAt,encodedBytes));
    }
    public FgTeraboxClient(Context context){this(context,null);}
    private FgTeraboxClient(Context context,String slot){this(context,slot,null);}
    private FgTeraboxClient(Context context,String slot,String scope){this(context,slot,scope,null);}
    private FgTeraboxClient(Context context,String slot,String scope,FgCloudReaderAuthority.Slot lease){
        fixedScope=scope;
        app=context.getApplicationContext();
        readerLease=lease;
        // The isolated reader still uses its existing directory-cache
        // observables. It never uses this preference copy for authorization.
        prefs=app.getSharedPreferences(slot==null?DEFAULT_PREFS:DEFAULT_PREFS+"_"+slot,Context.MODE_PRIVATE);
    }
    static boolean validScope(String scope){
        return scope!=null&&scope.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
    public static final class Account {
        public final String scope,label;
        public final boolean primary;
        Account(String scope,String label,boolean primary){this.scope=scope;this.label=label;this.primary=primary;}
    }
    public static List<Account> accounts(Context context){
        if(FgCloudReaderAuthority.separated(context))return FgCloudReaderAuthority.accounts(context);
        try{return checkedAccounts(context);}catch(IOException unavailable){return Collections.emptyList();}
    }
    public static List<Account> checkedAccounts(Context context)throws IOException{
        FgPermanentStorage.Owner owner=FgPermanentStorage.checked(context);
        return owner==null?Collections.emptyList():Collections.singletonList(new Account(owner.browser,"Library",true));
    }
    /** Display-only transition, including a known historical browser
     * whose connection is not yet a usable filesystem grant. Ordinary
     * callers must still use checkedAccounts/forScope. */
    public static final class ConnectionView {
        public final Account account;
        public final boolean ready,requiresCredential,verifyingHistory;
        ConnectionView(Account account,boolean ready,boolean credential,boolean history){
            this.account=account;this.ready=ready;this.requiresCredential=credential;this.verifyingHistory=history;
        }
    }
    public static ConnectionView connectionView(Context context)throws IOException{
        try{
            FgPermanentStorage.Owner owner=FgPermanentStorage.checked(context);
            if(owner==null)return new ConnectionView(null,false,true,false);
            return new ConnectionView(new Account(owner.browser,"Library",true),!owner.expired,owner.expired,false);
        }catch(FgPermanentStorage.PendingIdentity conflict){
            return new ConnectionView(new Account(conflict.base.browser,"Library",true),false,conflict.browserExpired,true);
        }
    }
    public static List<Account> independentlyReadableAccounts(Context context){return accounts(context);}
    public static Set<String> independentlyReadableScopes(Context context){
        List<Account> accounts=accounts(context);
        return accounts.isEmpty()?Collections.emptySet():Collections.singleton(accounts.get(0).scope);
    }
    private static final android.util.LruCache<String,FgTeraboxClient> scopedClients=new android.util.LruCache<>(8);
    public static FgTeraboxClient forScope(Context context,String scope)throws IOException{
        if(!validScope(scope))throw new IOException("Cloud account identity unavailable");
        if(FgCloudReaderAuthority.separated(context)){
            FgCloudReaderAuthority.Slot lease=FgCloudReaderAuthority.open(context,scope);
            FgTeraboxClient reader;
            synchronized(scopedClients){
                reader=scopedClients.get(scope);
                if(reader==null||reader.readerLease==null||!reader.readerLease.permit.equals(lease.permit)){
                    // This client's signed URL and metadata caches never
                    // cross an account renewal or revocation boundary.
                    reader=new FgTeraboxClient(context,lease.primary?null:scope,scope,lease);
                    scopedClients.put(scope,reader);
                }
            }
            reader.requireScope(scope);
            return reader;
        }
        synchronized(scopedClients){
            FgTeraboxClient client=scopedClients.get(scope);
            if(client==null){
                FgPermanentStorage.Owner owner=FgPermanentStorage.checked(context);
                if(owner==null||!scope.equals(owner.browser))throw new IOException("Unknown filesystem");
                client=new FgTeraboxClient(context,owner.named?scope:null,scope);
            }
            client.requireScope(scope);
            scopedClients.put(scope,client);
            return client;
        }
    }
    /** Local, non-network revocation check for active publication workers. */
    public static boolean scopeActive(Context context,String scope){
        if(!validScope(scope))return false;
        if(FgCloudReaderAuthority.separated(context))return FgCloudReaderAuthority.current(context,scope,null);
        FgPermanentStorage.Owner owner=FgPermanentStorage.current(context);
        return owner!=null&&scope.equals(owner.browser);
    }
    /** Offline retained-image/index authorization only. Never use this
     * weaker local ownership check as a network or original-read lease. */
    public static boolean retainedScopeActive(Context context,String scope){
        if(!validScope(scope))return false;
        if(FgCloudReaderAuthority.separated(context))return FgCloudReaderAuthority.retainedScope(context,scope);
        FgPermanentStorage.Owner owner=FgPermanentStorage.current(context);
        return owner!=null&&scope.equals(owner.browser);
    }
    static FgCloudReaderAuthority.Slot mainReaderSlot(Context context,String scope){
        if(!validScope(scope)||FgCloudReaderAuthority.separated(context))return null;
        FgPermanentStorage.Owner owner=FgPermanentStorage.current(context);
        if(owner==null||owner.expired||!scope.equals(owner.browser))return null;
        return new FgCloudReaderAuthority.Slot(scope,owner.sealed,owner.iv,true);
    }
    public void requireScope(String scope)throws IOException{
        FgDownloadNetwork.checkLiveIfScoped();
        if(readerLease!=null){
            if(!readerLease.scope.equals(scope)||!FgCloudReaderAuthority.current(app,scope,readerLease.permit))
                throw new IOException("Cloud reader session changed or disconnected; reopen the selected file");
            return;
        }
        if(FgCloudReaderAuthority.separated(app)){
            if(!validScope(scope)||!scope.equals(FgCloudReaderAuthority.primary(app))||!scopeActive(app,scope))
                throw new IOException("Cloud account changed or disconnected");
            return;
        }
        if((fixedScope!=null&&!fixedScope.equals(scope))||!scopeActive(app,scope))
            throw new IOException("Cloud account changed or disconnected");
    }
    public void retainAccountIdentity(String scope){
        if(readerLease!=null||FgCloudReaderAuthority.separated(app))return;
        try{
            requireScope(scope);
            FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
            if(owner==null||owner.subject!=null||owner.expired)return;
            synchronized(AUTH_CHECK){
                owner=FgPermanentStorage.checked(app);
                if(owner==null||owner.subject!=null||prefs.getLong("subject_retry_at",0)>System.currentTimeMillis())return;
                prefs.edit().putLong("subject_retry_at",System.currentTimeMillis()+86400000L).apply();
                JSONObject reply=rawApi("/api/check/login",Collections.emptyMap(),"ndus="+owner.token());
                String subject=FgProviderAccountProof.observe(reply).subject();
                rememberLogin(owner,reply);
                if(subject!=null)FgPermanentStorage.rememberSubject(app,owner,sealSubject(scope,subject));
            }
        }catch(Exception unavailable){/* A later successful observation can establish the legacy proof. */}
    }
    private FgProviderAccountProof.Observation observeLogin(String credential)throws Exception{
        return FgProviderAccountProof.observe(api("/api/check/login",
            Collections.singletonMap("web","1"),credential));
    }
    private byte[] subjectBinding(String scope){
        return ("terabox-owner.v1:"+scope).getBytes(StandardCharsets.UTF_8);
    }
    private String sealSubject(String scope,String subject)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key(true));
        cipher.updateAAD(subjectBinding(scope));
        byte[] ciphertext=cipher.doFinal(subject.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+
            Base64.encodeToString(ciphertext,Base64.NO_WRAP);
    }
    private String readSubject(String scope)throws Exception{
        return readSubject(scope,FgPermanentStorage.checked(app).subject);
    }
    private String readSubject(String scope,String encoded)throws Exception{
        if(encoded==null)return null;
        String[] parts=encoded.split(":",2);
        if(parts.length!=2)throw new IOException("Account verification unavailable");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,
            Base64.decode(parts[0],Base64.NO_WRAP)));
        cipher.updateAAD(subjectBinding(scope));
        String value=new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
        if(!value.matches("[0-9a-f]{64}"))throw new IOException("Account verification unavailable");
        return value;
    }
    public static final class AccountUnproved extends IOException{
        AccountUnproved(){super("The same TeraBox account could not be established");}
    }
    private static final Object AUTH_CHECK=new Object();
    // Only the transient import parameter is retained, never a login response.
    // The alternate upload host still negotiates its own transport parameters.
    private static String loginGeneration="",loginBds="";
    private static long loginUntil;
    private static void rememberLogin(FgPermanentStorage.Owner owner,JSONObject reply){
        JSONObject data=reply.optJSONObject("data");
        loginBds=data==null?"":data.optString("bdstoken","");
        loginGeneration=owner.generation;
        loginUntil=android.os.SystemClock.elapsedRealtime()+180000L;
    }
    public String writerAccess(String generation)throws Exception{
        synchronized(AUTH_CHECK){
            FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
            if(owner==null||owner.expired||!owner.generation.equals(generation))
                throw new IOException("Storage access changed");
            requireScope(owner.browser);
            if(generation.equals(loginGeneration)&&android.os.SystemClock.elapsedRealtime()<loginUntil)return loginBds;
            try{
                JSONObject login=rawApi("/api/check/login",Collections.emptyMap(),"ndus="+owner.token());
                if(!"0".equals(String.valueOf(login.opt("errno"))))throw new IOException("Incomplete login response");
                rememberLogin(owner,login);
                // A successful writer bootstrap is the same authenticated
                // provider login observation. Establish a missing historical
                // subject without another independent probe or token store.
                if(owner.subject==null){
                    String subject=FgProviderAccountProof.observe(login).subject();
                    if(subject!=null)FgPermanentStorage.rememberSubject(app,owner,sealSubject(owner.browser,subject));
                }
                return loginBds;
            }catch(MetadataFailure denied){
                if(denied.sessionExpired&&confirmRejection(generation,false,true))throw denied;
                throw new IOException("Temporary upload access failure",denied);
            }
        }
    }

    static FgPermanentStorage.Owner resolveLegacy(Context context,FgPermanentStorage.PendingIdentity conflict)throws Exception{
        synchronized(AUTH_CHECK){
            try{return FgPermanentStorage.checked(context);}
            catch(FgPermanentStorage.PendingIdentity stillPending){if(stillPending!=conflict)throw stillPending;}
            FgPermanentStorage.Owner base=conflict.base;
            FgTeraboxClient cloud=new FgTeraboxClient(context);
            String proof=cloud.readSubject(base.browser,base.subject);
            List<FgProviderAccountProof.Observation> verified=new ArrayList<>();
            String selected=null;
            JSONObject reply=null;
            for(String token:conflict.sessions){
                JSONObject login;
                try{login=cloud.rawApi("/api/check/login",Collections.emptyMap(),"ndus="+token);}
                catch(MetadataFailure rejected){
                    // An encrypted browser commitment can establish its old
                    // identity even after that particular cookie was revoked.
                    if(rejected.sessionExpired&&proof!=null&&token.equals(base.token())){
                        // A login endpoint's error is not proof of expiry;
                        // independently confirm the exact old browser root.
                        try{cloud.directoryRows("/",1,"ndus="+token,true);}
                        catch(MetadataFailure rootDenied){
                            if(!rootDenied.sessionExpired)throw rootDenied;
                            conflict.browserExpired=true;
                            continue;
                        }
                        throw new IOException("Historical login is temporarily unavailable",rejected);
                    }
                    if(rejected.sessionExpired&&proof!=null&&conflict.browserExpired)
                        throw new AccountUnproved(); // unrelated expired credentials are never rebound
                    throw rejected;
                }
                FgProviderAccountProof.Observation current=FgProviderAccountProof.observe(login);
                if(current.subject()==null)throw new AccountUnproved();
                if(selected==null){
                    if(proof!=null&&!current.includes(proof))throw new AccountUnproved();
                    selected=token;reply=login;
                }
                for(FgProviderAccountProof.Observation prior:verified)
                    if(!prior.sameAccount(current))throw new AccountUnproved();
                verified.add(current);
            }
            if(selected==null||verified.isEmpty())throw new AccountUnproved();
            cloud.directoryRows("/",1,"ndus="+selected,true);
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Verification interrupted");
            FgPermanentStorage.Owner result=FgPermanentStorage.verified(context,conflict,selected,
                cloud.sealSubject(base.browser,verified.get(0).subject()));
            rememberRoot(result);
            rememberLogin(result,reply);
            FgSavedBrowseAccess.renewed(result.browser);
            return result;
        }
    }

    /** A migration conflict cannot turn a proven expired browser into a
     * permanent Retry loop. Accept a new token only when independently
     * proving the old encrypted owner commitment and every other exact
     * retained session. A contradictory/unproved legacy writer remains
     * held; no historical reference is silently reassigned. */
    private static Account replacePending(Context context,FgPermanentStorage.PendingIdentity conflict,String token)throws Exception{
        if(!conflict.browserExpired||conflict.base.subject==null)throw new AccountUnproved();
        FgTeraboxClient cloud=new FgTeraboxClient(context);
        FgPermanentStorage.Owner old=conflict.base;
        String prior=cloud.readSubject(old.browser,old.subject);
        String session="ndus="+token;
        JSONObject response=cloud.rawApi("/api/check/login",Collections.emptyMap(),session);
        FgProviderAccountProof.Observation candidate=FgProviderAccountProof.observe(response);
        String subject=candidate.subject();
        if(subject==null||!candidate.includes(prior))throw new AccountUnproved();
        for(String historical:conflict.sessions){
            if(historical.equals(token)||historical.equals(old.token()))continue;
            FgProviderAccountProof.Observation other;
            try{other=cloud.observeLogin("ndus="+historical);}
            catch(MetadataFailure rejected){if(rejected.sessionExpired)throw new AccountUnproved();throw rejected;}
            if(!candidate.sameAccount(other))throw new AccountUnproved();
        }
        JSONArray root=cloud.directoryRows("/",1,session,true);
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Connection cancelled");
        FgPermanentStorage.Owner result=FgPermanentStorage.verified(context,conflict,token,cloud.sealSubject(old.browser,subject));
        cloud.rememberThumbnails(result.browser,root);
        rememberRoot(result);rememberLogin(result,response);
        FgSavedBrowseAccess.renewed(result.browser);
        return new Account(result.browser,"Library",true);
    }

    /** Authenticate before committing. A candidate has no slot and cannot
     * affect the current owner's status, reader permits or queued work. */
    public static Account connect(Context context,String token)throws Exception{
        if(token==null||token.length()<12||token.length()>4096||token.matches("(?s).*[;\\s].*"))
            throw new IOException("Invalid access");
        synchronized(AUTH_CHECK){
            FgPermanentStorage.Owner old;
            try{old=FgPermanentStorage.checked(context);}
            catch(FgPermanentStorage.PendingIdentity conflict){return replacePending(context,conflict,token);}
            String scope=old==null?UUID.randomUUID().toString():old.browser;
            FgTeraboxClient cloud=old==null?new FgTeraboxClient(context):forScope(context,scope);
            String next="ndus="+token;
            JSONObject reply=cloud.rawApi("/api/check/login",Collections.emptyMap(),next);
            FgProviderAccountProof.Observation login=FgProviderAccountProof.observe(reply);
            String proof=old==null?null:cloud.readSubject(scope);
            if(old!=null&&!login.includes(proof)){
                if(old.token().equals(token)){
                    if(proof!=null)throw new AccountUnproved();
                }else{
                    FgProviderAccountProof.Observation prior;
                    try{prior=cloud.observeLogin("ndus="+old.token());}
                    catch(MetadataFailure rejected){throw new AccountUnproved();}
                    if(proof!=null&&!prior.includes(proof)||!prior.sameAccount(login))throw new AccountUnproved();
                }
            }
            String subject=login.subject();
            if(subject==null)throw new AccountUnproved();
            JSONArray root=cloud.directoryRows("/",1,next,true);
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Connection cancelled");
            synchronized(SLOT_CHANGES){
                FgPermanentStorage.Owner installed=FgPermanentStorage.install(context,old,scope,token,cloud.sealSubject(scope,subject));
                cloud.linkCache.clear();cloud.thumbUrls.clear();
                cloud.rememberThumbnails(scope,root);
                rememberRoot(installed);
                rememberLogin(installed,reply);
                FgSavedBrowseAccess.renewed(scope);
            }
            return new Account(scope,"Library",true);
        }
    }
    private volatile String historicalGeneration="",historicalUser="";
    public boolean matchesHistoricalUser(String userId)throws Exception{
        if(userId==null||!userId.matches("[1-9][0-9]{0,19}")||readerLease!=null)return false;
        synchronized(AUTH_CHECK){
            FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
            if(owner==null||owner.expired)return false;
            requireScope(owner.browser);
            if(owner.generation.equals(historicalGeneration))return userId.equals(historicalUser);
            FgProviderAccountProof.Observation legacy=FgProviderAccountProof.observe(
                new JSONObject().put("errno",0).put("user_id",userId));
            String subject=readSubject(owner.browser);
            if(!legacy.includes(subject)){
                FgProviderAccountProof.Observation login=observeLogin("ndus="+owner.token());
                if(subject!=null&&!login.includes(subject)||!login.sameAccount(legacy))return false;
            }
            historicalGeneration=owner.generation;historicalUser=userId;
            return true;
        }
    }
    public boolean sameAuthorizedSession(String scope,String token)throws Exception{
        requireScope(scope);
        boolean matches=token!=null&&cookie().equals("ndus="+token);
        requireScope(scope);
        return matches;
    }
    public static int pageSize(){return PAGE;}
    private static synchronized SecretKey key(boolean create) throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey existing=(SecretKey)ks.getKey(KEY_ALIAS,null);
        if(existing!=null)return existing;
        if(!create)throw new IOException("Saved session locked");
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return gen.generateKey();
    }
    static String[] sealCookie(String token)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key(true));
        return new String[]{Base64.encodeToString(cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP),
            Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)};
    }
    public boolean configured(){
        if(readerLease!=null)return FgCloudReaderAuthority.current(app,readerLease.scope,readerLease.permit);
        if(FgCloudReaderAuthority.separated(app))return scopeActive(app,metadataScope());
        return scopeActive(app,metadataScope());
    }
    public String metadataScope(){
        if(readerLease!=null)return readerLease.scope;
        if(FgCloudReaderAuthority.separated(app))try{return FgCloudReaderAuthority.primary(app);}
        catch(IOException unavailable){return "";}
        FgPermanentStorage.Owner owner=FgPermanentStorage.current(app);
        return owner==null?"":owner.browser;
    }
    private String cookie() throws Exception{
        if(readerLease!=null){
            requireScope(readerLease.scope);
            String result=decodeCookie(readerLease.sealed,readerLease.iv);
            requireScope(readerLease.scope);
            return result;
        }
        if(FgCloudReaderAuthority.separated(app))return forScope(app,metadataScope()).cookie();
        FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
        if(owner==null||fixedScope!=null&&!fixedScope.equals(owner.browser))throw new IOException("Storage unavailable");
        if(owner.expired)throw new MetadataFailure("directory listing",-6);
        return "ndus="+owner.token();
    }
    static String decodeCookie(String ciphertext,String iv)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,
            Base64.decode(iv,Base64.NO_WRAP)));
        return "ndus="+new String(cipher.doFinal(
            Base64.decode(ciphertext,Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
    private static String safePath(String path){
        if(path==null||path.isEmpty()||"/".equals(path))return "/";
        if(!path.startsWith("/")||path.contains("\r")||path.contains("\n")||
            path.contains("\\")||path.contains("/../")||path.endsWith("/..")||
            path.contains("/./")||path.endsWith("/."))throw new IllegalArgumentException("Invalid cloud path");
        return path;
    }
    private static String typeFor(String name){
        String low=name.toLowerCase(Locale.ROOT);
        if(low.endsWith(".asterion"))return "application/x-asterion";
        if(low.endsWith(".apng"))return "image/apng";
        if(low.endsWith(".ugoira.zip")||low.endsWith(".ugoira"))return "image/x-ugoira";
        if(low.endsWith(".png"))return "image/png";
        if(low.endsWith(".webp"))return "image/webp";
        if(low.endsWith(".gif"))return "image/gif";
        if(low.endsWith(".bmp"))return "image/bmp";
        if(low.endsWith(".avif"))return "image/avif";
        if(low.endsWith(".heic"))return "image/heic";
        if(low.endsWith(".heif"))return "image/heif";
        if(low.endsWith(".tif")||low.endsWith(".tiff"))return "image/tiff";
        if(low.endsWith(".jpg")||low.endsWith(".jpeg"))return "image/jpeg";
        if(low.endsWith(".pdf"))return "application/pdf";
        String video=FgTeraboxVideoFormats.mime(low);
        if(video!=null)return video;
        if(low.endsWith(".mp3"))return "audio/mpeg";
        if(low.endsWith(".flac"))return "audio/flac";
        if(low.endsWith(".wav"))return "audio/wav";
        if(low.endsWith(".m4a"))return "audio/mp4";
        if(low.endsWith(".ogg")||low.endsWith(".opus"))return "audio/ogg";
        if(low.endsWith(".glb"))return "model/gltf-binary";
        if(low.endsWith(".gltf"))return "model/gltf+json";
        if(low.endsWith(".pmx"))return "model/x-pmx";
        if(low.endsWith(".pmd"))return "model/x-pmd";
        if(low.endsWith(".obj"))return "model/obj";
        if(low.endsWith(".stl"))return "model/stl";
        if(low.endsWith(".epub"))return "application/epub+zip";
        if(low.endsWith(".fb2"))return "application/x-fictionbook+xml";
        if(low.endsWith(".mobi"))return "application/x-mobipocket-ebook";
        if(low.endsWith(".azw")||low.endsWith(".azw3"))return "application/vnd.amazon.ebook";
        if(low.endsWith(".cbz"))return "application/vnd.comicbook+zip";
        if(low.endsWith(".cbr"))return "application/vnd.comicbook-rar";
        if(low.endsWith(".docx"))return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if(low.endsWith(".xlsx"))return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if(low.endsWith(".pptx"))return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if(low.endsWith(".doc"))return "application/msword";
        if(low.endsWith(".xls"))return "application/vnd.ms-excel";
        if(low.endsWith(".odt"))return "application/vnd.oasis.opendocument.text";
        if(low.endsWith(".ods"))return "application/vnd.oasis.opendocument.spreadsheet";
        if(low.endsWith(".odp"))return "application/vnd.oasis.opendocument.presentation";
        if(low.endsWith(".sdocx"))return "application/x-sdocx";
        if(low.endsWith(".csv"))return "text/csv";
        if(low.endsWith(".txt")||low.endsWith(".md"))return "text/plain";
        if(low.endsWith(".htm")||low.endsWith(".html"))return "text/html";
        if(low.endsWith(".rtf"))return "application/rtf";
        if(low.endsWith(".zip"))return "application/zip";
        return "application/octet-stream";
    }
    public static boolean image(String path){
        return typeFor(path).startsWith("image/");
    }
    public static String mime(String path){return typeFor(path);}
    /** Preserve numeric provider evidence without logging the authenticated
     * request URL, private folder path, cookie or raw response body. */
    public static final class MetadataFailure extends IOException {
        public final String operation;
        public final int providerCode;
        public final boolean sessionExpired;
        MetadataFailure(String operation,int code){this(operation,code,code==-6||code==-9||code==2);}
        private MetadataFailure(String operation,int code,boolean expired){
            super("TeraBox "+operation+" error code "+code+
                (expired?" (session may have expired)":""));
            this.operation=operation;
            this.providerCode=code;
            this.sessionExpired=expired;
        }
    }
    private static String metadataOperation(String endpoint){
        if("/api/list".equals(endpoint))return "directory listing";
        if("/api/filemetas".equals(endpoint))return "file metadata";
        if("/api/check/login".equals(endpoint))return "login";
        return "metadata";
    }
    private JSONObject api(String endpoint,Map<String,String> args) throws Exception{
        return api(endpoint,args,cookie());
    }
    private JSONObject api(String endpoint,Map<String,String> args,String authorizedSession) throws Exception{
        if("/api/check/login".equals(endpoint))return rawApi(endpoint,args,authorizedSession);
        if(FgCloudReaderAuthority.separated(app)){
            try{return rawApi(endpoint,args,authorizedSession);}
            catch(MetadataFailure denied){
                if(denied.sessionExpired&&readerLease!=null)FgCloudReaderAuthority.report(app,readerLease);
                throw new MetadataFailure(denied.operation,denied.providerCode,false);
            }
        }
        FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
        if(owner==null||!authorizedSession.equals("ndus="+owner.token()))throw new IOException("Session changed");
        if(owner.expired)throw new MetadataFailure("directory listing",-6);
        try{return rawApi(endpoint,args,authorizedSession);}
        catch(MetadataFailure denied){
            if(!denied.sessionExpired)throw denied;
            if(confirmRejection(owner.generation,"/api/list".equals(endpoint)&&"/".equals(args.get("dir")),false))
                throw new MetadataFailure("directory listing",denied.providerCode);
            throw new MetadataFailure(denied.operation,denied.providerCode,false);
        }
    }
    private JSONObject rawApi(String endpoint,Map<String,String> args,String authorizedSession)throws Exception{
        FgProviderRateGate.admit(app);
        Uri.Builder url=Uri.parse(API+endpoint).buildUpon();
        // Keep metadata and the donor's account check on the same TeraBox
        // web profile. In particular /api/filemetas also needs web=1.
        url.appendQueryParameter("app_id","250528")
            .appendQueryParameter("web","1")
            .appendQueryParameter("channel","dubox")
            .appendQueryParameter("clienttype","0");
        for(Map.Entry<String,String> entry:args.entrySet())
            if(!"web".equals(entry.getKey()))url.appendQueryParameter(entry.getKey(),entry.getValue());
        HttpURLConnection connection=FgDownloadNetwork.open(app,new URL(url.build().toString()));
        connection.setConnectTimeout(8500);
        connection.setReadTimeout(35000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Cookie",authorizedSession);
        connection.setRequestProperty("Referer",API+"/");
        connection.setRequestProperty("X-Requested-With","XMLHttpRequest");
        connection.setRequestProperty("Accept","application/json, text/plain, */*");
        // Preserve the established account-proof login profile, while
        // directory and file reads use Rounder's working Android profile.
        connection.setRequestProperty("User-Agent","/api/check/login".equals(endpoint)?WRITE_AGENTS[0]:READ_AGENT);
        try{
            int status=connection.getResponseCode();
            String retryAfter=connection.getHeaderField("Retry-After");
            if(FgCloudResponse.hasCooldown(status,retryAfter))throw FgProviderRateGate.throttle(app,retryAfter);
            if(status!=200)throw new IOException("TeraBox HTTP "+status);
            try(InputStream input=connection.getInputStream()){
                final int responseLimit=5*1024*1024;
                final JSONObject json;
                if("/api/list".equals(endpoint)){
                    json=FgDirectoryJson.read(input,responseLimit,PAGE);
                }else{
                    ByteArrayOutputStream output=new ByteArrayOutputStream();
                    byte[] buffer=new byte[32768];int n,total=0;
                    while((n=input.read(buffer))>=0){
                        if(Thread.currentThread().isInterrupted())
                            throw new java.io.InterruptedIOException("Metadata request cancelled");
                        total+=n;
                        if(total>responseLimit)throw new IOException("Cloud response exceeds metadata limit");
                        output.write(buffer,0,n);
                    }
                    json=new JSONObject(output.toString("UTF-8"));
                }
                if(json.has("errno")){
                    Object raw=json.opt("errno");
                    int error;
                    try{
                        if(raw==null||raw==JSONObject.NULL||
                            !raw.toString().matches("-?[0-9]{1,10}"))
                            throw new NumberFormatException();
                        error=Integer.parseInt(raw.toString());
                    }catch(NumberFormatException malformed){
                        throw new IOException("TeraBox "+metadataOperation(endpoint)+" returned an invalid error code");
                    }
                    if(error!=0)throw new MetadataFailure(metadataOperation(endpoint),error);
                }
                return json;
            }
        }finally{connection.disconnect();}
    }

    /** One ephemeral write transport route for the current durable
     * credential generation. No second credential or account authority.
     * Successful cookie-only negotiation is also cached briefly; otherwise
     * every new move repeats six failing homepage bootstrap requests. */
    private static final class WriteRoute {
        final String generation,base,token;
        final long until;
        WriteRoute(String generation,String base,String token,long ttl){
            this.generation=generation;this.base=base;this.token=token;
            this.until=android.os.SystemClock.elapsedRealtime()+ttl;
        }
    }
    private static final Object WRITE_ROUTE_LOCK=new Object();
    private static volatile WriteRoute sharedWriteRoute;
    private static final Map<String,java.util.concurrent.CompletableFuture<WriteRoute>> writeRoutes=new HashMap<>();
    private static final class ExpiredCloudJsToken extends IOException {
        final WriteRoute route;
        ExpiredCloudJsToken(int status,WriteRoute route){
            super("Cloud write token expired: "+status);this.route=route;
        }
    }
    private void requireWriteOwner(FgPermanentStorage.Owner expected)throws Exception {
        FgPermanentStorage.Owner current=FgPermanentStorage.checked(app);
        if(current==null||!current.browser.equals(expected.browser)||!current.generation.equals(expected.generation))
            throw new IOException("Filesystem session changed during cloud operation");
        requireScope(expected.browser);
        if(current.expired)throw new MetadataFailure("cloud write",-6);
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cloud operation interrupted");
    }
    private static final String[] WRITE_BASES={
        "https://www.terabox.com","https://www.terabox.app",
        "https://1024terabox.com"
    };
    private static final String[] WRITE_AGENTS={
        "terabox;1.37.0.7;PC;PC-Windows;10.0.22631;WindowsTeraBox",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
    };
    private static boolean permittedWriteHost(String host){
        if(host==null)return false;
        String value=host.toLowerCase(Locale.ROOT);
        return value.equals("terabox.com")||
               value.equals("www.terabox.com")||
               value.equals("terabox.app")||
               value.equals("www.terabox.app")||
               value.equals("1024terabox.com")||
               value.equals("www.1024terabox.com");
    }
    private WriteRoute cloudWebToken(FgPermanentStorage.Owner owner,String session,String base,String userAgent)throws Exception {
        URL url=new URL(base+"/");
        for(int hop=0;hop<4;hop++){
            requireWriteOwner(owner);
            if(!"https".equalsIgnoreCase(url.getProtocol())||!permittedWriteHost(url.getHost()))return null;
            FgProviderRateGate.admit(app);
            requireWriteOwner(owner);
            HttpURLConnection web=FgDownloadNetwork.open(app,url);
            web.setInstanceFollowRedirects(false);
            web.setConnectTimeout(5500);
            web.setReadTimeout(10000);
            web.setRequestProperty("Cookie",session);
            web.setRequestProperty("Referer",base+"/");
            web.setRequestProperty("User-Agent",userAgent);
            web.setRequestProperty("Accept","text/html,application/xhtml+xml,*/*");
            web.setRequestProperty("Accept-Encoding","identity");
            try {
                int status=web.getResponseCode();
                String retryAfter=web.getHeaderField("Retry-After");
                if(FgCloudResponse.hasCooldown(status,retryAfter))throw FgProviderRateGate.throttle(app,retryAfter);
                requireWriteOwner(owner);
                if(status==301||status==302||status==303||status==307||status==308){
                    String location=web.getHeaderField("Location");
                    if(location==null||location.length()>2048)return null;
                    URL follow=new URL(url,location);
                    if(!permittedWriteHost(follow.getHost())||!"https".equalsIgnoreCase(follow.getProtocol()))return null;
                    url=follow;continue;
                }
                if(status!=200)return null;
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try(InputStream in=web.getInputStream()){
                    byte[] buf=new byte[8192];int n;
                    while((n=in.read(buf))!=-1){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cloud bootstrap interrupted");
                        if(out.size()+n>5*1024*1024)return null;
                        out.write(buf,0,n);
                    }
                }
                requireWriteOwner(owner);
                String token=FgProviderWriteToken.extract(out.toString("UTF-8"),12);
                if(FgProviderWriteToken.valid(token,12))
                    return new WriteRoute(owner.generation,"https://"+url.getHost(),token,10L*60*1000L);
                return null;
            }finally{web.disconnect();}
        }
        return null;
    }
    private WriteRoute currentCloudWriteRoute(FgPermanentStorage.Owner owner,String session)throws Exception{
        requireWriteOwner(owner);
        final java.util.concurrent.CompletableFuture<WriteRoute> future;
        final boolean leader;
        synchronized(WRITE_ROUTE_LOCK){
            WriteRoute cached=sharedWriteRoute;
            if(cached!=null&&cached.generation.equals(owner.generation)&&
                android.os.SystemClock.elapsedRealtime()<cached.until)return cached;
            java.util.concurrent.CompletableFuture<WriteRoute> prior=writeRoutes.get(owner.generation);
            leader=prior==null;
            future=leader?new java.util.concurrent.CompletableFuture<>():prior;
            if(leader)writeRoutes.put(owner.generation,future);
        }
        if(leader){
            try{
                WriteRoute route=null;
                for(String base:WRITE_BASES){
                    for(String agent:WRITE_AGENTS){
                        requireWriteOwner(owner);
                        try{route=cloudWebToken(owner,session,base,agent);}
                        catch(FgProviderRateGate.RateLimitedException throttle){throw throttle;}
                        catch(IOException blocked){
                            requireWriteOwner(owner);
                            android.util.Log.d("FG_TERA_WRITE","Cloud web bootstrap temporarily unavailable");
                        }
                        if(route!=null)break;
                    }
                    if(route!=null)break;
                }
                requireWriteOwner(owner);
                // Cookie-only provider compatibility: a failed homepage is
                // neither logout nor completed write. The actual mutation
                // still requires explicit response and object verification.
                if(route==null)route=new WriteRoute(owner.generation,API,"",30_000L);
                synchronized(WRITE_ROUTE_LOCK){sharedWriteRoute=route;}
                future.complete(route);
            }catch(Throwable failure){
                future.completeExceptionally(failure);
                if(failure instanceof Exception)throw (Exception)failure;
                if(failure instanceof Error)throw (Error)failure;
                throw new IOException("Cloud write bootstrap unavailable");
            }finally{
                synchronized(WRITE_ROUTE_LOCK){writeRoutes.remove(owner.generation,future);}
            }
        }
        WriteRoute result;
        try{result=future.get();}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException("Cloud bootstrap interrupted");}
        catch(java.util.concurrent.ExecutionException failed){
            Throwable cause=failed.getCause();
            if(cause instanceof Exception)throw (Exception)cause;
            if(cause instanceof Error)throw (Error)cause;
            throw new IOException("Cloud write bootstrap unavailable");
        }
        requireWriteOwner(owner);
        return result;
    }
    private static void invalidateWriteRoute(WriteRoute rejected){
        synchronized(WRITE_ROUTE_LOCK){if(sharedWriteRoute==rejected)sharedWriteRoute=null;}
    }
    private void writeStatus(FgPermanentStorage.Owner owner,WriteRoute route,int error)throws Exception{
        requireWriteOwner(owner);
        if(error==4000023||error==450016)throw new ExpiredCloudJsToken(error,route);
        if(error==-6||error==-9||error==2){
            invalidateWriteRoute(route);
            // A write denial alone does not establish account expiration.
            // Consult the same main authority used by browsing and uploads.
            boolean expired=confirmRejection(owner.generation,false,false);
            throw new MetadataFailure("cloud write",error,expired);
        }
        if(error!=0)throw new IOException("Cloud operation rejected: "+error);
    }

    /** Cookie and write token are paired; refresh once only on a rejection
     * that explicitly indicates an expired write token.
     */
    private JSONObject postCloud(String endpoint,Map<String,String> query,
                                 Map<String,String> fields)throws Exception{
        if(readerLease!=null||FgCloudReaderAuthority.separated(app))throw new IOException("Cloud file reader is read-only");
        FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
        if(owner==null)throw new IOException("Storage unavailable");
        requireWriteOwner(owner);
        String session="ndus="+owner.token();
        try{return postCloudOnce(owner,session,endpoint,query,fields);}
        catch(ExpiredCloudJsToken rejected){
            invalidateWriteRoute(rejected.route);
            requireWriteOwner(owner);
            try{return postCloudOnce(owner,session,endpoint,query,fields);}
            catch(ExpiredCloudJsToken again){
                throw new IOException("TeraBox requires a valid write jsToken; authenticated web bootstrap unavailable");
            }
        }
    }
    private JSONObject postCloudOnce(FgPermanentStorage.Owner owner,String session,String endpoint,Map<String,String> query,
                                    Map<String,String> fields)throws Exception{
        WriteRoute route=currentCloudWriteRoute(owner,session);
        FgProviderRateGate.admit(app);
        requireWriteOwner(owner);
        String token=route.token;
        Uri.Builder url=Uri.parse(route.base+endpoint).buildUpon()
            .appendQueryParameter("app_id","250528")
            .appendQueryParameter("web","1")
            .appendQueryParameter("channel","dubox")
            .appendQueryParameter("clienttype","0");
        if(!token.isEmpty())url.appendQueryParameter("jsToken",token);
        for(Map.Entry<String,String> arg:query.entrySet())
            url.appendQueryParameter(arg.getKey(),arg.getValue());
        HttpURLConnection conn=FgDownloadNetwork.open(app,new URL(url.build().toString()));
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8500);
        conn.setReadTimeout(45000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Cookie",session);
        conn.setRequestProperty("Referer",route.base+"/");
        conn.setRequestProperty("X-Requested-With","XMLHttpRequest");
        conn.setRequestProperty("Accept","application/json");
        conn.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
        conn.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");
        StringBuilder form=new StringBuilder();
        for(Map.Entry<String,String> field:fields.entrySet()){
            if(form.length()>0)form.append('&');
            form.append(java.net.URLEncoder.encode(field.getKey(),"UTF-8"));
            form.append('=');
            form.append(java.net.URLEncoder.encode(field.getValue(),"UTF-8"));
        }
        byte[] data=form.toString().getBytes(StandardCharsets.UTF_8);
        if(data.length>8192)throw new IOException("Cloud operation too large");
        try {
            requireWriteOwner(owner);
            conn.setFixedLengthStreamingMode(data.length);
            try(OutputStream out=conn.getOutputStream()){out.write(data);}
            int status=conn.getResponseCode();
            String retryAfter=conn.getHeaderField("Retry-After");
            if(FgCloudResponse.hasCooldown(status,retryAfter))throw FgProviderRateGate.throttle(app,retryAfter);
            if(status!=200)throw new IOException("Cloud operation HTTP "+status);
            try(InputStream in=conn.getInputStream();
                ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] block=new byte[4096];int count;
                while((count=in.read(block))>=0){
                    if(out.size()+count>128*1024)
                        throw new IOException("Cloud response too large");
                    out.write(block,0,count);
                }
                JSONObject response=new JSONObject(out.toString("UTF-8"));
                writeStatus(owner,route,response.optInt("errno",-1));
                if(response.optJSONObject("info")!=null){
                    int nested=response.getJSONObject("info").optInt("errno",0);
                    // A nested rejection following outer success can be an
                    // uncertain/partial mutation, not safe token replay.
                    if(nested==4000023||nested==450016){
                        invalidateWriteRoute(route);
                        throw new IOException("Cloud operation requires exact outcome reconciliation");
                    }
                    writeStatus(owner,route,nested);
                }
                requireWriteOwner(owner);
                return response;
            }
        }finally{conn.disconnect();}
    }
    /** Explicitly create a destination directory. Never overwrite existing. */
    public void createDirectory(String path)throws Exception {
        String safe=safePath(path);
        if("/".equals(safe))return;
        Map<String,String> query=new LinkedHashMap<>();
        query.put("a","commit");
        Map<String,String> form=new LinkedHashMap<>();
        form.put("path",safe);form.put("isdir","1");
        form.put("block_list","[]");
        postCloud("/api/create",query,form);
    }
    /** Explicit creation under the selected folder identity. Return only an
     * object identity supplied by the provider, not an assumed path match. */
    public long createDirectorySelected(String scope,String parent,long parentId,String name)throws Exception {
        return createDirectorySelected(scope,parent,parentId,name,()->true);
    }
    public long createDirectorySelected(String scope,String parent,long parentId,String name,
                                        java.util.function.BooleanSupplier allowed)throws Exception {
        String safeParent=safePath(parent),target=cloudJoin(safeParent,checkedCloudName(name));
        requireScope(scope);
        if(directoryIdentity(scope,safeParent)!=parentId)throw new IOException("Selected parent folder changed");
        Map<String,String> query=new LinkedHashMap<>();
        query.put("a","commit");
        Map<String,String> form=new LinkedHashMap<>();
        form.put("path",target);form.put("isdir","1");form.put("block_list","[]");
        form.put("rtype","0");
        JSONObject response;
        if(!allowed.getAsBoolean())throw new java.io.InterruptedIOException("Folder creation paused before dispatch");
        try{response=postCloud("/api/create",query,form);}
        finally{invalidateCloudFolder(safeParent);}
        requireScope(scope);
        long id=FgCloudRevision.number(response,"fs_id",-1L);
        if(id<=0||!target.equals(response.optString("path","")))
            throw new IOException("Folder creation response lacks exact new object identity");
        return id;
    }
    /** Fail-closed server-side move with source and destination verification. */
    public void moveFileChecked(String source,String directory,String name,
                                long expectedSize)throws Exception {
        moveFileChecked(source,directory,name,expectedSize,0L,"");
    }
    public void moveFileChecked(String source,String directory,String name,
                                long expectedSize,long expectedId,String expectedMd5)throws Exception {
        moveFileChecked(source,directory,name,expectedSize,expectedId,expectedMd5,()->true);
    }
    /** Raised only before admitting a move request. A transport exception
     * after admission must instead be reconciled, never treated as paused. */
    public static final class MoveNotStarted extends java.io.InterruptedIOException {
        private MoveNotStarted(){super("Move paused before dispatch");}
    }
    public void moveFileChecked(String source,String directory,String name,
                                long expectedSize,long expectedId,String expectedMd5,
                                java.util.function.BooleanSupplier canProceed)throws Exception {
        moveFileReadback(source,directory,name,expectedSize,expectedId,expectedMd5,null,canProceed);
    }
    /** A successful, precisely revision-pinned server-side move. Only this
     * acknowledged route can carry already-read byte evidence across paths.
     * Returning a new clock never certifies it as the old byte revision. */
    public FgCloudRevision.Selection moveFileRevisionChecked(String expectedScope,FgCloudRevision.Selection selection,
            String directory,String name,java.util.function.BooleanSupplier canProceed)throws Exception{
        requireScope(expectedScope);
        if(selection==null||selection.md5==null)throw new IOException("Exact source revision and checksum required");
        JSONObject row=moveFileReadback(selection.path,directory,name,selection.size,selection.objectId,selection.md5,selection,canProceed);
        requireScope(expectedScope);
        long seconds=FgCloudRevision.number(row,"server_mtime",-1);
        return new FgCloudRevision.Selection(row.optString("path"),selection.objectId,selection.size,
            FgCloudRevision.fromProviderSeconds(seconds),selection.md5);
    }
    private JSONObject moveFileReadback(String source,String directory,String name,
                                long expectedSize,long expectedId,String expectedMd5,FgCloudRevision.Selection revision,
                                java.util.function.BooleanSupplier canProceed)throws Exception {
        String from=safePath(source),dest=safePath(directory);
        String target=dest.equals("/")?"/"+name:dest+"/"+name;
        if(from.equals("/")||name==null||
            name.isBlank()||name.contains("/")||name.contains("\\")||
            name.equals(".")||name.equals("..")||
            from.equals(target))
            throw new IllegalArgumentException("Invalid move");
        String scope=metadataScope();
        if(!scope.isEmpty())requireScope(scope);
        if(expectedId>0){
            JSONObject selected=selectedFileMetadata(from);
            requireMovedIdentity(selected,from,expectedSize,expectedId,expectedMd5);
            if(revision!=null)revision.requireDetails(selected);
        }
        if(!scope.isEmpty())requireScope(scope);
        JSONArray files=new JSONArray();
        files.put(new JSONObject().put("path",from).put("dest",dest)
            .put("newname",name));
        if(!canProceed.getAsBoolean())throw new MoveNotStarted();
        try{manageCloudFile("move",files);}
        finally{invalidateCloudFolder(cloudParent(from));invalidateCloudFolder(dest);}
        JSONObject readBack=selectedFileMetadata(target);
        if(!target.equals(readBack.optString("path","")))
            throw new IOException("Move response unverified: destination path");
        long remoteSize=FgCloudRevision.number(readBack,"size",-1);
        if(expectedSize>=0&&remoteSize!=expectedSize)
            throw new IOException("Move response unverified: destination size");
        if(expectedId>0)requireMovedIdentity(readBack,target,expectedSize,expectedId,expectedMd5);
        if(!scope.isEmpty())requireScope(scope);
        return readBack;
    }
    private static void requireMovedIdentity(JSONObject row,String path,long size,long id,String md5)throws IOException{
        if(!path.equals(row.optString("path"))||FgCloudRevision.number(row,"isdir",-1)!=0||
            FgCloudRevision.number(row,"fs_id",-1)!=id||FgCloudRevision.number(row,"size",-1)!=size||
            (md5!=null&&!md5.isEmpty()&&!md5.equalsIgnoreCase(row.optString("md5"))))
            throw new IOException("Selected remote object changed or could not be verified");
    }


    /**
     * Explicit owner-selected deletion of one cloud file. Request is sent
     * only after the original and a surviving matching copy were validated
     * by the organizer. Never called by scheduled sorting.
     *
     * TeraBox's filemanager/delete can move the file to its recycle bin;
     * actual recovery is provider-dependent. Verify absence before counting.
     */
    public void deleteDuplicateChecked(String path,String knownMd5,long knownSize)
            throws Exception {
        String safe=safePath(path);
        if(safe.equals("/")||knownSize<0||knownMd5==null||
           !knownMd5.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException("Invalid duplicate deletion request");
        JSONObject original=fileDetails(safe);
        String remoteMd5=original.optString("md5","").toLowerCase(Locale.ROOT);
        if(!knownMd5.equals(remoteMd5)||original.optLong("size",-1)!=knownSize)
            throw new IOException("Original content has changed; deletion refused");
        Map<String,String> query=new LinkedHashMap<>();
        query.put("opera","delete");
        query.put("onnest","fail");
        Map<String,String> form=new LinkedHashMap<>();
        form.put("async","0");
        form.put("filelist",new JSONArray().put(safe).toString());
        JSONObject response=postCloud("/api/filemanager",query,form);
        JSONArray info=response.optJSONArray("info");
        if(info!=null){
            for(int i=0;i<info.length();i++){
                JSONObject row=info.optJSONObject(i);
                if(row!=null&&row.optInt("errno",0)!=0)
                    throw new IOException("TeraBox rejected file deletion");
            }
        }
        // Metadata endpoint is authoritative for newly missing paths.
        // Unknown transport errors are not reported as confirmed deletion.
        JSONObject reread;
        try{reread=fileDetails(safe);}
        catch(IOException absent){
            // The provider can return a generic metadata failure, so the
            // result remains unverified until a fresh parent listing confirms.
            reread=null;
        }
        if(reread!=null&&reread.optString("path","").equals(safe))
            throw new IOException("TeraBox still reports the selected file");
        String parent=safe.substring(0,safe.lastIndexOf('/'));
        if(parent.isEmpty())parent="/";
        boolean stillListed=false;
        // Fresh listPage bypasses disk metadata cache, and does not fetch media.
        JSONArray listed=listPage(parent,1);
        for(int i=0;i<listed.length();i++){
            JSONObject row=listed.optJSONObject(i);
            if(row!=null&&safe.equals(row.optString("path",""))){
                stillListed=true;break;
            }
        }
        if(stillListed)
            throw new IOException("Deletion unverified: source remains in cloud folder");
        // For directories larger than one page, a single listing cannot prove
        // absence; leave the operation in a review-needed state.
        if(listed.length()>=pageSize())
            throw new IOException("Deletion submitted; verify cloud recycle bin and refresh index");
    }


    private static String checkedCloudName(String name) {
        if(name==null||name.isBlank()||name.length()>240||
           name.equals(".")||name.equals("..")||name.contains("/")||
           name.contains("\\")||name.indexOf('\n')>=0||
           name.indexOf('\r')>=0||name.indexOf((char)0)>=0)
            throw new IllegalArgumentException("Invalid TeraBox file name");
        return name;
    }
    private static String cloudParent(String path){
        int cut=path.lastIndexOf('/');
        return cut<=0?"/":path.substring(0,cut);
    }
    private static String cloudJoin(String folder,String name){
        return ("/".equals(folder)?"":folder)+"/"+checkedCloudName(name);
    }

    /** Invalidate only the modified folders, preserving huge account caches. */
    private void invalidateCloudFolder(String folder){
        // Even a rejected mutation used to run this finally path. Never
        // let a stale isolated preference snapshot overwrite renewed access.
        if(readerLease!=null||FgCloudReaderAuthority.separated(app))return;
        String scope=metadataScope();
        if(scope.isEmpty())return;
        String prefix=scope+"|"+folder+"|";
        synchronized(hotPages){
            for(String key:hotPages.snapshot().keySet())if(key.startsWith(prefix))hotPages.remove(key);
        }
        prefs.edit().putLong("directory_edit_"+cacheId(scope+"|"+folder),
            System.currentTimeMillis()).apply();
        synchronized(linkCache){linkCache.clear();}
        synchronized(thumbUrls){
            String prefixPath="/".equals(folder)?"/":folder+"/";
            thumbUrls.keySet().removeIf(path->path.equals(folder)||path.startsWith(prefixPath));
        }
    }
    private JSONObject manageCloudFile(String operation,JSONArray items)throws Exception{
        Map<String,String> query=new LinkedHashMap<>();
        query.put("opera",operation);
        query.put("onnest","fail");
        Map<String,String> form=new LinkedHashMap<>();
        form.put("async","0");form.put("ondup","fail");
        form.put("filelist",items.toString());
        JSONObject result=postCloud("/api/filemanager",query,form);
        JSONArray info=result.optJSONArray("info");
        if(info!=null)for(int i=0;i<info.length();i++){
            JSONObject row=info.optJSONObject(i);
            if(row!=null&&row.optInt("errno",0)!=0)
                throw new IOException("TeraBox "+operation+" failed for an item: "+
                    row.optInt("errno"));
        }
        return result;
    }
    /** Explicit tree operation. A successful provider response is only
     * request acceptance; the caller must reconcile actual tree contents. */
    public void transferSelectedCloud(String scope,String source,long objectId,boolean directory,
            long bytes,long modified,String md5,String destination,long destinationId,String newName,
            boolean copy)throws Exception{
        String from=safePath(source),dest=safePath(destination),name=checkedCloudName(newName);
        String target=cloudJoin(dest,name);
        requireScope(scope);
        if("/".equals(from)||objectId<=0||from.equals(target)||dest.equals(from)||dest.startsWith(from+"/"))
            throw new IllegalArgumentException("Invalid selected cloud transfer");
        if(directory){
            if(directoryIdentity(scope,from)!=objectId)throw new IOException("Selected source folder changed");
        }else{
            JSONObject row=fileDetails(from);
            requireMovedIdentity(row,from,bytes,objectId,md5);
            if(modified>0)new FgCloudRevision.Selection(from,objectId,bytes,modified).requireDetails(row);
        }
        if(directoryIdentity(scope,dest)!=destinationId)throw new IOException("Selected destination folder changed");
        requireScope(scope);
        JSONArray items=new JSONArray().put(new JSONObject().put("path",from).put("dest",dest).put("newname",name));
        try{
            manageCloudFile(copy?"copy":cloudParent(from).equals(dest)?"rename":"move",items);
        }finally{
            // A lost response can still have changed the provider state.
            invalidateCloudFolder(cloudParent(from));invalidateCloudFolder(dest);
            if(directory){invalidateCloudFolder(from);invalidateCloudFolder(target);}
        }
        requireScope(scope);
    }
    public void renameCloud(String source,String newName)throws Exception {
        String from=safePath(source), name=checkedCloudName(newName);
        if("/".equals(from))throw new IllegalArgumentException("Cannot rename cloud root");
        String target=cloudJoin(cloudParent(from),name);
        if(from.equals(target))throw new IllegalArgumentException("Name is unchanged");
        long before=fileDetails(from).optLong("size",-1);
        JSONArray files=new JSONArray().put(new JSONObject().put("path",from)
            .put("newname",name));
        manageCloudFile("rename",files);
        invalidateCloudFolder(cloudParent(from));
        JSONObject changed=fileDetails(target);
        if(!target.equals(changed.optString("path",target))||
           (before>=0&&changed.optLong("size",-1)!=before))
            throw new IOException("Rename submitted but target verification failed");
    }
    public void transferCloud(String source,String destination,boolean copy)throws Exception{
        String from=safePath(source),dest=safePath(destination);
        if("/".equals(from))throw new IllegalArgumentException("Cannot transfer cloud root");
        String name=checkedCloudName(from.substring(from.lastIndexOf('/')+1));
        String target=cloudJoin(dest,name);
        if(from.equals(target)||dest.equals(from)||dest.startsWith(from+"/"))
            throw new IllegalArgumentException("Cannot transfer into the same path or child");
        long before=fileDetails(from).optLong("size",-1);
        JSONArray files=new JSONArray().put(new JSONObject().put("path",from)
            .put("dest",dest).put("newname",name));
        manageCloudFile(copy?"copy":"move",files);
        invalidateCloudFolder(cloudParent(from));
        invalidateCloudFolder(dest);
        JSONObject created=fileDetails(target);
        if(!target.equals(created.optString("path",target))||
           (before>=0&&created.optLong("size",-1)!=before))
            throw new IOException("Cloud transfer submitted but target verification failed");
    }
    /** Owner-confirmed exact file mutation. The host journals admission and
     * proves the fresh directory postcondition. Never use a stale path alone. */
    public void deleteSelectedCloud(String scope,FgCloudRevision.Selection selection,String expectedMd5)throws Exception{
        if(selection==null||expectedMd5==null||!expectedMd5.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException("Exact cloud object and checksum required");
        String from=safePath(selection.path);
        if("/".equals(from))throw new IllegalArgumentException("Cannot delete cloud root");
        requireScope(scope);
        JSONObject details=fileDetails(from);
        if(selection.size==0L){
            // An empty object may omit its provider MD5. Authenticate the
            // actual zero-byte stream and revalidate the exact revision;
            // this narrow proof does not relax nonempty checksum checks.
            final String empty="d41d8cd98f00b204e9800998ecf8427e";
            if(!empty.equals(expectedMd5)||(selection.md5!=null&&!empty.equals(selection.md5)))
                throw new IOException("Empty original checksum differs");
            FgCloudRevision.Selection extent=new FgCloudRevision.Selection(from,selection.objectId,0L,selection.modified);
            extent.requireDetails(details);
            String observed=details.optString("md5");
            if(!observed.isEmpty()&&!empty.equalsIgnoreCase(observed))throw new IOException("Empty original checksum differs");
            verifyEmptyOriginal(scope,from,selection.objectId);
            details=fileDetails(from);extent.requireDetails(details);
            observed=details.optString("md5");
            if(!observed.isEmpty()&&!empty.equalsIgnoreCase(observed))throw new IOException("Empty original changed during verification");
            requireMovedIdentity(details,from,0L,selection.objectId,observed.isEmpty()?"":empty);
        }else{
            selection.requireDetails(details);
            requireMovedIdentity(details,from,selection.size,selection.objectId,expectedMd5);
        }
        requireScope(scope);
        try{manageCloudFile("delete",new JSONArray().put(from));}
        finally{invalidateCloudFolder(cloudParent(from));}
        requireScope(scope);
    }
    public void deleteCloud(String path)throws Exception{
        String from=safePath(path);
        if("/".equals(from))throw new IllegalArgumentException("Cannot delete cloud root");
        fileDetails(from); // refuse removal of an already missing/stale path
        manageCloudFile("delete",new JSONArray().put(from));
        invalidateCloudFolder(cloudParent(from));
        // Provider reports an accepted operation; absence is checked afresh.
        try{
            JSONObject remaining=fileDetails(from);
            if(from.equals(remaining.optString("path",from)))
                throw new IOException("Cloud deletion unverified: source still exists");
        }catch(IOException failure){
            if(failure.getMessage()!=null&&failure.getMessage().startsWith(
                    "Cloud deletion unverified"))throw failure;
            // File metadata unavailable is expected after a successful removal.
            if(!"TeraBox file metadata unavailable".equals(failure.getMessage())&&
               !"TeraBox file is inaccessible".equals(failure.getMessage()))
                throw new IOException("Deletion submitted; verification needs refresh",failure);
        }
    }
    public void createCloudFolder(String destination,String name)throws Exception{
        String path=cloudJoin(safePath(destination),checkedCloudName(name));
        createDirectory(path);
        invalidateCloudFolder(safePath(destination));
        JSONObject created=fileDetails(path);
        if(created.optInt("isdir",0)!=1)
            throw new IOException("Folder creation unverified");
    }
    /** Folder picker: small paginated metadata requests, never enumerate account. */
    public JSONObject listCloudFolders(String folder,int page)throws Exception{
        String path=safePath(folder);
        if(page<1)throw new IllegalArgumentException("Invalid folder page");
        JSONArray rows=listPage(path,page);
        JSONArray children=new JSONArray();
        for(int i=0;i<rows.length();i++){
            JSONObject item=rows.optJSONObject(i);
            if(item!=null&&item.optInt("isdir",0)==1){
                String child=item.optString("path","");
                if(child.startsWith("/")&&!child.equals(path))
                    children.put(new JSONObject().put("path",child)
                        .put("name",item.optString("server_filename",
                             child.substring(child.lastIndexOf('/')+1))));
            }
        }
        return new JSONObject().put("path",path).put("page",page)
            .put("hasMore",rows.length()>=PAGE).put("folders",children);
    }

    // A folder's network observations and catalogue commits share a lock
    // across app processes. A slower response must not overwrite metadata
    // observed by a later request. Never hold a SQLite writer over network I/O.
    private static final java.util.concurrent.locks.ReentrantLock[] listingLocks=
        new java.util.concurrent.locks.ReentrantLock[64];
    static{for(int i=0;i<listingLocks.length;i++)listingLocks[i]=new java.util.concurrent.locks.ReentrantLock(true);}
    interface ListingConsumer{void accept(JSONArray rows)throws Exception;}
    interface ListingWork{JSONArray read()throws Exception;}
    private JSONArray underListingLock(String scope,String folder,ListingWork work)throws Exception{
        if(scope.isEmpty())return work.read();
        String key=cacheId(scope+"|"+folder);
        int stripe=Integer.parseInt(key.substring(0,2),16)%listingLocks.length;
        java.util.concurrent.locks.ReentrantLock local=listingLocks[stripe];
        local.lockInterruptibly();
        try{
            File dir=new File(app.getFilesDir(),"terabox-listing-locks");
            if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("Catalogue lock unavailable");
            try(RandomAccessFile owner=new RandomAccessFile(new File(dir,stripe+".lock"),"rw");
                java.nio.channels.FileLock ignored=owner.getChannel().lock()){
                requireScope(scope);
                return work.read();
            }
        }finally{local.unlock();}
    }
    private void observeListing(String scope,String folder,int page,JSONArray rows)throws Exception{
        requireScope(scope);
        try(FgTeraboxSearchIndex index=new FgTeraboxSearchIndex(app,this,scope,null)){
            index.ingestIncoming(folder,page,rows);
        }
    }

    /** Fresh metadata for newest incoming items; bypass the browsing cache.
     * Its time-descending offsets are NOT normal directory page offsets. */
    public JSONArray listIncomingPage(String path,int page)throws Exception{
        if(page<1||page>20)throw new IllegalArgumentException("Incoming page out of range");
        return listIncomingCataloguePage(path,page);
    }
    /** The persistent catalogue owns its continuation rather than the
     * interactive organizer's short sample. It has no total-page ceiling. */
    JSONArray listIncomingCataloguePage(String path,int page)throws Exception{
        if(page<1)throw new IllegalArgumentException("Incoming page out of range");
        String folder=safePath(path),scope=metadataScope();
        return underListingLock(scope,folder,()->{
            long editedAt=directoryEditedAt(scope,folder);
            JSONArray rows=readIncomingPage(folder,page);
            if(!scope.isEmpty()){
                requireScope(scope);
                if(directoryEditedAt(scope,folder)!=editedAt)throw new DirectoryChanged();
                rememberThumbnails(scope,rows); // positive newest-page hints, no original acquisition
                observeListing(scope,folder,-1,rows);
            }
            return rows;
        });
    }
    private JSONArray readIncomingPage(String path,int page)throws Exception{
        if(page<1)throw new IllegalArgumentException("Incoming page out of range");
        Map<String,String> args=new LinkedHashMap<>();
        args.put("dir",safePath(path));
        args.put("page",Integer.toString(page));
        args.put("num",Integer.toString(PAGE));
        args.put("order","time");args.put("desc","1");args.put("web","1");
        JSONObject data=api("/api/list",args);
        JSONArray rows=data.optJSONArray("list");
        if(rows==null)throw new IOException("TeraBox incoming listing not available");
        return rows;
    }
    public JSONArray listPage(String path,int page) throws Exception{
        final String requestScope=metadataScope();
        JSONArray rows=requestScope.isEmpty()?directoryRows(path,page,cookie()):currentDirectoryRows(requestScope,path,page);
        if(!requestScope.isEmpty()){
            requireScope(requestScope);
            rememberThumbnails(requestScope,rows);
            if("/".equals(path)&&page==1)retainAccountIdentity(requestScope);
            requireScope(requestScope);
        }
        return rows;
    }

    // A folder denial is not an account denial. Check the same saved slot
    // without enrolling it, refreshing identity, recording thumbnails or
    // writing catalogue state just to decide which recovery control to show.
    private static volatile String recentRoot="",recentDenial="";
    private static volatile long rootAt,denialAt;
    private static void rememberRoot(FgPermanentStorage.Owner owner){
        rootAt=android.os.SystemClock.elapsedRealtime();
        recentRoot=owner.generation;
    }
    public void checkSavedBrowseRoot(String scope)throws Exception{
        requireScope(scope);
        if(FgCloudReaderAuthority.separated(app)){currentDirectoryRows(scope,"/",1);return;}
        synchronized(AUTH_CHECK){
            FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
            if(owner==null||!owner.browser.equals(scope))throw new IOException("Session changed");
            if(owner.expired)throw new MetadataFailure("directory listing",-6);
            if(owner.generation.equals(recentRoot)&&android.os.SystemClock.elapsedRealtime()-rootAt<30000L)return;
            currentDirectoryRows(scope,"/",1);
        }
    }
    /** Serialize independent evidence. A failed operation, HTTP status, missing
     * folder or rejected signed URL cannot revoke a filesystem. Both a login
     * and a live root request must reject this same credential generation. */
    public boolean confirmWriterRejection(String generation,boolean loginRejected)throws Exception{
        return confirmRejection(generation,false,loginRejected);
    }
    private boolean confirmRejection(String generation,boolean rootRejected,boolean loginRejected)throws Exception{
        if(readerLease!=null||FgCloudReaderAuthority.separated(app))return false;
        synchronized(AUTH_CHECK){
            FgPermanentStorage.Owner owner=FgPermanentStorage.checked(app);
            if(owner==null||!owner.generation.equals(generation))return false;
            if(owner.expired)return true;
            long now=android.os.SystemClock.elapsedRealtime();
            if(!rootRejected&&!loginRejected&&generation.equals(recentRoot)&&now-rootAt<30000L)return false;
            if(generation.equals(recentDenial)&&now-denialAt<15000L)return false;
            recentDenial=generation;denialAt=now;
            String session="ndus="+owner.token();
            if(!rootRejected)try{
                directoryRows("/",1,session,true);
                rememberRoot(owner);
                return false;
            }catch(MetadataFailure failure){if(!failure.sessionExpired)throw failure;}
            if(!loginRejected)try{
                observeLogin(session);
                return false;
            }catch(MetadataFailure failure){if(!failure.sessionExpired)throw failure;}
            if(!FgPermanentStorage.status(app,generation,true))return false;
            FgSavedBrowseAccess.root(owner.browser,FgSavedBrowseAccess.beginRead(),true);
            return true;
        }
    }
    /** A live location denial is not an account denial. Only an independent
     * current-credential root rejection can be used to request reconnect. */
    public Exception distinguishLocationFailure(String scope,MetadataFailure denied)throws Exception{
        return FgDirectoryFailure.classifyLocation(denied,()->checkSavedBrowseRoot(scope));
    }

    private JSONArray currentDirectoryRows(String scope,String folder,int page)throws Exception{
        // A single visible page or account root read may finish just
        // after successful reconnect. Reject the old response and reopen
        // the SAME page under the already verified replacement session.
        // Multi-page playback below keeps its stricter single-session fence.
        return FgDirectoryEvidence.currentScopedRead(()->{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Folder read cancelled");
            synchronized(SLOT_CHANGES){
                requireScope(scope);
                return cookie();
            }
        },session->{
            if(page!=1||!"/".equals(folder))return directoryRows(folder,page,session);
            final long observation=FgSavedBrowseAccess.beginRead();
            try{
                JSONArray rows=directoryRows(folder,page,session);
                observeSavedRoot(scope,session,observation,false);
                return rows;
            }catch(MetadataFailure rejected){
                if(rejected.sessionExpired)observeSavedRoot(scope,session,observation,true);
                throw rejected;
            }
        });
    }

    private void observeSavedRoot(String scope,String session,long number,boolean rejected){
        synchronized(SLOT_CHANGES){
            try{
                requireSameBrowseSession(scope,session);
                FgPermanentStorage.Owner owner=FgPermanentStorage.current(app);
                if(owner==null||owner.expired!=rejected)return;
                if(!rejected)rememberRoot(owner);
                FgSavedBrowseAccess.root(scope,number,rejected);
            }catch(Exception changed){
                // The caller's scoped read retries its exact request. Never
                // display a disconnect based on a superseded credential.
            }
        }
    }

    private JSONArray currentDirectoryRows(String scope,String folder,int page,String session)throws Exception{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Folder continuation cancelled");
        requireSameBrowseSession(scope,session);
        JSONArray rows;
        try{rows=directoryRows(folder,page,session);}
        catch(MetadataFailure rejected){
            // A late rejection of a superseded credential is not evidence
            // against its replacement, even when the scope is unchanged.
            requireSameBrowseSession(scope,session);
            throw rejected;
        }
        requireSameBrowseSession(scope,session);
        return rows;
    }
    @FunctionalInterface public interface BrowsePageFingerprint {
        String of(JSONArray rows,boolean includeChecksum)throws Exception;
    }

    /** Playback follows live offsets without writing to, or depending on,
     * the background catalogue. Keep all proof on this exact saved session. */
    public JSONArray browseDirectoryContinuation(String scope,String folder,int page,Long folderId,
            String boundary,boolean checksumBoundary,BrowsePageFingerprint fingerprint)throws Exception{
        if(!scope.equals(fixedScope)||page<2)
            throw new IOException("Saved playback folder changed");
        String path=safePath(folder);
        requireScope(scope);
        String session=cookie();
        long epoch=directoryEditedAt(scope,path);
        JSONArray rows=FgDirectoryEvidence.checkedContinuation(path,page,PAGE,boundary,checksumBoundary,
            number->{
                if(directoryEditedAt(scope,path)!=epoch)throw new DirectoryChanged();
                return currentDirectoryRows(scope,path,number,session);
            },fingerprint,()->{
                if(folderId!=null&&directoryIdentity(scope,path,session)!=folderId)
                    throw new IOException("The selected playback folder changed. Reopen it from its parent.");
            });
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Folder continuation cancelled");
        requireSameBrowseSession(scope,session);
        if(directoryEditedAt(scope,path)!=epoch)throw new DirectoryChanged();
        return rows;
    }

    private void requireSameBrowseSession(String scope,String session)throws Exception{
        synchronized(SLOT_CHANGES){
            requireScope(scope);
            if(!cookie().equals(session))throw new IOException("Saved browsing session changed; retry the folder");
        }
    }

    private JSONArray directoryRows(String path,int page,String authorizedSession)throws Exception {
        return directoryRows(path,page,authorizedSession,false);
    }
    private JSONArray directoryRows(String path,int page,String authorizedSession,boolean probe)throws Exception {
        if(page<1)throw new IllegalArgumentException("Page out of range");
        Map<String,String> args=new LinkedHashMap<>();
        args.put("dir",safePath(path));args.put("page",Integer.toString(page));
        args.put("num",Integer.toString(PAGE));
        JSONObject response=probe?rawApi("/api/list",args,authorizedSession):api("/api/list",args,authorizedSession);
        JSONArray rows=response.optJSONArray("list");
        if(!"0".equals(String.valueOf(response.opt("errno")))||rows==null||rows.length()>PAGE)
            throw new IOException("TeraBox did not confirm the requested directory page");
        return rows;
    }

    private void rememberThumbnails(String scope,JSONArray rows){
        for(int i=0;i<rows.length();i++){
            JSONObject item=rows.optJSONObject(i);
            if(item==null||item.optInt("isdir",0)==1)continue;
            ThumbnailHint hint=new ThumbnailHint(scope,item);
            if(!hint.path.isEmpty()){
                // Do not retain a URL belonging to an older path revision.
                if(hint.url.startsWith("https://"))thumbUrls.put(hint.path,hint);
                else thumbUrls.remove(hint.path);
            }
        }
    }

    private File directoryPageFile(String key){
        return new File(new File(app.getFilesDir(),"terabox-directory-pages-v1"),cacheId(key)+".gz");
    }

    private long directoryEditedAt(String scope,String folder){
        return prefs.getLong("directory_edit_"+cacheId(scope+"|"+folder),0L);
    }
    /** Local invalidation marker only, not a remote snapshot token. */
    public long directoryObservationEpoch(String scope,String folder)throws IOException{
        requireScope(scope);
        return directoryEditedAt(scope,safePath(folder));
    }

    /** Cache-only lookup for instant folder rendering, including offline launches. */
    public JSONArray cachedDirectoryPage(String folder,int page,boolean allowExpired)throws IOException{
        final String scope=metadataScope();
        if(scope.isEmpty())return null;
        requireScope(scope);
        final String key=scope+"|"+folder+"|"+page;
        final long editedAt=directoryEditedAt(scope,folder);
        final long now=System.currentTimeMillis();
        synchronized(hotPages){
            HotPage hit=hotPages.get(key);
            if(hit!=null){
                if(hit.fetchedAt<editedAt||hit.fetchedAt>now)hotPages.remove(key);
                else if(allowExpired||now-hit.fetchedAt<15L*60*1000L){
                    requireScope(scope);return hit.rows;
                }
            }
        }
        File saved=directoryPageFile(key);
        long fetchedAt=saved.lastModified();
        if(!saved.isFile()||fetchedAt<editedAt||fetchedAt>now||
            (!allowExpired&&now-fetchedAt>=15L*60*1000L))return null;
        try(java.util.zip.GZIPInputStream in=new java.util.zip.GZIPInputStream(new FileInputStream(saved))){
            FgDirectoryJson.CachedPage hit=FgDirectoryJson.readCached(in,DIRECTORY_PAGE_CACHE_LIMIT,PAGE);
            requireScope(scope);
            if(fetchedAt<directoryEditedAt(scope,folder))return null;
            rememberThumbnails(scope,hit.rows);
            cacheHotPage(key,hit.rows,fetchedAt,hit.bytes);
            return hit.rows;
        }catch(IOException unreadable){
            if(unreadable instanceof InterruptedIOException)throw unreadable;
            return null;
        }
    }
    /**
     * Persist DIRECTORY METADATA only. Files and original image pixels are
     * never copied. Reopening a huge library reuses its last short-lived
     * page index, while new/changed entries are rechecked after the TTL.
     */
    public JSONArray listPageCached(String folder,int page)throws Exception{
        JSONArray cached=cachedDirectoryPage(folder,page,false);
        return cached!=null?cached:refreshDirectoryPage(folder,page);
    }

    public static final class DirectoryChanged extends IOException {
        DirectoryChanged(){super("Cloud folder changed while loading; page must be read again");}
    }
    public JSONArray refreshDirectoryPage(String folder,int page)throws Exception{
        final String safe=safePath(folder),scope=metadataScope();
        if(scope.isEmpty())return listPage(safe,page);
        return refreshDirectoryPageForIndex(safe,page,rows->observeListing(scope,safe,page,rows));
    }

    /** Browsing can use a live provider page even while the independent
     * search index is busy, out of storage, or cannot ingest this listing.
     * Never acknowledge a scanner task here. Its own recorded cursor wins. */
    public JSONArray browseDirectoryPage(String folder,int page)throws Exception{
        String safe=safePath(folder),scope=metadataScope();
        requireScope(scope);
        return underListingLock(scope,safe,()->{
            long epoch=directoryEditedAt(scope,safe);
            JSONArray rows=readDirectoryPage(scope,safe,page);
            requireScope(scope);
            try{observeListing(scope,safe,page,rows);}
            catch(Exception unavailable){
                if(Thread.currentThread().isInterrupted()||unavailable instanceof InterruptedIOException||
                    unavailable instanceof InterruptedException)throw unavailable;
                android.util.Log.w("FG_TERA","Directory indexing deferred: "+unavailable.getClass().getSimpleName());
            }
            requireScope(scope);
            if(directoryEditedAt(scope,safe)!=epoch)throw new DirectoryChanged();
            return rows;
        });
    }

    /** Scanner owns its pending cursor; commit its received page under the
     * same listing lease used for fresh browsing and incoming observations. */
    JSONArray refreshDirectoryPageForIndex(String folder,int page,ListingConsumer consumer)throws Exception{
        final String safe=safePath(folder),scope=metadataScope();
        requireScope(scope);
        return underListingLock(scope,safe,()->{
            JSONArray rows=readDirectoryPage(scope,safe,page);
            requireScope(scope);
            consumer.accept(rows);
            return rows;
        });
    }

    private JSONArray readDirectoryPage(String scope,String folder,int page)throws Exception{
        requireScope(scope);
        String hotKey=scope+"|"+folder+"|"+page;
        long editedAt=directoryEditedAt(scope,folder);
        JSONArray latest=listPage(folder,page);
        requireScope(scope);
        if(directoryEditedAt(scope,folder)!=editedAt)
            throw new DirectoryChanged();
        long fetchedAt=System.currentTimeMillis();
        File saved=directoryPageFile(hotKey);
        File dir=saved.getParentFile();
        if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory()){
            requireScope(scope);
            if(directoryEditedAt(scope,folder)!=editedAt)throw new DirectoryChanged();
            return latest;
        }
        File tmp=new File(dir,saved.getName()+"."+java.util.UUID.randomUUID()+".part");
        try{
            int bytes;
            try(FileOutputStream output=new FileOutputStream(tmp);
                java.util.zip.GZIPOutputStream zip=new java.util.zip.GZIPOutputStream(output)){
                bytes=FgDirectoryJson.writeCached(latest,zip,DIRECTORY_PAGE_CACHE_LIMIT);
                zip.finish();zip.flush();output.getFD().sync();
            }
            requireScope(scope);
            if(directoryEditedAt(scope,folder)!=editedAt)throw new DirectoryChanged();
            if(tmp.setLastModified(fetchedAt)&&tmp.renameTo(saved))cacheHotPage(hotKey,latest,fetchedAt,bytes);
        }catch(FgDirectoryJson.CachePageTooLarge ignored){
            // A live page larger than the optional disk budget remains usable.
            // Do not keep it alive a second time via the hot cache.
            hotPages.remove(hotKey);
        }catch(InterruptedIOException|DirectoryChanged interrupted){
            throw interrupted;
        }catch(IOException unavailable){
            // A failed cache write must not turn a verified live page into a
            // provider failure. Authority and the directory epoch are rechecked.
        }finally{
            if(tmp.isFile())tmp.delete();
        }
        requireScope(scope);
        if(directoryEditedAt(scope,folder)!=editedAt)throw new DirectoryChanged();
        return latest;
    }

    public JSONObject fileDetails(String path) throws Exception{
        return fileDetails(path,false,true,true);
    }
    /** Same scoped client and request as browsing. An explicit selection
     * cannot take the first row of an ambiguous single-target response. */
    public JSONObject selectedFileDetails(String path) throws Exception{
        return fileDetails(path,true,true,true);
    }
    /** Metadata-only actions do not depend on a CDN being able to issue a
     * media URL. The same account and exact file row are still required. */
    public JSONObject selectedFileMetadata(String path)throws Exception{
        return fileDetails(path,true,false,false);
    }
    private JSONObject fileDetails(String path,boolean selected,boolean link,boolean dlna) throws Exception{
        String safe=safePath(path);
        JSONArray names=new JSONArray();names.put(safe);
        Map<String,String> args=new LinkedHashMap<>();
        args.put("target",names.toString());args.put("dlink",link?"1":"0");
        if(link&&dlna)args.put("origin","dlna");
        if(selected&&fixedScope!=null)
            return FgDirectoryEvidence.currentSelectedFile(safe,()->{
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Original metadata read cancelled");
                synchronized(SLOT_CHANGES){
                    requireScope(fixedScope);
                    return cookie();
                }
            },credential->api("/api/filemetas",args,credential));
        JSONObject result=api("/api/filemetas",args);
        if(selected)return FgDirectoryEvidence.selectedFileRow(result,safe);
        JSONArray info=result.optJSONArray("info");
        if(info==null||info.length()<1)throw new IOException("TeraBox file metadata unavailable");
        JSONObject details=info.getJSONObject(0);
        if(details.optInt("errno",0)!=0)throw new IOException("TeraBox file is inaccessible");
        return details;
    }
    /** Independent exact-location evidence for catalogue reconciliation.
     * Undocumented provider codes and malformed responses are NOT absence. */
    enum PathPresence { PRESENT, ABSENT, UNKNOWN }
    /** Exact provider proof of absence is distinct from a generic error.
     * Callers may skip full directory enumeration only for this exact path. */
    public boolean confirmedPathAbsent(String expectedScope,String path)throws Exception {
        return probePathPresence(expectedScope,path)==PathPresence.ABSENT;
    }
    PathPresence probePathPresence(String expectedScope,String path)throws Exception{
        String safe=safePath(path);
        requireScope(expectedScope);
        Map<String,String> args=new LinkedHashMap<>();
        args.put("target",new JSONArray().put(safe).toString());args.put("dlink","0");
        JSONObject response;
        try{response=api("/api/filemetas",args);}
        catch(MetadataFailure rejected){
            if(rejected.sessionExpired)throw rejected;
            return PathPresence.UNKNOWN;
        }
        requireScope(expectedScope);
        JSONArray rows=response.optJSONArray("info");
        if(rows==null||response.optInt("errno",Integer.MIN_VALUE)!=0)return PathPresence.UNKNOWN;
        if(rows.length()==0)return PathPresence.ABSENT;
        if(rows.length()!=1)return PathPresence.UNKNOWN;
        JSONObject row=rows.optJSONObject(0);
        if(row==null||row.optInt("errno",0)!=0||!safe.equals(row.optString("path","")))
            return PathPresence.UNKNOWN;
        return PathPresence.PRESENT;
    }

    /** A publication destination is a DIRECTORY, not a downloadable file.
     * Metadata-only filemetas avoids requesting a nonexistent directory
     * download link. Some provider responses reject directory filemetas;
     * confirm existence by enumerating the actual parent in that case.
     * Only a successfully exhausted parent listing can prove absence. */
    /** Exact directory object identity, not merely an existing path. A
     * replaced folder must not inherit an older publication reservation.
     * Root is account-scoped and uses identity zero; all real folders have a
     * positive provider fs_id. An inconclusive response never grants access. */
    public long directoryIdentity(String expectedScope,String path)throws Exception{
        return directoryIdentity(expectedScope,path,null);
    }
    private long directoryIdentity(String expectedScope,String path,String session)throws Exception{
        String folder=safePath(path);requireScope(expectedScope);
        if(session!=null)requireSameBrowseSession(expectedScope,session);
        if("/".equals(folder))return 0L;
        Map<String,String> args=new LinkedHashMap<>();
        args.put("target",new JSONArray().put(folder).toString());args.put("dlink","0");
        try{
            JSONObject response=session==null?api("/api/filemetas",args):api("/api/filemetas",args,session);
            if(session!=null)requireSameBrowseSession(expectedScope,session);
            JSONArray info=response.optJSONArray("info");
            JSONObject row=FgDirectoryEvidence.exactMetadataRow(info,folder);
            if(row!=null){
                if(FgCloudRevision.number(row,"isdir",-1)!=1)throw new IOException("Destination is not a directory");
                long id=FgCloudRevision.number(row,"fs_id",-1L);
                if(id>0){requireScope(expectedScope);return id;}
            }
        }catch(MetadataFailure rejected){
            if(session!=null)requireSameBrowseSession(expectedScope,session);
            // A filemetas rejection for a directory is ambiguous. A live
            // listing of its parent can still prove the exact directory id.
        }
        String parent=cloudParent(folder);
        Set<String> seen=new java.util.HashSet<>();
        long editedAt=directoryEditedAt(expectedScope,parent);
        for(int page=1;;page=Math.incrementExact(page)){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Directory verification cancelled");
            requireScope(expectedScope);
            JSONArray rows=session==null?browseDirectoryPage(parent,page):
                currentDirectoryRows(expectedScope,parent,page,session);
            if(directoryEditedAt(expectedScope,parent)!=editedAt)throw new DirectoryChanged();
            JSONObject row=FgDirectoryEvidence.checkedChildPage(rows,parent,folder,seen);
            if(row!=null){
                long id=FgCloudRevision.number(row,"fs_id",-1L);
                if(FgCloudRevision.number(row,"isdir",-1)!=1||id<=0)throw new IOException("Directory identity unavailable");
                requireScope(expectedScope);return id;
            }
            if(rows.length()<pageSize())throw new IOException("The reserved directory is unavailable");
        }
    }
    public boolean existingDirectory(String path)throws Exception{
        String folder=safePath(path),scope=metadataScope();
        requireScope(scope);
        if("/".equals(folder))return true;
        String session=cookie();
        requireSameBrowseSession(scope,session);
        Map<String,String> args=new LinkedHashMap<>();
        args.put("target",new JSONArray().put(folder).toString());args.put("dlink","0");
        try{
            JSONObject response=api("/api/filemetas",args,session);
            requireSameBrowseSession(scope,session);
            JSONArray info=response.optJSONArray("info");
            JSONObject row=FgDirectoryEvidence.exactMetadataRow(info,folder);
            if(row!=null&&row.optInt("isdir",-1)==1){
                requireScope(scope);return true;
            }
        }catch(MetadataFailure rejected){
            requireSameBrowseSession(scope,session);
            // Metadata can deny a folder even while its parent is readable.
            // Let the exact authorized live parent determine its presence.
            // Transport failures and rate limits are not caught here.
        }
        String parent=folder.substring(0,folder.lastIndexOf('/'));
        if(parent.isEmpty())parent="/";
        Set<String> seen=new java.util.HashSet<>();
        long editedAt=directoryEditedAt(scope,parent);
        for(int page=1;;page=Math.incrementExact(page)){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Directory verification cancelled");
            requireScope(scope);
            // This proof needs the live parent, not a successful publish
            // to Rounder's disk cache or search index. Pin the same saved
            // session across metadata and every fallback page.
            JSONArray rows=currentDirectoryRows(scope,parent,page,session);
            if(directoryEditedAt(scope,parent)!=editedAt)throw new DirectoryChanged();
            JSONObject row=FgDirectoryEvidence.checkedChildPage(rows,parent,folder,seen);
            if(row!=null){
                int type=row.optInt("isdir",-1);
                if(type==1){requireScope(scope);return true;}
                if(type!=0)throw new IOException("Destination directory type unavailable");
            }
            if(rows.length()<pageSize()){requireScope(scope);return false;}
        }
    }
    private static final class Link {
        final String url;
        final long timestamp;
        Link(String url,long timestamp){this.url=url;this.timestamp=timestamp;}
    }
    private final Map<String,Link> linkCache=Collections.synchronizedMap(
        new LinkedHashMap<String,Link>(64,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,Link> entry){
                return size()>128;
            }
        });
    private String linkKey(String path,FgCloudRevision.Selection revision){
        return revision==null?path:path+"\n"+revision.suffix();
    }
    private String liveLink(String path,FgCloudRevision.Selection revision,boolean refresh) throws Exception{
        return liveLink(path,revision,refresh,false);
    }
    private String liveLink(String path,FgCloudRevision.Selection revision,boolean refresh,boolean originalRoute) throws Exception{
        path=safePath(path);
        if(revision!=null&&!path.equals(revision.path))throw new IOException("Cloud revision path mismatch");
        String scope=metadataScope();
        if(!scope.isEmpty())requireScope(scope);
        String key=linkKey(path,revision)+(originalRoute?"\noriginal":"");
        Link cached=linkCache.get(key);
        long now=android.os.SystemClock.elapsedRealtime();
        if(!refresh&&cached!=null&&now-cached.timestamp<180000)return cached.url;
        JSONObject details;
        try{details=originalRoute?fileDetails(path,revision!=null,true,false):revision==null?fileDetails(path):selectedFileDetails(path);}
        catch(MetadataFailure unavailable){
            if(!originalRoute||unavailable.sessionExpired||unavailable.providerCode==-6||
                unavailable.providerCode==-9||unavailable.providerCode==2)throw unavailable;
            // Do not mistake unsupported route negotiation for file absence.
            // Revalidate the exact file first; never switch account/object.
            if(revision!=null)revision.requireDetails(selectedFileMetadata(path));
            return liveLink(path,revision,true,false);
        }
        if(revision!=null)revision.requireDetails(details);
        String link=details.optString("dlink","");
        if(!link.startsWith("https://")&&originalRoute)
            return liveLink(path,revision,true,false);
        if(!link.startsWith("https://"))
            throw new IOException("TeraBox has not supplied an HTTPS file stream");
        if(!scope.isEmpty())requireScope(scope);
        linkCache.put(key,new Link(link,now));
        return link;
    }
    /**
     * Open a single persistent HTTPS byte-range response for sequential media
     * decoding. A seek creates a new response, but ordinary reads reuse the
     * existing connection instead of making one HTTP request per 512 KiB.
     * Never downloads, caches or exposes a complete movie.
     */
    public InputStream openRangeStream(String path,long offset) throws Exception {
        if(offset<0)throw new IllegalArgumentException("Negative media offset");
        return originalStream(path,offset,-1L,null);
    }

    /** The caller already has an authorized scoped source length. A ranged
     * media response advertising a different original must not be decoded. */
    public InputStream openRangeStream(String path,long offset,long expectedLength)throws Exception{
        return openRangeStream(path,offset,expectedLength,null);
    }

    public InputStream openRangeStream(String path,long offset,long expectedLength,FgCloudRevision.Selection revision)throws Exception{
        if(offset<0||expectedLength< -1L||(expectedLength>=0&&offset>=expectedLength)||
            (revision!=null&&expectedLength!=revision.size))
            throw new IllegalArgumentException("Invalid media range");
        return originalStream(path,offset,expectedLength,revision);
    }

    /** Integrity retries must not reuse a path-only link for an older object.
     * This is still one authorized read; a supplied revision is always checked. */
    public InputStream openVerificationStream(String path,long expectedLength,FgCloudRevision.Selection revision)throws Exception{
        if(expectedLength<=0||(revision!=null&&expectedLength!=revision.size))
            throw new IllegalArgumentException("Invalid verification extent");
        return originalStream(path,0L,expectedLength,revision,true);
    }

    /** A distinct transport for a bounded integrity retry. No Range header,
     * fresh signed link, no cached response; requires an exact HTTP 200. */
    public InputStream openCompleteVerificationStream(String path,FgCloudRevision.Selection revision)throws Exception{
        if(revision==null||revision.size<=0L||!revision.path.equals(path))
            throw new IllegalArgumentException("Missing original revision");
        return originalStream(path,-1L,revision.size,revision,true);
    }

    private InputStream originalStream(String path,long offset,long expectedLength,FgCloudRevision.Selection revision)throws Exception{
        return originalStream(path,offset,expectedLength,revision,false);
    }

    @FunctionalInterface public interface RevisionCheck {
        FgCloudRevision.Selection bind(JSONObject details)throws Exception;
    }
    /** The signed URL and revision are from one exact live response. The
     * caller independently pins it to the receipt before any bytes flow.
     * A rejected URL always obtains fresh metadata for that same revision. */
    public InputStream openPinnedReadback(String path,long expectedLength,boolean complete,RevisionCheck check)throws Exception{
        String safe=safePath(path),scope=metadataScope();
        requireScope(scope);
        JSONObject details;
        try{details=fileDetails(safe,true,true,false);}
        catch(MetadataFailure unavailable){
            if(unavailable.sessionExpired||unavailable.providerCode==-6||unavailable.providerCode==-9||unavailable.providerCode==2)throw unavailable;
            details=selectedFileDetails(safe);
        }
        if(!details.optString("dlink","").startsWith("https://"))details=selectedFileDetails(safe);
        String url=details.optString("dlink","");
        FgCloudRevision.Selection revision=check.bind(details);
        if(revision==null||!revision.path.equals(safe)||revision.size!=expectedLength||expectedLength<=0||
            !url.startsWith("https://"))throw new IOException("Original unavailable");
        revision.requireDetails(details);
        requireScope(scope);
        return originalStream(safe,complete?-1L:0L,expectedLength,revision,true,url);
    }
    private InputStream originalStream(String path,long offset,long expectedLength,FgCloudRevision.Selection revision,
                                       boolean freshLink)throws Exception{
        return originalStream(path,offset,expectedLength,revision,freshLink,null);
    }
    private InputStream originalStream(String path,long offset,long expectedLength,FgCloudRevision.Selection revision,
                                       boolean freshLink,String initialLink)throws Exception{
        String safe=safePath(path);
        String scope=metadataScope();
        for(int attempt=0;attempt<2;attempt++){
            if(!scope.isEmpty())requireScope(scope);
            // Each new media stream/seek revalidates the selected version;
            // it cannot inherit a link resolved for a newer same-sized path.
            URL url=new URL(attempt==0&&initialLink!=null?initialLink:
                liveLink(safe,revision,attempt!=0||freshLink||revision!=null,revision!=null));
            for(int redirect=0;redirect<7;redirect++){
                if(!"https".equalsIgnoreCase(url.getProtocol())||url.getUserInfo()!=null||url.getHost().isEmpty())
                    throw new IOException("Insecure TeraBox media redirect");
                FgProviderRateGate.admit(app);
                HttpURLConnection c=FgDownloadNetwork.open(app,url);
                if(freshLink||revision!=null){
                    c.setUseCaches(false);
                    c.setRequestProperty("Cache-Control","no-cache, no-transform");
                }
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(9000);
                c.setReadTimeout(35000);
                c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36");
                c.setRequestProperty("Referer","https://www.terabox.com/");
                if(offset>=0)c.setRequestProperty("Range","bytes="+offset+"-");
                c.setRequestProperty("Accept-Encoding","identity");
                String host=url.getHost().toLowerCase(Locale.ROOT);
                if(host.equals("terabox.com")||host.endsWith(".terabox.com")||
                   host.equals("dubox.com")||host.endsWith(".dubox.com")||
                   host.equals("freeterabox.com")||host.endsWith(".freeterabox.com"))
                    c.setRequestProperty("Cookie",cookie());
                try{
                    int status=c.getResponseCode();
                    String retryAfter=c.getHeaderField("Retry-After");
                    FgCloudResponse.Action action=FgCloudResponse.beforeBody(status,retryAfter,attempt==0,
                        revision!=null&&!scope.isEmpty());
                    if(action==FgCloudResponse.Action.DEFER)throw FgProviderRateGate.throttle(app,retryAfter);
                    if(action==FgCloudResponse.Action.WAIT_REMOTE)throw new FgCloudResponse.EdgeUnavailable();
                    if(status>=300&&status<400){
                        String location=c.getHeaderField("Location");
                        if(location==null||location.isEmpty())
                            throw new IOException("Missing cloud media redirect");
                        url=new URL(url,location);
                        c.disconnect();
                        continue;
                    }
                    if(action==FgCloudResponse.Action.REFRESH_LINK||action==FgCloudResponse.Action.RETRY_ROUTE){
                        synchronized(linkCache){linkCache.remove(linkKey(safe,revision));linkCache.remove(linkKey(safe,revision)+"\noriginal");}
                        c.disconnect();
                        break;
                    }
                    if(!(status==206&&offset>=0)&&!(status==200&&offset<=0)){
                        if(revision!=null&&offset>0&&status==200)
                            throw new FgCloudRevision.RepresentationMismatch("Cloud did not honor the resumed original offset");
                        if(revision!=null&&(status==401||status==403||status==404||status==410)){
                            revision.requireDetails(selectedFileMetadata(safe));
                            throw new FgCloudResponse.EdgeUnavailable();
                        }
                        throw new IOException("TeraBox original stream HTTP "+status);
                    }
                    String encoding=c.getHeaderField("Content-Encoding");
                    if(encoding!=null&&!encoding.equalsIgnoreCase("identity"))
                        throw new FgCloudRevision.RepresentationMismatch("Encoded cloud original response rejected");
                    if(status==206){
                        String contentRange=c.getHeaderField("Content-Range");
                        java.util.regex.Matcher range=java.util.regex.Pattern
                            .compile("^bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)$",java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(contentRange==null?"":contentRange.trim());
                        if(!range.matches())throw new FgCloudRevision.RepresentationMismatch("Cloud media byte-range mismatch");
                        long first=Long.parseLong(range.group(1)),last=Long.parseLong(range.group(2));
                        long total=range.group(3).equals("*")?-1L:Long.parseLong(range.group(3));
                        if(revision!=null&&expectedLength==revision.size)
                            revision.rejectInitialPrefix(offset,first,last,total,c.getContentLengthLong());
                        if(first!=offset||last<first||(total>=0&&last!=total-1L)||
                           (expectedLength>=0&&total!=expectedLength))
                            throw new FgCloudRevision.RepresentationMismatch("Cloud media range does not match the selected original");
                        long declared=c.getContentLengthLong();
                        if(declared>=0&&declared!=last-first+1L)throw new FgCloudRevision.RepresentationMismatch("Cloud media range length mismatch");
                    }else if(expectedLength>=0&&c.getContentLengthLong()>=0&&
                            c.getContentLengthLong()!=expectedLength){
                        throw new FgCloudRevision.RepresentationMismatch("Cloud original length changed");
                    }
                    if(!scope.isEmpty())requireScope(scope);
                    final InputStream response=c.getInputStream();
                    final HttpURLConnection live=c;
                    return new FilterInputStream(response){
                        @Override public void close() throws IOException {
                            try{super.close();}finally{live.disconnect();}
                        }
                    };
                }catch(Exception error){c.disconnect();throw error;}
            }
        }
        throw new IOException("TeraBox original stream unavailable");
    }

    /**
     * Read exactly a bounded region of a TeraBox file, without a whole-file
     * temp copy. HTTP 206 and the matching Content-Range are mandatory for
     * nonzero offsets. This is the random-access contract used by Android's
     * DocumentsProvider for PDF, ZIP64, video and image decoders.
     */
    public byte[] readRange(String path,long offset,int requested) throws Exception{
        return readRange(path,offset,requested,-1L);
    }
    /** Exact extent is mandatory for a revision-pinned original. Legacy
     * readers may still request a bounded prefix with unknown total length. */
    public byte[] readRange(String path,long offset,int requested,long expectedLength) throws Exception{
        return readRange(path,offset,requested,expectedLength,null);
    }
    public byte[] readRange(String path,long offset,int requested,long expectedLength,FgCloudRevision.Selection revision) throws Exception{
        return readRange(path,offset,requested,expectedLength,revision,null);
    }
    void preparePackageDocument(FgCloudRevision.Selection revision,android.os.CancellationSignal signal)throws Exception{
        requireRangeAccess(signal);
        liveLink(revision.path,revision,true,true);
        requireRangeAccess(signal);
    }

    byte[] readDocumentRange(String path,long offset,int requested,long expectedLength,
                             FgCloudRevision.Selection revision,android.os.CancellationSignal signal)throws Exception{
        return readRange(path,offset,requested,expectedLength,revision,null,false,signal);
    }

    /** Per-descriptor link: never reuse a path-only or unpinned cache entry. */
    final class IndexedRange implements AutoCloseable {
        private final FgIndexedDocument id;
        private final String scope;
        private final FgIndexedWindows windows;
        private final android.os.CancellationSignal signal;
        private FgIndexedWindows.Lease lease;
        private Link current;
        private URL verifiedRoute;
        private boolean closed;
        IndexedRange(FgIndexedDocument id,String scope,FgIndexedWindows windows,
                     android.os.CancellationSignal signal)throws IOException{
            requireScope(scope);
            if(id.scope!=null&&!id.scope.equals(scope))throw new IOException("Indexed account changed");
            this.id=id;this.scope=scope;this.windows=windows;this.signal=signal;
        }
        private void requireAccess()throws IOException{
            if(closed||Thread.currentThread().isInterrupted()||(signal!=null&&signal.isCanceled()))
                throw new InterruptedIOException("Indexed read cancelled");
            requireScope(scope);
        }
        private URL live(boolean renew)throws Exception{
            requireAccess();
            long now=android.os.SystemClock.elapsedRealtime();
            if(!renew&&current!=null&&now>=current.timestamp&&now-current.timestamp<180000L)
                return verifiedRoute==null?new URL(current.url):verifiedRoute;
            current=null;
            verifiedRoute=null;
            JSONObject details=selectedFileDetails(id.path);
            requireAccess();
            try{
                if(!"0".equals(details.optString("isdir","")))throw new IOException("Indexed file required");
                id.requireMatching(scope,details.optString("path",""),details.optString("fs_id",""),
                    details.optString("size",""),details.optString("server_mtime",""),details.optString("md5",""));
            }catch(IOException changed){
                if(lease!=null)lease.invalidate();
                throw changed;
            }
            String url=details.optString("dlink","");
            if(!url.startsWith("https://"))throw new IOException("Indexed stream unavailable");
            URL resolved=new URL(url);
            if(lease==null)lease=windows.join(id,readerLease==null?null:readerLease.permit);
            current=new Link(url,now);
            return resolved;
        }
        private String origin(URL url){
            return url.getHost().toLowerCase(Locale.ROOT)+":"+(url.getPort()<0?443:url.getPort());
        }
        synchronized int copy(long offset,int stride,byte[] data,int start,int count)throws Exception{
            // Even an in-memory hit requires this descriptor's live metadata and grant.
            live(false);
            int copied=lease.copy(offset,stride,data,start,count,this::requireAccess,
                (position,length)->readRange(id.path,position,length,id.size,null,this));
            requireAccess();
            return copied;
        }
        synchronized IndexedRange renewExact(FgTeraboxClient renewed)throws Exception{
            if(closed||renewed==FgTeraboxClient.this)throw new IOException("Indexed reader renewal unavailable");
            renewed.requireScope(scope);
            JSONObject details=renewed.selectedFileMetadata(id.path);
            if(!"0".equals(details.optString("isdir","")))throw new IOException("Indexed file required");
            // Preserve the existing selector instance: it retains the
            // original object ID and revision clock observed on first read.
            // Re-parsing the URI would discard that independent pin.
            id.requireMatching(scope,details.optString("path",""),details.optString("fs_id",""),
                details.optString("size",""),details.optString("server_mtime",""),details.optString("md5",""));
            renewed.requireScope(scope);
            return renewed.new IndexedRange(id,scope,windows,signal);
        }
        @Override public synchronized void close(){
            closed=true;current=null;verifiedRoute=null;
            if(lease!=null)lease.close();
            lease=null;
        }
    }

    /** Independently checked segmented original recovery. Only each range
     * is bounded; the original's total size is not a decoder memory budget.
     * The first segment refreshes its revision-bound signed link. Subsequent
     * segments may reuse that link until expiry; the final digest and live
     * revision still have to match before accepting any original. */
    public byte[] readOriginalVerificationRange(FgCloudRevision.Selection selected,long offset,int requested)throws Exception{
        if(selected==null||selected.md5==null||selected.size<=0L)
            throw new IllegalArgumentException("Expected a checksum-bearing selected original");
        return readRange(selected.path,offset,requested,selected.size,selected,null,true);
    }

    private byte[] readRange(String path,long offset,int requested,long expectedLength,
                             FgCloudRevision.Selection revision,IndexedRange indexed)throws Exception{
        return readRange(path,offset,requested,expectedLength,revision,indexed,false);
    }

    private byte[] readRange(String path,long offset,int requested,long expectedLength,
                             FgCloudRevision.Selection revision,IndexedRange indexed,boolean recovery)throws Exception{
        return readRange(path,offset,requested,expectedLength,revision,indexed,recovery,null);
    }

    private static void requireRangeAccess(android.os.CancellationSignal signal)throws InterruptedIOException{
        FgDownloadNetwork.checkLiveIfScoped();
        if(Thread.currentThread().isInterrupted()||(signal!=null&&signal.isCanceled()))
            throw new InterruptedIOException("Original range interrupted");
    }

    private byte[] readRange(String path,long offset,int requested,long expectedLength,
                             FgCloudRevision.Selection revision,IndexedRange indexed,boolean recovery,
                             android.os.CancellationSignal signal)throws Exception{
        if(offset<0||requested<1||requested>2*1024*1024||offset>Long.MAX_VALUE-requested||
            expectedLength< -1L||(expectedLength>=0&&offset+requested>expectedLength)||
            (revision!=null&&expectedLength!=revision.size))
            throw new IllegalArgumentException("Invalid byte range");
        String safe=safePath(path);
        String scope=indexed==null?metadataScope():indexed.scope;
        final boolean scopedSelection=revision!=null&&fixedScope!=null&&fixedScope.equals(scope);
        long requestedEnd=offset+requested-1L;
        for(int attempt=0;attempt<2;attempt++){
            requireRangeAccess(signal);
            if(!scope.isEmpty())requireScope(scope);
            // Retrying a private block is not resuming its partial body.
            // Revalidate the exact selection before opening the same range.
            boolean freshResponse=(recovery&&offset==0L)||(scopedSelection&&attempt!=0);
            URL url=indexed==null?new URL(liveLink(safe,revision,freshResponse,recovery||revision!=null)):indexed.live(indexed.current==null);
            for(int redirect=0;redirect<7;redirect++){
                requireRangeAccess(signal);
                if(!"https".equalsIgnoreCase(url.getProtocol())||url.getUserInfo()!=null||url.getHost().isEmpty())
                    throw new IOException("Insecure TeraBox range redirect");
                if(!scope.isEmpty())requireScope(scope);
                if(indexed!=null)indexed.requireAccess();
                FgProviderRateGate.admit(app);
                requireRangeAccess(signal);
                if(indexed!=null)indexed.requireAccess();
                HttpURLConnection c=FgDownloadNetwork.open(app,url);
                if(indexed!=null){
                    String validator=indexed.lease.condition(indexed.origin(url));
                    if(validator!=null)c.setRequestProperty("If-Match",validator);
                }
                if(indexed!=null||revision!=null||recovery||freshResponse){
                    c.setUseCaches(false);
                    c.setRequestProperty("Cache-Control","no-cache, no-transform");
                }
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(9000);c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android) AppleWebKit/537.36");
                c.setRequestProperty("Referer","https://www.terabox.com/");
                c.setRequestProperty("Range","bytes="+offset+"-"+requestedEnd);
                c.setRequestProperty("Accept-Encoding","identity");
                String host=url.getHost().toLowerCase(Locale.ROOT);
                if(host.equals("terabox.com")||host.endsWith(".terabox.com")||
                   host.equals("dubox.com")||host.endsWith(".dubox.com")||
                   host.equals("freeterabox.com")||host.endsWith(".freeterabox.com"))
                    c.setRequestProperty("Cookie",cookie());
                try{
                    int status=c.getResponseCode();
                    String retryAfter=c.getHeaderField("Retry-After");
                    FgCloudResponse.Action action=FgCloudResponse.beforeBody(status,retryAfter,attempt==0,
                        indexed!=null||(revision!=null&&!scope.isEmpty()));
                    if(action==FgCloudResponse.Action.DEFER)throw FgProviderRateGate.throttle(app,retryAfter);
                    if(action==FgCloudResponse.Action.WAIT_REMOTE)throw new FgCloudResponse.EdgeUnavailable();
                    if(indexed!=null&&status==412){
                        indexed.lease.invalidate();
                        throw new IOException("Indexed original changed; reopen the file");
                    }
                    if(status>=300&&status<400){
                        String location=c.getHeaderField("Location");
                        if(location==null||location.isEmpty())throw new IOException("Missing redirect");
                        url=new URL(url,location);
                        continue;
                    }
                    if(action==FgCloudResponse.Action.REFRESH_LINK||action==FgCloudResponse.Action.RETRY_ROUTE){
                        if(indexed==null){synchronized(linkCache){linkCache.remove(linkKey(safe,revision));linkCache.remove(linkKey(safe,revision)+"\noriginal");}}
                        else{
                            if(action==FgCloudResponse.Action.REFRESH_LINK)indexed.current=null;
                            indexed.verifiedRoute=null;
                        }
                        break;
                    }
                    if(recovery&&status!=206)
                        throw new IOException("TeraBox did not provide the requested original range");
                    if(indexed!=null&&status==200&&(requested!=expectedLength||c.getContentLengthLong()!=expectedLength))
                        throw new IOException("Indexed range was not honored");
                    if(status!=206 && !(status==200&&offset==0))
                        throw new IOException("TeraBox range unsupported (HTTP "+status+")");
                    String encoding=c.getHeaderField("Content-Encoding");
                    if(encoding!=null&&!encoding.equalsIgnoreCase("identity"))
                        throw new IOException("Encoded cloud original response rejected");
                    long required=requested;
                    if(status==206){
                        String range=c.getHeaderField("Content-Range");
                        java.util.regex.Matcher parsed=java.util.regex.Pattern
                            .compile("^bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)$",java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(range==null?"":range.trim());
                        if(!parsed.matches())throw new IOException("TeraBox returned an invalid Content-Range");
                        long first=Long.parseLong(parsed.group(1)),last=Long.parseLong(parsed.group(2));
                        long total=parsed.group(3).equals("*")?-1L:Long.parseLong(parsed.group(3));
                        if(first!=offset||last<first||last>requestedEnd||
                            (total>=0&&(last>=total||last!=Math.min(requestedEnd,total-1)))||
                            (expectedLength>=0&&(total!=expectedLength||last!=requestedEnd))||
                            (total<0&&last!=requestedEnd))
                            throw new IOException("Cloud range does not match the requested original");
                        required=last-first+1;
                        long declared=c.getContentLengthLong();
                        if(declared>=0&&declared!=required)throw new IOException("Cloud range length mismatch");
                    }else{
                        long declared=c.getContentLengthLong();
                        if(expectedLength>=0&&(declared>=0&&declared!=expectedLength))
                            throw new IOException("Cloud original extent changed");
                        if(declared>=0)required=Math.min(required,declared);
                    }
                    if(indexed!=null){
                        indexed.requireAccess();
                        byte[] exact=new byte[requested];
                        try(InputStream in=c.getInputStream()){
                            int read=0;
                            while(read<requested){
                                indexed.requireAccess();
                                int n=in.read(exact,read,Math.min(65536,requested-read));
                                if(n<=0)throw new IOException("Indexed range ended prematurely");
                                read+=n;
                            }
                            if(c.getContentLengthLong()<0&&in.read()!=-1)
                                throw new IOException("Indexed range exceeded the expected tail");
                        }
                        indexed.requireAccess();
                        indexed.lease.acceptValidator(indexed.origin(url),c.getHeaderField("ETag"));
                        indexed.verifiedRoute=url;
                        return exact;
                    }
                    try(InputStream in=c.getInputStream();
                        ByteArrayOutputStream bytes=new ByteArrayOutputStream(requested)){
                        byte[] buffer=new byte[32768];
                        int emptyReads=0;
                        while(bytes.size()<required){
                            requireRangeAccess(signal);
                            int n=in.read(buffer,0,(int)Math.min(buffer.length,required-bytes.size()));
                            if(n<0)break;
                            if(n==0){if(++emptyReads>8)throw new IOException("Cloud range made no progress");continue;}
                            emptyReads=0;bytes.write(buffer,0,n);
                        }
                        if((status==206||expectedLength>=0)&&bytes.size()!=required){
                            if(status==206&&scopedSelection)throw new FgCloudResponse.IncompleteRange();
                            throw new IOException("Cloud range ended prematurely");
                        }
                        if(expectedLength>=0&&bytes.size()!=requested)
                            throw new IOException("Pinned original range incomplete");
                        if(recovery&&in.read()!=-1)throw new IOException("Original range contains extra bytes");
                        requireRangeAccess(signal);
                        if(!scope.isEmpty())requireScope(scope);
                        return bytes.toByteArray();
                    }
                }catch(IOException failure){
                    if(!FgCloudResponse.retryRangeTransport(failure,attempt==0,indexed!=null,scopedSelection))
                        throw failure;
                    requireRangeAccess(signal);
                    if(!scope.isEmpty())requireScope(scope);
                    if(indexed!=null){
                        indexed.requireAccess();
                        indexed.verifiedRoute=null;
                    }
                    break;
                }finally{c.disconnect();}
            }
        }
        throw new IOException("TeraBox access denied or too many redirects");
    }
    public InputStream open(String path) throws Exception{
        return originalStream(path,-1,-1L,null);
    }
    /** A non-ranged GET is necessary for an empty original: bytes=0-
     * cannot address a zero-length object. Metadata alone proves no bytes. */
    public long verifyEmptyOriginal(String scope,String path,long expectedId)throws Exception{
        requireScope(scope);
        if(expectedId<=0)throw new IllegalArgumentException("Expected empty object identity required");
        String safe=safePath(path);
        JSONObject before=fileDetails(safe);
        requireMovedIdentity(before,safe,0L,expectedId,"");
        String md5=before.optString("md5");
        if(!md5.isEmpty()&&!"d41d8cd98f00b204e9800998ecf8427e".equalsIgnoreCase(md5))
            throw new IOException("Empty original checksum differs");
        long modified=FgCloudRevision.fromProviderSeconds(before.optLong("server_mtime",-1));
        FgCloudRevision.Selection revision=new FgCloudRevision.Selection(safe,expectedId,0L,modified);
        requireScope(scope);
        try(InputStream input=originalStream(safe,-1,0L,revision)){
            if(input.read()!=-1)throw new IOException("Empty original returned nonempty bytes");
        }
        requireScope(scope);
        JSONObject after=fileDetails(safe);
        revision.requireDetails(after);
        String afterMd5=after.optString("md5");
        if(!afterMd5.isEmpty()&&!"d41d8cd98f00b204e9800998ecf8427e".equalsIgnoreCase(afterMd5))
            throw new IOException("Empty original changed during readback");
        requireScope(scope);
        return System.currentTimeMillis();
    }
    /**
     * Read a cloud-provided thumbnail without downloading a full image.
     * Returned stream is closed by the WebResourceResponse consumer.
     */
    private static String cacheId(String value){
        try{
            byte[] bytes=java.security.MessageDigest.getInstance("SHA-256").digest(
                value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out=new StringBuilder();
            for(byte b:bytes)out.append(String.format(Locale.ROOT,"%02x",b&255));
            return out.toString();
        }catch(Exception ex){return Integer.toHexString(value.hashCode());}
    }
    /** Account-private, revision-scoped WebP previews. */
    public InputStream openThumbnail(String path) throws Exception{
        return openThumbnail(path,null,-1);
    }
    /**
     * An optional metadata-page hint recovers a batch of up to 100 signed
     * thumbnail URLs from the local page cache. This prevents a separate
     * /api/filemetas network call for every visible thumbnail after the
     * 1600-entry in-memory URL window has rotated out on huge collections.
     * The original file is never downloaded on this code path.
     */
    public InputStream openThumbnail(String path,String folder,int page) throws Exception{
        return openVersionedThumbnail(path,folder,page,"");
    }
    /** Empty larger variants must not mask a valid smaller provider URL. */
    public static String bestThumbnail(JSONObject urls){
        if(urls==null)return "";
        for(String key:new String[]{"url3","url2","url1"}){
            String value=urls.optString(key,"");
            if(value.startsWith("https://"))return value;
        }
        return "";
    }
    private ThumbnailHint freshThumbnail(String scope,String path,String revision)throws Exception{
        JSONObject row=fileDetails(path);
        requireScope(scope);
        ThumbnailHint hint=new ThumbnailHint(scope,row);
        if(!path.equals(hint.path)||!hint.matches(revision))
            throw new IOException("Thumbnail source revision changed");
        if(hint.url.startsWith("https://"))thumbUrls.put(path,hint);
        return hint;
    }

    private ThumbnailHint thumbnailHint(String scope,String path,String folder,int page,
                                       String revision)throws Exception{
        // Without a source revision, obtain current metadata. Never trust a
        // versionless signed URL from the lifetime of a previous file.
        if(revision==null||revision.isEmpty())return freshThumbnail(scope,path,"");
        ThumbnailHint hint=thumbUrls.get(path);
        if(hint!=null&&scope.equals(hint.scope)&&hint.matches(revision)&&!hint.url.isEmpty())return hint;
        if(folder!=null&&page>0){
            try{
                JSONArray rows=cachedDirectoryPage(folder,page,true);
                if(rows==null)rows=listPageCached(folder,page);
                rememberThumbnails(scope,rows);
            }catch(FgProviderRateGate.RateLimitedException throttle){throw throttle;}
            catch(InterruptedIOException interrupted){throw interrupted;}
            catch(Exception unavailable){requireScope(scope);}
            hint=thumbUrls.get(path);
            if(hint!=null&&scope.equals(hint.scope)&&hint.matches(revision)&&!hint.url.isEmpty())return hint;
        }
        return freshThumbnail(scope,path,revision);
    }

    public void invalidateVersionedThumbnail(String path,String revision)throws Exception{
        String scope=metadataScope();requireScope(scope);
        String safe=safePath(path);
        String version=revision==null?"":revision;
        if(version.isEmpty()){
            ThumbnailHint hint=thumbUrls.get(safe);
            if(hint!=null&&scope.equals(hint.scope))version=hint.revision();
        }
        FgProviderThumbnailStore.invalidate(app,cacheId(scope+":"+safe+":"+version));
        thumbUrls.remove(safe);
        requireScope(scope);
    }
    public InputStream openVersionedThumbnail(String path,String folder,int page,String revision) throws Exception{
        final String safe=safePath(path);
        final String scope=metadataScope();requireScope(scope);
        // Current versioned callers can hit disk without any provider
        // metadata or original-file request. Unversioned callers must first
        // learn a real revision or receive an ephemeral representation.
        final String requested=revision==null?"":revision;
        final ThumbnailHint known=requested.isEmpty()?thumbnailHint(scope,safe,folder,page,requested):null;
        final String version=known==null?requested:known.revision();
        final String key=cacheId(scope+":"+safe+":"+version);
        final String oldKey=cacheId(scope+":"+safe+(version.isEmpty()?"":":"+version));
        InputStream result=FgProviderThumbnailStore.open(app,key,oldKey,!version.isEmpty(),destination->{
            ThumbnailHint hint=known!=null?known:thumbnailHint(scope,safe,folder,page,version);
            if(hint.url.isEmpty())throw new FgProviderThumbnailStore.Rejected("No server thumbnail");
            fetchThumbnail(scope,safe,version,hint.url,destination);
            requireScope(scope);
        });
        try{requireScope(scope);return result;}
        catch(Exception changed){result.close();throw changed;}
    }

    /** Fetch a complete server representation into a private staging file. */
    private void fetchThumbnail(String scope,String safe,String revision,String thumb,File destination)throws Exception{
        URL url=new URL(thumb);
        if(!"https".equalsIgnoreCase(url.getProtocol()))
            throw new IOException("Insecure thumbnail URL");
        // Refresh expired signed thumbnails once, without fetching originals.
        boolean refreshedSignedUrl=false;
        // TeraBox may redirect thumbnails to a signed CDN.
        for(int hop=0;hop<6;hop++){
            FgProviderRateGate.admit(app);
            HttpURLConnection request=FgDownloadNetwork.open(app,url);
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(7000);
            request.setReadTimeout(12000);
            request.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36");
            request.setRequestProperty("Referer","https://www.terabox.com/");
            request.setRequestProperty("Accept-Encoding","identity");
            String host=url.getHost().toLowerCase(Locale.ROOT);
            if(host.equals("terabox.com")||host.endsWith(".terabox.com")||
               host.equals("dubox.com")||host.endsWith(".dubox.com")||
                   host.equals("freeterabox.com")||host.endsWith(".freeterabox.com"))
                request.setRequestProperty("Cookie",cookie());
            try{
                int response=request.getResponseCode();
                if((response==401||response==403||response==404)&&!refreshedSignedUrl){
                    refreshedSignedUrl=true;
                    try{
                        ThumbnailHint current=freshThumbnail(scope,safe,revision);
                        String fresh=current.url;
                        if(fresh.startsWith("https://")&&!fresh.equals(url.toString())){
                            url=new URL(fresh);
                            continue;
                        }
                    }catch(FgProviderRateGate.RateLimitedException throttle){throw throttle;}
                    catch(InterruptedIOException interrupted){throw interrupted;}
                    catch(Exception staleMetadata){requireScope(scope);throw staleMetadata;}
                }
                if(response>=300&&response<400){
                    String redirect=request.getHeaderField("Location");
                    if(redirect==null||redirect.isEmpty())throw new IOException("Thumbnail redirect missing");
                    url=new URL(url,redirect);
                    if(!"https".equalsIgnoreCase(url.getProtocol()))
                        throw new IOException("Insecure thumbnail redirect");
                    continue;
                }
                if(response==429)throw FgProviderRateGate.throttle(app,request.getHeaderField("Retry-After"));
                if(response!=200)throw new IOException("Incomplete thumbnail HTTP "+response);
                long length=request.getContentLengthLong(),total=0;
                FgProviderThumbnailStore.requireRepresentation(request.getContentType(),length);
                try(InputStream in=request.getInputStream();
                    FileOutputStream out=new FileOutputStream(destination)){
                    byte[] buffer=new byte[16384];int n;
                    while((n=in.read(buffer))!=-1){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Thumbnail cancelled");
                        if(n==0)continue;
                        total+=n;
                        FgProviderThumbnailStore.requireLength(total);
                        if(length>=0&&total>length)throw new IOException("Server thumbnail length exceeded");
                        out.write(buffer,0,n);
                    }
                    if(total<=0||length>=0&&total!=length)throw new IOException("Incomplete server thumbnail");
                    out.getFD().sync();
                }
                requireScope(scope);
                return;
            }finally{request.disconnect();}
        }
        throw new IOException("Too many thumbnail redirects");
    }
    public void save(String path,OutputStream output) throws Exception{
        try(InputStream input=open(path)){
            byte[] bytes=new byte[128*1024];int n;
            while((n=input.read(bytes))>=0)output.write(bytes,0,n);
        }
    }
    /**
     * Only provider metadata determines a missing TeraBox preview. A provider
     * placeholder returned as a valid image is NOT automatically diagnosed as
     * restricted; the owner can flag those through Rounder's file actions.
     * An absent HTTPS thumbnail is an observable, accurate condition.
     */
    public static boolean previewUnavailable(JSONObject source){
        if(source==null||source.optInt("isdir",0)!=0||
           !image(source.optString("server_filename","")))return false;
        JSONObject urls=source.optJSONObject("thumbs");
        if(urls==null)return true;
        for(String key:new String[]{"url1","url2","url3"}){
            String value=urls.optString(key,"");
            if(value.startsWith("https://"))return false;
        }
        return true;
    }
    public static JSONObject mapEntry(JSONObject source) throws Exception{
        String name=source.optString("server_filename","");
        String path=source.optString("path","");
        if(name.isEmpty()||path.isEmpty())throw new IOException("Cloud item missing name/path");
        long type=FgCloudRevision.number(source,"isdir",-1);
        if(type!=0&&type!=1)throw new IOException("Cloud entry type unavailable");
        boolean folder=type==1;
        long size=FgCloudRevision.number(source,"size",-1);
        long modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(source,"server_mtime",0));
        return new JSONObject().put("id",path).put("path",path)
            .put("name",name).put("title",name).put("folder",folder)
            .put("size",size).put("modified",modified)
            .put("mime",folder?"vnd.android.document/directory":typeFor(name))
            .put("uri","fgterabox://file/"+Uri.encode(path))
            .put("terabox",true)
            .put("previewUnavailable",!folder&&previewUnavailable(source));
    }
}
