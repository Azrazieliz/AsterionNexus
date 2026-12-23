package org.asterion.runtime;

import android.media.MediaDataSource;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/** Feed verified embedded byte ranges to Android's media codecs. Owns a dedicated read handle. */
public final class ResourceMediaSource extends MediaDataSource {
    private final NativePackage file;
    private final String resource;
    private final long size;
    public ResourceMediaSource(NativePackage dedicatedHandle,String resource) throws IOException {
        this.file=dedicatedHandle;
        this.resource=resource;
        try {
            JSONObject m=new JSONObject(file.request("{\"method\":\"inspect\"}")).getJSONObject("manifest");
            size=m.getJSONObject("resources").getJSONObject(resource).getLong("size");
        } catch(JSONException e) { throw new IOException("Missing media resource",e); }
    }
    @Override public long getSize() { return size; }
    @Override public int readAt(long position, byte[] buffer,int offset,int length) throws IOException {
        if(position<0||length<0||offset<0||length>buffer.length-offset)throw new IOException("Invalid media range");
        if(length==0)return 0;
        if(position>=size)return -1;
        int n=(int)Math.min(Math.min((long)length,4L<<20),size-position);
        byte[] chunk=file.range(resource,position,position+n);
        System.arraycopy(chunk,0,buffer,offset,chunk.length);
        return chunk.length;
    }
    @Override public void close() { file.close(); }
}
