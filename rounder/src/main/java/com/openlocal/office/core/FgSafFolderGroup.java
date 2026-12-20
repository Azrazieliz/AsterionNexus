package com.openlocal.office.core;

import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** One bounded Android Files group. A retry builds an independent prefix;
 * it never appends a previously loaded page into the visible window. */
final class FgSafFolderGroup {
    private final String folder;
    private final int pageSize;
    private final ArrayList<JSONObject> rows=new ArrayList<>();
    private Set<String> paths=new HashSet<>();

    FgSafFolderGroup(String folder,int pageSize){this.folder=folder;this.pageSize=pageSize;}

    void append(JSONArray page)throws IOException{
        if(page==null||page.length()>pageSize)throw new IOException("Incomplete TeraBox picker group");
        Set<String> next=new HashSet<>(paths);
        FgDirectoryEvidence.checkedChildPage(page,folder,null,next);
        for(int i=0;i<page.length();i++){
            JSONObject row=page.optJSONObject(i);
            long type=FgCloudRevision.number(row,"isdir",-1L);
            if(type!=1L&&(type!=0L||FgCloudRevision.number(row,"size",-1L)<0L))
                throw new IOException("Unconfirmed TeraBox picker entry");
        }
        for(int i=0;i<page.length();i++)rows.add(page.optJSONObject(i));
        paths=next;
    }

    /** Retain the old complete prefix until the replacement catches up.
     * A confirmed smaller group is allowed to replace it at finalization. */
    ArrayList<JSONObject> visible(int retained,boolean completed){
        if(!completed&&rows.size()<retained)return null;
        return new ArrayList<>(rows);
    }

    static final class Retry {
        final long notBefore;
        final int attempts;
        final boolean automatic;
        Retry(long notBefore,int attempts,boolean automatic){
            this.notBefore=notBefore;this.attempts=attempts;this.automatic=automatic;
        }
    }

    static Retry after(Exception failure,Retry previous,long elapsed,long epoch){
        int attempts=previous==null?1:Math.min(6,previous.attempts+1);
        long delay=5_000L<<(attempts-1);
        boolean transientFailure=failure instanceof SocketTimeoutException||
            failure instanceof SocketException||failure instanceof UnknownHostException||
            failure instanceof FgProviderRateGate.RateLimitedException;
        if(failure instanceof FgProviderRateGate.RateLimitedException){
            long provider=((FgProviderRateGate.RateLimitedException)failure).retryAtMs;
            if(provider>epoch)delay=Math.max(delay,provider-epoch);
        }
        long deadline=delay>Long.MAX_VALUE-elapsed?Long.MAX_VALUE:elapsed+delay;
        return new Retry(deadline,attempts,transientFailure&&attempts<=3);
    }
}
