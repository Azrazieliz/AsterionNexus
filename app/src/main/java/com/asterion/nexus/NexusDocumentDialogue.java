package com.asterion.nexus;

import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact adjacent-source direct-speech witness. A first-person utterance
 * may be associated with an explicitly named reporting speaker, never
 * inferred from alternation, character popularity or the machine's answer.
 * Ambiguous/nested/cross-section speech does not establish attribution. */
final class NexusDocumentDialogue {
    record Report(String speaker,String utterance,NexusDocumentComprehensionCore.Anchor witness){}
    private static final String NAME="[\\p{Lu}][\\p{L}\\p{M}’'.-]*(?:[ \\t]+[\\p{Lu}][\\p{L}\\p{M}’'.-]*)*";
    private static final String VERB="(?i:said|asked|answered|replied|continued|remarked|declared|added|explained|went\\s+on|stated)";
    private static final Pattern BEFORE=Pattern.compile("("+NAME+")\\s+"+VERB+"\\s*[,.:;!?—]?\\s*$");
    private static final Pattern AFTER=Pattern.compile("^\\s*[,.;—]?\\s*("+NAME+")\\s+"+VERB+"(?=\\s*[,.;:!?—])");
    private static final Pattern AFTER_INVERTED=Pattern.compile("^\\s*[,.;—]?\\s*"+VERB+"\\s+("+NAME+")(?=\\s*[,.;:!?—])");
    private static final Pattern QUOTE=Pattern.compile("“[^“”]+”|\"[^\"\\r\\n]+\"");
    private static final Set<String> PRONOUN=Set.of("i","he","she","they","we","you","it","someone","somebody","nobody","everyone","everybody");
    private static final Set<String> CONNECTOR=Set.of("then","however","thereupon","thereafter","meanwhile","finally","presently","now","again","and","but");
    private final long maximumChars;private final Consumer<Report> observe;
    private final StringBuilder buffer=new StringBuilder();
    private NexusDocumentComprehensionCore.Anchor previous;private long start,processedEnd;
    NexusDocumentDialogue(long memory,Consumer<Report> observe){maximumChars=Math.max(0L,memory/4);this.observe=observe;}
    private static String folded(String s){return s.strip().toLowerCase(Locale.ROOT);}
    private record Attribution(String name,int from,int to){}
    private static Attribution match(Pattern p,String source,int origin){
        Matcher m=p.matcher(source);if(!m.find())return null;
        String name=m.group(1).strip();while(name.contains(" ")){
            int at=name.indexOf(' ');if(!CONNECTOR.contains(folded(name.substring(0,at))))break;name=name.substring(at+1).strip();
        }
        if(name.isBlank()||PRONOUN.contains(folded(name)))return null;
        return new Attribution(name,origin+m.start(),origin+m.end());
    }
    private static Attribution after(Pattern pattern,String suffix,int origin){
        Attribution attribution=match(pattern,suffix,origin);
        if(attribution==null)return null;
        // A new paragraph's named reporting clause can be the prefix to
        // that next quotation, not a suffix to the preceding speaker.
        String frame=suffix.substring(0,attribution.to()-origin);
        return frame.matches("(?s).*\\R[ \t]*\\R.*")?null:attribution;
    }
    private static Attribution choose(Attribution a,Attribution b){
        if(a==null)return b;if(b==null)return a;return folded(a.name()).equals(folded(b.name()))?a:null;
    }
    private void reset(){buffer.setLength(0);previous=null;start=processedEnd=0;}
    void accept(NexusDocumentComprehensionCore.Anchor a){
        if(a.source().isEmpty())return;
        boolean adjacent=previous!=null&&previous.section()==a.section()&&previous.title().equals(a.title())&&previous.coverage().equals(a.coverage())&&previous.endCodePoint()==a.startCodePoint();
        if(!adjacent){finish();reset();start=processedEnd=a.startCodePoint();}
        if(!Set.of("native_text","certified_rendered_text").contains(a.coverage())||a.source().length()>maximumChars){reset();return;}
        long stableEnd=previous==null?a.startCodePoint():previous.endCodePoint();
        if((long)buffer.length()+a.source().length()>maximumChars){
            // No incomplete quote or reporting frame is promoted when its
            // exact source cannot fit the actual dialogue workspace.
            finish();reset();start=processedEnd=a.startCodePoint();stableEnd=a.startCodePoint();
        }
        buffer.append(a.source());previous=a;evaluate(stableEnd);
        if(buffer.length()==0)start=a.endCodePoint();
    }
    void finish(){if(previous!=null)evaluate(previous.endCodePoint());}
    private void evaluate(long stableEnd){
        if(previous==null||buffer.isEmpty())return;
        String text=buffer.toString();Matcher quotes=QUOTE.matcher(text);int consumed=0;
        while(quotes.find()){
            long close=start+text.codePointCount(0,quotes.end());
            if(close>stableEnd)break;
            if(close<=processedEnd){consumed=quotes.end();continue;}
            String prefix=text.substring(consumed,quotes.start());String suffix=text.substring(quotes.end());
            // A preceding unmatched quotation opening may make this a
            // nested direct speech excerpt rather than a unique speaker.
            boolean nested=prefix.indexOf('“')>=0||prefix.indexOf('”')>=0||prefix.indexOf('"')>=0;
            int ownedEnd=quotes.end();
            if(!nested){
                Attribution before=match(BEFORE,prefix,consumed);
                Attribution after=choose(after(AFTER,suffix,quotes.end()),after(AFTER_INVERTED,suffix,quotes.end()));
                // A reporting suffix owns this utterance. Do not retain it
                // as a new prefix for the next speaker merely because the
                // book contains adjacent dialogue or continued quotations.
                if(after!=null)ownedEnd=Math.max(ownedEnd,after.to());
                Attribution speaker=choose(before,after);
                if(speaker!=null&&quotes.group().substring(1,quotes.group().length()-1).codePoints().noneMatch(c->c=='“'||c=='”'||c=='"')){
                    int from=before==null?quotes.start():Math.min(quotes.start(),before.from());
                    int to=after==null?quotes.end():Math.max(quotes.end(),after.to());
                    String literal=text.substring(from,to);String utterance=text.substring(quotes.start()+1,quotes.end()-1);
                    long absolute=start+text.codePointCount(0,from);
                    observe.accept(new Report(speaker.name(),utterance,new NexusDocumentComprehensionCore.Anchor(previous.section(),previous.title(),literal,absolute,absolute+literal.codePointCount(0,literal.length()),previous.coverage())));
                }
            }
            processedEnd=close;consumed=ownedEnd;
        }
        // A completed quote and its own reporting suffix no longer
        // participate in later attribution. New utterances require their
        // own explicit source witness.
        if(consumed>0){start+=text.codePointCount(0,consumed);buffer.delete(0,consumed);}
        // A quote-free source can be very long. The previous exact source
        // unit is the only one that can immediately precede the next quote.
        else if(text.indexOf('“')<0&&text.indexOf('"')<0&&previous!=null&&!previous.source().isBlank()&&text.length()>previous.source().length()){
            int remove=text.length()-previous.source().length();start+=text.codePointCount(0,remove);buffer.delete(0,remove);
        }
    }
}
