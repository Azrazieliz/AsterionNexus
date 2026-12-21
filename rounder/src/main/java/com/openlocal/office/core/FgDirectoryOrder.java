package com.openlocal.office.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** SQL ordering and keysets for the existing retained catalogue. No SQL or
 * identifiers are accepted from a file, provider, or caller. */
public final class FgDirectoryOrder {
    private FgDirectoryOrder() {}
    public static final List<String> ORDERS = java.util.Collections.unmodifiableList(Arrays.asList(
        "Folder order", "Name A–Z", "Name Z–A", "Newest first", "Oldest first", "Largest first", "Smallest first"));

    private static String metric(String order) {
        if (order.equals("Newest first") || order.equals("Oldest first"))
            return "CASE WHEN modified>0 THEN modified ELSE 0 END";
        if (order.equals("Largest first") || order.equals("Smallest first"))
            return "CASE WHEN folder=0 AND size>=0 THEN size ELSE 0 END";
        return null;
    }
    private static String unknown(String order) {
        if (order.equals("Newest first") || order.equals("Oldest first"))
            return "CASE WHEN modified>0 THEN 0 ELSE 1 END";
        return "CASE WHEN folder=1 OR size>=0 THEN 0 ELSE 1 END";
    }
    private static boolean descending(String order) {
        return order.equals("Newest first") || order.equals("Largest first");
    }
    public static String orderBy(String order) {
        check(order);
        if (order.equals("Folder order")) return "path COLLATE BINARY ASC";
        String metric=metric(order);
        return "folder DESC," + (metric==null ? "" : unknown(order)+" ASC,"+metric+(descending(order)?" DESC,":" ASC,")) +
            "name COLLATE NOCASE"+(order.equals("Name Z–A")?" DESC,":" ASC,")+"path COLLATE BINARY ASC";
    }
    static boolean chronological(String order){
        return "Newest first".equals(order)||"Oldest first".equals(order);
    }
    /** Normalize historical TeraBox seconds before LIMIT, like the merged view. */
    static String cloudOrderBy(String order,boolean qualified){
        String sql=orderBy(order);
        if(qualified)sql=sql.replaceAll("\\b(folder|name|path|size|modified)\\b","o.$1");
        return cloudClock(sql,qualified?"o.modified":"modified");
    }
    /** The cursor has already been normalized by FgCloudRevision. */
    static Predicate afterCloud(String order,String path,String name,boolean folder,long size,long clockMillis){
        Predicate keyset=after(order,path,name,folder,size,clockMillis);
        return new Predicate(cloudClock(keyset.sql,"modified"),keyset.args);
    }
    private static String cloudClock(String sql,String column){
        // Keep this range identical to FgCloudRevision.canonicalMillis.
        return sql.replace(column,"(CASE WHEN "+column+">=1000000000 AND "+column+
            "<100000000000 THEN "+column+"*1000 ELSE "+column+" END)");
    }
    /** Same observed-metadata order for sources containing only files. Column
     * expressions are host constants; the selected order is still whitelisted. */
    public static String files(String order,String name,String size,String modified,String key){
        return orderBy(order).replace("folder DESC,","").replace("folder=0 AND ","").replace("folder=1 OR ","")
            .replace("modified",modified).replace("size",size).replace("name",name).replace("path",key);
    }
    public static final class Predicate {
        public final String sql;
        public final List<String> args;
        Predicate(String sql,List<String> args){this.sql=sql;this.args=args;}
    }
    /** Strict lexicographic continuation, including every tie breaker. */
    public static Predicate after(String order,String path,String name,boolean folder,long size,long modified) {
        check(order);
        List<String> expressions=new ArrayList<>(), operators=new ArrayList<>(), values=new ArrayList<>();
        if (!order.equals("Folder order")) {
            expressions.add("folder");operators.add("<");values.add(folder?"1":"0");
            if(metric(order)!=null) {
                boolean dates=order.equals("Newest first") || order.equals("Oldest first");
                boolean known=dates?modified>0:folder||size>=0;
                expressions.add(unknown(order));operators.add(">");values.add(known?"0":"1");
                expressions.add(metric(order));operators.add(descending(order)?"<":">");
                values.add(Long.toString(dates?(known?modified:0):(!folder&&known?size:0)));
            }
            expressions.add("name COLLATE NOCASE");operators.add(order.equals("Name Z–A")?"<":">");values.add(name);
        }
        expressions.add("path COLLATE BINARY");operators.add(">");values.add(path);
        List<String> disjunction=new ArrayList<>(), args=new ArrayList<>();
        for(int i=0;i<expressions.size();i++) {
            List<String> terms=new ArrayList<>();
            for(int j=0;j<i;j++){terms.add(expressions.get(j)+"="+parameter(expressions.get(j)));args.add(values.get(j));}
            terms.add(expressions.get(i)+operators.get(i)+parameter(expressions.get(i)));args.add(values.get(i));
            disjunction.add("("+String.join(" AND ",terms)+")");
        }
        return new Predicate("("+String.join(" OR ",disjunction)+")",args);
    }
    private static String parameter(String expression) {
        return expression.startsWith("name")||expression.startsWith("path")?"?":"CAST(? AS INTEGER)";
    }
    private static void check(String order) {
        if(!ORDERS.contains(order))throw new IllegalArgumentException("Unsupported folder order");
    }
}
