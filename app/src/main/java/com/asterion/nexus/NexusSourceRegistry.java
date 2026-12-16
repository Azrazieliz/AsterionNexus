package com.asterion.nexus;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Explicit SAF source grants; no access to private folders of donor applications. */
public final class NexusSourceRegistry {
    private static final String PREFERENCES="nexus_sources_v1";
    private static final String KEY="persisted_roots";
    // Older versions could only admit the first 32 records. Never infer
    // authority for an unversioned tail from a historical preferences file.
    private static final int LEGACY_SOURCES=32;
    private static final Object LOCK=new Object();
    private static final String EPOCH="connection_epoch:";
    private static final String GRANT_TIME="grant_time:";
    private static final String LEGACY="legacy", REVOKED="revoked";
    private final Context app;
    public NexusSourceRegistry(Context context){app=context.getApplicationContext();}
    private SharedPreferences prefs(){return app.getSharedPreferences(PREFERENCES,Context.MODE_PRIVATE);}
    private Map<String,Long> granted(){
        Map<String,Long> active=new LinkedHashMap<>();
        for(UriPermission permission:app.getContentResolver().getPersistedUriPermissions()){
            if(permission.isReadPermission())active.put(permission.getUri().toString(),permission.getPersistedTime());
        }
        return active;
    }
    /** The root identity is stable; its current connection is independent.
     * An observed loss of a persisted Android grant cannot be undone by
     * restoring an old URI token or native research grant. */
    public Map<Uri,String> connections(){
        synchronized(LOCK){return connectionsLocked();}
    }
    private Map<Uri,String> connectionsLocked(){return connectionsLocked(granted());}
    static boolean liveGrant(String epoch,Long current,long recorded){
        return !REVOKED.equals(epoch)&&current!=null&&
            (recorded==Long.MIN_VALUE||recorded==current.longValue());
    }
    static boolean admitted(int index,String epoch,long recorded){
        return index<LEGACY_SOURCES||(!LEGACY.equals(epoch)&&!REVOKED.equals(epoch)&&epoch!=null&&
            !epoch.isBlank()&&recorded!=Long.MIN_VALUE);
    }
    private Map<Uri,String> connectionsLocked(Map<String,Long> active){
        LinkedHashMap<Uri,String> result=new LinkedHashMap<>();
        SharedPreferences p=prefs();
        SharedPreferences.Editor changes=p.edit();
        boolean changed=false;
        try{
            JSONArray saved=new JSONArray(p.getString(KEY,"[]"));
            for(int i=0;i<saved.length();i++){
                String entry=saved.optString(i,"");
                Uri uri=Uri.parse(entry);
                if(!"content".equals(uri.getScheme())||uri.getAuthority()==null)continue;
                String epoch=p.getString(EPOCH+entry,LEGACY);
                Long currentGrant=active.get(entry);
                long recordedGrant=p.getLong(GRANT_TIME+entry,Long.MIN_VALUE);
                if(!admitted(i,epoch,recordedGrant))continue;
                if(!liveGrant(epoch,currentGrant,recordedGrant)){
                    if(!REVOKED.equals(epoch)){
                        changes.putString(EPOCH+entry,REVOKED);changed=true;
                    }
                }else{
                    // Migrate existing active connections without imposing another owner approval.
                    if(recordedGrant==Long.MIN_VALUE){changes.putLong(GRANT_TIME+entry,currentGrant);changed=true;}
                    result.put(uri,epoch);
                }
            }
        }catch(org.json.JSONException malformed){
            throw new IllegalStateException("Retained Nexus source directory is unreadable",malformed);
        }
        if(changed&&!changes.commit())throw new IllegalStateException("Cannot retain observed source revocation");
        return result;
    }
    public List<Uri> roots(){return new ArrayList<>(connections().keySet());}
    static boolean sameConnection(String expected,String active){
        return expected!=null&&!expected.isEmpty()&&!REVOKED.equals(expected)&&expected.equals(active);
    }

