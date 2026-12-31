package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Media3 adapter for seekable TeraBox HTTP byte-range reads.
 * Never downloads an entire video into a temporary file.
 */
@androidx.media3.common.util.UnstableApi
public final class FgTeraboxMediaDataSource implements DataSource {
    private final Uri contentUri;
    private Uri requestedUri;
    private FgTeraboxClient cloud;
    private final Context app;
    private final FgMediaByteWindow window;
    private final Uri mainUri;
    private FgMediaByteWindow.Identity retainedIdentity;
    private String openedScope;
    private String cloudPath;
    private long remaining=C.LENGTH_UNSET;
    private InputStream stream;
    private FgActiveOriginalUse.Lease activeUse;
    private boolean closed;
    private FgCloudRevision.Selection revision;
    private long position,sourceLength=-1;
    private byte[] block;
    private long blockStart=-1;
    private boolean segmented;
    private boolean recoverable(Throwable failure){
        return revision!=null&&(failure instanceof FgCloudRevision.IncompleteInitialRange||
            failure instanceof FgCloudRevision.RepresentationMismatch||failure instanceof java.io.EOFException||
            FgCloudTransportFault.interrupted(failure));
    }
    private void enterSegments()throws Exception{
        if(revision==null||Thread.currentThread().isInterrupted())throw new IOException("Selected media recovery unavailable");
        cloud.requireScope(openedScope);revision.requireDetails(cloud.selectedFileMetadata(cloudPath));cloud.requireScope(openedScope);
        if(stream!=null){try{stream.close();}catch(IOException ignored){}finally{stream=null;}}
        segmented=true;block=null;blockStart=-1;
    }

