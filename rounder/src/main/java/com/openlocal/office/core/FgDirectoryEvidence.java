package com.openlocal.office.core;

import java.io.IOException;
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
            if(wanted.equals(path))match=row;
        }
        return match;
    }
}
