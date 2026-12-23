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
    private final String accountSlot;
    private final String fixedScope;
    private final FgCloudReaderAuthority.Slot readerLease;
    private static final String DEFAULT_PREFS="fg_terabox_secure";
    private static final Object SLOT_CHANGES=new Object();
    private static final String ACCOUNTS_PREFS="fg_terabox_account_slots";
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
        accountSlot=slot;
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
    /** Only opaque account IDs and owner labels are stored in the account directory.
     * Each independent credential remains encrypted inside its own private slot.
     */
    public static java.util.List<Account> accounts(Context context){
        Context app=context.getApplicationContext();
        if(FgCloudReaderAuthority.separated(app))return FgCloudReaderAuthority.accounts(app);
        java.util.List<Account> result=new java.util.ArrayList<>();
        FgTeraboxClient primary=new FgTeraboxClient(app);
        if(primary.configured()&&validScope(primary.metadataScope()))
            result.add(new Account(primary.metadataScope(),"Primary",true));
        java.util.Map<String,?> slots=app.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).getAll();
        java.util.ArrayList<String> ids=new java.util.ArrayList<>(slots.keySet());
        java.util.Collections.sort(ids);
        for(String id:ids)if(validScope(id)&&slots.get(id) instanceof String){
            FgTeraboxClient candidate=new FgTeraboxClient(app,id);
            if(candidate.configured()&&id.equals(candidate.metadataScope()))
                result.add(new Account(id,(String)slots.get(id),false));
        }
        return result;
    }
    /** Settings and admission must distinguish a genuinely new installation
     * from a directory whose incomplete rows the legacy listing omits.
     * This is a local shape check; no decryption, repair or provider call. */
    public static java.util.List<Account> checkedAccounts(Context context)throws IOException{
        Context app=context.getApplicationContext();
        if(FgCloudReaderAuthority.separated(app))throw new IOException("Account controls unavailable in the reader");
        synchronized(SLOT_CHANGES){
            java.util.List<Account> result=accounts(app);
            SharedPreferences primary=app.getSharedPreferences(DEFAULT_PREFS,Context.MODE_PRIVATE);
            boolean retained=primary.contains("preview_scope")||primary.contains("ndus")||
                primary.contains("iv")||primary.contains("account_subject");
            Map<String,?> names=app.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).getAll();
            if(names.size()+(retained?1:0)!=result.size())
                throw new IOException("A saved account is incomplete");
            java.util.HashSet<String> seen=new java.util.HashSet<>();
            for(Account account:result){
                if(!seen.add(account.scope)||account.label.trim().isEmpty()||account.label.length()>60)
                    throw new IOException("A saved account is ambiguous");
                SharedPreferences slot=account.primary?primary:
                    app.getSharedPreferences(DEFAULT_PREFS+"_"+account.scope,Context.MODE_PRIVATE);
                if(!account.scope.equals(slot.getString("preview_scope",""))||
                    slot.getString("ndus","").length()<16||slot.getString("iv","").isEmpty())
                    throw new IOException("A saved account is incomplete");
            }
            return result;
        }
    }
    /** Positive account evidence only. A damaged neighbor is not evidence
     * that a different, unambiguous account was disconnected. Never use
     * this partial set to update account ownership or publication policy. */
    public static java.util.List<Account> independentlyReadableAccounts(Context context){
        Context app=context.getApplicationContext();
        if(FgCloudReaderAuthority.separated(app))return java.util.Collections.emptyList();
        synchronized(SLOT_CHANGES){
            Map<String,?> names=app.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).getAll();
            Object raw=app.getSharedPreferences(DEFAULT_PREFS,Context.MODE_PRIVATE).getAll().get("preview_scope");
            String primary=raw instanceof String?(String)raw:null;
            java.util.List<Account> result=new java.util.ArrayList<>();
            if(validScope(primary)&&!names.containsKey(primary)&&mainReaderSlot(app,primary)!=null)
                result.add(new Account(primary,"Primary",true));
            java.util.List<String> ids=new java.util.ArrayList<>(names.keySet());
            java.util.Collections.sort(ids);
            for(String scope:ids){
                Object label=names.get(scope);
                if(!validScope(scope)||scope.equals(primary)||!(label instanceof String))continue;
                String name=((String)label).trim();
                if(!name.isEmpty()&&((String)label).length()<=60&&mainReaderSlot(app,scope)!=null)
                    result.add(new Account(scope,(String)label,false));
            }
            return result;
        }
    }
    public static java.util.Set<String> independentlyReadableScopes(Context context){
        java.util.Set<String> scopes=new java.util.HashSet<>();
        for(Account account:independentlyReadableAccounts(context))scopes.add(account.scope);
        return scopes;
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
                SharedPreferences primary=context.getSharedPreferences(DEFAULT_PREFS,Context.MODE_PRIVATE);
                // A malformed primary value cannot select a named slot or prevent
                // opening a separately proven named scope.
                String slot=scope.equals(primary.getAll().get("preview_scope"))?null:scope;
                client=new FgTeraboxClient(context,slot,scope);
            }
            if(client.accountSlot!=null&&!context.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).contains(scope))
                throw new IOException("Cloud account is no longer authorized");
            client.requireScope(scope);
            scopedClients.put(scope,client);
            return client;
        }
    }
    /** Local, non-network revocation check for active publication workers. */
    public static boolean scopeActive(Context context,String scope){
        if(!validScope(scope))return false;
        if(FgCloudReaderAuthority.separated(context))return FgCloudReaderAuthority.current(context,scope,null);
        SharedPreferences current=context.getSharedPreferences(DEFAULT_PREFS,Context.MODE_PRIVATE);
        if(!scope.equals(current.getString("preview_scope",""))){
            if(!context.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).contains(scope))return false;
            current=context.getSharedPreferences(DEFAULT_PREFS+"_"+scope,Context.MODE_PRIVATE);
        }
        return scope.equals(current.getString("preview_scope",""))&&current.contains("ndus")&&current.contains("iv");
    }
    /** Main-process encrypted slot snapshot. The Binder bridge checks the
     * caller UID before deriving either a lease or its validity at use. */
    static FgCloudReaderAuthority.Slot mainReaderSlot(Context context,String scope){
        if(!validScope(scope)||FgCloudReaderAuthority.separated(context))return null;
        synchronized(SLOT_CHANGES){
            Map<String,?> entry=context.getSharedPreferences(DEFAULT_PREFS,Context.MODE_PRIVATE).getAll();
            boolean primary=scope.equals(entry.get("preview_scope"));
            boolean named=context.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).getAll().get(scope) instanceof String;
            if(primary&&named||!primary&&!named)return null;
            if(!primary){
                entry=context.getSharedPreferences(DEFAULT_PREFS+"_"+scope,Context.MODE_PRIVATE).getAll();
            }
            if(!scope.equals(entry.get("preview_scope"))||!(entry.get("ndus") instanceof String sealed)||
                !(entry.get("iv") instanceof String iv))return null;
            try{return new FgCloudReaderAuthority.Slot(scope,sealed,iv,primary);}
            catch(IllegalArgumentException unreadable){return null;}
        }
    }
    private boolean accountDirectoryContains(String scope){
        // A temporary enrollment client verifies credentials before the slot
        // is published. Scoped clients must remain in the authorized directory.
        return fixedScope==null||accountSlot==null||
            app.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).getAll().get(scope) instanceof String;
    }
    public void requireScope(String scope)throws IOException{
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
        Map<String,?> snapshot=prefs.getAll();
        if(!validScope(scope)||!scope.equals(snapshot.get("preview_scope"))||
            !(snapshot.get("ndus") instanceof String)||!(snapshot.get("iv") instanceof String)||
            (fixedScope!=null&&!fixedScope.equals(scope))||!accountDirectoryContains(scope))
            throw new IOException("Cloud account changed or disconnected");
    }
    // Remember only an opaque, encrypted subject authenticated by the current
    // provider. Old installs without proof can enroll while still signed in.
    // Failure to obtain a subject must not break an otherwise valid read.
    public void retainAccountIdentity(String scope){
        if(readerLease!=null||FgCloudReaderAuthority.separated(app))return;
        try{
            requireScope(scope);
            long now=System.currentTimeMillis();
            synchronized(this){
                if(prefs.contains("account_subject")||prefs.getLong("subject_retry_at",0)>now)return;
                prefs.edit().putLong("subject_retry_at",now+24L*60*60*1000).apply();
            }
            String current=cookie();
            String subject=loginSubject(current);
            if(subject==null)return;
            String sealed=sealSubject(scope,subject);
            synchronized(SLOT_CHANGES){
                requireScope(scope);
                if(cookie().equals(current)&&!prefs.contains("account_subject"))
                    prefs.edit().putString("account_subject",sealed).remove("subject_retry_at").commit();
            }
        }catch(Exception unavailable){
            // Browsing is independent of permission to rotate an upload identity.
        }
    }
    private String loginSubject(String credential)throws Exception{
        return observeLogin(credential).subject();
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
        cipher.init(Cipher.ENCRYPT_MODE,key());
        cipher.updateAAD(subjectBinding(scope));
        byte[] ciphertext=cipher.doFinal(subject.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+":"+
            Base64.encodeToString(ciphertext,Base64.NO_WRAP);
    }
    private String readSubject(String scope)throws Exception{
        String encoded=prefs.getString("account_subject",null);
        if(encoded==null)return null;
        String[] parts=encoded.split(":",2);
        if(parts.length!=2)throw new IOException("Account verification unavailable");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,
            Base64.decode(parts[0],Base64.NO_WRAP)));
        cipher.updateAAD(subjectBinding(scope));
        String value=new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
        if(!value.matches("[0-9a-f]{64}"))throw new IOException("Account verification unavailable");
        return value;
    }
    public static final class AccountUnproved extends IOException{
        AccountUnproved(){super("The same TeraBox account could not be established");}
    }
    /** An in-memory grant for a single verified change, bound to the exact
     * account and pre-change credential. No account is added or selected. */
    public final class VerifiedRenewal{
        private final String scope,previous,replacement,priorSubject,subject;
        private final FgProviderAccountProof.Observation browsing,previousObservation;
        private VerifiedRenewal(String scope,String previous,String replacement,String priorSubject,String subject,
                                FgProviderAccountProof.Observation browsing,FgProviderAccountProof.Observation previousObservation){
            this.scope=scope;this.previous=previous;this.replacement=replacement;this.priorSubject=priorSubject;
            this.subject=subject;this.browsing=browsing;this.previousObservation=previousObservation;
        }
        public boolean changesCredential(){return !previous.equals(replacement);}
        @FunctionalInterface public interface SavedPublisherCredential {
            void run(String token)throws Exception;
        }
        /** In-process binding of an explicitly requested upload to the same
         * already verified browser session. This does not enroll a new account,
         * change the session, or make it available to a reader-only grant. */
        public void verifySavedPublisher(SavedPublisherCredential action)throws Exception{
            if(changesCredential()||readerLease!=null||fixedScope==null)throw new AccountUnproved();
            requireScope(scope);
            if(!previous.equals(cookie()))throw new AccountUnproved();
            action.run(previous.substring(5));
            requireScope(scope);
            if(!previous.equals(cookie()))throw new AccountUnproved();
        }
        /** Commit under the same browser identity fence after the caller
         * has checked its publication policy and independently authenticated. */
        public void retainSavedPublisher(SavedPublisherCredential action)throws Exception{
            synchronized(SLOT_CHANGES){
                if(changesCredential()||readerLease!=null||fixedScope==null||
                    Thread.currentThread().isInterrupted())throw new AccountUnproved();
                requireScope(scope);
                if(!previous.equals(cookie())||!java.util.Objects.equals(priorSubject,readSubject(scope)))
                    throw new AccountUnproved();
                action.run(previous.substring(5));
            }
        }
        public void requirePublisher(JSONObject authenticatedLogin)throws Exception{
            FgProviderAccountProof.Observation publisher=FgProviderAccountProof.observe(authenticatedLogin);
            if((previousObservation!=null&&previousObservation.contradicts(publisher))||
                (!previous.equals(replacement)&&!browsing.sameAccount(publisher)))
                throw new AccountUnproved();
        }
        public void install()throws Exception{
            synchronized(SLOT_CHANGES){
                requireScope(scope);
                if(!previous.equals(cookie())||!java.util.Objects.equals(priorSubject,readSubject(scope)))throw new AccountUnproved();
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Reconnect cancelled");
                SharedPreferences.Editor change=prefs.edit();
                if(subject!=null)change.putString("account_subject",sealSubject(scope,subject)).remove("subject_retry_at");
                if(!previous.equals(replacement)){
                    Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.ENCRYPT_MODE,key());
                    byte[] sealed=cipher.doFinal(replacement.substring(5).getBytes(StandardCharsets.UTF_8));
                    change.putString("ndus",Base64.encodeToString(sealed,Base64.NO_WRAP))
                        .putString("iv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP));
                }
                if(!change.commit())throw new IOException("Could not save renewed access");
                fgWriteJsToken="";fgWriteJsTokenTime=0L;
                synchronized(hotPages){hotPages.evictAll();}
                linkCache.clear();thumbUrls.clear();
                requireScope(scope);
                if(!replacement.equals(cookie()))throw new IOException("Could not verify renewed access");
                FgSavedBrowseAccess.renewed(scope);
            }
        }
    }
    public boolean sameAuthorizedSession(String scope,String token)throws Exception{
        requireScope(scope);
        boolean matches=token!=null&&cookie().equals("ndus="+token);
        requireScope(scope);
        return matches;
    }
    /** Verify before either vault is changed. Missing proof is never replaced
     * by trusting a matching display name, path or number of accounts. */
    public VerifiedRenewal prepareRenewal(String scope,String token)throws Exception{
        requireScope(scope);
        if(readerLease!=null||fixedScope==null||!scope.equals(fixedScope)||(token!=null&&(token.length()<12||
           token.length()>4096||token.matches("(?s).*[;\\s].*"))))throw new IOException("Invalid access");
        String current=cookie(),next=token==null?current:"ndus="+token;
        String stored=readSubject(scope);
        boolean exact=current.equals(next);
        FgProviderAccountProof.Observation browsing=null,previousObservation=null;
        String nextSubject=stored;
        if(!exact){
            browsing=observeLogin(next);
            if(!browsing.includes(stored)){
                // An older proof may contain a formerly returned field. The
                // only replacement bridge is an authenticated observation
                // under the still-valid previous credential, bound to the
                // complete prior proof. An expired unproved account stays held.
                try{previousObservation=observeLogin(current);}
                catch(MetadataFailure expired){
                    if(expired.sessionExpired)throw new AccountUnproved();
                    throw expired;
                }
                if(stored!=null&&!previousObservation.includes(stored)||
                    !previousObservation.sameAccount(browsing))throw new AccountUnproved();
                // Freeze the strongest known same-namespace observation, not
                // a display name, file id or a slot count.
                nextSubject=browsing.subject();
            }
        }
        // Verify the ordinary first page with the actual browser parameters.
        // A successful one-row probe used to send the owner back to a
        // directory request which had never been checked.
        JSONArray root=directoryRows("/",1,next);
        if(exact&&stored==null){
            // Legacy accounts may still browse when login identity fields
            // are unavailable. This never authorizes a credential change.
            try{
                browsing=observeLogin(current);
                nextSubject=browsing.subject();
            }catch(Exception unavailable){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Reconnect cancelled");
            }
        }
        requireScope(scope);
        if(!current.equals(cookie())||!java.util.Objects.equals(stored,readSubject(scope)))throw new AccountUnproved();
        if(exact)rememberThumbnails(scope,root);
        return new VerifiedRenewal(scope,current,next,stored,nextSubject,browsing,previousObservation);
    }

    /** Compatibility entry point: only recheck the selected account. New
     * account enrollment remains a separate, explicit owner action. */
    @Deprecated
    public static synchronized Account reconnectForBrowsing(Context context,String expectedScope,
            String label,String token)throws Exception{
        FgTeraboxClient selected=forScope(context,expectedScope);
        if(!selected.sameAuthorizedSession(expectedScope,token))throw new AccountUnproved();
        selected.listPage("/",1);
        selected.requireScope(expectedScope);
        for(Account account:accounts(context))if(expectedScope.equals(account.scope))return account;
        throw new IOException("Account authorization changed");
    }
    public static synchronized Account addAccount(Context context,String label,String token)throws Exception{
        return registerAccount(context,label,token,null);
    }
    private static Account registerAccount(Context context,String label,String token,String expectedScope)throws Exception{
        String name=label==null?"":label.trim();
        if(name.isEmpty()||name.length()>60||name.contains("\\n")||name.contains("\\r"))
            throw new IllegalArgumentException("Account label must contain 1–60 characters");
        String id=java.util.UUID.randomUUID().toString();
        FgTeraboxClient candidate=new FgTeraboxClient(context,id);
        try{
            if(!candidate.setCookie(token))throw new IOException("Invalid cloud session");
            candidate.listPage("/",1);
            if(expectedScope!=null)forScope(context,expectedScope).requireScope(expectedScope);
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Sign in cancelled");
            if(!context.getSharedPreferences(ACCOUNTS_PREFS,Context.MODE_PRIVATE).edit().putString(id,name).commit())
                throw new IOException("Account directory could not be saved");
            return new Account(id,name,false);
        }catch(Exception error){
            try{candidate.disconnect();}catch(RuntimeException cleanup){error.addSuppressed(cleanup);}
            throw error;
        }
    }
    public static int pageSize(){return PAGE;}
    private SecretKey key() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey existing=(SecretKey)ks.getKey(KEY_ALIAS,null);
        if(existing!=null)return existing;
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return gen.generateKey();
    }
    public synchronized boolean setCookie(String userInput){
        if(userInput==null||fixedScope!=null||FgCloudReaderAuthority.separated(app))return false;
        String token=userInput.trim();
        java.util.regex.Matcher found=java.util.regex.Pattern
            .compile("(?:^|;\\s*)ndus=([^;]+)",java.util.regex.Pattern.CASE_INSENSITIVE)
            .matcher(token);
        if(found.find())token=found.group(1).trim();
        else if(token.contains(";")||token.contains("="))return false;
        if(token.length()<12||token.length()>8192||token.contains("\n")||
           token.contains("\r")||token.contains(" "))return false;
        try{
            // Same exact credential reconnect retains the established account namespace.
            try{if(configured()&&validScope(metadataScope())&&cookie().equals("ndus="+token))return true;}catch(Exception unreadable){/* Owner supplied a replacement credential. */}
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key());
            byte[] ciphertext=cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            fgWriteJsToken="";fgWriteJsTokenTime=0L;
            synchronized(hotPages){hotPages.evictAll();}
            linkCache.clear();thumbUrls.clear();
            synchronized(SLOT_CHANGES){
                return prefs.edit().remove("account_subject").remove("subject_retry_at")
                    .putString("preview_scope",accountSlot==null?java.util.UUID.randomUUID().toString():accountSlot)
                    .putString("ndus",Base64.encodeToString(ciphertext,Base64.NO_WRAP))
                    .putString("iv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP))
                    .commit();
            }
        }catch(Exception error){
            android.util.Log.w("FG_TERA","Keystore failed: "+error.getClass().getSimpleName());
            return false;
        }
    }
    public synchronized void disconnect(){
        if(fixedScope!=null||FgCloudReaderAuthority.separated(app))throw new IllegalStateException("Cannot mutate a scoped cloud client");
        fgWriteJsToken="";fgWriteJsTokenTime=0L;
        linkCache.clear();thumbUrls.clear();
        synchronized(hotPages){hotPages.evictAll();}
        synchronized(SLOT_CHANGES){
            if(!prefs.edit().remove("ndus").remove("iv").remove("preview_scope")
                    .remove("account_subject").remove("subject_retry_at").commit())
                throw new IllegalStateException("Cloud disconnect could not be durably retained");
        }
    }
    public boolean configured(){
        if(readerLease!=null)return FgCloudReaderAuthority.current(app,readerLease.scope,readerLease.permit);
        if(FgCloudReaderAuthority.separated(app))return scopeActive(app,metadataScope());
        return prefs.contains("ndus")&&prefs.contains("iv");
    }
    // Random UUID is rotated on reconnect and is NOT the ndus token.
    // Scoped private metadata pages can never leak between TeraBox accounts.
    public String metadataScope(){
        if(readerLease!=null)return readerLease.scope;
        if(FgCloudReaderAuthority.separated(app))try{return FgCloudReaderAuthority.primary(app);}
        catch(IOException unavailable){return "";}
        return prefs.getString("preview_scope","");
    }
    private String cookie() throws Exception{
        if(readerLease!=null){
            requireScope(readerLease.scope);
            String result=decodeCookie(readerLease.sealed,readerLease.iv);
            requireScope(readerLease.scope);
            return result;
        }
        if(FgCloudReaderAuthority.separated(app))return forScope(app,metadataScope()).cookie();
        Map<String,?> snapshot=prefs.getAll();
        if(fixedScope!=null){
            requireScope(fixedScope);
            if(!fixedScope.equals(snapshot.get("preview_scope")))throw new IOException("Cloud account changed or disconnected");
        }
        String ciphertext=(String)snapshot.get("ndus");
        String iv=(String)snapshot.get("iv");
        if(ciphertext==null||iv==null)throw new IOException("TeraBox account is not connected");
        String result=decodeCookie(ciphertext,iv);
        if(fixedScope!=null)requireScope(fixedScope);
        return result;
    }
    private String decodeCookie(String ciphertext,String iv)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,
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
        MetadataFailure(String operation,int code){
            super("TeraBox "+operation+" error code "+code+
                ((code==-6||code==-9||code==2)?" (session may have expired)":""));
            this.operation=operation;
            this.providerCode=code;
            this.sessionExpired=code==-6||code==-9||code==2;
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
        HttpURLConnection connection=(HttpURLConnection)new URL(url.build().toString()).openConnection();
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

    private volatile String fgWriteJsToken="";
    private volatile long fgWriteJsTokenTime=0L;
    private static final class ExpiredCloudJsToken extends IOException {
        ExpiredCloudJsToken(int status){super("Cloud write token expired: "+status);}
    }
    /** The token is obtained from the already authorized TeraBox account,
     * never stored on disk, shared with JavaScript or written to logs.
     */
    // Session-authenticated web bootstrap: the standard API endpoints remain
    // independent and existing cloud read/stream behavior stays untouched.
    private volatile String fgWriteBase=API;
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
    private String cloudWebToken(String base,String userAgent)throws Exception {
        URL url=new URL(base+"/");
        for(int hop=0;hop<4;hop++){
            if(!"https".equalsIgnoreCase(url.getProtocol())||
                !permittedWriteHost(url.getHost()))return "";
            HttpURLConnection web=(HttpURLConnection)url.openConnection();
            web.setInstanceFollowRedirects(false);
            web.setConnectTimeout(5500);
            web.setReadTimeout(10000);
            web.setRequestProperty("Cookie",cookie());
            web.setRequestProperty("Referer",base+"/");
            web.setRequestProperty("User-Agent",userAgent);
            web.setRequestProperty("Accept","text/html,application/xhtml+xml,*/*");
            web.setRequestProperty("Accept-Encoding","identity");
            try {
                int status=web.getResponseCode();
                if(status==301||status==302||status==303||
                   status==307||status==308){
                    String location=web.getHeaderField("Location");
                    if(location==null||location.length()>2048)return "";
                    URL follow=new URL(url,location);
                    if(!permittedWriteHost(follow.getHost())||
                       !"https".equalsIgnoreCase(follow.getProtocol()))return "";
                    url=follow;continue;
                }
                if(status!=200)return "";
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                try(InputStream in=web.getInputStream()){
                    byte[] buf=new byte[8192];int n;
                    while((n=in.read(buf))!=-1){
                        if(out.size()+n>5*1024*1024)return "";
                        out.write(buf,0,n);
                    }
                }
                String token=FgProviderWriteToken.extract(out.toString("UTF-8"),12);
                if(!token.isEmpty())fgWriteBase="https://"+url.getHost();
                return token;
            }finally{web.disconnect();}
        }
        return "";
    }
    private synchronized String currentCloudJsToken()throws Exception{
        if(!fgWriteJsToken.isEmpty()&&
           System.currentTimeMillis()-fgWriteJsTokenTime<10L*60*1000L)
            return fgWriteJsToken;
        // Never claim a write failed before checking authenticated endpoints.
        // Some regions redirect or forbid the web home while /api/list works.
        fgWriteJsToken="";
        fgWriteBase=API;
        for(String base:WRITE_BASES){
            for(String agent:WRITE_AGENTS){
                String candidate="";
                try{candidate=cloudWebToken(base,agent);}
                catch(IOException blocked){
                    android.util.Log.d("FG_TERA_WRITE",
                        "Cloud web bootstrap unavailable for "+base);
                }
                if(FgProviderWriteToken.valid(candidate,12)){
                    fgWriteJsToken=candidate;
                    fgWriteJsTokenTime=System.currentTimeMillis();
                    return candidate;
                }
            }
        }
        // No bogus static token: try an authenticated cookie-only write once
        // and let the actual provider status determine whether it is supported.
        fgWriteJsTokenTime=System.currentTimeMillis();
        return "";
    }
    /** Cookie and write token are paired; refresh once only on a rejection
     * that explicitly indicates an expired write token.
     */
    private JSONObject postCloud(String endpoint,Map<String,String> query,
                                 Map<String,String> fields)throws Exception{
        if(readerLease!=null||FgCloudReaderAuthority.separated(app))throw new IOException("Cloud file reader is read-only");
        try{return postCloudOnce(endpoint,query,fields);}
        catch(ExpiredCloudJsToken rejected){
            synchronized(this){fgWriteJsToken="";fgWriteJsTokenTime=0L;}
            try{return postCloudOnce(endpoint,query,fields);}
            catch(ExpiredCloudJsToken again){
                throw new IOException("TeraBox requires a valid write jsToken; authenticated web bootstrap unavailable");
            }
        }
    }
    private JSONObject postCloudOnce(String endpoint,Map<String,String> query,
                                    Map<String,String> fields)throws Exception{
        String token=currentCloudJsToken();
        Uri.Builder url=Uri.parse(fgWriteBase+endpoint).buildUpon()
            .appendQueryParameter("app_id","250528")
            .appendQueryParameter("web","1")
            .appendQueryParameter("channel","dubox")
            .appendQueryParameter("clienttype","0");
        if(!token.isEmpty())url.appendQueryParameter("jsToken",token);
        for(Map.Entry<String,String> arg:query.entrySet())
            url.appendQueryParameter(arg.getKey(),arg.getValue());
        HttpURLConnection conn=(HttpURLConnection)new URL(url.build().toString()).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8500);
        conn.setReadTimeout(45000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Cookie",cookie());
        conn.setRequestProperty("Referer",API+"/");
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
            conn.setFixedLengthStreamingMode(data.length);
            try(OutputStream out=conn.getOutputStream()){out.write(data);}
            int status=conn.getResponseCode();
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
                int error=response.optInt("errno",-1);
                if(error==4000023||error==450016)
                    throw new ExpiredCloudJsToken(error);
                if(error!=0)
                    throw new IOException("Cloud operation rejected: "+error);
                if(response.optJSONObject("info")!=null&&
                   response.getJSONObject("info").optInt("errno",0)!=0)
                    throw new IOException("Cloud operation reported nested failure");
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
        String from=safePath(source),dest=safePath(directory);
        String target=dest.equals("/")?"/"+name:dest+"/"+name;
        if(from.equals("/")||name==null||
            name.isBlank()||name.contains("/")||name.contains("\\")||
            name.equals(".")||name.equals("..")||
            from.equals(target))
            throw new IllegalArgumentException("Invalid move");
        String scope=metadataScope();
        if(!scope.isEmpty())requireScope(scope);
        if(expectedId>0)requireMovedIdentity(fileDetails(from),from,expectedSize,expectedId,expectedMd5);
        if(!scope.isEmpty())requireScope(scope);
        JSONArray files=new JSONArray();
        files.put(new JSONObject().put("path",from).put("dest",dest)
            .put("newname",name));
        if(!canProceed.getAsBoolean())throw new MoveNotStarted();
        try{manageCloudFile("move",files);}
        finally{invalidateCloudFolder(cloudParent(from));invalidateCloudFolder(dest);}
        JSONObject readBack=fileDetails(target);
        if(!target.equals(readBack.optString("path","")))
            throw new IOException("Move response unverified: destination path");
        long remoteSize=FgCloudRevision.number(readBack,"size",-1);
        if(expectedSize>=0&&remoteSize!=expectedSize)
            throw new IOException("Move response unverified: destination size");
        if(expectedId>0)requireMovedIdentity(readBack,target,expectedSize,expectedId,expectedMd5);
        if(!scope.isEmpty())requireScope(scope);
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
        selection.requireDetails(details);
        requireMovedIdentity(details,from,selection.size,selection.objectId,expectedMd5);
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
        if(page<1||page>100000)throw new IllegalArgumentException("Invalid folder page");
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
    public void checkSavedBrowseRoot(String scope)throws Exception{
        if(!scope.equals(fixedScope))throw new IOException("Saved browsing account changed");
        currentDirectoryRows(scope,"/",1);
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
        if(!scope.equals(fixedScope)||page<2||page>100000)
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
        if(page<1||page>100000)throw new IllegalArgumentException("Page out of range");
        Map<String,String> args=new LinkedHashMap<>();
        args.put("dir",safePath(path));args.put("page",Integer.toString(page));
        args.put("num",Integer.toString(PAGE));
        JSONObject response=api("/api/list",args,authorizedSession);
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
        return fileDetails(path,false);
    }
    /** Same scoped client and request as browsing. An explicit selection
     * cannot take the first row of an ambiguous single-target response. */
    public JSONObject selectedFileDetails(String path) throws Exception{
        return fileDetails(path,true);
    }
    private JSONObject fileDetails(String path,boolean selected) throws Exception{
        String safe=safePath(path);
        JSONArray names=new JSONArray();names.put(safe);
        Map<String,String> args=new LinkedHashMap<>();
        args.put("target",names.toString());args.put("dlink","1");
        args.put("origin","dlna");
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
        for(int page=1;page<=100000;page++){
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
        throw new IOException("Destination parent enumeration incomplete");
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
        for(int page=1;page<=64;page++){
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
        throw new IOException("Destination parent enumeration incomplete");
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
        path=safePath(path);
        if(revision!=null&&!path.equals(revision.path))throw new IOException("Cloud revision path mismatch");
        String scope=metadataScope();
        if(!scope.isEmpty())requireScope(scope);
        String key=linkKey(path,revision);
        Link cached=linkCache.get(key);
        long now=android.os.SystemClock.elapsedRealtime();
        if(!refresh&&cached!=null&&now-cached.timestamp<180000)return cached.url;
        JSONObject details=revision==null?fileDetails(path):selectedFileDetails(path);
        if(revision!=null)revision.requireDetails(details);
        String link=details.optString("dlink","");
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

    private InputStream originalStream(String path,long offset,long expectedLength,FgCloudRevision.Selection revision,
                                       boolean freshLink)throws Exception{
        String safe=safePath(path);
        String scope=metadataScope();
        for(int attempt=0;attempt<2;attempt++){
            if(!scope.isEmpty())requireScope(scope);
            // Each new media stream/seek revalidates the selected version;
            // it cannot inherit a link resolved for a newer same-sized path.
            URL url=new URL(liveLink(safe,revision,freshLink||revision!=null));
            for(int redirect=0;redirect<7;redirect++){
                if(!"https".equalsIgnoreCase(url.getProtocol()))
                    throw new IOException("Insecure TeraBox media redirect");
                FgProviderRateGate.admit(app);
                HttpURLConnection c=(HttpURLConnection)url.openConnection();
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
                        synchronized(linkCache){linkCache.remove(linkKey(safe,revision));}
                        c.disconnect();
                        break;
                    }
                    if(!(status==206&&offset>=0)&&!(status==200&&offset<=0))
                        throw new IOException("TeraBox original stream HTTP "+status);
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
        liveLink(revision.path,revision,true);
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
        @Override public synchronized void close(){
            closed=true;current=null;verifiedRoute=null;
            if(lease!=null)lease.close();
            lease=null;
        }
    }

    /** Explicit image recovery only. Require a checksum-bearing revision
     * and a fresh exact 206, with no reuse of the failed full-body route. */
    public byte[] readOriginalVerificationRange(FgCloudRevision.Selection selected,long offset,int requested)throws Exception{
        if(selected==null||selected.md5==null||selected.size<=0L||
           selected.size>FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES)
            throw new IllegalArgumentException("Expected a bounded selected image");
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
            boolean freshResponse=recovery||(scopedSelection&&attempt!=0);
            URL url=indexed==null?new URL(liveLink(safe,revision,freshResponse)):indexed.live(indexed.current==null);
            for(int redirect=0;redirect<7;redirect++){
                requireRangeAccess(signal);
                if(!"https".equalsIgnoreCase(url.getProtocol())||url.getUserInfo()!=null||url.getHost().isEmpty())
                    throw new IOException("Insecure TeraBox range redirect");
                if(!scope.isEmpty())requireScope(scope);
                if(indexed!=null)indexed.requireAccess();
                FgProviderRateGate.admit(app);
                requireRangeAccess(signal);
                if(indexed!=null)indexed.requireAccess();
                HttpURLConnection c=(HttpURLConnection)url.openConnection();
                if(indexed!=null){
                    String validator=indexed.lease.condition(indexed.origin(url));
                    if(validator!=null)c.setRequestProperty("If-Match",validator);
                }
                if(indexed!=null||freshResponse){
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
                        if(indexed==null){synchronized(linkCache){linkCache.remove(linkKey(safe,revision));}}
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
            HttpURLConnection request=(HttpURLConnection)url.openConnection();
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
