package com.asterion.nexus;

import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;

/** Existing Android Open File grants are the only authority for direct-device
 * continuation. No filesystem enumeration and no copied original. */
public record NexusDeviceRevision(String identity,long size,long modified) {
    public static NexusDeviceRevision read(Context context,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||
            FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())||
            (context.getPackageName()+".library").equals(uri.getAuthority()))return null;
        try{
            if(!DocumentsContract.isDocumentUri(context,uri))return null;
            boolean retained=false;
            for(UriPermission permission:context.getContentResolver().getPersistedUriPermissions()){
                if(!permission.isReadPermission())continue;
                Uri grant=permission.getUri();
                if(grant.equals(uri)){retained=true;break;}
                if(grant.getAuthority()!=null&&grant.getAuthority().equals(uri.getAuthority())&&
                    DocumentsContract.isTreeUri(grant)&&DocumentsContract.isTreeUri(uri)&&
                    DocumentsContract.getTreeDocumentId(grant).equals(DocumentsContract.getTreeDocumentId(uri))){
                    retained=true;break;
                }
            }
            if(!retained)return null;
            try(Cursor c=context.getContentResolver().query(uri,
                new String[]{DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                null,null,null)){
                if(c==null||!c.moveToFirst()||c.isNull(0)||c.isNull(1))return null;
                long bytes=c.getLong(0),time=c.getLong(1);
                if(bytes<=0||time<=0)return null;
                return new NexusDeviceRevision("device-revision:"+NexusOriginalStore.sourceKey(
                    uri.toString()+"\n"+bytes+"\n"+time),bytes,time);
            }
        }catch(RuntimeException unavailable){return null;}
    }
}
