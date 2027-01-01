package com.openlocal.office.core;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Literal filename search plus separator-tolerant matching. No inferred identity. */
public final class FgFilenameSearch {
    private static final Pattern SEPARATOR=Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private FgFilenameSearch(){}
    // Display and search only. Never use a folded name as a location, provider
    // key or content identity. Preserve whitespace in explicit literal filters.
    public static String fold(String value){
        if(value==null||value.isEmpty())return "";
        return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('ς','σ');
    }
    public static String needle(String value){
        return fold(value).trim();
    }
    public static String escapeLike(String value){
        return value.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");
    }
    public static List<String> tokens(String value){
        return words(needle(value));
    }
    private static List<String> words(String pattern){
        LinkedHashSet<String> unique=new LinkedHashSet<>();
        for(String word:SEPARATOR.split(pattern)){
            if(!word.isEmpty())unique.add(word);
        }
        return new ArrayList<>(unique);
    }
    public static int rank(String name,String value){
        return new Prepared(value).rank(name);
    }
    /** Reuse one normalized query across the viewport and later playback
     * pages. In particular, do not tokenize and normalize it in a comparator. */
    public static final class Prepared {
        private final String query;
        private final List<String> tokens;
        public Prepared(String value){
            query=needle(value);
            tokens=words(query);
        }
        public int rank(String name){
            return query.isEmpty()?0:rankFolded(needle(name));
        }
        public int rankFolded(String source){
            if(query.isEmpty()||source.equals(query))return 0;
            if(source.startsWith(query))return 1;
            if(source.contains(query))return 2;
            if(tokens.size()<2)return -1;
            for(String word:tokens)if(!source.contains(word))return -1;
            return 3;
        }
    }

    /** Exact same literal-or-all-words predicate for filename and internal
     * chapter lookups. A larger vocabulary uses one bound token-list value
     * and a correlated recursive CTE, avoiding SQLite's bind/expression
     * ceilings without silently changing the required conjunction.
     * The separator is impossible in a token extracted by SEPARATOR. */
    static String matchFolded(String column,String pattern,List<String> args){
        if(pattern.isEmpty())return "1";
        String test="instr("+column+",?)>0";
        args.add(pattern);
        List<String> words=words(pattern);
        if(words.size()<=1)return test;
        if(words.size()<=16){
            args.addAll(words);
            return "("+test+" OR ("+String.join(" AND ",Collections.nCopies(words.size(),test))+"))";
        }
        args.add(String.join("\u001f",words)+"\u001f");
        return "("+test+" OR NOT EXISTS (WITH RECURSIVE nxs_terms(tail,word) AS ("+
            "SELECT ?,'' UNION ALL SELECT substr(tail,instr(tail,char(31))+1),"+
            "substr(tail,1,instr(tail,char(31))-1) FROM nxs_terms WHERE tail<>'') "+
            "SELECT 1 FROM nxs_terms WHERE word<>'' AND coalesce(instr("+column+",word),0)=0))";
    }

    /** One bind order and ranking policy for all three filename indexes. The
     * legacy columns are only for standalone API 29 hosts of Rounder. */
    public enum Field {
        REGISTERED("nexus_fold_name(l.display_name)"),
        DOCUMENT("nexus_fold_name(name)"),
        CLOUD("nexus_fold_name(o.name)"),
        DEVICE_FOLDER("folded"),
        LEGACY_DOCUMENT("lookup"),
        LEGACY_CLOUD("o.needle"),
        LEGACY_DIRECTORY("needle");

        private final String column;
        Field(String column){this.column=column;}
        private String bound(String value){
            // Host API 29 has no scalar functions. Its materialized columns
            // were written with Locale.ROOT only, before compatibility fold.
            if(value==null)return "";
            return this==LEGACY_DOCUMENT||this==LEGACY_CLOUD||this==LEGACY_DIRECTORY?
                value.toLowerCase(Locale.ROOT):fold(value);
        }
        public String literal(String value,List<String> args){
            args.add(bound(value));
            return "instr("+column+",?)>0";
        }
        public String match(String query,List<String> args){
            return matchFolded(column,bound(query).trim(),args);
        }
        public String relevance(String query,List<String> args){
            String pattern=bound(query).trim();
            if(pattern.isEmpty())return "";
            Collections.addAll(args,pattern,pattern,pattern);
            return "CASE WHEN "+column+"=? THEN 0 WHEN instr("+column+",?)=1 THEN 1 "+
                "WHEN instr("+column+",?)>0 THEN 2 ELSE 3 END,";
        }
    }
}
