package com.asterion.nexus;

import java.util.*;

/** Private Unicode-codepoint unigram/bigram terms for languages where
 * unicode61's word tokenization cannot find substrings inside a sentence.
 * Original text is always retained and exact-match checked after ranking. */
public final class NexusCjkTerms {
    private NexusCjkTerms(){}
    private static final int CAP=50000;
    public static final class Terms{
        public final String text;
        public final boolean complete;
        final String scripts;
        Terms(String text,boolean complete,String scripts){this.text=text;this.complete=complete;this.scripts=scripts;}
    }
    static boolean cjk(int cp){
        return eligible(Character.UnicodeScript.of(cp));
    }
    private static boolean eligible(Character.UnicodeScript script){
        return script==Character.UnicodeScript.HAN||script==Character.UnicodeScript.HIRAGANA
            ||script==Character.UnicodeScript.KATAKANA||script==Character.UnicodeScript.HANGUL;
    }
    public static boolean contains(String value){
        return value!=null&&value.codePoints().anyMatch(NexusCjkTerms::cjk);
    }
    /** One written character can be a whole private Library word/title.
     * Only letters already eligible for the CJK unigram index qualify. */
    static boolean singleLibraryLetter(String value){
        if(value==null||value.isEmpty()||value.codePointCount(0,value.length())!=1)return false;
        int cp=value.codePointAt(0);
        return Character.isLetter(cp)&&cjk(cp);
    }
    /** Language evidence uses actual observed characters, not the
     * potentially truncated posting list. At most one per script. */
    static final class Scripts {
        private final EnumSet<Character.UnicodeScript> seen=EnumSet.noneOf(Character.UnicodeScript.class);
        private final StringBuilder sample=new StringBuilder();
        boolean add(int cp){
            if(!Character.isValidCodePoint(cp))return false;
            Character.UnicodeScript script=Character.UnicodeScript.of(cp);
            if(!eligible(script))return false;
            if(seen.add(script))sample.appendCodePoint(cp);
            return true;
        }
        void add(String text){
            for(int i=0;i<text.length();){
                int cp=text.codePointAt(i);i+=Character.charCount(cp);
                add(cp);
            }
        }
        boolean legacy(String terms){
            StringTokenizer tokens=new StringTokenizer(terms);
            while(tokens.hasMoreTokens()){
                String token=tokens.nextToken();
                if(token.startsWith("g"))continue;
                if(!token.startsWith("c"))return false;
                try{if(!add(Integer.parseInt(token.substring(1),16)))return false;}
                catch(NumberFormatException malformed){return false;}
            }
            return true;
        }
        String text(){return sample.toString();}
    }

    /** SQLite substr windows end on code-point boundaries. Keep the
     * predecessor across windows for bigrams, but not across separators. */
    static final class Builder {
        private final Set<String> tokens=new LinkedHashSet<>();
        private final Scripts scripts=new Scripts();
        private int previous=-1;
        private boolean complete=true;
        void append(String value){
            if(value==null)return;
            for(int i=0;i<value.length();){
                int cp=value.codePointAt(i);i+=Character.charCount(cp);
                if(!scripts.add(cp)){previous=-1;continue;}
                if(!complete)continue;
                tokens.add("c"+Integer.toHexString(cp));
                if(previous>=0)tokens.add("g"+Integer.toHexString(previous)+"x"+Integer.toHexString(cp));
                previous=cp;
                if(tokens.size()>CAP)complete=false;
            }
        }
        Terms finish(){return new Terms(String.join(" ",tokens),complete,scripts.text());}
    }
    public static Terms index(String value){
        Builder builder=new Builder();
        builder.append(value);
        return builder.finish();
    }
    public static String query(String value){
        // Generated terms contain only ASCII letters and digits, never user
        // FTS operators. FTS4 uses implicit AND between these exact tokens.
        return index(value).text;
    }
}
