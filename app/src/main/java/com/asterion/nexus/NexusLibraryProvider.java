package com.asterion.nexus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Read-only, revocable URI grants. No arbitrary paths or original mutation. */
public final class NexusLibraryProvider extends ContentProvider {
    @Override public boolean onCreate(){return getContext()!=null;}
    private NexusRegistry.Item find(Uri uri){
        if(uri==null||uri.getPathSegments().size()!=2)
            throw new IllegalArgumentException("Invalid library URI");
        String kind=uri.getPathSegments().get(0);
        if("grant".equals(kind)){
            if(uri.getEncodedQuery()!=null||uri.getFragment()!=null)throw new IllegalArgumentException("Invalid grant URI");
            return NexusPartnerBridge.grantedItem(getContext(),uri.getLastPathSegment(),android.os.Binder.getCallingUid());
        }
        return selectedOriginal(getContext(),uri);
    }

    /** Resolve the exact user-selected catalogue row. Never substitute another
     * account or location for a stale selection. Hash-only legacy links retain
     * their existing content-addressed meaning. */
    static NexusRegistry.Item selectedOriginal(android.content.Context context,Uri uri){
        if(uri==null||!(context.getPackageName()+".library").equals(uri.getAuthority())||
            uri.getPathSegments().size()!=2||!"original".equals(uri.getPathSegments().get(0))||
            uri.getFragment()!=null)
            throw new IllegalArgumentException("Invalid library original URI");
        String sha=uri.getLastPathSegment();
        NexusRegistry registry=new NexusRegistry(context);
        String location=uri.getQueryParameter("location");
        NexusRegistry.Item item;
        if(location!=null){
            if(uri.getQueryParameters("location").size()!=1||!location.matches("[1-9][0-9]{0,18}"))
                throw new IllegalArgumentException("Invalid selected location");
            try{item=registry.findLocation(Long.parseLong(location),sha);}
            catch(NumberFormatException invalid){throw new IllegalArgumentException("Invalid selected location",invalid);}
        }else item=registry.find(sha);
        if(item==null)throw new IllegalArgumentException("Unknown verified original");
        boolean joinPreview=uri.getQueryParameter("joinPreview")!=null;
        if(joinPreview||uri.getQueryParameter("localReceipt")!=null){
            // Both local-only addresses are canonical. Join review additionally
            // carries the exact selected row witness into the eventual player.
            if(location==null||!uri.equals(joinPreview?uriForJoinPreview(context,item):uriForLocalReceipt(context,item))||
                    "cloud-verified".equals(item.sourceKind)||!registry.localPresent(item))
                throw new IllegalArgumentException("The selected local receipt is no longer available");
        }
        if(uri.getQueryParameter("localPin")!=null){
            if(location==null||uri.getQueryParameters("localPin").size()!=1||!"1".equals(uri.getQueryParameter("localPin")))
                throw new IllegalArgumentException("Invalid retained pin");
            NexusRegistry.RemoteLocation exact=registry.exactOfflinePin(item);
            if(exact==null||!exact.pinned||!registry.localPresent(item))
                throw new IllegalArgumentException("The retained pin is no longer available");
        }
        return item;
    }
    @Override public String getType(Uri uri){return find(uri).mime;}
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order){
        NexusRegistry.Item item=find(uri);
        String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,"mime_type"}:projection;
        MatrixCursor cursor=new MatrixCursor(columns,1);
        Object[] row=new Object[columns.length];
        for(int i=0;i<columns.length;i++){
            if(OpenableColumns.DISPLAY_NAME.equals(columns[i]))row[i]=item.displayName;
            else if(OpenableColumns.SIZE.equals(columns[i]))row[i]=item.length;
            else if("mime_type".equals(columns[i]))row[i]=item.mime;
        }
        cursor.addRow(row);return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        return openFile(uri,mode,null);
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode,CancellationSignal signal)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("Originals are read-only");
        NexusRegistry.Item item;
        try{item=find(uri);}
        catch(IllegalArgumentException problem){throw new FileNotFoundException(problem.getMessage());}
        NexusRegistry registry=new NexusRegistry(getContext());
        try{
            // A partner lease always addresses exactly one selected source.
            boolean grant="grant".equals(uri.getPathSegments().get(0));
            if(grant){
                final int uid=android.os.Binder.getCallingUid();
                ParcelFileDescriptor opened;
                if("cloud-verified".equals(item.sourceKind)){
                    long identity=android.os.Binder.clearCallingIdentity();
                    try{opened=NexusCloudRetention.openExactRemote(getContext(),item);}
                    finally{android.os.Binder.restoreCallingIdentity(identity);}
                }else{
                    if(!registry.verifyOriginal(item))throw new IOException("Selected original unavailable or changed");
                    opened=ParcelFileDescriptor.open(registry.original(item),ParcelFileDescriptor.MODE_READ_ONLY);
                }
                try{
                    NexusPartnerBridge.grantedItem(getContext(),uri.getLastPathSegment(),uid);
                    return opened;
                }catch(Exception closed){opened.close();throw closed;}
            }
            // These explicit local-only selections never fall through to another
            // account, a hash-equivalent cloud object or a network request.
            if(localOnly(getContext(),uri)){
                if(uri.getQueryParameter("joinPreview")!=null)
                    return NexusVerifiedJoinPlayback.open(getContext(),registry,item,uri,signal);
                ParcelFileDescriptor opened=ParcelFileDescriptor.open(registry.original(item),ParcelFileDescriptor.MODE_READ_ONLY);
                try{
                    NexusRegistry.Item confirmed=selectedOriginal(getContext(),uri);
                    if(confirmed.locationId!=item.locationId||!confirmed.sha256.equals(item.sha256)||
                        !confirmed.accountKey.equals(item.accountKey)||confirmed.length!=item.length)
                        throw new IOException("Retained pin changed");
                    return opened;
                }catch(Exception changed){opened.close();throw changed;}
            }
            if(uri.getQueryParameter("location")!=null&&"cloud-verified".equals(item.sourceKind)){
                long identity=android.os.Binder.clearCallingIdentity();
                try{return NexusCloudRetention.openExactRemote(getContext(),item);}
                finally{android.os.Binder.restoreCallingIdentity(identity);}
            }
            // The exact certified remote survivor is authoritative once
            // the eviction receipt exists. A stale local inode (even one
            // of the same size) must not shadow it or be silently repaired.
            if(registry.recordedEvictionReadSurvivor(item)!=null){
                long identity=android.os.Binder.clearCallingIdentity();
                try{return NexusCloudRetention.openExactRemote(getContext(),item);}
                catch(Exception unavailable){
                    // An existing, independently verified local original is
                    // still usable during temporary remote failure; do not
                    // fall back to damaged bytes or another remote copy.
                    if(!registry.localPresent(item)||!registry.verifyOriginal(item))throw unavailable;
                    return ParcelFileDescriptor.open(registry.original(item),ParcelFileDescriptor.MODE_READ_ONLY);
                }finally{android.os.Binder.restoreCallingIdentity(identity);}
            }
            if(registry.localPresent(item))try{
                return ParcelFileDescriptor.open(registry.original(item),ParcelFileDescriptor.MODE_READ_ONLY);
            }catch(IOException changed){
                if(registry.localPresent(item))throw changed;
            }
            if(uri.getQueryParameter("location")!=null&&NexusDeviceEpisodes.KIND.equals(item.sourceKind))
                throw new FileNotFoundException("Restore the selected episode from its device folder");
            // An explicit Library row can follow only its recorded survivor.
            // Only the old digest-only address retains content-addressed lookup.
            long identity=android.os.Binder.clearCallingIdentity();
            try{
                if(uri.getQueryParameter("location")!=null)
                    return NexusCloudRetention.openExactRemote(getContext(),item);
                return NexusCloudRetention.openEvicted(getContext(),item);
            }finally{android.os.Binder.restoreCallingIdentity(identity);}
        }catch(Exception problem){throw new FileNotFoundException("Verified original unavailable: "+problem.getClass().getSimpleName());}
    }
    @Override public Uri insert(Uri uri,ContentValues values){
        throw new UnsupportedOperationException("Immutable original");
    }
    @Override public int update(Uri uri,ContentValues values,String where,String[] args){
        throw new UnsupportedOperationException("Immutable original");
    }
    @Override public int delete(Uri uri,String where,String[] args){
        throw new UnsupportedOperationException("Immutable original");
    }
    public static Uri uriForItem(android.content.Context context,NexusRegistry.Item item){
        if(item==null||item.locationId<=0)throw new IllegalArgumentException("Selected location required");
        return uriForCollection(context,item.sha256,item.locationId,false);
    }
    static boolean retainedPin(android.content.Context context,Uri uri){
        return uri!=null&&"content".equals(uri.getScheme())&&(context.getPackageName()+".library").equals(uri.getAuthority())&&
            "1".equals(uri.getQueryParameter("localPin"));
    }
    static boolean localOnly(android.content.Context context,Uri uri){
        return retainedPin(context,uri)||(uri!=null&&"content".equals(uri.getScheme())&&
            (context.getPackageName()+".library").equals(uri.getAuthority())&&
            "1".equals(uri.getQueryParameter("localReceipt")));
    }
    static Uri uriForLocalReceipt(android.content.Context context,NexusRegistry.Item item){
        if(item==null||item.locationId<=0)throw new IllegalArgumentException("Selected location required");
        return uriForContinuation(context,item.sha256,item.locationId,2);
    }
    static Uri uriForJoinPreview(android.content.Context context,NexusRegistry.Item item){
        if(!item.mime.startsWith("video/"))throw new IllegalArgumentException("Video selection required");
        return uriForLocalReceipt(context,item).buildUpon()
            .appendQueryParameter("joinPreview",item.registeredSelectionKey()).build();
    }
    static Uri uriForContinuation(android.content.Context context,String sha,long location,int mode){
        return switch(mode){
            case 0,1->uriForCollection(context,sha,location,mode==1);
            case 2->uriForCollection(context,sha,location,false).buildUpon().appendQueryParameter("localReceipt","1").build();
            default->throw new IllegalArgumentException("Unknown Library access mode");
        };
    }
    static Uri uriForCollection(android.content.Context context,String sha,long location,boolean retainedPin){
        if(location<=0)throw new IllegalArgumentException("Selected location required");
        Uri.Builder uri=uriFor(context,sha).buildUpon().appendQueryParameter("location",Long.toString(location));
        if(retainedPin)uri.appendQueryParameter("localPin","1");
        return uri.build();
    }
    public static Uri uriFor(android.content.Context context,String contentSha256){
        if(contentSha256==null||!contentSha256.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid original ID");
        return Uri.parse("content://"+context.getPackageName()+".library/original/"+contentSha256);
    }
}
