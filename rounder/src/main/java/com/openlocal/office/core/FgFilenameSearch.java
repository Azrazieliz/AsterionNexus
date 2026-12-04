package com.openlocal.office.core;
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
    public static String needle(String value){
        return value==null?"":value.trim().toLowerCase(Locale.ROOT);
    }
    public static String escapeLike(String value){
        return value.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");
    }
    public static List<String> tokens(String value){
        LinkedHashSet<String> unique=new LinkedHashSet<>();
        for(String word:SEPARATOR.split(needle(value))){
            if(!word.isEmpty())unique.add(word);
            if(unique.size()>16)return Collections.emptyList();
        }
        return new ArrayList<>(unique);
    }
    public static int rank(String name,String value){
        String source=needle(name), query=needle(value);
        if(query.isEmpty()||source.equals(query))return 0;
        if(source.startsWith(query))return 1;
        if(source.contains(query))return 2;
        List<String> words=tokens(value);
        if(!words.isEmpty()&&words.stream().allMatch(source::contains))return 3;
        return -1;
    }
}
