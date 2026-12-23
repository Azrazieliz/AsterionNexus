package com.openlocal.office.core;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exact, account-independent directory evidence parsing. Authorization and
 * provider revision checks remain the caller's responsibility. */
final class FgDirectoryEvidence {
    private FgDirectoryEvidence() {}

    static JSONObject exactMetadataRow(JSONArray rows,String expected) {
        if(rows==null||rows.length()!=1)return null;
        JSONObject row=rows.optJSONObject(0);
        return row!=null&&row.optInt("errno",0)==0&&expected.equals(row.optString("path",""))?row:null;
    }

    /** A selected file is not a directory listing, and missing metadata
     * never proves that the object is absent. Require one exact successful
     * file row before a caller binds identity or uses its deferred link. */
    static JSONObject selectedFileRow(JSONObject response,String expected)throws IOException {
        if(response==null||!"0".equals(String.valueOf(response.opt("errno"))))
            throw new IOException("Unconfirmed selected file metadata");
        JSONObject row=exactMetadataRow(response.optJSONArray("info"),expected);
        if(row==null||!expected.equals(row.opt("path"))||!"0".equals(String.valueOf(row.opt("isdir")))||
            (row.has("errno")&&!"0".equals(String.valueOf(row.opt("errno")))))
            throw new IOException("Selected file metadata is missing or ambiguous");
        return row;
    }

    interface ScopedSession { String current()throws Exception; }
    interface ScopedRead<T> { T read(String credential)throws Exception; }

    /** Response status and bytes belong to the credential that made the
     * request. Retry one exact metadata read when that slot proves renewal,
     * but never reinterpret network or account errors as fresh authority. */
    static <T> T currentScopedRead(ScopedSession authority,ScopedRead<T> request)throws Exception {
        String credential=authority.current();
        for(int attempt=0;attempt<2;attempt++){
            T response;
            try{response=request.read(credential);}
            catch(FgTeraboxClient.MetadataFailure rejected){
                String current=authority.current();
                if(credential.equals(current))throw rejected;
                if(attempt!=0||!rejected.sessionExpired)break;
                credential=current;
                continue;
            }
            String current=authority.current();
            if(credential.equals(current))return response;
            credential=current;
        }
        throw new IOException("Saved account renewed while opening this selection; try again");
    }

    static JSONObject currentSelectedFile(String path,ScopedSession authority,ScopedRead<JSONObject> request)throws Exception {
        return selectedFileRow(currentScopedRead(authority,request),path);
    }

    interface PageRead { JSONArray read(int page)throws Exception; }
    interface FolderProof { void verify()throws Exception; }

    /** Offsets have no provider snapshot token. Bracket the new page with
     * the same prior boundary and refuse a duplicated or shifting window. */
    static JSONArray checkedContinuation(String folder,int page,int pageSize,String boundary,
            boolean checksumBoundary,PageRead provider,FgTeraboxClient.BrowsePageFingerprint fingerprint,
            FolderProof folderProof)throws Exception {
        JSONArray before=provider.read(page-1);
        String exact=fingerprint.of(before,true);
        if(before.length()!=pageSize||!(checksumBoundary?exact:fingerprint.of(before,false)).equals(boundary))
            throw new IOException("Folder contents changed; reopen the folder to continue in the new order");
        JSONArray rows=provider.read(page);
        Set<String> seen=new HashSet<>();
        checkedChildPage(before,folder,null,seen);
        checkedChildPage(rows,folder,null,seen);
        folderProof.verify();
        JSONArray after=provider.read(page-1);
        checkedChildPage(after,folder,null,new HashSet<>());
        if(!exact.equals(fingerprint.of(after,true)))
            throw new IOException("Folder contents changed while continuing playback; reopen the folder");
        return rows;
    }

    /** Inspect the entire returned page before accepting any matching row.
     * A duplicated, malformed or out-of-parent response cannot establish
     * an exact directory identity or justify a subsequent absence decision. */
    static JSONObject checkedChildPage(JSONArray rows,String parent,String wanted,Set<String> seen)throws IOException {
        if(rows==null)throw new IOException("Incomplete destination directory listing");
        String prefix="/".equals(parent)?"/":parent+"/";
        JSONObject match=null;
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null||row.optInt("errno",0)!=0)throw new IOException("Incomplete destination directory listing");
            String path=row.optString("path","");
            String child=path.startsWith(prefix)?path.substring(prefix.length()):"";
            if(child.isEmpty()||child.equals(".")||child.equals("..")||child.indexOf('/')>=0||
                child.indexOf('\\')>=0||child.indexOf('\r')>=0||child.indexOf('\n')>=0||!seen.add(path))
                throw new IOException("Unstable destination directory pagination");
            if(path.equals(wanted))match=row;
        }
        return match;
    }
}
