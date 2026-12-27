package com.openlocal.office.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * One durable owner. The two UUIDs are foreign keys into existing catalogues and
 * outboxes, never two accounts. Installing this record changes the interpretation
 * of all of those references atomically, without touching any indexed row.
 * Legacy stores are read-only migration inputs. They are never consulted again
 * once the transaction commits. Only the main process can write the record.
 */
public final class FgPermanentStorage {
    private static final String DEFAULT_HOST="www.terabox.com";
    private static final String PRIMARY="fg_terabox_secure";
    private static final String LEGACY_KEY="nocturne-ndus-aes-gcm-v1";
    private static volatile Owner active;
    private static volatile boolean loaded;
    private static volatile PendingIdentity pending;
    private static volatile PublicationPolicy activePolicy;
    private static final class PublicationPolicy {
        final long epoch,wake;
        PublicationPolicy(long epoch,long wake)throws IOException{
            if(epoch<=0||(wake!=0&&wake!=epoch))throw new IOException("Invalid saved publication policy");
            this.epoch=epoch;this.wake=wake;
        }
    }

    // Keep an ambiguous installation closed to workers. The migration worker
    // can authenticate distinct legacy sessions outside the SQLite lock.
    static final class PendingIdentity extends IOException {
        final Owner base;
        final List<String> sessions;
        // Only a positively refused browser login AND root with a retained
        // owner commitment can offer the same-identity replacement form.
        volatile boolean browserExpired;
        PendingIdentity(Owner base,Set<String> sessions){
            super("Waiting for historical storage verification");
            this.base=base;
            this.sessions=List.copyOf(sessions);
        }
    }
    private static SQLiteDatabase database;
    private FgPermanentStorage(){}

