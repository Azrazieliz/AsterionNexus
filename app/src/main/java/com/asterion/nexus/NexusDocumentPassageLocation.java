package com.asterion.nexus;

/** Streaming exact passage address, independent of source chunk boundaries.
 * A typed excerpt must be unique; a selection made in the source viewport
 * can instead identify the original UTF-16 position, even for repeated prose. */
final class NexusDocumentPassageLocation {
    record Match(long utf16Offset,long codePointOffset){}
    private final String literal;private final Long selected,selectedCodePoint;private final int[] prefix;
    private int matched;private long utf16,points;private char previous;private Match match;private boolean ambiguous;
    NexusDocumentPassageLocation(String literal,Long selected){this(literal,selected,null);}
    static NexusDocumentPassageLocation atCodePoint(String literal,long codePoint){return new NexusDocumentPassageLocation(literal,null,codePoint);}
    private NexusDocumentPassageLocation(String literal,Long selected,Long selectedCodePoint){
        if(literal.isEmpty()||selectedCodePoint!=null&&selectedCodePoint<0)throw new IllegalArgumentException("Invalid passage");
        this.literal=literal;this.selected=selected;this.selectedCodePoint=selectedCodePoint;prefix=new int[literal.length()];
        for(int i=1,j=0;i<literal.length();i++){
            while(j>0&&literal.charAt(i)!=literal.charAt(j))j=prefix[j-1];
            if(literal.charAt(i)==literal.charAt(j))j++;
            prefix[i]=j;
        }
    }
    void accept(String chunk){
        for(int i=0;i<chunk.length();i++){
            char c=chunk.charAt(i);utf16++;
            if(!Character.isLowSurrogate(c)||!Character.isHighSurrogate(previous))points++;
            previous=c;
            while(matched>0&&literal.charAt(matched)!=c)matched=prefix[matched-1];
            if(literal.charAt(matched)==c)matched++;
            if(matched==literal.length()){
                long start=utf16-literal.length();
                long pointStart=points-literal.codePointCount(0,literal.length());
                if((selected==null||selected==start)&&(selectedCodePoint==null||selectedCodePoint==pointStart)){
                    if(match!=null)ambiguous=true;
                    else match=new Match(start,pointStart);
                }
                matched=prefix[matched-1];
            }
        }
    }
    Match result(){return ambiguous?null:match;}
    boolean ambiguous(){return ambiguous;}
}
