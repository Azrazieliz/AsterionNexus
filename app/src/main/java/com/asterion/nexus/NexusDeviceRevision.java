package com.asterion.nexus;

import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;

/** Existing Android Open File grants are the only authority for direct-device
 * continuation. No filesystem enumeration and no copied original. */
public record NexusDeviceRevision(String identity,long size,long modified) {
    /** Observation is never itself a revision or a grant. A provider may
     * return either field independently, including a known zero-byte file. */
    record Observation(Long size,Long modified) {
        NexusDeviceRevision revision(Uri uri){
            if(size==null||size<=0||modified==null||modified<=0)return null;
            return new NexusDeviceRevision("device-revision:"+NexusOriginalStore.sourceKey(
                uri.toString()+"\n"+size+"\n"+modified),size,modified);
        }
    }

    public static NexusDeviceRevision read(Context context,Uri uri){
        return read(context,uri,null);
    }
    static NexusDeviceRevision read(Context context,Uri uri,CancellationSignal signal){
        Observation observation=observe(context,uri,signal);
        return observation==null?null:observation.revision(uri);
    }

    private static boolean covers(Uri grant,Uri uri){
        return grant.equals(uri) || (grant.getAuthority()!=null && grant.getAuthority().equals(uri.getAuthority()) &&
            DocumentsContract.isTreeUri(grant) && DocumentsContract.isTreeUri(uri) &&
            DocumentsContract.getTreeDocumentId(grant).equals(DocumentsContract.getTreeDocumentId(uri)));
    }

    /** A grant epoch for playback preferences, never an access capability.
     * Reconnecting the same folder is a new selection. Unknown time or
     * overlapping grants leave track choices local to this session. */
    record Grant(String digest,long since){}
    static Grant trackGrant(Context context,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||
            FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())||
            (context.getPackageName()+".library").equals(uri.getAuthority()))return null;
        try{
            Grant selected=null;
            for(UriPermission permission:context.getContentResolver().getPersistedUriPermissions()){
                Uri grant=permission.getUri();
                if(!permission.isReadPermission()||!covers(grant,uri))continue;
                if(selected!=null||permission.getPersistedTime()<=0)return null;
                selected=new Grant(NexusOriginalStore.sourceKey(grant.toString()),permission.getPersistedTime());
            }
            return selected;
        }catch(RuntimeException unavailable){return null;}
    }

    private static Long field(Cursor cursor,String name,long minimum){
        try{
            int column=cursor.getColumnIndex(name);
            if(column<0||cursor.isNull(column))return null;
            long value=cursor.getLong(column);
            return value>=minimum?value:null;
        }catch(NumberFormatException unsupported){return null;}
    }

    static Observation observe(Context context,Uri uri){
        return observe(context,uri,null);
    }
    private static Observation observe(Context context,Uri uri,CancellationSignal signal){
        if(signal!=null)signal.throwIfCanceled();
        if(uri==null||!"content".equals(uri.getScheme())||
            FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())||
            (context.getPackageName()+".library").equals(uri.getAuthority()))return null;
        try{
            if(!DocumentsContract.isDocumentUri(context,uri))return null;
            boolean retained=false;
            for(UriPermission permission:context.getContentResolver().getPersistedUriPermissions()){
                if(!permission.isReadPermission())continue;
                if(covers(permission.getUri(),uri)){retained=true;break;}
            }
            if(!retained)return null;
            if(signal!=null)signal.throwIfCanceled();
            try(Cursor c=context.getContentResolver().query(uri,
                new String[]{DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                null,null,null,signal)){
                if(signal!=null){
                    signal.throwIfCanceled();
                    if(c==null)throw new IllegalStateException("Document provider unavailable");
                }
                if(c==null||!c.moveToFirst())return null;
                return new Observation(field(c,DocumentsContract.Document.COLUMN_SIZE,0),
                    field(c,DocumentsContract.Document.COLUMN_LAST_MODIFIED,1));
            }
        }catch(RuntimeException unavailable){
            // A revoked grant is ineligible. A cancelled or broken provider
            // query cannot certify a complete, empty history instead.
            if(signal!=null){
                signal.throwIfCanceled();
                if(!(unavailable instanceof SecurityException))throw unavailable;
            }
            return null;
        }
    }
}
