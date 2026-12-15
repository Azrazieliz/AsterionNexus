package com.openlocal.office.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** App-owned audio state. The private provider also synchronizes other app
 * processes; standalone Rounder retains an independent local preference. */
public final class FgApplicationAudio {
    private FgApplicationAudio(){}
    private static String authority(Context c){return c.getPackageName()+".audio-policy";}
    private static Uri uri(Context c){return Uri.parse("content://"+authority(c)+"/state");}
    private static SharedPreferences local(Context c){return c.getSharedPreferences("nexus_application_audio",0);}
    private static boolean shared(Context c){return c.getPackageManager().resolveContentProvider(authority(c),0)!=null;}
    public static boolean muted(Context c){
        if(!shared(c))return local(c).getBoolean("muted",false);
        Bundle result=c.getContentResolver().call(uri(c),"get",null,null);
        if(result==null||!result.containsKey("muted"))throw new IllegalStateException("Audio policy unavailable");
        return result.getBoolean("muted");
    }
    public static void setMuted(Context c,boolean value){
        if(!shared(c)){
            if(!local(c).edit().putBoolean("muted",value).commit())throw new IllegalStateException("Audio preference not saved");
            return;
        }
        Bundle request=new Bundle();request.putBoolean("muted",value);
        Bundle result=c.getContentResolver().call(uri(c),"set",null,request);
        if(result==null||!result.containsKey("muted")||result.getBoolean("muted")!=value)
            throw new IllegalStateException("Audio preference not saved");
    }
    /** A UI click requests the value shown by its label, never a later
     * toggle of a preference another player may already have changed.
     * Preference commit and provider IPC must not block playback controls. */
    public static void requestMuted(Context context,boolean target,Consumer<Boolean> completed){
        Context app=context.getApplicationContext();
        Handler main=new Handler(Looper.getMainLooper());
        new Thread(()->{
            try{
                setMuted(app,target);
                main.post(()->completed.accept(true));
            }catch(RuntimeException failure){
                main.post(()->completed.accept(false));
            }
        },"nexus-audio-preference").start();
    }
    public static float volume(boolean muted,boolean inline){return muted||inline?0f:1f;}
    /** Deliver changes on the main looper. Register before reading the initial
     * value so a concurrent preference update cannot be silently lost. */
    public static AutoCloseable observe(Context context,Consumer<Boolean> listener){
        Context c=context.getApplicationContext();
        Handler main=new Handler(Looper.getMainLooper());
        AtomicBoolean attached=new AtomicBoolean(true);
        Runnable changed=()->{
            if(!attached.get())return;
            boolean value;
            // Policy failure while playing is not permission to carry on
            // with sound, nor should it crash the main looper.
            try{value=muted(c);}
            catch(RuntimeException unavailable){value=true;}
            if(attached.get())listener.accept(value);
        };
        if(!shared(c)){
            SharedPreferences p=local(c);
            SharedPreferences.OnSharedPreferenceChangeListener observer=(prefs,key)->{
                if(key==null||"muted".equals(key))main.post(changed);
            };
            p.registerOnSharedPreferenceChangeListener(observer);
            try{listener.accept(p.getBoolean("muted",false));}
            catch(RuntimeException failure){
                attached.set(false);p.unregisterOnSharedPreferenceChangeListener(observer);throw failure;
            }
            return ()->{if(attached.getAndSet(false))p.unregisterOnSharedPreferenceChangeListener(observer);};
        }
        ContentObserver observer=new ContentObserver(main){
            @Override public void onChange(boolean selfChange){changed.run();}
        };
        c.getContentResolver().registerContentObserver(uri(c),false,observer);
        try{listener.accept(muted(c));}
        catch(RuntimeException failure){
            attached.set(false);c.getContentResolver().unregisterContentObserver(observer);throw failure;
        }
        return ()->{if(attached.getAndSet(false))c.getContentResolver().unregisterContentObserver(observer);};
    }
}