    /** Called only after an explicit Android tree choice. Do not churn
     * persistedTime on an already-connected source or release a grant that
     * another Nexus workflow owned before this attempt. */
    public String connectReadOnly(Uri source){
        if(source==null||!"content".equals(source.getScheme())||source.getAuthority()==null||
            source.toString().length()>4096||!android.provider.DocumentsContract.isTreeUri(source)||
            android.provider.DocumentsContract.getTreeDocumentId(source).isBlank())
            throw new IllegalArgumentException("Invalid SAF folder");
        synchronized(LOCK){
            Map<String,Long> existing=granted();
            String current=connectionsLocked(existing).get(source);
            if(current!=null)return current;
            boolean newRead=!existing.containsKey(source.toString());
            if(newRead)app.getContentResolver().takePersistableUriPermission(source,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try{
                add(source);
                String epoch=connectionsLocked().get(source);
                if(epoch==null)throw new SecurityException("The selected read grant was not retained");
                return epoch;
            }catch(RuntimeException failure){
                if(newRead)try{
                    app.getContentResolver().releasePersistableUriPermission(source,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }catch(RuntimeException rollback){failure.addSuppressed(rollback);}
                throw failure;
            }
        }
    }

    /** The owner chose this same connected tree again in Android's write
     * picker. A successful take may change persistedTime; treat that as a
     * fresh connection instead of invalidating the newly approved grant or
     * letting old operations inherit the new authority. */
    public String enableOrganization(Uri source,String expectedEpoch){
        synchronized(LOCK){
            if(!sameConnection(expectedEpoch,connectionsLocked().get(source)))
                throw new SecurityException("The selected folder connection changed");
            app.getContentResolver().takePersistableUriPermission(source,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION|
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            add(source);
            String connection=connectionsLocked().get(source);
            for(UriPermission permission:app.getContentResolver().getPersistedUriPermissions()){
                if(connection!=null&&source.equals(permission.getUri())&&
                    permission.isReadPermission()&&permission.isWritePermission())return connection;
            }
            throw new SecurityException("Organization access was not granted");
        }
    }
    public void disconnect(Uri source,String expectedEpoch){
        synchronized(LOCK){
            if(!sameConnection(expectedEpoch,connectionsLocked().get(source)))
                throw new SecurityException("The selected folder connection changed");
            remove(source);
        }
    }
    public void add(Uri source){
        if(source==null||!"content".equals(source.getScheme())||
           source.getAuthority()==null)throw new IllegalArgumentException("Invalid SAF source URI");
        String id=source.toString();
        synchronized(LOCK){
            Map<String,Long> active=granted();
            Long grant=active.get(id);
            if(id.length()>4096||grant==null)
                throw new SecurityException("Persistent read grant required");
            Map<Uri,String> current=connectionsLocked(active);
            if(current.containsKey(source))return;
            // A new connection already has a current Android grant. Keep
            // those exact grants rather than silently truncating the directory.
            Set<String> sources=new LinkedHashSet<>();
            for(Uri existing:current.keySet())sources.add(existing.toString());
            sources.add(id);
            save(sources,prefs().edit().putString(EPOCH+id,UUID.randomUUID().toString()).putLong(GRANT_TIME+id,grant));
        }
    }
    public void remove(Uri source){
        if(source==null)return;
        synchronized(LOCK){
            LinkedHashSet<String> sources=new LinkedHashSet<>();
            for(Uri existing:connectionsLocked().keySet())if(!existing.equals(source))sources.add(existing.toString());
            save(sources,prefs().edit().putString(EPOCH+source.toString(),REVOKED));
            try{
                int flags=0;
                for(UriPermission permission:app.getContentResolver().getPersistedUriPermissions()){
                    if(!source.equals(permission.getUri()))continue;
                    if(permission.isReadPermission())flags|=android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION;
                    if(permission.isWritePermission())flags|=android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                }
                if(flags!=0)app.getContentResolver().releasePersistableUriPermission(source,flags);
            }catch(SecurityException ignored){}
        }
    }
    private void save(Set<String> values,SharedPreferences.Editor editor){
        JSONArray array=new JSONArray();
        for(String item:values)array.put(item);
        if(!editor.putString(KEY,array.toString()).commit())
            throw new IllegalStateException("Cannot persist owner-selected SAF sources");
    }
}
