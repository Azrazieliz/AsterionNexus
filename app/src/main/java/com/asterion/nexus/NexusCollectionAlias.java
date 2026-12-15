package com.asterion.nexus;

import java.util.Collections;
import java.util.List;

/** Registry metadata only. No account/network access in a SQLite callback. */
final class NexusCollectionAlias {
    private NexusCollectionAlias(){}
    /** Resolve a current alias before canonicalizing by digest, sorting or
     * paging. A proof for an equal hash on a different account or fsId is
     * not authority for a cloud-only location. A local pin remains local. */
    static String eligible(List<String> scopes,com.ailm.android.runtime.FusionCollectionOrder.Predicate metadata,List<String> args){
        return eligible(scopes,metadata,args,false);
    }
    static String eligible(List<String> scopes,com.ailm.android.runtime.FusionCollectionOrder.Predicate metadata,List<String> args,boolean manual){
        return eligible(scopes,metadata,args,manual?" AND (cm.selected_location IS NULL OR cm.selected_location=other.id)":"");
    }
    static String history(List<String> scopes,com.ailm.android.runtime.FusionCollectionOrder.Predicate metadata,List<String> args){
        // Apply the original row constraint before MIN/filtering: a disconnected
        // or renamed selection cannot turn into a different filename match.
        return eligible(scopes,metadata,args," AND (p.selected_location IS NULL OR p.selected_location=other.id)")+
            " AND (p.local_pin=0 OR (p.selected_location=l.id AND "+retainedPin()+"=1))";
    }
    private static String eligible(List<String> scopes,com.ailm.android.runtime.FusionCollectionOrder.Predicate metadata,List<String> args,String selected){
        String connected=scopes.isEmpty()?"0":"r.account IN ("+String.join(",",Collections.nCopies(scopes.size(),"?"))+")";
        args.addAll(scopes);args.addAll(metadata.args);
        String local="NOT EXISTS(SELECT 1 FROM local_evictions ev WHERE ev.sha256=other.sha256)";
        String device="other.source_kind<>'cloud-verified'";
        String accessible="(("+device+" AND "+local+") OR EXISTS("+
            "SELECT 1 FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id "+
            "AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5 "+
            "WHERE r.sha256=other.sha256 AND r.bytes=o.byte_length AND ("+connected+" OR (r.pinned=1 AND "+local+")) "+
            "AND ("+device+" OR (other.account_key=r.account AND other.origin_key=nexus_collection_origin('terabox:'||r.account||':'||r.fs_id)))))";
        // Only the library's typed predicate is projected onto a matching alias.
        String filter=metadata.sql.replace("i.filename","other.display_name").replace("i.size_bytes","o.byte_length");
        return "l.id=(SELECT MIN(other.id) FROM locations other WHERE other.sha256=l.sha256"+selected+" AND "+accessible+" AND ("+filter+"))";
    }

    /** Only the exact selected cloud object may contribute its pinned
     * status. A byte-identical object on another account cannot lend it. */
    static String retainedPin(){
        return "CASE WHEN l.source_kind='cloud-verified' AND EXISTS("+
            "SELECT 1 FROM remote_locations r WHERE r.account=l.account_key AND r.sha256=l.sha256 "+
            "AND r.bytes=o.byte_length AND r.pinned=1 AND l.origin_key=nexus_collection_origin('terabox:'||r.account||':'||r.fs_id) "+
            "AND NOT EXISTS(SELECT 1 FROM local_evictions ev WHERE ev.sha256=l.sha256)) THEN 1 ELSE 0 END";
    }
}
