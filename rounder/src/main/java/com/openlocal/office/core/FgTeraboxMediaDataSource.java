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
    private FgTeraboxClient cloud;
    private final Context app;
    private String openedScope;
    private String cloudPath;
    private long remaining=C.LENGTH_UNSET;
    private InputStream stream;
    private boolean closed;

    public FgTeraboxMediaDataSource(Context context,Uri uri){
        contentUri=uri;
        app=context.getApplicationContext();
    }
    @Override public long open(DataSpec spec)throws IOException {
        try{
            // Media3 may reopen the SAME DataSource after seeking. close()
            // releases only the current response, not the entire instance.
            if(stream!=null){stream.close();stream=null;}
            closed=false;
            cloudPath=FgTeraboxDocumentsProvider.cloudPath(contentUri);
            if(cloud==null){
                FgTeraboxClient selected=FgTeraboxDocumentsProvider.clientForUri(app,contentUri);
                String scope=selected.metadataScope();
                selected.requireScope(scope);
                cloud=selected;openedScope=scope;
            }
            cloud.requireScope(openedScope);
            long position=spec.position;
            remaining=spec.length;
            if(position<0)throw new IOException("Invalid media position");
            long length=FgTeraboxDocumentsProvider.sizeHint(contentUri);
            if(length>=0){
                long available=Math.max(0,length-position);
                remaining=remaining==C.LENGTH_UNSET?available:Math.min(remaining,available);
            }
            if(remaining==0)return 0;
            FgCloudRevision.Selection revision=FgTeraboxDocumentsProvider.revisionForUri(contentUri);
            stream=cloud.openRangeStream(cloudPath,position,length,revision);
            cloud.requireScope(openedScope);
            return remaining;
        }catch(Exception e){
            if(stream!=null)try{stream.close();}catch(IOException ignored){}
            stream=null;remaining=C.LENGTH_UNSET;closed=true;
            throw new IOException("Cannot open TeraBox media",e);
        }
    }
    @Override public int read(byte[] destination,int offset,int length)throws IOException {
        if(closed)throw new IOException("Player stream not open");
        if(length==0)return 0;
        if(remaining==0)return C.RESULT_END_OF_INPUT;
        if(stream==null)throw new IOException("Player stream not open");
        int requested=remaining<0?length:(int)Math.min((long)length,remaining);
        cloud.requireScope(openedScope);
        int count=stream.read(destination,offset,requested);
        cloud.requireScope(openedScope);
        if(count<0){
            if(remaining>0)throw new java.io.EOFException("Incomplete original media stream");
            return C.RESULT_END_OF_INPUT;
        }
        if(remaining>=0)remaining-=count;
        return count;
    }
    @Override public Uri getUri(){return contentUri;}
    @Override public Map<String,List<String>> getResponseHeaders(){return Collections.emptyMap();}
    @Override public void addTransferListener(TransferListener listener){}
    @Override public void close()throws IOException{
        closed=true;
        if(stream!=null){try{stream.close();}finally{stream=null;}}
    }
}
