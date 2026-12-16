package com.ailm.android.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Metadata-only view over existing Fusion membership. It neither allocates
 * canonical identities nor changes collections or image observations. */
public final class FusionCollectionOrder {
    private FusionCollectionOrder(){}
    public static final List<String> ORDERS=Collections.unmodifiableList(Arrays.asList(
        "Collection order","Name A–Z","Name Z–A","Newest first","Oldest first","Largest first","Smallest first"));
    public static final class View {
        public final String order,name;
        public final Long minimum,maximum;
        public View(){this("Collection order","",null,null);}
        public View(String order,String name,Long minimum,Long maximum){
            if(!ORDERS.contains(order)||name==null||name.length()>256||name.indexOf(0)>=0||minimum!=null&&minimum<0||
                maximum!=null&&maximum<0||minimum!=null&&maximum!=null&&minimum>maximum)throw new IllegalArgumentException("Invalid collection view");
            this.order=order;this.name=name;this.minimum=minimum;this.maximum=maximum;
        }
    }
    public static final class Anchor {
        public final long id;
        public final String name;
        public final long size,modified;
        public Anchor(long id,String name,long size,long modified){this.id=id;this.name=name;this.size=size;this.modified=modified;}
    }
    public static final class Predicate {
        public final String sql;
        public final List<String> args;
        Predicate(String sql,List<String> args){this.sql=sql;this.args=args;}
    }
    /** Literal display-name comparison only. Keep source URIs, canonical
     * identities and the existing sort/keyset tie-breaks untouched. */
    public static String fold(String value){
        if(value==null||value.isEmpty())return "";
        return java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
            .toLowerCase(java.util.Locale.ROOT).replace('ς','σ');
    }
    public static Predicate filter(View view){
        List<String> clauses=new ArrayList<>(),args=new ArrayList<>();clauses.add("1=1");
        if(!view.name.isEmpty()){clauses.add("instr(nexus_fold_name(i.filename),?)>0");args.add(fold(view.name));}
        if(view.minimum!=null){clauses.add("i.size_bytes>=CAST(? AS INTEGER)");args.add(view.minimum.toString());}
        if(view.maximum!=null){clauses.add("i.size_bytes>=0 AND i.size_bytes<=CAST(? AS INTEGER)");args.add(view.maximum.toString());}
        return new Predicate(String.join(" AND ",clauses),args);
    }
    private static boolean dates(View v){return v.order.equals("Newest first")||v.order.equals("Oldest first");}
    private static boolean metric(View v){return dates(v)||v.order.equals("Largest first")||v.order.equals("Smallest first");}
    private static String column(View v){return dates(v)?"i.modified_at_ms":"i.size_bytes";}
    private static String known(View v){return column(v)+(dates(v)?">0":">=0");}
    private static String unknown(View v){return "CASE WHEN "+known(v)+" THEN 0 ELSE 1 END";}
    private static String magnitude(View v){return "CASE WHEN "+known(v)+" THEN "+column(v)+" ELSE 0 END";}
    private static boolean descending(View v){return v.order.equals("Newest first")||v.order.equals("Largest first");}
    public static String orderBy(View view){
        if(view.order.equals("Collection order"))return "i.image_id ASC";
        return (metric(view)?unknown(view)+" ASC,"+magnitude(view)+(descending(view)?" DESC,":" ASC,"):"")+
            "i.filename COLLATE NOCASE"+(view.order.equals("Name Z–A")?" DESC,":" ASC,")+"i.image_id ASC";
    }
    public static Predicate after(View view,long id,Anchor anchor){
        if(id<0)throw new IllegalArgumentException("Invalid collection continuation");
        if(id==0||view.order.equals("Collection order"))return new Predicate("i.image_id>CAST(? AS INTEGER)",Collections.singletonList(Long.toString(id)));
        if(anchor==null||anchor.id!=id)throw new IllegalArgumentException("Collection continuation changed; refresh the view");
        List<String> columns=new ArrayList<>(),values=new ArrayList<>(),operators=new ArrayList<>();
        if(metric(view)){
            long value=dates(view)?anchor.modified:anchor.size;boolean known=dates(view)?value>0:value>=0;
            columns.add(unknown(view));values.add(known?"0":"1");operators.add(">");
            columns.add(magnitude(view));values.add(Long.toString(known?value:0));operators.add(descending(view)?"<":">");
        }
        columns.add("i.filename COLLATE NOCASE");values.add(anchor.name);operators.add(view.order.equals("Name Z–A")?"<":">");
        columns.add("i.image_id");values.add(Long.toString(id));operators.add(">");
        List<String> disjunction=new ArrayList<>(),args=new ArrayList<>();
        for(int i=0;i<columns.size();i++){
            List<String> terms=new ArrayList<>();
            for(int j=0;j<=i;j++){
                String parameter=columns.get(j).startsWith("i.filename")?"?":"CAST(? AS INTEGER)";
                terms.add(columns.get(j)+(j==i?operators.get(j):"=")+parameter);args.add(values.get(j));
            }
            disjunction.add("("+String.join(" AND ",terms)+")");
        }
        return new Predicate("("+String.join(" OR ",disjunction)+")",args);
    }
}
