package com.asterion.nexus;

import com.ailm.android.runtime.FusionCollectionOrder;
import com.openlocal.office.core.FgDirectoryOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One metadata query over real registered, device and scoped cloud reading
 * history. Original dates are independent of the last-used timestamp. */
final class NexusContinuationOrder {
    static final class Anchor {
        final String key,name;
        final long size,modified;
        Anchor(String key,String name,long size,long modified){this.key=key;this.name=name;this.size=size;this.modified=modified;}
    }
    static final class Query {
        final String sql;final String[] args;
        Query(String sql,List<String> args){this.sql=sql;this.args=args.toArray(new String[0]);}
    }
    static final class Plan {
        private final String base,order;
        private final boolean recent;
        private final List<String> args=new ArrayList<>();
        Plan(boolean watching,FusionCollectionOrder.View view,List<String> scopes){
            if(scopes.size()>256||scopes.stream().anyMatch(s->s==null||s.isEmpty()))throw new IllegalArgumentException("Invalid connected history scope");
            String table=watching?"playback_progress":"reading_progress",position=watching?"position_ms":"position",total=watching?"duration_ms":"total";
            String local=watching?"o.mime LIKE 'video/%' AND p.position_ms>0":"(p.position<p.total-1 OR p.remaining_scroll=1)";
            String remote=watching?"p.mime LIKE 'video/%' AND p.position>0":"(p.position<p.total-1 OR p.remaining_scroll=1)";
            String kind=watching?"watch":"read";
            String connected=scopes.isEmpty()?"1=0":"p.scope IN ("+String.join(",",Collections.nCopies(scopes.size(),"?"))+")";
            String location=NexusCollectionAlias.history(scopes,FusionCollectionOrder.filter(view),args);
            args.add(kind);args.add(kind);args.addAll(scopes);
            String population="SELECT 'local' AS source_kind,p.sha256 AS source_ref,l.display_name AS name,o.mime AS mime,p.sha256 AS identity,p."+position+
                " AS position,p."+total+" AS total,p.updated_at,o.byte_length AS source_bytes,0 AS source_modified,'local:'||p.sha256 AS row_key,"+
                "l.id AS selected_id,"+NexusCollectionAlias.retainedPin()+" AS local_pin "+
                "FROM "+table+" p JOIN originals o ON o.sha256=p.sha256 JOIN locations l ON l.sha256=p.sha256 AND "+location+" WHERE "+local+
                " UNION ALL SELECT 'device',p.uri,p.name,p.mime,p.identity,p.position,p.total,p.updated_at,COALESCE(p.source_bytes,-1),COALESCE(p.source_modified,0),'device:'||p.uri,0,0 "+
                "FROM device_progress p WHERE p.kind=? AND "+remote+
                " UNION ALL SELECT 'cloud',p.uri,p.name,p.mime,p.identity,p.position,p.total,p.updated_at,COALESCE(p.source_bytes,-1),COALESCE(p.source_modified,0),'cloud:'||p.uri,0,0 "+
                "FROM cloud_progress p WHERE p.kind=? AND "+connected+" AND "+remote+
                " AND substr(p.identity,1,length(p.scope)+1)=p.scope||':' AND NOT EXISTS (SELECT 1 FROM cloud_progress newer WHERE newer.scope=p.scope AND newer.kind=p.kind AND newer.uri=p.uri "+
                "AND substr(newer.identity,1,length(newer.scope)+1)=newer.scope||':' AND (newer.updated_at>p.updated_at OR (newer.updated_at=p.updated_at AND newer.rowid>p.rowid)))";
            List<String> where=new ArrayList<>();where.add("1=1");
            if(!view.name.isEmpty()){where.add("instr(nexus_fold_name(name),?)>0");args.add(FusionCollectionOrder.fold(view.name));}
            if(view.minimum!=null){where.add("source_bytes>=CAST(? AS INTEGER)");args.add(view.minimum.toString());}
            if(view.maximum!=null){where.add("source_bytes>=0 AND source_bytes<=CAST(? AS INTEGER)");args.add(view.maximum.toString());}
            recent=view.order.equals("Collection order");order=recent?"Newest first":view.order;
            base="WITH population AS ("+population+"),observed AS (SELECT *,"+
                (view.order.equals("Collection order")?"updated_at":"source_modified")+" AS order_modified FROM population),filtered AS (SELECT * FROM observed WHERE "+String.join(" AND ",where)+") ";
        }
        Query page(Anchor anchor,int limit){
            if(limit<1||limit>101)throw new IllegalArgumentException("Invalid history page extent");
            List<String> bound=new ArrayList<>(args);String predicate="1=1";
            if(anchor!=null){
                if(recent){
                    predicate="(order_modified<CAST(? AS INTEGER) OR (order_modified=CAST(? AS INTEGER) AND row_key COLLATE BINARY>?))";
                    bound.add(Long.toString(anchor.modified));bound.add(Long.toString(anchor.modified));bound.add(anchor.key);
                }else{
                    FgDirectoryOrder.Predicate after=FgDirectoryOrder.after(order,anchor.key,anchor.name,false,anchor.size,anchor.modified);
                    predicate=columns(after.sql);bound.addAll(after.args);
                }
            }
            bound.add(Integer.toString(limit));
            return new Query(base+"SELECT source_kind,source_ref,name,mime,identity,position,total,updated_at,source_bytes,source_modified,row_key,order_modified,selected_id,local_pin "+
                "FROM filtered WHERE "+predicate+" ORDER BY "+(recent?"order_modified DESC,row_key COLLATE BINARY ASC":FgDirectoryOrder.files(order,"name","source_bytes","order_modified","row_key"))+" LIMIT CAST(? AS INTEGER)",bound);
        }
        private static String columns(String sql){return sql.replace("folder","(0+0)").replace("modified","order_modified").replace("size","source_bytes").replace("path","row_key");}
    }
}
