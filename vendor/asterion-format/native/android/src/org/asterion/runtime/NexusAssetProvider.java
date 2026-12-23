package org.asterion.runtime;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import org.json.JSONObject;
import java.io.FileNotFoundException;
import java.util.List;

/** Host-package capability endpoint discovered by Nexus. Every operation uses
 * the actual Binder UID and current owner pin; payload caller text alone never
 * conveys authority. Output paths and native construction grants stay private. */
public final class NexusAssetProvider extends ContentProvider {
    @Override public boolean onCreate(){return true;}
    private NexusAssetReceiver receiver(){return NexusAssetReceiver.get(getContext());}
    private String outputId(Uri uri) throws Exception {
        List<String> segments=uri.getPathSegments();NexusAssetReceiver.require("content".equals(uri.getScheme())&&
            NexusAssetReceiver.outputAuthority(getContext()).equals(uri.getAuthority())&&segments.size()==2&&"output".equals(segments.get(0))&&
            segments.get(1).matches(NexusAssetReceiver.UUID)&&uri.getQuery()==null&&uri.getFragment()==null,"E_AUTHORITY");return segments.get(1);
    }
    @Override public Bundle call(String method,String argument,Bundle extras) {
        try {
            NexusAssetReceiver receiver=receiver();NexusAssetReceiver.Caller caller=receiver.authenticate(Binder.getCallingUid());
            NexusAssetReceiver.require(argument==null&&extras!=null&&extras.getInt("protocol_version",0)==1,"E_TYPE");
            long identity=Binder.clearCallingIdentity();JSONObject result;
            try {
                if("asterion.v1.capabilities".equals(method))result=receiver.capabilities(caller);
                else if("asterion.v1.invoke".equals(method))result=receiver.invoke(caller,extras.getString("action"),extras.getString("request_id"),extras.getString("payload_json"));
                else if("asterion.v1.status".equals(method))result=receiver.status(caller,extras.getString("request_id"));
                else if("asterion.v1.cancel".equals(method))result=receiver.cancel(caller,extras.getString("request_id"));
                else throw NexusAssetReceiver.failure("E_UNSUPPORTED");
            }finally{Binder.restoreCallingIdentity(identity);}
            String json=result.toString();NexusAssetReceiver.require(json.length()<=8192,"E_LIMIT");Bundle response=new Bundle();response.putString("result_json",json);return response;
        }catch(Exception error){
            Bundle response=new Bundle();String code=NexusAssetReceiver.errorCode(error);boolean denied="E_AUTHORITY".equals(code)||"E_PERMISSION".equals(code);
            // This protocol's admission errors are ordinary bounded replies;
            // they never reveal signer paths, private files or native requests.
            response.putString("result_json","{\"ok\":false,\"status\":\""+(denied?"permission_denied":"rejected")+"\",\"reason\":\""+
                (denied?"caller_denied":code)+"\"}");return response;
        }
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
        try {
            NexusAssetReceiver.require("r".equals(mode),"E_PERMISSION");NexusAssetReceiver receiver=receiver();
            NexusAssetReceiver.Caller caller=receiver.authenticate(Binder.getCallingUid());String id=outputId(uri);long identity=Binder.clearCallingIdentity();
            try{return receiver.openOutput(caller,id);}finally{Binder.restoreCallingIdentity(identity);}
        }catch(Exception error){throw new FileNotFoundException(NexusAssetReceiver.errorCode(error)+": unavailable read-only original result");}
    }
    @Override public String getType(Uri uri) {
        try {NexusAssetReceiver receiver=receiver();NexusAssetReceiver.Caller caller=receiver.authenticate(Binder.getCallingUid());String id=outputId(uri);
            long identity=Binder.clearCallingIdentity();try{receiver.output(caller,id);return "application/x-asterion";}finally{Binder.restoreCallingIdentity(identity);}}
        catch(Exception error){throw new SecurityException("Unavailable selected-original result");}
    }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) {
        try {
            NexusAssetReceiver.require(selection==null&&args==null&&sort==null,"E_TYPE");NexusAssetReceiver receiver=receiver();
            NexusAssetReceiver.Caller caller=receiver.authenticate(Binder.getCallingUid());String id=outputId(uri);long identity=Binder.clearCallingIdentity();JSONObject output;
            try{output=receiver.output(caller,id);}finally{Binder.restoreCallingIdentity(identity);}
            String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
            NexusAssetReceiver.require(columns.length<=3,"E_LIMIT");MatrixCursor result=new MatrixCursor(columns,1);Object[] row=new Object[columns.length];
            for(int i=0;i<columns.length;i++){
                if(OpenableColumns.DISPLAY_NAME.equals(columns[i]))row[i]="Asterion-"+id+".asterion";
                else if(OpenableColumns.SIZE.equals(columns[i]))row[i]=output.getLong("bytes");
                else if("mime_type".equals(columns[i]))row[i]="application/x-asterion";
                else throw NexusAssetReceiver.failure("E_TYPE");
            }result.addRow(row);return result;
        }catch(Exception error){throw new SecurityException("Unavailable selected-original result");}
    }
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException("Read-only result provider");}
    @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new UnsupportedOperationException("Read-only result provider");}
    @Override public int delete(Uri uri,String selection,String[] args){throw new UnsupportedOperationException("Read-only result provider");}
}
