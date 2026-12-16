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
            String expectedId,long expectedSize,long expectedModified,String expectedChecksum)throws IOException{
        this.scope=scope;this.path=path;
        id=Long.toString(FgCloudRevision.number(row,"fs_id",0L));
        md5=FgCloudRevision.checksum(row.opt("md5") instanceof String?(String)row.opt("md5"):null);
        size=FgCloudRevision.number(row,"size",-1L);
        modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0L));
        long expected=FgCloudRevision.canonicalMillis(expectedModified);
        if(!path.equals(row.optString("path"))||FgCloudRevision.number(row,"isdir",-1)!=0||
            size<0||expectedSize>=0&&expectedSize!=size||
            expected>0&&expected!=modified||
            expectedChecksum!=null&&!expectedChecksum.isEmpty()&&!expectedChecksum.equalsIgnoreCase(md5)||
            knownId(expectedId)&&!expectedId.equals(id))
            throw new IOException("Original preview source revision changed or unavailable");
        durable=knownId(expectedId)&&expectedSize>=0&&expected>0&&knownId(id)&&modified>0;
    }
    private static boolean knownId(String value){return value!=null&&!value.isEmpty()&&!"0".equals(value);}
    public static FgCloudPreviewRevision observe(FgTeraboxClient cloud,String scope,String path,
            String id,long size,long modified)throws Exception{
        return observe(cloud,scope,path,id,size,modified,null);
    }
    public static FgCloudPreviewRevision observe(FgTeraboxClient cloud,String scope,String path,
            String id,long size,long modified,String checksum)throws Exception{
        cloud.requireScope(scope);
        FgCloudPreviewRevision result=new FgCloudPreviewRevision(scope,path,cloud.selectedFileDetails(path),
            id,size,modified,checksum);
        cloud.requireScope(scope);
        return result;
    }
    /** Carry the actual observed identity into the decoder, not just the
     * surrounding checks. Path-only cached ranges can refer to an older file. */
    public FgCloudRevision.Selection selection(){
        if(!knownId(id)||modified<=0)return null;
        try{return new FgCloudRevision.Selection(path,Long.parseLong(id),size,modified,md5);}
        catch(IllegalArgumentException unavailable){return null;}
    }
    long observedSize(){return size;}
    public boolean durable(){return durable&&selection()!=null;}
    public void verify(FgTeraboxClient cloud)throws Exception{
        cloud.requireScope(scope);
        JSONObject row=cloud.selectedFileDetails(path);
        FgCloudPreviewRevision after=new FgCloudPreviewRevision(scope,path,row,id,size,modified,md5);
        if(!id.equals(after.id)||modified!=after.modified||!java.util.Objects.equals(md5,after.md5))
            throw new IOException("Original preview source changed during decode");
        cloud.requireScope(scope);
    }
}
