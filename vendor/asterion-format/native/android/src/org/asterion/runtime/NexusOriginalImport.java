package org.asterion.runtime;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** Consumer of Nexus's existing signer-bound asterion.asset-action.v1
 * read grant. The authority is the installed Nexus provider and the owner-
 * configured signer pin, never a URL, filename or generated asset identity. */
final class NexusOriginalImport {
    private NexusOriginalImport() {}

    private static void require(boolean valid,String message) throws IOException {
        if(!valid)throw new IOException(message);
    }

    static String signer(Context context,String pkg) throws Exception {
        PackageManager manager=context.getPackageManager();
        PackageInfo info;
        Signature[] signatures;
        if(Build.VERSION.SDK_INT>=28){
            info=manager.getPackageInfo(pkg,PackageManager.GET_SIGNING_CERTIFICATES);
            signatures=info.signingInfo==null?null:info.signingInfo.getApkContentsSigners();
        }else{
            info=manager.getPackageInfo(pkg,PackageManager.GET_SIGNATURES);
            signatures=info.signatures;
        }
        require(signatures!=null&&signatures.length==1,"E_AUTHORITY: Nexus signing certificate");
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray());
        StringBuilder text=new StringBuilder(64);
        for(byte b:digest)text.append(String.format(Locale.ROOT,"%02x",b&255));
        return text.toString();
    }

    private static void live(long expiry) throws IOException {
        require(System.currentTimeMillis()<expiry,"E_AUTHORITY: Nexus original grant expired");
        require(!Thread.currentThread().isInterrupted(),"E_CANCELLED: Nexus original acquisition");
    }

    static String construct(NativePackage runtime,Context context,String constructionJson,String pkg,
            String pinnedSigner,String capability,String actionJson,String evidenceObject) throws IOException {
        try {
            require(pkg!=null&&pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")&&
                pinnedSigner!=null&&pinnedSigner.matches("[0-9a-f]{64}"),
                "E_AUTHORITY: explicit Nexus package and signer pin required");
            require(pinnedSigner.equals(signer(context,pkg)),"E_AUTHORITY: Nexus signer changed");
            require(actionJson!=null&&actionJson.length()<=8192,"E_LIMIT: Nexus asset action");
            JSONObject action=new JSONObject(actionJson);
            String request=action.getString("request_id");
            require(request.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")&&
                "asterion.asset-action.v1".equals(action.getString("contract_version"))&&
                (pkg+":"+pinnedSigner).equals(action.getString("caller"))&&
                capability!=null&&capability.equals(action.getString("target_capability"))&&
                request.equals(action.getString("owner_approval_scope"))&&request.equals(action.getString("trace_id"))&&
                request.equals(action.getString("idempotency_key")),
                "E_AUTHORITY: Nexus request or owner approval binding");
            long expiry=Instant.parse(action.getString("expires_at")).toEpochMilli();
            live(expiry);
            JSONArray assets=action.getJSONArray("asset_refs");
            require(assets.length()==1,"E_TYPE: one selected original per grant");
            JSONObject ref=assets.getJSONObject(0);
            String sha=ref.getString("content_sha256"),nexusId=ref.getString("nexus_id"),mime=ref.getString("media_kind");
            require(sha.matches("[0-9a-f]{64}")&&sha.equals(nexusId)&&"NEXUS".equals(ref.getString("source_kind"))&&
                mime.matches("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+"),"E_EVIDENCE: Nexus original identity or MIME");
            Uri uri=Uri.parse(ref.getString("location_ref"));
            require(("content://"+pkg+".library/grant/"+request).equals(uri.toString()),"E_AUTHORITY: exact original grant URI");
            ProviderInfo provider=context.getPackageManager().resolveContentProvider(uri.getAuthority(),0);
            require(provider!=null&&pkg.equals(provider.packageName),"E_AUTHORITY: Nexus provider ownership");
            long length=action.getJSONObject("parameters").getLong("byte_length");
            require(length>0,"E_EVIDENCE: Nexus original size");
            ContentResolver resolver=context.getContentResolver();
            try(Cursor cursor=resolver.query(uri,new String[]{OpenableColumns.SIZE,"mime_type"},null,null,null)){
                require(cursor!=null&&cursor.moveToFirst()&&cursor.getLong(0)==length&&mime.equals(cursor.getString(1))&&
                    !cursor.moveToNext(),"E_INTEGRITY: granted original metadata changed");
            }
            require(mime.equals(resolver.getType(uri)),"E_INTEGRITY: granted original MIME changed");
            JSONObject construction=new JSONObject(constructionJson);
            String method=construction.getString("method");
            require(("nativeConstruct".equals(method)||"nativeStageCandidate".equals(method))&&
                construction.getBoolean("construct")&&construction.getBoolean("edit")&&!construction.has("nexusOriginals"),
                "E_PERMISSION: owner-authorized native evidence construction required");
            require(evidenceObject!=null&&evidenceObject.startsWith(construction.getString("namespace")+":"),
                "E_AUTHORITY: evidence object must belong to construction target");
            live(expiry);
            try(ParcelFileDescriptor original=resolver.openFileDescriptor(uri,"r")){
                require(original!=null,"E_UNAVAILABLE: Nexus original descriptor");
                long stat=original.getStatSize();
                require(stat<0||stat==length,"E_INTEGRITY: original descriptor extent");
                require(pinnedSigner.equals(signer(context,pkg)),"E_AUTHORITY: Nexus signer changed");
                live(expiry);
                JSONObject source=new JSONObject().put("object",evidenceObject)
                    .put("nexusId",nexusId).put("sha256",sha).put("mime",mime).put("bytes",length)
                    .put("requestId",request).put("callerPackage",pkg).put("callerSigner",pinnedSigner)
                    .put("ownerApprovalScope",request).put("contractVersion","asterion.asset-action.v1")
                    .put("sourceKind","NEXUS").put("locationRef",uri.toString()).put("expiresAtEpochMs",expiry)
                    .put("sourcePath","/proc/self/fd/"+original.getFd());
                construction.put("nexusOriginals",new JSONArray().put(source));
                // No original bytes cross JNI as JSON or are written to a
                // parallel cache. Rust reads the live descriptor in chunks.
                return runtime.request(construction.toString());
            }
        } catch(IOException e){throw e;}
          catch(SecurityException e){throw new IOException("E_AUTHORITY: Nexus read grant denied",e);}
          catch(Exception e){throw new IOException("E_UNAVAILABLE: invalid or unavailable Nexus original grant",e);}
    }
}
