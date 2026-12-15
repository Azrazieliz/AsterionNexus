package com.openlocal.office.core;

import android.net.Uri;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional display evidence, never a playback revision or an access grant.
 * Reuse the timeline already observed for an admitted poster or a ready
 * player. Do not make a second metadata/range request to fill a label.
 * Keep compact revision keys only; no paths, titles, thumbnails or grants.
 */
public final class FgVideoTiming {
    private FgVideoTiming(){}
    private static final Map<String,Long> observed=new LinkedHashMap<>(128,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Long> eldest){return size()>512;}
    };
    public static synchronized long read(String key){
        if(key==null)return -1L;
        return observed.getOrDefault(key,-1L);
    }
    public static synchronized void remember(String key,long durationMs){
        if(key==null||key.isBlank()||key.length()>384||durationMs<=0)return;
        observed.put(key,durationMs);
    }
    public static String cloudKey(String scope,FgCloudRevision.Selection exact){
        if(scope==null||scope.isBlank()||exact==null||exact.size<=0||exact.modified<=0)return null;
        return "cloud-video:"+scope.length()+":"+scope+":"+exact.suffix();
    }
    public static String cloudKey(Uri uri){
        try{
            FgCloudRevision.Selection revision=FgTeraboxDocumentsProvider.revisionForUri(uri);
            return revision==null?null:cloudKey(FgTeraboxDocumentsProvider.scopedFile(uri).scope,revision);
        }catch(Exception unsupported){return null;}
    }
}