    public static final class Owner {
        public final String browser,upload,host,generation;
        public final boolean paused,expired,recovery;
        final String sealed,iv,subject;
        final boolean named;
        private volatile String credential;
        Owner(String browser,String upload,String host,String generation,String sealed,String iv,
              String subject,boolean named,boolean paused,boolean expired,boolean recovery)throws IOException{
            if(!FgTeraboxClient.validScope(browser)||!FgTeraboxClient.validScope(upload)||
                !FgTeraboxClient.validScope(generation)||!validHost(host)||sealed==null||sealed.isEmpty()||
                iv==null||iv.isEmpty())throw new IOException("Incomplete filesystem identity");
            this.browser=browser;this.upload=upload;this.host=host;this.generation=generation;
            this.sealed=sealed;this.iv=iv;this.subject=subject;this.named=named;
            this.paused=paused;this.expired=expired;this.recovery=recovery;
        }
        public String token()throws Exception{
            String value=credential;
            if(value==null)synchronized(this){
                if(credential==null)credential=FgTeraboxClient.decodeCookie(sealed,iv).substring(5);
                value=credential;
            }
            return value;
        }
        Owner flags(String proof,boolean stopped,boolean rejected,boolean pending)throws IOException{
            Owner copy=new Owner(browser,upload,host,generation,sealed,iv,proof,named,stopped,rejected,pending);
            copy.credential=credential;
            return copy;
        }
    }
    private static boolean validHost(String host){
        return DEFAULT_HOST.equals(host)||"nephobox.com".equals(host);
    }
    private static void main(Context context)throws IOException{
        if(!context.getPackageName().equals(android.app.Application.getProcessName()))
            throw new IOException("Use the private filesystem authority");
    }
    private static SQLiteDatabase db(Context context){
        if(database==null){
            SQLiteDatabase opened=context.openOrCreateDatabase("nexus_filesystem.db",0,null);
            opened.execSQL("CREATE TABLE IF NOT EXISTS owner (id INTEGER PRIMARY KEY CHECK(id=1),"+
                "browser TEXT NOT NULL,upload TEXT NOT NULL,host TEXT NOT NULL,generation TEXT NOT NULL,"+
                "sealed TEXT NOT NULL,iv TEXT NOT NULL,subject TEXT,named INTEGER NOT NULL,"+
                "paused INTEGER NOT NULL,expired INTEGER NOT NULL,recovery INTEGER NOT NULL)");
            opened.execSQL("CREATE TABLE IF NOT EXISTS publication_policy (id INTEGER PRIMARY KEY CHECK(id=1),epoch INTEGER NOT NULL,wake INTEGER NOT NULL)");
            opened.execSQL("CREATE TABLE IF NOT EXISTS recovery_steps (generation TEXT NOT NULL,step TEXT NOT NULL,PRIMARY KEY(generation,step)) WITHOUT ROWID");
            database=opened;
        }
        return database;
    }
    private static Owner read(SQLiteDatabase db)throws IOException{
        try(Cursor row=db.rawQuery("SELECT browser,upload,host,generation,sealed,iv,subject,named,paused,expired,recovery FROM owner WHERE id=1",null)){
            if(!row.moveToFirst())return null;
            return new Owner(row.getString(0),row.getString(1),row.getString(2),row.getString(3),
                row.getString(4),row.getString(5),row.getString(6),row.getInt(7)!=0,row.getInt(8)!=0,
                row.getInt(9)!=0,row.getInt(10)!=0);
        }
    }
    private static void write(SQLiteDatabase db,Owner value){
        db.execSQL("INSERT OR REPLACE INTO owner VALUES(1,?,?,?,?,?,?,?,?,?,?,?)",new Object[]{
            value.browser,value.upload,value.host,value.generation,value.sealed,value.iv,value.subject,
            value.named?1:0,value.paused?1:0,value.expired?1:0,value.recovery?1:0});
    }
    private static void writePolicy(SQLiteDatabase db,PublicationPolicy policy){
        db.execSQL("INSERT OR REPLACE INTO publication_policy VALUES(1,?,?)",new Object[]{policy.epoch,policy.wake});
    }
    // Only the first migration reads the former donor's policy preferences.
    // An owner pause and its approval revocation now share one transaction.
    private static synchronized PublicationPolicy policy(Context context)throws IOException{
        main(context);
        if(activePolicy!=null)return activePolicy;
        SQLiteDatabase db=db(context);
        PublicationPolicy value=null;
        db.beginTransaction();
        try{
            try(Cursor row=db.rawQuery("SELECT epoch,wake FROM publication_policy WHERE id=1",null)){
                if(row.moveToFirst())value=new PublicationPolicy(row.getLong(0),row.getLong(1));
            }
            if(value==null){
                SharedPreferences old=context.getSharedPreferences("nocturne_ndus_cloud",0);
                long epoch=old.getLong("publication-epoch",1L),wake=old.getLong("confirmed-phone-wake",0L);
                value=new PublicationPolicy(epoch,wake==epoch?wake:0L);
                writePolicy(db,value);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        // Commit the row before exposing it as the process authority.
        activePolicy=value;return value;
    }
    public static long publicationEpoch(Context context)throws IOException{return policy(context).epoch;}
    public static synchronized long phoneWakeEpoch(Context context)throws IOException{
        Owner owner=checked(context);
        return owner!=null&&owner.paused?policy(context).wake:0L;
    }
    public static synchronized void requestPhoneWake(Context context,long epoch)throws IOException{
        Owner owner=checked(context);PublicationPolicy old=policy(context);
        if(owner==null||!owner.paused||epoch!=old.epoch)throw new IOException("Publication approval changed");
        if(old.wake==epoch)return;
        PublicationPolicy next=new PublicationPolicy(epoch,epoch);
        writePolicy(db(context),next);activePolicy=next;
    }
    public static Owner checked(Context context)throws IOException{
        if(loaded)return active;
        synchronized(FgPermanentStorage.class){
            if(loaded)return active;
            main(context);
            if(pending!=null)throw pending;
            try{
                SQLiteDatabase db=db(context);
                Owner owner=read(db);
                if(owner==null){
                    db.beginTransaction();
                    try{
                        owner=migrate(context);
                        if(owner!=null)write(db,owner);
                        db.setTransactionSuccessful();
                    }finally{db.endTransaction();}
                }
                active=owner;
                loaded=true;
                return owner;
            }catch(PendingIdentity conflict){pending=conflict;throw conflict;}
            catch(IOException error){throw error;}
            catch(Exception unavailable){throw new IOException("Saved filesystem temporarily unavailable",unavailable);}
        }
    }
    public static Owner restore(Context context,boolean online)throws Exception{
        try{return checked(context);}
        catch(PendingIdentity conflict){
            if(!online)throw conflict;
            return FgTeraboxClient.resolveLegacy(context,conflict);
        }
    }
    static synchronized Owner verified(Context context,PendingIdentity observed,String token,String proof)throws Exception{
        main(context);
        if(loaded)return active;
        require(pending==observed&&(observed.sessions.contains(token)||observed.browserExpired&&observed.base.subject!=null));
        Owner base=observed.base;
        String[] parts=FgTeraboxClient.sealCookie(token);
        Owner result=new Owner(base.browser,base.upload,base.host,base.generation,parts[0],parts[1],
            proof,base.named,base.paused,false,true);
        require(token.equals(result.token()));
        SQLiteDatabase db=db(context);
        db.beginTransaction();
        try{
            require(read(db)==null);
            write(db,result);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        active=result;
        loaded=true;
        pending=null;
        return result;
    }
    public static Owner current(Context context){
        try{return checked(context);}catch(IOException unavailable){return null;}
    }
    static synchronized Owner install(Context context,Owner previous,String scope,String token,String subject)throws Exception{
        main(context);
        Owner now=checked(context);
        if(previous==null?now!=null:now==null||!previous.generation.equals(now.generation)||
            !now.browser.equals(scope)||!Objects.equals(previous.subject,now.subject))
            throw new FgTeraboxClient.AccountUnproved();
        String[] parts=FgTeraboxClient.sealCookie(token);
        Owner replacement=new Owner(scope,now==null?scope:now.upload,now==null?DEFAULT_HOST:now.host,
            UUID.randomUUID().toString(),parts[0],parts[1],subject,now!=null&&now.named,
            now!=null&&now.paused,false,true);
        if(!token.equals(replacement.token()))throw new IOException("Session verification failed");
        SQLiteDatabase db=db(context);
        db.beginTransaction();
        try{
            write(db,replacement);
            db.execSQL("DELETE FROM recovery_steps");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        active=replacement;
        return replacement;
    }
    static synchronized void rememberSubject(Context context,Owner observed,String proof)throws IOException{
        Owner owner=checked(context);
        if(owner==null||!observed.generation.equals(owner.generation)||owner.subject!=null)return;
        persist(context,owner.flags(proof,owner.paused,owner.expired,owner.recovery));
    }
    static synchronized boolean status(Context context,String generation,boolean expired)throws IOException{
        Owner owner=checked(context);
        if(owner==null||!owner.generation.equals(generation))return false;
        if(owner.expired!=expired)persist(context,owner.flags(owner.subject,owner.paused,expired,!expired));
        return true;
    }
    private static Owner recoveryOwner(Context context,String generation,boolean paused)throws IOException{
        main(context);
        Owner owner=checked(context);
        if(owner==null||!owner.generation.equals(generation)||owner.paused!=paused||owner.expired||!owner.recovery)
            throw new IOException("Filesystem recovery scope changed");
        return owner;
    }
    private static void recoveryName(String step)throws IOException{
        if(step==null||!step.matches("[a-z][a-z-]{0,63}"))throw new IOException("Invalid recovery step");
    }
    /** A busy downstream queue cannot force all other queues to repeat
     * their recovery. These markers carry no new transfer authorization. */
    public static synchronized boolean recoveryStepDone(Context context,String generation,boolean paused,String step)throws IOException{
        recoveryOwner(context,generation,paused);recoveryName(step);
        try(Cursor row=db(context).rawQuery("SELECT 1 FROM recovery_steps WHERE generation=? AND step=?",new String[]{generation,step})){
            return row.moveToFirst();
        }
    }
    public static synchronized void recoveryStepCompleted(Context context,String generation,boolean paused,String step)throws IOException{
        recoveryOwner(context,generation,paused);recoveryName(step);
        db(context).execSQL("INSERT OR IGNORE INTO recovery_steps(generation,step) VALUES(?,?)",new Object[]{generation,step});
    }
    public static synchronized void recovered(Context context,String generation,boolean paused)throws IOException{
        Owner owner=recoveryOwner(context,generation,paused);
        Owner completed=owner.flags(owner.subject,owner.paused,false,false);
        SQLiteDatabase db=db(context);
        db.beginTransaction();
        try{
            write(db,completed);
            db.execSQL("DELETE FROM recovery_steps WHERE generation=?",new Object[]{generation});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        active=completed;
    }
    public static synchronized void pause(Context context,boolean paused)throws IOException{
        main(context);
        Owner owner=checked(context);
        if(owner==null)throw new IOException("Storage unavailable");
        if(owner.paused==paused)return;
        Owner update=owner.flags(owner.subject,paused,owner.expired,owner.recovery||!paused);
        PublicationPolicy previous=policy(context);
        PublicationPolicy next=new PublicationPolicy(paused?Math.incrementExact(previous.epoch):previous.epoch,0L);
        SQLiteDatabase db=db(context);
        db.beginTransaction();
        try{
            write(db,update);
            writePolicy(db,next);
            // Deliberate policy changes form a new recovery pass, not a
            // different account or a different credential generation.
            db.execSQL("DELETE FROM recovery_steps WHERE generation=?",new Object[]{owner.generation});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        activePolicy=next;
        active=update;
    }
    private static void persist(Context context,Owner value){
        write(db(context),value);
        active=value;
    }
    private static String legacy(String encoded)throws Exception{
        if(encoded==null)return null;
        String[] pair=encoded.split(":",2);
        if(pair.length!=2)throw new IOException("Incomplete saved session");
        KeyStore keys=KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        SecretKey key=(SecretKey)keys.getKey(LEGACY_KEY,null);
        if(key==null)throw new IOException("Saved session locked");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.decode(pair[0],Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(pair[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
    private static void require(boolean valid)throws IOException{
        if(!valid)throw new IOException("Historical filesystem ownership unresolved");
    }
    private static Owner migrate(Context context)throws Exception{
        SharedPreferences primary=context.getSharedPreferences(PRIMARY,0);
        SharedPreferences donor=context.getSharedPreferences("nocturne_ndus_cloud",0);
        SharedPreferences slots=context.getSharedPreferences("nexus_upload_account_vault",0);
        SharedPreferences binding=context.getSharedPreferences("nexus_cloud_binding",0);
        Map<String,?> names=context.getSharedPreferences("fg_terabox_account_slots",0).getAll();
        String selected=binding.getString("browser",null),linked=binding.getString("upload",null);
        String old=donor.getString("account_scope",null),global=donor.getString("ndus_cipher",null);
        String first=primary.getString("preview_scope",null);
        Set<String> browsers=new LinkedHashSet<>(names.keySet());
        if(first!=null)require(browsers.add(first));
        else require(!primary.contains("ndus")&&!primary.contains("iv")&&!primary.contains("account_subject"));
        Set<String> vault=new HashSet<>();
        for(String key:slots.getAll().keySet())vault.add(key.split(":",2)[0]);
        if(selected==null&&linked==null&&browsers.isEmpty()&&vault.isEmpty()&&old==null&&global==null)return null;
        require((selected==null)==(linked==null));
        if(selected==null){
            if(browsers.size()==1)selected=browsers.iterator().next();
            else if(browsers.isEmpty()&&vault.size()==1)selected=vault.iterator().next();
            else if(browsers.isEmpty()&&vault.isEmpty()&&global!=null)
                selected=old==null?UUID.randomUUID().toString():old;
            else if(old!=null){
                for(String browser:vault)if(old.equals(slots.getString(browser+":scope",null))){
                    require(selected==null&&browsers.contains(browser));
                    selected=browser;
                }
            }
        }
        require(FgTeraboxClient.validScope(selected));
        boolean named=names.containsKey(selected);
        SharedPreferences slot=named?context.getSharedPreferences(PRIMARY+"_"+selected,0):primary;
        String prefix=selected+":";
        String upload=slots.getString(prefix+"scope",null);
        if(vault.contains(selected))require(FgTeraboxClient.validScope(upload)&&slots.contains(prefix+"cipher"));
        if(upload==null)upload=linked!=null?linked:old!=null?old:selected;
        require(linked==null||linked.equals(upload));
        for(String browser:vault)if(!browser.equals(selected))
            require(!upload.equals(slots.getString(browser+":scope",null)));
        String host=slots.getString(prefix+"domain",donor.getString("domain",DEFAULT_HOST));
        String token=null,proof=null,sealed=null,iv=null;
        if(browsers.contains(selected)){
            require(selected.equals(slot.getString("preview_scope",null)));
            sealed=slot.getString("ndus",null);iv=slot.getString("iv",null);
            proof=slot.getString("account_subject",null);
            require(sealed!=null&&iv!=null);
            token=FgTeraboxClient.decodeCookie(sealed,iv).substring(5);
        }else require(browsers.isEmpty());
        String writer=legacy(slots.getString(prefix+"cipher",null));
        String staged=slots.getString(prefix+"renewal",null);
        String previous=null;
        if(staged!=null){
            require(token!=null&&upload.equals(slots.getString(prefix+"renewal_scope",null))&&
                host.equals(slots.getString(prefix+"renewal_host",null))&&
                Objects.equals(slots.getString(prefix+"previous",null),slots.getString(prefix+"cipher",null)));
            // The old two-vault protocol used the browser write as its commit point.
            if(token.equals(legacy(staged))){previous=writer;writer=token;}
        }
        if(token==null)token=writer;
        Set<String> sessions=new LinkedHashSet<>();
        if(token!=null)sessions.add(token);
        if(writer!=null)sessions.add(writer);
        if(old!=null&&!old.equals(upload))require(linked!=null&&writer!=null);
        else if(global!=null){
            String saved=legacy(global);
            if(token==null)token=saved;
            if(!saved.equals(previous))sessions.add(saved);
        }else if(old!=null&&writer==null)require(false);
        require(token!=null&&token.length()>=12);
        if(sealed==null){
            String[] parts=FgTeraboxClient.sealCookie(token);
            sealed=parts[0];iv=parts[1];
        }
        boolean paused=!donor.getBoolean("enabled",false)&&donor.getLong("publication-epoch",1)>1;
        Owner migrated=new Owner(selected,upload,host,UUID.randomUUID().toString(),sealed,iv,proof,named,paused,false,true);
        require(migrated.token().equals(token));
        if(sessions.size()>1)throw new PendingIdentity(migrated,sessions);
        return migrated;
    }
}
