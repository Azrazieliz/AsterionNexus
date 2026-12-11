package com.asterion.nexus;

import com.openlocal.office.core.FgDirectoryOrder;
import java.util.ArrayList;
import java.util.List;

/** Global SQL ordering of exact retained observation extents. Only metadata
 * enters the query; no original is read and no loaded UI subset is sorted. */
final class NexusRetainedOrder {
    static final class Source {
        final int index;
        final String inventory,collection,kind;
        final long count;
        Source(int index,String inventory,long count,String collection,String kind){
            this.index=index;this.inventory=inventory;this.count=count;this.collection=collection;this.kind=kind;
        }
    }
    static final class Query {
        final String sql;
        final String[] args;
        Query(String sql,List<String> args){this.sql=sql;this.args=args.toArray(new String[0]);}
    }
    static final class Anchor {
        final String name,path;
        final long size,modified;
        Anchor(String name,long size,long modified,String path){this.name=name;this.size=size;this.modified=modified;this.path=path;}
    }
    static final class Plan {
        private final String cte,order;
        private final List<String> args;
        Plan(List<Source> sources,String order,String name,String mime,Long minimum,Long maximum){
            if(sources.isEmpty()||sources.size()>256||!FgDirectoryOrder.ORDERS.contains(order)||order.equals("Folder order"))
                throw new IllegalArgumentException("Unsupported retained ordering scope");
            if(minimum!=null&&minimum<0||maximum!=null&&maximum<0||minimum!=null&&maximum!=null&&minimum>maximum)
                throw new IllegalArgumentException("Invalid retained size bounds");
            this.order=order;this.args=new ArrayList<>();
            List<String> values=new ArrayList<>();
            for(Source s:sources){
                if(s.count<0||s.index<0||s.inventory.isEmpty())throw new IllegalArgumentException("Invalid retained source");
                values.add("(?,CAST(? AS INTEGER),CAST(? AS INTEGER),?,?)");
                args.add(s.inventory);args.add(Long.toString(s.count));args.add(Integer.toString(s.index));args.add(s.collection);args.add(s.kind);
            }
            List<String> where=new ArrayList<>();
            where.add("1=1");
            if(!name.isEmpty()){where.add("instr(lower(name),lower(?))>0");args.add(name);}
            if(!mime.isEmpty()){where.add("substr(mime,1,?)=?");args.add(Integer.toString(mime.length()));args.add(mime);}
            if(minimum!=null){where.add("size>=CAST(? AS INTEGER)");args.add(Long.toString(minimum));}
            if(maximum!=null){where.add("size>=0 AND size<=CAST(? AS INTEGER)");args.add(Long.toString(maximum));}
            cte="WITH pinned(inventory_id,extent,source_index,collection,kind) AS (VALUES "+String.join(",",values)+"),"+
                "observed AS (SELECT e.*,p.source_index,0 AS folder,"+
                "CASE WHEN e.display_name='' THEN e.path ELSE e.display_name END AS name,e.bytes AS size,"+
                "CASE WHEN p.kind='terabox' AND e.modified>=1000000000 AND e.modified<100000000000 THEN e.modified*1000 ELSE e.modified END AS order_modified,"+
                "p.collection||':'||printf('%019d',e.ordinal) AS order_path "+
                "FROM pinned p JOIN inventory_entries e ON e.inventory_id=p.inventory_id AND e.ordinal<p.extent),"+
                "filtered AS (SELECT * FROM observed WHERE "+String.join(" AND ",where)+") ";
        }
        Query anchor(int source,long ordinal){
            List<String> bound=new ArrayList<>(args);bound.add(Integer.toString(source));bound.add(Long.toString(ordinal));
            return new Query(cte+"SELECT name,size,order_modified,order_path FROM filtered WHERE source_index=CAST(? AS INTEGER) AND ordinal=CAST(? AS INTEGER)",bound);
        }
        Query page(Anchor anchor,int limit){
            if(limit<1||limit>129)throw new IllegalArgumentException("Invalid retained page extent");
            List<String> bound=new ArrayList<>(args);String predicate="1=1";
            if(anchor!=null){
                FgDirectoryOrder.Predicate after=FgDirectoryOrder.after(order,anchor.path,anchor.name,false,anchor.size,anchor.modified);
                // A retained cursor identifies the first unconsumed row. Keep
                // that row inclusive, including reply-budget continuations.
                predicate="("+columns(after.sql)+" OR order_path=?)";
                bound.addAll(after.args);bound.add(anchor.path);
            }
            bound.add(Integer.toString(limit));
            return new Query(cte+"SELECT ordinal,asset_id,fs_id,path,bytes,md5,mime,revision,display_name,modified,registered_donor,source_index "+
                "FROM filtered WHERE "+predicate+" ORDER BY "+columns(FgDirectoryOrder.orderBy(order))+" LIMIT CAST(? AS INTEGER)",bound);
        }
        private static String columns(String sql){return sql.replace("modified","order_modified").replace("path","order_path");}
    }
}
