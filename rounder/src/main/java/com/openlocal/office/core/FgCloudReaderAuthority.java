package com.openlocal.office.core;

import android.app.Application;
import android.content.Context;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Same-app read lease for Nexus's isolated SAF reader. Android caches
 * MODE_PRIVATE preferences per process; neither a successful main-process
 * renewal nor revocation can rely on another process's preference cache. */
public final class FgCloudReaderAuthority {
    private static final String OPEN="open-scoped-reader-v1";
    private static final String CURRENT="check-scoped-reader-v1";
    private static final String ACCOUNTS="reader-accounts-v1";
    private static final String PRIMARY="reader-primary-v1";
    private static final String CHECK="verify-scoped-reader-v1";
    private static final String RETAINED="retained-preview-owner-v1";
    private static final java.util.concurrent.atomic.AtomicBoolean checking=new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.Executor checks=java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final String PERMIT="permit";
    private FgCloudReaderAuthority(){}

    static boolean separated(Context context){
        String identity=context.getPackageName();
        return identity.startsWith("com.asterion.nexus")&&(identity+":terabox").equals(Application.getProcessName());
    }
    static String authority(Context context){return context.getPackageName()+".cloud-reader";}

    // Nothing goes into a URI, Intent, cache file, worker argument or log.
    // Only the already Keystore-sealed slot is exchanged within this UID.
    static final class Slot {
        final String scope,sealed,iv,permit;
        final boolean primary;
        Slot(String scope,String sealed,String iv,boolean primary){
            if(!FgTeraboxClient.validScope(scope)||sealed==null||sealed.length()<16||sealed.length()>16_384||
                iv==null||iv.isEmpty()||iv.length()>64)throw new IllegalArgumentException("Invalid sealed reader slot");
            this.scope=scope;this.sealed=sealed;this.iv=iv;
            this.primary=primary;
            this.permit=witness(scope,sealed,iv,primary);
        }
        Bundle bundle(){
            Bundle value=new Bundle();
            value.putString("scope",scope);value.putString("sealed",sealed);value.putString("iv",iv);
            value.putBoolean("primary",primary);
            return value;
        }
    }
    static String witness(String scope,String sealed,String iv,boolean primary){
        try{
            byte[] digest=MessageDigest.getInstance("SHA-256")
                .digest(("asterion-cloud-reader-v1\n"+scope+"\n"+sealed+"\n"+iv+"\n"+primary).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder(64);
            for(byte b:digest){hex.append(Character.forDigit((b>>4)&15,16));hex.append(Character.forDigit(b&15,16));}
            return hex.toString();
        }catch(java.security.NoSuchAlgorithmException missing){throw new AssertionError(missing);}
    }

    private static Bundle request(Context context,String method,String scope,Bundle args)throws IOException{
        if(!separated(context))throw new IOException("Isolated cloud reader unavailable");
        // The SAF open may itself have originated in another app holding
        // a read URI. Its identity must not be forwarded to the private
        // app service, nor can that URI grant reach this authority directly.
        long identity=Binder.clearCallingIdentity();
        try{
            Bundle result=context.getContentResolver().call(authority(context),method,scope,args);
            if(result!=null)return result;
        }catch(RuntimeException refused){throw new IOException("Cloud access authority unavailable");}
        finally{Binder.restoreCallingIdentity(identity);}
        throw new IOException("Cloud access authority unavailable");
    }
    static Slot open(Context context,String scope)throws IOException{
        Bundle bundle=request(context,OPEN,scope,null);
        try{
            if(!scope.equals(bundle.getString("scope")))throw new IOException("Cloud account changed or disconnected");
            return new Slot(scope,bundle.getString("sealed"),bundle.getString("iv"),bundle.getBoolean("primary"));
        }catch(IllegalArgumentException ex){throw new IOException("Sealed cloud access unavailable");}
    }
    static boolean current(Context context,String scope,String permit){
        try{
            Bundle args=new Bundle();
            if(permit!=null)args.putString(PERMIT,permit);
            return request(context,CURRENT,scope,args).getBoolean("current",false);
        }catch(IOException unavailable){return false;}
    }
    /** Local retained previews do not require a credential lease. This
     * only exposes an exact current-owner yes/no to the same UID. */
    static boolean retainedScope(Context context,String scope){
        try{return request(context,RETAINED,scope,null).getBoolean("retained",false);}
        catch(IOException unavailable){return false;}
    }
    static List<FgTeraboxClient.Account> accounts(Context context){
        try{
            Bundle result=request(context,ACCOUNTS,null,null);
            ArrayList<String> scopes=result.getStringArrayList("scopes"),labels=result.getStringArrayList("labels");
            String primary=result.getString("primary");
            if(scopes==null||labels==null||scopes.size()!=labels.size())return List.of();
            ArrayList<FgTeraboxClient.Account> answers=new ArrayList<>(scopes.size());
            for(int i=0;i<scopes.size();i++){
                String scope=scopes.get(i),label=labels.get(i);
                if(!FgTeraboxClient.validScope(scope)||label==null||label.length()>60)return List.of();
                answers.add(new FgTeraboxClient.Account(scope,label,scope.equals(primary)));
            }
            return answers;
        }catch(IOException unavailable){return List.of();}
    }
    static void report(Context context,Slot observed){
        Bundle args=new Bundle();
        args.putString(PERMIT,observed.permit);
        try{request(context,CHECK,observed.scope,args);}
        catch(IOException unavailable){/* Next live read can retry. */}
    }
    static String primary(Context context)throws IOException{
        return request(context,PRIMARY,null,null).getString("primary","");
    }

    /** Called only by the non-exported, non-grantable main-process bridge.
     * A SAF file/folder grant is never a credential grant. */
    public static Bundle answer(Context context,String method,String scope,Bundle arguments){
        if(Binder.getCallingUid()!=Process.myUid()||!context.getPackageName().equals(Application.getProcessName()))
            throw new SecurityException("Private cloud access authority");
        if(PRIMARY.equals(method)||ACCOUNTS.equals(method)){
            if(scope!=null||arguments!=null&&!arguments.isEmpty())throw new IllegalArgumentException("Invalid cloud account request");
            Bundle reply=new Bundle();
            List<FgTeraboxClient.Account> accounts=FgTeraboxClient.accounts(context);
            for(FgTeraboxClient.Account account:accounts)if(account.primary){reply.putString("primary",account.scope);break;}
            if(ACCOUNTS.equals(method)){
                ArrayList<String> ids=new ArrayList<>(),labels=new ArrayList<>();
                for(FgTeraboxClient.Account account:accounts){ids.add(account.scope);labels.add(account.label);}
                reply.putStringArrayList("scopes",ids);reply.putStringArrayList("labels",labels);
            }
            return reply;
        }
        if(!FgTeraboxClient.validScope(scope))throw new IllegalArgumentException("Invalid cloud reader account");
        if(RETAINED.equals(method)){
            if(arguments!=null&&!arguments.isEmpty())throw new IllegalArgumentException("Invalid retained preview scope");
            FgPermanentStorage.Owner owner=FgPermanentStorage.current(context);
            Bundle reply=new Bundle();
            reply.putBoolean("retained",owner!=null&&scope.equals(owner.browser));
            return reply;
        }
        if(OPEN.equals(method)){
            if(arguments!=null&&!arguments.isEmpty())throw new IllegalArgumentException("Invalid cloud reader scope");
            Slot slot=FgTeraboxClient.mainReaderSlot(context,scope);
            return slot==null?new Bundle():slot.bundle();
        }
        if(CHECK.equals(method)){
            // Expiry is decided in the main process. Never probe on a Binder
            // thread or interpret an old read failure against a newer lease.
            String permit=arguments==null?null:arguments.getString(PERMIT);
            if(permit==null||!permit.matches("[0-9a-f]{64}")||arguments.size()!=1)
                throw new IllegalArgumentException("Invalid reader observation");
            if(checking.compareAndSet(false,true))checks.execute(()->{
                try{
                    FgPermanentStorage.Owner owner=FgPermanentStorage.checked(context);
                    Slot slot=FgTeraboxClient.mainReaderSlot(context,scope);
                    if(owner!=null&&slot!=null&&permit.equals(slot.permit))
                        FgTeraboxClient.forScope(context,scope).confirmWriterRejection(owner.generation,false);
                }catch(Exception unavailable){/* Keep access until independent confirmation. */}
                finally{checking.set(false);}
            });
            return new Bundle();
        }
        if(CURRENT.equals(method)){
            String permit=arguments==null?null:arguments.getString(PERMIT);
            if(arguments!=null&&arguments.size()>(permit==null?0:1)||permit!=null&&!permit.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid cloud reader permit");
            Slot slot=FgTeraboxClient.mainReaderSlot(context,scope);
            Bundle reply=new Bundle();
            reply.putBoolean("current",slot!=null&&(permit==null||slot.permit.equals(permit)));
            return reply;
        }
        throw new IllegalArgumentException("Unknown cloud reader request");
    }
}
