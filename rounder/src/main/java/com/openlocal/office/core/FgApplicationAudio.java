package com.openlocal.office.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
    public static float volume(boolean muted,boolean inline){return muted||inline?0f:1f;}
    /** Deliver changes on the main looper. Register before reading the initial
     * value so a concurrent preference update cannot be silently lost. */
    public static AutoCloseable observe(Context context,Consumer<Boolean> listener){
        Context c=context.getApplicationContext();
        Handler main=new Handler(Looper.getMainLooper());
        if(!shared(c)){
            SharedPreferences p=local(c);
            SharedPreferences.OnSharedPreferenceChangeListener observer=(prefs,key)->{
                if("muted".equals(key))main.post(()->listener.accept(prefs.getBoolean("muted",false)));
            };
            p.registerOnSharedPreferenceChangeListener(observer);
            listener.accept(p.getBoolean("muted",false));
            return ()->p.unregisterOnSharedPreferenceChangeListener(observer);
        }
        ContentObserver observer=new ContentObserver(main){
            @Override public void onChange(boolean selfChange){listener.accept(muted(c));}
        };
        c.getContentResolver().registerContentObserver(uri(c),false,observer);
        try{listener.accept(muted(c));}
        catch(RuntimeException failure){c.getContentResolver().unregisterContentObserver(observer);throw failure;}
        return ()->c.getContentResolver().unregisterContentObserver(observer);
    }
}
