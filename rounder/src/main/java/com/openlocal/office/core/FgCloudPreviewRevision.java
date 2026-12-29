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
            String expectedId,long expectedSize,long expectedModified,String expectedMd5)throws IOException{
        this.scope=scope;this.path=path;
        id=Long.toString(FgCloudRevision.number(row,"fs_id",0));
        String checksum=row.optString("md5","").toLowerCase(java.util.Locale.ROOT);
        md5=checksum.matches("[0-9a-f]{32}")?checksum:"";
        size=FgCloudRevision.number(row,"size",-1);
        modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0));
        long expected=FgCloudRevision.canonicalMillis(expectedModified);
        if(!path.equals(row.optString("path"))||row.optInt("isdir",-1)!=0||
            size<0||expectedSize>=0&&expectedSize!=size||
            expected>0&&expected!=modified||
            knownId(expectedId)&&!expectedId.equals(id)||expectedMd5!=null&&!expectedMd5.equals(md5))
            throw new IOException("Original preview source revision changed or unavailable");
        durable=knownId(expectedId)&&expectedSize>=0&&expected>0&&knownId(id)&&modified>0;
    }
    private static boolean knownId(String value){return value!=null&&!value.isEmpty()&&!"0".equals(value);}
    public static FgCloudPreviewRevision observe(FgTeraboxClient cloud,String scope,String path,
            String id,long size,long modified)throws Exception{
        return observe(cloud,scope,path,id,size,modified,null);
    }
    public static FgCloudPreviewRevision observe(FgTeraboxClient cloud,String scope,String path,
            String id,long size,long modified,String expectedMd5)throws Exception{
        cloud.requireScope(scope);
        FgCloudPreviewRevision result=new FgCloudPreviewRevision(scope,path,cloud.selectedFileMetadata(path),id,size,modified,expectedMd5);
        cloud.requireScope(scope);
        return result;
    }
    /** Carry the actual observed identity into the decoder, not just the
     * surrounding checks. Path-only cached ranges can refer to an older file. */
    FgCloudRevision.Selection selection(){
        if(!knownId(id)||modified<=0)return null;
        try{return new FgCloudRevision.Selection(path,Long.parseLong(id),size,modified,md5.isEmpty()?null:md5);}
        catch(IllegalArgumentException unavailable){return null;}
    }
    long observedSize(){return size;}
    public boolean durable(){return durable&&selection()!=null;}
    public void verify(FgTeraboxClient cloud)throws Exception{
        cloud.requireScope(scope);
        JSONObject row=cloud.selectedFileMetadata(path);
        FgCloudPreviewRevision after=new FgCloudPreviewRevision(scope,path,row,id,size,modified,md5.isEmpty()?null:md5);
        if(!id.equals(after.id)||modified!=after.modified||!md5.equals(after.md5))
            throw new IOException("Original preview source changed during decode");
        cloud.requireScope(scope);
    }
}
