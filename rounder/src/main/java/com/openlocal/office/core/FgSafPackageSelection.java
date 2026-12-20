package com.openlocal.office.core;

import java.io.IOException;
import java.util.Locale;
import org.json.JSONObject;

/** A picker observation is a transport pin, never publisher trust or task admission. */
final class FgSafPackageSelection {
    private static final String MISSING="no-package-revision-";
    private FgSafPackageSelection(){}

    static boolean packageName(String value){
        return value!=null&&value.toLowerCase(Locale.ROOT).endsWith(".asterion");
    }

    /** Keep a failed-to-pin package visible, but never turn its newly selected
     * row into a path-only read. Existing ordinary IDs still use plain length. */
    static String listedExtent(String path,String name,long fileSize,JSONObject row){
        if(!packageName(name)&&!packageName(path))return Long.toString(Math.max(0L,fileSize));
        long object=FgCloudRevision.number(row,"fs_id",0L);
        long modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",0L));
        Object field=row.opt("md5");
        String checksum=FgCloudRevision.checksum(field instanceof String?(String)field:null);
        boolean supplied=field!=null&&field!=JSONObject.NULL&&!"".equals(field);
        if(!packageName(path)||fileSize<=0L||FgCloudRevision.number(row,"size",-1L)!=fileSize||
            !path.equals(row.opt("path"))||FgCloudRevision.number(row,"isdir",-1L)!=0L||object<=0L||modified<=0L||
            supplied&&checksum==null)return MISSING+Math.max(0L,fileSize);
        return new FgCloudRevision.Selection(path,object,fileSize,modified,checksum).suffix();
    }

    static long length(String extent,boolean scoped){
        if(!extent.startsWith(MISSING))return FgCloudRevision.parseLength(extent);
        if(!scoped)throw new IllegalArgumentException("Unscoped package revision");
        String size=extent.substring(MISSING.length());
        long length=Long.parseLong(size);
        if(length<0L||!size.equals(Long.toString(length)))throw new IllegalArgumentException("Invalid package extent");
        return length;
    }

    static FgCloudRevision.Selection openRevision(String path,String extent)throws IOException{
        if(extent.startsWith(MISSING))
            throw new IOException("Refresh the TeraBox folder before opening this package; its exact revision is unavailable");
        return FgCloudRevision.parseSelection(path,extent);
    }
}
