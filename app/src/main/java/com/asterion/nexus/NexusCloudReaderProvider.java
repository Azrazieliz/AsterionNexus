package com.asterion.nexus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import com.openlocal.office.core.FgCloudReaderAuthority;

/** Private same-UID connection back to the existing main-process account
 * store. Never a SAF document or grantable media endpoint. */
public final class NexusCloudReaderProvider extends ContentProvider {
    @Override public boolean onCreate(){return getContext()!=null;}
    @Override public Bundle call(String method,String account,Bundle request){
        return FgCloudReaderAuthority.answer(java.util.Objects.requireNonNull(getContext()),method,account,request);
    }
    @Override public String getType(Uri uri){return null;}
    @Override public Cursor query(Uri uri,String[] fields,String filter,String[] inputs,String order){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException("Private cloud access only");}
    @Override public int update(Uri uri,ContentValues values,String filter,String[] inputs){throw new UnsupportedOperationException("Private cloud access only");}
    @Override public int delete(Uri uri,String filter,String[] inputs){throw new UnsupportedOperationException("Private cloud access only");}
}