    public FgTeraboxMediaDataSource(Context context,Uri uri){
        this(context,uri,uri,FgMediaByteWindow.session());
    }
    FgTeraboxMediaDataSource(Context context,Uri uri,Uri mainUri,FgMediaByteWindow window){
        contentUri=uri;this.mainUri=mainUri;this.window=window;
        app=context.getApplicationContext();
    }
    /** Distinguish an optional subtitle transport failure from main-video
     * transport failure. A generic player exception is never sufficient
     * evidence to silently throw away the already selected subtitle. */
    static final class SourceFailure extends IOException {
        final boolean sidecar;
        SourceFailure(boolean sidecar,Throwable cause){
            super(sidecar?"Selected sidecar unavailable":"Selected media unavailable",cause);
            this.sidecar=sidecar;
        }
    }
    private SourceFailure sourceFailure(Throwable cause){
        return new SourceFailure(mainUri!=null&&requestedUri!=null&&!mainUri.equals(requestedUri),cause);
    }
    private void openAtPosition()throws Exception{
        if(stream!=null||segmented)return;
        long length=sourceLength;
        try{stream=cloud.openRangeStream(cloudPath,position,length,revision);}
        catch(IOException rejected){if(!recoverable(rejected))throw rejected;enterSegments();}
    }
    @Override public long open(DataSpec spec)throws IOException {
        try{
            // Media3 may reopen the SAME DataSource after seeking. close()
            // releases only the current response, not the entire instance.
            try{if(stream!=null)stream.close();}
            finally{stream=null;if(activeUse!=null){activeUse.close();activeUse=null;}}
            closed=false;segmented=false;block=null;blockStart=-1;revision=null;retainedIdentity=null;
            // DefaultMediaSourceFactory may construct separate instances
            // for video and verified sidecar subtitle data. Each dynamic
            // instance must bind the actual request URI, never the main video.
            requestedUri=contentUri!=null?contentUri:spec.uri;
            if(requestedUri==null||!FgTeraboxDocumentsProvider.AUTHORITY.equals(requestedUri.getAuthority()))
                throw new IOException("Unqualified cloud media request");
            Uri current=FgTeraboxDocumentsProvider.currentExactReadUri(app,requestedUri);
            cloudPath=FgTeraboxDocumentsProvider.cloudPath(current);
            FgTeraboxClient selected=FgTeraboxDocumentsProvider.clientForUri(app,current);
            String scope=selected.metadataScope();selected.requireScope(scope);
            if(openedScope!=null&&!openedScope.equals(scope))throw new IOException("Selected media account changed");
            cloud=selected;openedScope=scope;
            cloud.requireScope(openedScope);
            position=spec.position;
            remaining=spec.length;
            if(position<0)throw new IOException("Invalid media position");
            long length=FgTeraboxDocumentsProvider.sizeHint(current);sourceLength=length;
            if(length>=0){
                long available=Math.max(0,length-position);
                remaining=remaining==C.LENGTH_UNSET?available:Math.min(remaining,available);
            }
            if(remaining==0)return 0;
            revision=FgTeraboxDocumentsProvider.revisionForUri(current);
            activeUse=FgActiveOriginalUse.read(app,openedScope,cloudPath,revision==null?0L:revision.objectId);
            retainedIdentity=FgMediaByteWindow.identity(openedScope,revision);
            // Exact previously delivered bytes can satisfy a buffered seek
            // before a new HTTP response is needed. Unqualified legacy reads
            // keep their original eager transport behavior.
            if(retainedIdentity==null)openAtPosition();
            cloud.requireScope(openedScope);
            return remaining;
        }catch(Exception e){
            if(stream!=null)try{stream.close();}catch(IOException ignored){}
            stream=null;remaining=C.LENGTH_UNSET;closed=true;
            if(activeUse!=null){activeUse.close();activeUse=null;}
            throw sourceFailure(e);
        }
    }
    @Override public int read(byte[] destination,int offset,int length)throws IOException {
        try{return readSelected(destination,offset,length);}
        catch(IOException failure){throw sourceFailure(failure);}
        catch(Exception failure){throw sourceFailure(failure);}
    }
    private int readSelected(byte[] destination,int offset,int length)throws Exception{
        if(closed)throw new IOException("Player stream not open");
        if(length==0)return 0;
        if(remaining==0)return C.RESULT_END_OF_INPUT;
        int requested=remaining<0?length:(int)Math.min((long)length,remaining);
        cloud.requireScope(openedScope);
        int count=-1;
        if(!segmented&&stream==null){
            final int reused=window.read(retainedIdentity,position,destination,offset,requested);
            if(reused>0){
                cloud.requireScope(openedScope);
                position+=reused;if(remaining>=0)remaining-=reused;
                return reused;
            }
            openAtPosition();
        }
        if(!segmented){
            if(stream==null)throw new IOException("Player stream not open");
            try{count=stream.read(destination,offset,requested);}
            catch(IOException failure){
                if(!recoverable(failure))throw failure;
                try{enterSegments();}catch(Exception unavailable){failure.addSuppressed(unavailable);throw failure;}
            }
            cloud.requireScope(openedScope);
            if(!segmented&&count<0){
                if(remaining<=0)return C.RESULT_END_OF_INPUT;
                if(revision==null)throw new java.io.EOFException("Incomplete original media stream");
                try{enterSegments();}catch(Exception unavailable){throw new IOException("Incomplete selected original",unavailable);}
            }
        }
        if(segmented){
            try{
                if(block==null||position<blockStart||position>=blockStart+block.length){
                    int extent=(int)Math.min(512L*1024,revision.size-position);
                    if(extent<=0)throw new java.io.EOFException("Selected media range exhausted");
                    block=cloud.readDocumentRange(cloudPath,position,extent,revision.size,revision,null);
                    blockStart=position;
                    if(block.length!=extent)throw new java.io.EOFException("Incomplete selected media range");
                }
                cloud.requireScope(openedScope);
                int start=(int)(position-blockStart);
                count=Math.min(requested,block.length-start);
                System.arraycopy(block,start,destination,offset,count);
            }catch(Exception unavailable){throw new IOException("Cannot continue exact original media range",unavailable);}
        }
        if(count>0)try{window.retain(retainedIdentity,position,destination,offset,count);}
        catch(OutOfMemoryError pressure){window.close();/* Optional seek cache, not a playback requirement. */}
        position+=count;
        if(remaining>=0)remaining-=count;
        return count;
    }
    @Override public Uri getUri(){return requestedUri!=null?requestedUri:contentUri;}
    @Override public Map<String,List<String>> getResponseHeaders(){return Collections.emptyMap();}
    @Override public void addTransferListener(TransferListener listener){}
    @Override public void close()throws IOException{
        closed=true;block=null;blockStart=-1;retainedIdentity=null;
        try{if(stream!=null)stream.close();}
        finally{stream=null;if(activeUse!=null){activeUse.close();activeUse=null;}}
    }
}
