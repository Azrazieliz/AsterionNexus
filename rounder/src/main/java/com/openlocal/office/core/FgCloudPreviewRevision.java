package com.openlocal.office.core;

import java.io.IOException;
import org.json.JSONObject;

/** Exact provider metadata observed around a new original-derived decode.
 * A local catalogue entry is not itself proof that the current remote bytes
 * still belong to that revision. Cache hits remain entirely local. */
public final class FgCloudPreviewRevision {
    private final String scope,path,id,md5;
    private final long size,modified;
    private final boolean durable;
    private FgCloudPreviewRevision(String scope,String path,JSONObject row,
            String expectedId,long expectedSize,long expectedModified)throws IOException{
        this.scope=scope;this.path=path;
        id=row.optString("fs_id","");
        md5=row.optString("md5","");
        size=row.optLong("size",-1);
        modified=FgCloudRevision.fromProviderSeconds(row.optLong("server_mtime",0));
        long expected=FgCloudRevision.canonicalMillis(expectedModified);
        if(!path.equals(row.optString("path"))||row.optInt("isdir",-1)!=0||
            size<0||expectedSize>=0&&expectedSize!=size||
            expected>0&&expected!=modified||
            knownId(expectedId)&&!expectedId.equals(id))
            throw new IOException("Original preview source revision changed or unavailable");
        durable=knownId(expectedId)&&expectedSize>=0&&expected>0&&knownId(id)&&modified>0;
    }
    private static boolean knownId(String value){return value!=null&&!value.isEmpty()&&!"0".equals(value);}
    public static FgCloudPreviewRevision observe(FgTeraboxClient cloud,String scope,String path,
            String id,long size,long modified)throws Exception{
        cloud.requireScope(scope);
        FgCloudPreviewRevision result=new FgCloudPreviewRevision(scope,path,cloud.fileDetails(path),id,size,modified);
        cloud.requireScope(scope);
        return result;
    }
    /** Carry the actual observed identity into the decoder, not just the
     * surrounding checks. Path-only cached ranges can refer to an older file. */
    FgCloudRevision.Selection selection(){
        if(!knownId(id)||modified<=0)return null;
        try{return new FgCloudRevision.Selection(path,Long.parseLong(id),size,modified);}
        catch(IllegalArgumentException unavailable){return null;}
    }
    long observedSize(){return size;}
    public boolean durable(){return durable&&selection()!=null;}
    public void verify(FgTeraboxClient cloud)throws Exception{
        cloud.requireScope(scope);
        JSONObject row=cloud.fileDetails(path);
        FgCloudPreviewRevision after=new FgCloudPreviewRevision(scope,path,row,id,size,modified);
        if(!id.equals(after.id)||modified!=after.modified||!md5.equals(after.md5))
            throw new IOException("Original preview source changed during decode");
        cloud.requireScope(scope);
    }
}
