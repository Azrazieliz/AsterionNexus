package com.asterion.nexus;

import java.math.BigDecimal;
import java.math.MathContext;
import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only, source-grounded discourse and quantity reducer. Unlike FTS, this
 * consumes every selected source section, relates explicit propositions, and
 * performs operations over witnessed values. Native E07 contextual rankings
 * may inform retrieval, but never constitute a source fact. */
final class NexusDocumentComprehensionCore {
    enum Detail { BRIEF, DETAILED, COMPREHENSIVE;
        static Detail parse(String value) {
            if (value==null) return DETAILED;
            return switch(value.toLowerCase(Locale.ROOT)) {case "brief" -> BRIEF;case "comprehensive" -> COMPREHENSIVE;default -> DETAILED;};
        }
    }
    record Anchor(int section,String title,String source,long startCodePoint,long endCodePoint,String coverage) {
        Anchor {Objects.requireNonNull(title);Objects.requireNonNull(source);Objects.requireNonNull(coverage);
            if(section<0||startCodePoint<0||endCodePoint<startCodePoint||source.codePointCount(0,source.length())!=endCodePoint-startCodePoint)
                throw new IllegalArgumentException("Unbound source anchor");}
    }
    enum AggregateRow { DETAIL, TOTAL, SUBTOTAL, GRAND_TOTAL, SUM, AMBIGUOUS;
        private static final Pattern QUALIFIED=Pattern.compile("^(?:grand[- ]total|sub[- ]?total|total|sum)\\s+(.+)$");
        static AggregateRow literal(String label,String header,String unit){
            // Exact whole structural labels are definitive. A qualified
            // prefix may be a summary or an ordinary entity name; an exact
            // shared metric token warrants abstention, never promotion.
            String normalized=folded(label==null?"":label).strip().replaceAll("\\s+"," ").replaceFirst("\\s*:$","");
            AggregateRow whole=switch(normalized){case "total"->TOTAL;case "subtotal","sub-total","sub total"->SUBTOTAL;case "grand total","grand-total"->GRAND_TOTAL;case "sum"->SUM;default->DETAIL;};
            if(whole!=DETAIL)return whole;
            Matcher prefix=QUALIFIED.matcher(normalized);
            if(!prefix.matches()||header==null||header.isBlank())return DETAIL;
            Set<String> metric=literalWords(header);
            if(unit!=null)metric.removeAll(literalWords(unit));
            metric.retainAll(literalWords(prefix.group(1)));
            return metric.isEmpty()?DETAIL:AMBIGUOUS;
        }
        private static Set<String> literalWords(String source){
            Set<String> words=new HashSet<>();Matcher m=WORD.matcher(folded(source));
            while(m.find())if(!STOP.contains(m.group()))words.add(m.group());return words;
        }
        String display(){return name().toLowerCase(Locale.ROOT).replace('_',' ');}
    }
    record Cell(String table,long row,long column,String field,String header,String rowLabel,String unit,Anchor headerWitness,Anchor rowWitness,AggregateRow aggregate) {
        Cell {Objects.requireNonNull(aggregate);if(aggregate!=AggregateRow.literal(rowLabel,header,unit))throw new IllegalArgumentException("Unbound source aggregate label");}
        Cell(String table,long row,long column,String field,String header,String rowLabel,String unit,Anchor headerWitness,Anchor rowWitness){this(table,row,column,field,header,rowLabel,unit,headerWitness,rowWitness,AggregateRow.literal(rowLabel,header,unit));}
        Cell(String table,long row,long column,String field,String header,String rowLabel,String unit){this(table,row,column,field,header,rowLabel,unit,null,null);}
    }
    record Evidence(Anchor anchor,Cell cell) {}
    record Output(String text,List<Anchor> citations,int sections,long sourceCodePoints,long units,long uncoveredSections,boolean reduced,String method) {}
    interface Scan {void scan(Consumer<Evidence> consumer) throws Exception;}
    record NativeArgument(String role,String form,String value){
        NativeArgument{if(role==null||role.isBlank()||!Set.of("entity","literal","claim").contains(form)||value==null)throw new IllegalArgumentException("Invalid acquired argument");}
    }
    record NativeClaim(Anchor anchor,String parser,String predicate,String scope,boolean negative,String commitment,String speaker,List<NativeArgument> arguments,boolean crossWindowUnknown){
        NativeClaim{
            Objects.requireNonNull(anchor);Objects.requireNonNull(arguments);arguments=List.copyOf(arguments);
            if(!parser.matches("[0-9a-f]{64}")||predicate.isBlank()||scope.isBlank()||!Set.of("asserted","quoted","hypothetical").contains(commitment)||
                (commitment.equals("quoted")&&(speaker==null||speaker.isBlank()))||(!commitment.equals("quoted")&&speaker!=null))throw new IllegalArgumentException("Invalid acquired claim witness");
        }
        Set<String> terms(){Set<String> out=NexusDocumentComprehensionCore.terms(anchor.source()+" "+predicate);for(NativeArgument arg:arguments)if(!arg.form().equals("claim"))out.addAll(NexusDocumentComprehensionCore.terms(arg.value()));return out;}
    }
    /** Actual progressive source extent and independent parser/encoder
     * coverage. Successful but unresolved parser readback still counts as a
     * read, not a recognized claim. Resource failures remain visible. */
    record NativeCoverage(long windows,long sourcePoints,long readablePoints,long parserPoints,long encoderPoints,long observedClaims,int retainedClaims,String limitation){
        NativeCoverage{if(windows<0||sourcePoints<0||readablePoints<0||readablePoints>sourcePoints||parserPoints<0||parserPoints>readablePoints||encoderPoints<0||encoderPoints>readablePoints||observedClaims<0||retainedClaims<0||retainedClaims>observedClaims)throw new IllegalArgumentException("Invalid acquired coverage");Objects.requireNonNull(limitation);}
    }
    record LocalCoverage(long eligiblePoints,long retainedPoints,String limitation){
        LocalCoverage{if(eligiblePoints<0||retainedPoints<0||retainedPoints>eligiblePoints)throw new IllegalArgumentException("Invalid literal context coverage");Objects.requireNonNull(limitation);}
    }
    record ContextEvidence(Map<Anchor,Double> ranks,List<NativeClaim> claims,NativeCoverage coverage,Map<Anchor,Double> localRanks,LocalCoverage localCoverage){
        ContextEvidence{ranks=Map.copyOf(ranks);claims=List.copyOf(claims);localRanks=Map.copyOf(localRanks);
            if(localRanks.values().stream().anyMatch(v->!Double.isFinite(v)||v<=0||v>1))throw new IllegalArgumentException("Invalid literal context resemblance");}
        ContextEvidence(Map<Anchor,Double> ranks,List<NativeClaim> claims,NativeCoverage coverage){this(ranks,claims,coverage,Map.of(),null);}
        ContextEvidence(Map<Anchor,Double> ranks,List<NativeClaim> claims){this(ranks,claims,null);}
        ContextEvidence withLocal(Map<Anchor,Double> ranks,LocalCoverage coverage){return new ContextEvidence(this.ranks,claims,this.coverage,ranks,coverage);}
        static ContextEvidence empty(){return new ContextEvidence(Map.of(),List.of());}
    }
    interface ContextRanking {ContextEvidence evidence(String question,List<Anchor> anchors) throws Exception;}
    interface ProgressiveContext {ContextEvidence evidence(String question,Scan scan,Consumer<Evidence> projection)throws Exception;}
    /** Group exact adjacent scalar spans under the acquired Writer's actual
     * request aperture and the phone's measured Java batch memory. Each
     * source unit is emitted once to the projection reducer independently of
     * native availability. No fixed source count, no document rescan, and no
     * native lease remains held while the original viewer decodes pages. */
    record SourceWindow(Anchor anchor,boolean leftBoundary,boolean rightBoundary){}
    static final class ProgressiveWindows {
        final long batchGrant;final int maximumScalars;final Consumer<List<SourceWindow>> consume;
        final ArrayList<SourceWindow> batch=new ArrayList<>();final StringBuilder current=new StringBuilder();
        Anchor first,previous;boolean leftBoundary,rightBoundary;long currentEnd,batchBytes,windows,sourcePoints,readablePoints;
        ProgressiveWindows(int maximumScalars,long batchGrant,Consumer<List<SourceWindow>> consume){
            if(maximumScalars<1||batchGrant<1024)throw new IllegalArgumentException("Insufficient document window grant");
            // Every Unicode scalar can occupy two UTF-16 code units. Leave
            // envelope overhead for the exact anchor and its source text.
            this.maximumScalars=(int)Math.min(maximumScalars,Math.max(1L,(batchGrant-768L)/4L));this.batchGrant=batchGrant;this.consume=consume;
        }
        private static boolean sentenceEnd(String text){String visible=text.stripTrailing();if(visible.isEmpty())return false;int cp=visible.codePointBefore(visible.length());return cp=='.'||cp=='!'||cp=='?'||cp==0x3002||cp==0xff01||cp==0xff1f||text.endsWith("\n\n");}
        void accept(Anchor anchor){
            if(anchor.source().isEmpty())return;
            boolean adjacent=previous!=null&&previous.section()==anchor.section()&&previous.title().equals(anchor.title())&&previous.coverage().equals(anchor.coverage())&&previous.endCodePoint()==anchor.startCodePoint();
            if(first!=null&&!adjacent)window();
            int charAt=0;long pointAt=anchor.startCodePoint();
            while(charAt<anchor.source().length()){
                if(first==null){first=new Anchor(anchor.section(),anchor.title(),"",pointAt,pointAt,anchor.coverage());currentEnd=pointAt;
                    leftBoundary=pointAt==0&&previous==null&&anchor.section()==0||charAt==0&&previous!=null&&sentenceEnd(previous.source())&&(adjacent||pointAt==0);}
                int capacity=maximumScalars-Math.toIntExact(currentEnd-first.startCodePoint());
                int count=Math.min(capacity,Math.toIntExact(anchor.endCodePoint()-pointAt));
                int charEnd=anchor.source().offsetByCodePoints(charAt,count);current.append(anchor.source(),charAt,charEnd);
                currentEnd=Math.addExact(currentEnd,count);pointAt+=count;charAt=charEnd;
                rightBoundary=charAt==anchor.source().length()&&sentenceEnd(anchor.source());
                if(currentEnd-first.startCodePoint()==maximumScalars)window();
            }
            previous=anchor;
        }
        private void window(){
            if(first==null)return;Anchor anchor=new Anchor(first.section(),first.title(),current.toString(),first.startCodePoint(),currentEnd,first.coverage());
            current.setLength(0);first=null;long points=anchor.endCodePoint()-anchor.startCodePoint();sourcePoints=Math.addExact(sourcePoints,points);windows=Math.addExact(windows,1L);
            if(anchor.source().isBlank())return;readablePoints=Math.addExact(readablePoints,points);
            long cost=768L+2L*(anchor.source().length()+anchor.title().length()+anchor.coverage().length());
            // An unusually large metadata label cannot consume a second
            // batch: process the one already existing bound anchor alone.
            if(!batch.isEmpty()&&cost>batchGrant-batchBytes)flushBatch();
            batch.add(new SourceWindow(anchor,leftBoundary,rightBoundary));batchBytes=Math.addExact(batchBytes,cost);if(batchBytes>=batchGrant)flushBatch();
        }
        private void flushBatch(){if(batch.isEmpty())return;consume.accept(List.copyOf(batch));batch.clear();batchBytes=0;}
        void finish(){window();flushBatch();}
    }
    private static final Set<String> STOP=Set.of("a","an","the","and","or","of","to","in","is","are","was","were","be","been","being","do","does","did","can","could","would","should","will","have","has","had","i","you","it","that","this","these","those","they","their","its","for","by","from","at","on","with","as","what","which","who","whose","why","where","when","how","please","about","me","tell","explain","compare","between","more","less","most","many","much","total","sum","average","mean","difference","highest","lowest","minimum","maximum","count","calculate","change","increase","decrease","percent","percentage","overall","together","each","all","document","section","page","according","across","both","text","source","answer","summary","summarize","summarise","find","list","show");
    private static final Pattern WORD=Pattern.compile("[\\p{L}\\p{N}\\p{M}]+(?:[-’'][\\p{L}\\p{N}\\p{M}]+)*");
    private static final Pattern CONDITION=Pattern.compile("(?i)\\b(if|unless|except(?: when| for)?|provided that|only if|subject to|notwithstanding|although|however|but|may|might|could|planned|proposed|estimated|approximately|not|never|no longer|uncertain)\\b");
    private static final Pattern CAUSE=Pattern.compile("(?i)^(.+?)\\s+(because|due to|as a result of|owing to|therefore|thus|consequently|resulted in|led to|caused)\\s+(.+)$");
    private static final Pattern TIME=Pattern.compile("(?i)\\b(before|after|during|until|since|then|subsequently|previously|later|earlier|by \\d|on \\d|in (?:19|20)\\d{2})\\b");
    private static final Pattern COPULA=Pattern.compile("(?i)^(.+?)\\s+(is|are|was|were|has|have|had|contains|contain|includes|include|equals|equal|requires|require|means|mean|depends on|consists of|belongs to|reports to|works for|works with|must|shall)\\s+(.+)$");
    private static final Pattern DECLARATIVE=Pattern.compile("(?i)^(.+?)\\s+(increased|decreased|rose|fell|declined|grew|dropped|changed|recorded|reported|received|reached|began|ended|started|completed|approved|rejected|remained|became|occurred|failed|succeeded|requires|produces|supports|prevents|allows|allows for)\\s+(.+)$");
    private static final String DECIMAL_LITERAL="[+−-]?(?:(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?|\\.\\d+)(?:[eE][+−-]?\\d+)?";
    private static final Pattern VALUE=Pattern.compile("(?<![\\p{L}\\p{N}.])("+DECIMAL_LITERAL+")(?:\\s*(%|USD|EUR|GBP|JPY|€|\\$|£|kg|mg|g|km|cm|mm|m|ms|seconds?|minutes?|hours?|days?|years?|items?|units?|people|patients?|participants?|cases?|samples?|kWh|MWh|GB|MB|million|billion|thousand))?(?![\\p{L}\\p{N}.])",Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
    private static final Pattern SIMPLE_QUANTITY=Pattern.compile("(?i)^\\s*([$€£])?\\s*("+DECIMAL_LITERAL+")\\s*(%|[\\p{L}]+)?\\s*$");
    private static final Pattern LEADING_IF=Pattern.compile("(?i)^(if|unless|provided that|although|when|while)\\s+(.+?),\\s+(.+)$");
    private static final Pattern COMPARISON=Pattern.compile("(?i)\\b(from)\\s+("+DECIMAL_LITERAL+")(?:\\s+([\\p{L}%]+))?\\s+to\\s+("+DECIMAL_LITERAL+")(?:\\s+([\\p{L}%]+))?(?![\\p{L}\\p{N}]|\\.\\d)");
    private static final String TRANSITION_NUMBER=DECIMAL_LITERAL;
    private static final String TRANSITION_UNIT="%|USD|EUR|GBP|JPY|€|\\$|£|kg|mg|g|km|cm|mm|m|ms|seconds?|minutes?|hours?|days?|years?|items?|units?|people|patients?|participants?|cases?|samples?|kWh|MWh|GB|MB|million|billion|thousand|M|K|B";
    private static final Pattern TRANSITION=Pattern.compile("(?iu)(?<![\\p{L}\\p{N}.])(?:(from)\\s+)?("+TRANSITION_NUMBER+")\\s*("+TRANSITION_UNIT+")?\\s*(→|->|to)\\s*("+TRANSITION_NUMBER+")\\s*("+TRANSITION_UNIT+")?(?![\\p{L}\\p{N}]|\\.\\d)");
    private static String transitionUnit(String value){
        // A compact capital M/K/B is a source literal unless an unambiguous
        // surrounding unit was provided; never silently convert M to metres.
        if(Set.of("M","K","B").contains(value==null?"":value))return value;
        return normalizedUnit(value);
    }
    private static List<Quantity> labelledTransitions(Fact fact,Set<String> desired){
        Anchor origin=fact.anchor();String literal=origin.source();Matcher matches=TRANSITION.matcher(literal);
        ArrayList<Quantity> result=new ArrayList<>();int priorEnd=0;
        while(matches.find()){
            if(matches.group(4).equalsIgnoreCase("to")&&matches.group(1)==null){priorEnd=matches.end();continue;}
            // Every pair keeps its own immediate metric name, so adjacent
            // precision and recall or unrelated before/after figures cannot
            // be silently combined. Delimiter boundaries are source-exact.
            int start=matches.start();while(start>priorEnd&&",;:.\n".indexOf(literal.charAt(start-1))<0)start--;
            while(start<matches.start()&&Character.isWhitespace(literal.charAt(start)))start++;
            String label=literal.substring(start,matches.start()).strip().replaceFirst("^[-•*]+\\s*", "");
            String first=transitionUnit(matches.group(3)),second=transitionUnit(matches.group(6));
            if(first.isEmpty())first=second;if(second.isEmpty())second=first;
            if(!label.isBlank()&&relevance(desired,terms(label))>0&&compatible(first,second)){
                int end=matches.end();while(end>start&&Character.isWhitespace(literal.charAt(end-1)))end--;
                long a=Math.addExact(origin.startCodePoint(),literal.codePointCount(0,start)),z=Math.addExact(origin.startCodePoint(),literal.codePointCount(0,end));
                Anchor witness=new Anchor(origin.section(),origin.title(),literal.substring(start,end),a,z,origin.coverage());
                String metric="source transition / "+folded(label);
                BigDecimal before=number(matches.group(2)),after=number(matches.group(5));
                result.add(new Quantity(before,first,witness,label+" (before)",metric,!fact.qualification().isEmpty(),List.of(origin)));
                result.add(new Quantity(after,second,witness,label+" (after)",metric,!fact.qualification().isEmpty(),List.of(origin)));
            }
            priorEnd=matches.end();
        }
        return result;
    }

    private enum Kind { DIRECT, RELATION, CAUSE, CONDITION, CHRONOLOGY, QUANTITY, TEXT }
    private record Fact(Anchor anchor,String subject,String predicate,String value,String qualification,Kind kind,Set<String> words) {
        String rendering(){
            // Preserve explicit modals, negation, reported speech and all
            // qualifiers. Do not recast an inferred conditional as a fact.
            if(kind==Kind.CAUSE) return "Stated relationship: "+subject+" "+predicate+" "+value;
            if(kind==Kind.CONDITION)return "Qualified statement: "+anchor.source().strip();
            if(kind==Kind.CHRONOLOGY)return "Chronology: "+anchor.source().strip();
            if(kind==Kind.RELATION||kind==Kind.DIRECT||kind==Kind.QUANTITY)return subject+" "+predicate+" "+value;
            return anchor.source().strip();
        }
    }
    private record CellIdentity(String table,long row,long column){}
    private record Quantity(BigDecimal number,String unit,Anchor anchor,String label,String metric,boolean qualified,List<Anchor> context,CellIdentity cell) {
        Quantity(BigDecimal number,String unit,Anchor anchor,String label,String metric,boolean qualified,List<Anchor> context){
            this(number,unit,anchor,label,metric,qualified,context,null);
        }
    }
    private record Candidate(Fact fact,double score) {}
    private record Reported(NexusDocumentDialogue.Report report,double score,long bytes){}
    private static final Pattern EXPLICIT_CHOICE=Pattern.compile("(?i)^which\\s+(.+?)\\s+(?:did|do|does|is|are|was|were|has|have|had|can|could|will|would|should)\\b");
    private static String folded(String text){return Normalizer.normalize(text,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);}
    private static Set<String> terms(String text){
        LinkedHashSet<String> result=new LinkedHashSet<>();Matcher m=WORD.matcher(folded(text));
        while(m.find()){String w=m.group();if(!STOP.contains(w)&&w.codePointCount(0,w.length())>1){result.add(w);
            // Minimal grammatical correspondence, not an asserted synonym.
            if(w.length()>4&&w.endsWith("ies"))result.add(w.substring(0,w.length()-3)+"y");
            else if(w.length()>4&&w.endsWith("s")&&!w.endsWith("ss"))result.add(w.substring(0,w.length()-1));
        }}return result;
    }
    private static String qualification(String literal){
        if(literal.matches("(?is).*[\"“”].*")||literal.matches("(?is).*\\b(according to|claimed|said|supposed|hypothetical|assumed|alleged)\\b.*"))return "attributed or hypothetical";
        Matcher m=CONDITION.matcher(literal);return m.find()?m.group():"";
    }
    private static Fact fact(Evidence item){
        Anchor a=item.anchor();String literal=a.source().strip().replaceAll("\\s+"," ");Set<String> words=terms(literal);
        if(item.cell()!=null){Cell c=item.cell();String label=(c.rowLabel().isBlank()?"Row "+c.row():c.rowLabel())+" · "+(c.header().isBlank()?"column "+c.column():c.header());
            words.addAll(terms(label));words.addAll(terms(c.table()));
            String displayed=literal;
            if(c.field().equals("structured_empty")||c.field().equals("empty_value"))displayed="an explicitly empty value";
            else if(c.field().equals("structured_whitespace"))displayed="a retained whitespace-only value ("+a.source().codePointCount(0,a.source().length())+" characters)";
            return new Fact(a,label,c.field().equals("formula")?"contains stored formula":"is recorded as",displayed,"",Kind.DIRECT,words);}
        String q=qualification(literal);Matcher lead=LEADING_IF.matcher(literal);if(lead.matches())return new Fact(a,lead.group(3),lead.group(1),lead.group(2),lead.group(1),Kind.CONDITION,words);
        Matcher cause=CAUSE.matcher(literal);if(cause.matches())return new Fact(a,cause.group(1),cause.group(2),cause.group(3),q,Kind.CAUSE,words);
        Matcher relation=COPULA.matcher(literal);if(!relation.matches()){relation=DECLARATIVE.matcher(literal);}
        if(relation.matches())return new Fact(a,relation.group(1),relation.group(2),relation.group(3),q,
            !q.isEmpty()?Kind.CONDITION:TIME.matcher(literal).find()?Kind.CHRONOLOGY:VALUE.matcher(literal).find()?Kind.QUANTITY:Kind.RELATION,words);
        return new Fact(a,"","",literal,q,TIME.matcher(literal).find()?Kind.CHRONOLOGY:Kind.TEXT,words);
    }
    /** Split without losing a scalar even at a large, punctuation-free
     * section boundary. The caller supplies codepoint-safe chunks and this
     * assembler emits bounded source units for discourse observation. */
    static final class Sentences {
        private final int section;private final String title,coverage;private final Consumer<Evidence> out;
        private final StringBuilder carry=new StringBuilder();private long start;
        Sentences(int section,String title,String coverage,Consumer<Evidence> out){this.section=section;this.title=title;this.coverage=coverage;this.out=out;}
        void accept(String value){
            if(value==null)throw new IllegalArgumentException("Missing source chunk");
            carry.append(value);if(carry.length()>=4096)flush(false);
        }
        private void emit(String value){
            long extent=value.codePointCount(0,value.length());if(extent>0)out.accept(new Evidence(new Anchor(section,title,value,start,start+extent,coverage),null));start+=extent;
        }
        private void flush(boolean end){
            String pending=carry.toString();BreakIterator it=BreakIterator.getSentenceInstance(Locale.ROOT);it.setText(pending);
            int from=it.first(),until=it.next();
            while(until!=BreakIterator.DONE&&(end||until<pending.length())){
                String value=pending.substring(from,until);
                // A section may contain a very long unpunctuated record.
                // Bound each observation, not the amount of source scanned.
                split(value);from=until;until=it.next();
            }
            String suffix=pending.substring(from);carry.setLength(0);
            if(end){split(suffix);return;}
            while(suffix.length()>8192){int boundary=4096;if(Character.isHighSurrogate(suffix.charAt(boundary-1)))boundary--;
                emit(suffix.substring(0,boundary));suffix=suffix.substring(boundary);}
            carry.append(suffix);
        }
        private void split(String value){
            int at=0;while(at<value.length()){
                int next=(int)Math.min((long)value.length(),(long)at+8192L);if(next<value.length()&&Character.isHighSurrogate(value.charAt(next-1)))next--;
                // A visual PDF line-wrap is not a semantic boundary. Split
                // paragraphs and retain every newline in the actual witness.
                for(int line=at;line<next;){int nl=value.indexOf("\n\n",line);int limit=nl>=0&&nl+1<next?nl+2:next;emit(value.substring(line,limit));line=limit;}
                at=next;
            }
        }
        void finish(){flush(true);}
    }
    private static final Comparator<Candidate> LOWEST=Comparator.comparingDouble(Candidate::score)
        .thenComparing((Candidate c)->c.fact().anchor().section(),Comparator.reverseOrder())
        .thenComparing((Candidate c)->c.fact().anchor().startCodePoint(),Comparator.reverseOrder());
    private static final Comparator<Fact> SOURCE_ORDER=Comparator.comparingInt((Fact f)->f.anchor().section()).thenComparingLong(f->f.anchor().startCodePoint());
    /** The grant bounds response evidence retained in memory, not document
     * input. All input is scanned; reduction only affects presentation and
     * is explicitly reported. */
    private static final class Retained {
        final PriorityQueue<Candidate> queue=new PriorityQueue<>(LOWEST);final long maximum;long used,considered;
        Retained(long maximum){this.maximum=Math.max(1024,maximum);}
        long bytes(Fact f){return 512L+2L*(f.anchor().source().length()+f.subject().length()+f.predicate().length()+f.value().length()+f.anchor().title().length())+f.words().stream().mapToLong(w->64L+w.length()*2L).sum();}
        void add(Fact fact,double score){
            considered++;long cost=bytes(fact);if(cost>maximum)return;
            Candidate row=new Candidate(fact,score);
            if(used+cost>maximum&&!queue.isEmpty()&&LOWEST.compare(row,queue.peek())<=0)return;
            while(used+cost>maximum&&!queue.isEmpty())used-=bytes(queue.remove().fact());
            queue.add(row);used+=cost;
        }
        List<Candidate> rows(){ArrayList<Candidate> out=new ArrayList<>(queue);out.sort(LOWEST.reversed());return out;}
    }
    /** Bound acquired evidence by actual bytes while still assimilating every
     * admitted window. Late stronger evidence evicts earlier weaker evidence.
     * Similarity normalization uses the complete successfully represented
     * cohort's online mean, not a misleading per-batch rank. */
    static final class ProgressiveEvidence {
        private record Rank(Anchor anchor,double score,long bytes){}
        private record Claim(NativeClaim claim,double score,long bytes){}
        final long rankGrant,claimGrant;final Set<String> wanted;
        final PriorityQueue<Rank> ranks=new PriorityQueue<>(Comparator.comparingDouble(Rank::score).thenComparing((Rank r)->r.anchor().section(),Comparator.reverseOrder()).thenComparing((Rank r)->r.anchor().startCodePoint(),Comparator.reverseOrder()));
        final PriorityQueue<Claim> claims=new PriorityQueue<>(Comparator.comparingDouble(Claim::score).thenComparing((Claim c)->c.claim().anchor().section(),Comparator.reverseOrder()).thenComparing((Claim c)->c.claim().anchor().startCodePoint(),Comparator.reverseOrder()));
        final Set<NativeClaim> seen=new HashSet<>();long rankBytes,claimBytes,scoreCount,observedClaims,parserPoints,encoderPoints;double mean;
        String limitation="";
        ProgressiveEvidence(String question,long memory){wanted=terms(question==null?"":question);rankGrant=Math.max(1024L,memory/8);claimGrant=Math.max(1024L,memory/4);}
        void parserRead(Anchor observed,List<NativeClaim> read){parserRead(observed,read,read.size());}
        void parserRead(Anchor observed,List<NativeClaim> read,long observedCount){
            if(observedCount<read.size())throw new IllegalArgumentException("Invalid acquired observation count");
            parserPoints=Math.addExact(parserPoints,observed.endCodePoint()-observed.startCodePoint());observedClaims=Math.addExact(observedClaims,observedCount);
            for(NativeClaim claim:read){
                if(claim.anchor().section()!=observed.section()||!claim.anchor().title().equals(observed.title())||!claim.anchor().coverage().equals(observed.coverage())||claim.anchor().startCodePoint()<observed.startCodePoint()||claim.anchor().endCodePoint()>observed.endCodePoint())throw new IllegalArgumentException("Acquired claim escaped its source window");
                int from=observed.source().offsetByCodePoints(0,Math.toIntExact(claim.anchor().startCodePoint()-observed.startCodePoint()));int to=observed.source().offsetByCodePoints(0,Math.toIntExact(claim.anchor().endCodePoint()-observed.startCodePoint()));
                if(!observed.source().substring(from,to).equals(claim.anchor().source()))throw new IllegalArgumentException("Acquired claim source changed");
                if(seen.contains(claim))continue;
                long bytes=768L+2L*(claim.anchor().source().length()+claim.anchor().title().length()+claim.predicate().length()+claim.scope().length()+(claim.speaker()==null?0:claim.speaker().length()))+claim.arguments().stream().mapToLong(a->128L+2L*(a.role().length()+a.value().length())).sum();
                double score=relevance(wanted,claim.terms())*16+(claim.negative()||!claim.commitment().equals("asserted")?1.5:0.0)+Math.log1p(claim.arguments().size());
                Claim value=new Claim(claim,score,bytes);if(bytes>claimGrant)continue;
                if(claimBytes+bytes>claimGrant&&!claims.isEmpty()&&claims.comparator().compare(value,claims.peek())<=0)continue;
                while(claimBytes+bytes>claimGrant&&!claims.isEmpty()){Claim drop=claims.remove();claimBytes-=drop.bytes();seen.remove(drop.claim());}
                claims.add(value);seen.add(claim);claimBytes+=bytes;
            }
        }
        void encoderRead(Anchor anchor,double similarity){
            if(!Double.isFinite(similarity)||similarity<-1.0||similarity>1.0)throw new IllegalArgumentException("Invalid acquired similarity");
            encoderPoints=Math.addExact(encoderPoints,anchor.endCodePoint()-anchor.startCodePoint());scoreCount++;mean+=(similarity-mean)/scoreCount;
            long bytes=512L+2L*(anchor.source().length()+anchor.title().length()+anchor.coverage().length());Rank candidate=new Rank(anchor,similarity,bytes);
            if(bytes>rankGrant)return;
            if(rankBytes+bytes>rankGrant&&!ranks.isEmpty()&&ranks.comparator().compare(candidate,ranks.peek())<=0)return;
            while(rankBytes+bytes>rankGrant&&!ranks.isEmpty())rankBytes-=ranks.remove().bytes();ranks.add(candidate);rankBytes+=bytes;
        }
        void limited(String reason){if(reason!=null&&!reason.isBlank()&&limitation.isEmpty())limitation=reason;}
        ContextEvidence finish(long windows,long points,long readable){
            LinkedHashMap<Anchor,Double> scores=new LinkedHashMap<>();ArrayList<Rank> sorted=new ArrayList<>(ranks);sorted.sort(ranks.comparator().reversed());
            if(scoreCount>=2)for(Rank rank:sorted)if(rank.score()>0&&rank.score()-mean>1e-9)scores.put(rank.anchor(),Math.max(0,Math.min(1,(rank.score()-mean)/Math.max(1e-9,1-mean))));
            ArrayList<Claim> observed=new ArrayList<>(claims);observed.sort(claims.comparator().reversed());List<NativeClaim> values=observed.stream().map(Claim::claim).toList();
            return new ContextEvidence(scores,values,new NativeCoverage(windows,points,readable,parserPoints,encoderPoints,observedClaims,values.size(),limitation));
        }
    }
    private static double relevance(Set<String> desired,Set<String> words){if(desired.isEmpty())return 0;int hits=0;for(String term:desired)if(words.contains(term))hits++;return (double)hits/desired.size();}
    private static double importance(Fact fact){double value=switch(fact.kind()){case CAUSE,CONDITION -> 3.2;case QUANTITY,CHRONOLOGY -> 2.8;case RELATION,DIRECT -> 2;case TEXT -> 0.6;};
        if(!fact.qualification().isEmpty())value+=0.7;
        if(fact.anchor().coverage().startsWith("ocr_")||fact.anchor().coverage().equals("native_ocr"))value-=0.5;
        if(fact.anchor().source().length()>768)value-=0.25;
        return value;
    }
    private static String qmode(String query){String q=folded(query);
        String aggregate="(?:grand total|total|subtotal|sub-total|sum)";
        String stated="(?:reported|recorded|stated|shown|listed|declared)";
        boolean explicitReported=q.matches("(?s).*\\b"+stated+"\\s+"+aggregate+"\\b.*")||
            q.matches("(?s).*\\b"+aggregate+"\\b.*\\b(?:is|was|are|were|has been|have been)\\s+"+stated+"\\b.*")||
            q.matches("(?s).*\\b(?:report|record|state|show|list|declare)\\s+(?:as\\s+)?(?:the\\s+)?"+aggregate+"\\b.*");
        if(explicitReported&&!q.matches("(?s).*\\b(calculate|compute|recompute|recalculate|derive|add together|sum up)\\b.*"))return "reported_aggregate";
        if(q.matches("(?s).*\\b(percent|percentage)\\b.*\\b(change|increase|decrease|difference|growth)\\b.*")||q.matches("(?s).*\\b(change|increase|decrease|difference|growth)\\b.*\\b(percent|percentage)\\b.*"))return "percent";
        if(q.matches("(?s).*\\b(total|sum|add together)\\b.*")||q.matches("(?s).*\\bcombined\\b.*"))return "sum";
        if(q.matches("(?s).*\\b(average|mean)\\b.*"))return "average";
        if(q.matches("(?s).*\\b(highest|maximum|largest)\\b.*"))return "max";
        if(q.matches("(?s).*\\b(lowest|minimum|smallest)\\b.*"))return "min";
        if(q.matches("(?s).*\\b(difference|subtract|how much more|how much less|change|increase|decrease)\\b.*"))return "difference";
        if(q.matches("(?s).*\\b(compare|comparison|versus)\\b.*"))return "compare";
        if(q.matches("(?s).*\\b(why|cause|reason|led to)\\b.*"))return "why";
        if(q.matches("(?s).*\\b(when|timeline|chronology|sequence)\\b.*"))return "when";
        return "fact";
    }
    private static BigDecimal number(String literal){try{return new BigDecimal(literal.replace(",", "").replace('−','-'));}catch(NumberFormatException unsupported){return null;}}
    private static String normalizedUnit(String unit){if(unit==null||unit.isBlank())return "";return switch(folded(unit)){case "$", "usd"->"USD";case "€", "eur"->"EUR";case "£", "gbp"->"GBP";case "jpy"->"JPY";case "seconds"->"second";case "minutes"->"minute";case "hours"->"hour";case "days"->"day";case "years"->"year";case "items"->"item";case "units"->"unit";case "cases"->"case";case "patients"->"patient";case "participants"->"participant";case "samples"->"sample";default->folded(unit);};}
    /** Exact dimensional transformations only. Currency, ambiguous storage
     * conventions, calendar periods and unrelated measures cannot be converted.
     * Base values use exact decimal multiplication; source values are retained. */
    private record Measure(String dimension,String base,BigDecimal factor){}
    private static Measure scale(String unit){
        return switch(unit){
            case "mg"->new Measure("mass","g",new BigDecimal("0.001"));
            case "g"->new Measure("mass","g",BigDecimal.ONE);
            case "kg"->new Measure("mass","g",BigDecimal.valueOf(1000));
            case "mm"->new Measure("length","m",new BigDecimal("0.001"));
            case "cm"->new Measure("length","m",new BigDecimal("0.01"));
            case "m"->new Measure("length","m",BigDecimal.ONE);
            case "km"->new Measure("length","m",BigDecimal.valueOf(1000));
            case "ms"->new Measure("elapsed time","second",new BigDecimal("0.001"));
            case "second"->new Measure("elapsed time","second",BigDecimal.ONE);
            case "minute"->new Measure("elapsed time","second",BigDecimal.valueOf(60));
            case "hour"->new Measure("elapsed time","second",BigDecimal.valueOf(3600));
            default->new Measure("literal unit:"+unit,unit,BigDecimal.ONE);
        };
    }
    private static boolean compatible(String a,String b){return scale(a).dimension().equals(scale(b).dimension());}
    private static BigDecimal baseValue(Quantity q){return q.number().multiply(scale(q.unit()).factor());}
    private static BigDecimal divide(BigDecimal numerator,BigDecimal denominator){
        try{return numerator.divide(denominator);}catch(ArithmeticException repeating){return numerator.divide(denominator,MathContext.DECIMAL128);}
    }
    private static List<Quantity> quantities(Evidence item,Fact fact,Set<String> desired,String mode){
        if(!Set.of("native_text","certified_rendered_text").contains(item.anchor().coverage()))return List.of();
        if(item.cell()!=null){Cell c=item.cell();if(c.aggregate()!=AggregateRow.DETAIL||!c.field().equals("value")||c.header().isBlank()||relevance(desired,terms(c.header()))==0)return List.of();
            Matcher m=SIMPLE_QUANTITY.matcher(item.anchor().source());if(!m.matches())return List.of();
            String explicit=m.group(1)!=null?m.group(1):m.group(3);String unit=normalizedUnit(explicit!=null?explicit:c.unit());
            ArrayList<Anchor> context=new ArrayList<>();if(c.headerWitness()!=null)context.add(c.headerWitness());if(c.rowWitness()!=null)context.add(c.rowWitness());
            BigDecimal measured=number(m.group(2));
            return List.of(new Quantity(measured,unit,item.anchor(),c.table()+" / "+c.header()+" / "+c.row(),c.table()+" / "+c.column()+" / "+c.header(),false,List.copyOf(context),new CellIdentity(c.table(),c.row(),c.column())));}
        if(desired.isEmpty()||relevance(desired,fact.words())<0.6)return List.of();
        if(Set.of("difference","percent","compare").contains(mode)){
            List<Quantity> transitions=labelledTransitions(fact,desired);if(!transitions.isEmpty())return transitions;
        }
        // Date years, measurement labels and negated/estimated amounts must
        // not be silently treated as a measured value. Bare numeric prose is
        // only eligible when the whole value slot is a number, not a date.
        String value=fact.value();if(fact.subject().isBlank()||value.isBlank())return List.of();
        Matcher change=COMPARISON.matcher(value);if(change.find()){
            String first=normalizedUnit(change.group(3)),second=normalizedUnit(change.group(5));if(first.isEmpty())first=second;if(second.isEmpty())second=first;
            BigDecimal before=number(change.group(2)),after=number(change.group(4));
            if(!compatible(first,second))return List.of();
            return List.of(new Quantity(before,first,item.anchor(),fact.subject()+" (before)","",!fact.qualification().isEmpty(),List.of()),new Quantity(after,second,item.anchor(),fact.subject()+" (after)","",!fact.qualification().isEmpty(),List.of()));}
        Matcher exact=SIMPLE_QUANTITY.matcher(value.replaceFirst("[.!?]$", ""));if(exact.matches()){
            String which=exact.group(1)!=null?exact.group(1):exact.group(3);String unit=normalizedUnit(which);
            BigDecimal measured=number(exact.group(2));
            if(measured!=null&&unit.isEmpty()&&measured.scale()==0&&measured.compareTo(BigDecimal.valueOf(1900))>=0&&measured.compareTo(BigDecimal.valueOf(2100))<=0)return List.of();
            return List.of(new Quantity(measured,unit,item.anchor(),fact.subject(),"",!fact.qualification().isEmpty(),List.of()));}
        return List.of();
    }
    private static final class Amounts implements AutoCloseable {
        long count;BigDecimal sum=BigDecimal.ZERO;String unit,tableMetric,firstUnit;boolean conflict,qualified,duplicates,converted,resourceLimited,incompleteGrid,ambiguousAggregate;
        private record Key(CellIdentity cell,String statement){}
        private record Seen(BigDecimal base,String dimension){}
        Quantity first,last,min,max;
        final LinkedHashMap<Key,Quantity> proofs=new LinkedHashMap<>();
        final Map<Key,Seen> seen=new HashMap<>();
        final long limit;final NexusDocumentMeasureLedger.Factory ledgerFactory;final Runnable cancellation;long retained,identityRetained;
        NexusDocumentMeasureLedger ledger;
        Amounts(long grant,NexusDocumentMeasureLedger.Factory ledgerFactory,Runnable cancellation){limit=Math.max(4096,grant);this.ledgerFactory=ledgerFactory;this.cancellation=cancellation;}
        public void close()throws java.io.IOException{if(ledger!=null)ledger.close();}
        private static long proofCost(Key key,Quantity value){
            return 512L+2L*(value.label().length()+value.anchor().source().length()+value.anchor().title().length())+
                value.context().stream().mapToLong(a->256L+2L*(a.source().length()+a.title().length())).sum();
        }
        private boolean reserve(long required){
            // Exact distinct-measure custody takes precedence over optional
            // reference display. Condensing references must never silently
            // turn repeated or conflicting source cells into new addends.
            while(required>limit-retained&&!proofs.isEmpty()){
                var it=proofs.entrySet().iterator();var entry=it.next();
                retained-=proofCost(entry.getKey(),entry.getValue());it.remove();
            }
            if(required>limit-retained)return false;
            retained+=required;return true;
        }
        private NexusDocumentMeasureLedger.Entry disk(Key key,Seen value)throws java.io.IOException{
            CellIdentity cell=key.cell();return ledger.observe(cell==null?null:cell.table(),cell==null?0:cell.row(),cell==null?0:cell.column(),key.statement(),value.base(),value.dimension());
        }
        private boolean spill(){
            if(ledgerFactory==null)return false;
            try{
                ledger=ledgerFactory.open(limit/2,cancellation);
                for(var entry:seen.entrySet())if(disk(entry.getKey(),entry.getValue())!=NexusDocumentMeasureLedger.Entry.NEW)throw new java.io.IOException("Duplicate exact measure during spill");
                if(ledger.count()!=seen.size())throw new java.io.IOException("Incomplete exact measure spill");
                seen.clear();retained-=identityRetained;identityRetained=0;
                // The remainder stays available for exact decimal arithmetic
                // and condensed citations; disk does not excuse a large
                // in-memory key or decimal operation.
                return reserve(limit/2);
            }catch(java.io.InterruptedIOException cancelled){throw new java.io.UncheckedIOException(cancelled);}
            catch(java.io.IOException unavailable){
                if(ledger!=null)try{ledger.close();}catch(java.io.IOException cleanup){unavailable.addSuppressed(cleanup);}ledger=null;return false;
            }
        }
        private static long alignedDigits(BigDecimal a,BigDecimal b){
            long scale=Math.max(a.scale(),b.scale());
            return Math.max((long)a.precision()+scale-a.scale(),(long)b.precision()+scale-b.scale());
        }
        void add(Quantity value){
            if(value.qualified()){qualified=true;return;}
            if(resourceLimited)return;
            if(value.number()==null){resourceLimited=true;return;}
            if(!value.metric().isBlank()){
                if(tableMetric==null)tableMetric=value.metric();else if(!tableMetric.equals(value.metric())){conflict=true;return;}
            }
            Key key=new Key(value.cell(),value.cell()==null?folded(value.label()):"");
            BigDecimal base;
            try{base=baseValue(value);}catch(ArithmeticException unsupported){resourceLimited=true;return;}
            String dimension=scale(value.unit()).dimension();
            Seen current=new Seen(base,dimension);
            if(ledger==null){
                Seen prior=seen.get(key);
                if(prior!=null){duplicates=true;if(!prior.dimension().equals(dimension)||prior.base().compareTo(base)!=0)conflict=true;return;}
                // One exact coordinate is one cell, even when two distinct rows
                // have the same visible label; repeated prose uses its subject.
                long identityCost=224L+2L*(key.statement().length()+dimension.length()+
                    (key.cell()==null?0:key.cell().table().length()))+(long)base.precision();
                if(reserve(identityCost)){seen.put(key,current);identityRetained+=identityCost;}
                else if(!spill()){resourceLimited=true;return;}
            }
            if(ledger!=null){
                try{
                    var existing=disk(key,current);
                    if(existing!=NexusDocumentMeasureLedger.Entry.NEW){duplicates=true;if(existing==NexusDocumentMeasureLedger.Entry.CONFLICT)conflict=true;return;}
                }catch(java.io.InterruptedIOException cancelled){throw new java.io.UncheckedIOException(cancelled);}
                catch(java.io.IOException unavailable){resourceLimited=true;return;}
            }
            long cost=proofCost(key,value);
            if(cost<=limit-retained){proofs.put(key,value);retained+=cost;}
            if(firstUnit==null){firstUnit=value.unit();unit=firstUnit;}
            else if(!compatible(firstUnit,value.unit())){conflict=true;return;}
            else if(!firstUnit.equals(value.unit())){converted=true;unit=scale(firstUnit).base();}
            // Exact decimal addition can allocate by exponent distance,
            // not merely input length. Bound its actual working extent by
            // the same resource grant, and withhold the result on pressure.
            if(first!=null&&alignedDigits(sum,base)>limit/2){resourceLimited=true;return;}
            try{sum=first==null?base:sum.add(base);}catch(ArithmeticException unsupported){resourceLimited=true;return;}
            if(first==null)first=value;last=value;count++;
            if(min==null||base.compareTo(baseValue(min))<0)min=value;if(max==null||base.compareTo(baseValue(max))>0)max=value;
        }
        BigDecimal displayBase(BigDecimal base){return divide(base,scale(unit==null?"":unit).factor());}
        String fmt(BigDecimal base){return literal(displayBase(base),unit);}
        String original(Quantity q){return literal(q.number(),q.unit());}
        String mean(){return literal(divide(displayBase(sum),BigDecimal.valueOf(count)),unit);}
        String decimal(BigDecimal value){
            BigDecimal n;
            try{n=value.stripTrailingZeros();}catch(ArithmeticException unsupported){return value.toString();}
            long extent=Math.max((long)n.precision(),Math.abs((long)n.scale())+n.precision()+2L);
            return extent<=limit/4?n.toPlainString():n.toString();
        }
        private String literal(BigDecimal n,String u){String shown=decimal(n);return shown+(u==null||u.isEmpty()?"":u.equals("%")?"%":" "+u);}
        List<Anchor> cite(){LinkedHashSet<Anchor> out=new LinkedHashSet<>();if(first!=null){out.addAll(first.context());out.add(first.anchor());}
            for(Quantity row:proofs.values()){out.addAll(row.context());out.add(row.anchor());}if(last!=null){out.addAll(last.context());out.add(last.anchor());}return List.copyOf(out);}
    }
    /** Exact source aggregate rows are a separate observation, not an
     * operand in detail arithmetic or a promise that a total is correct. */
    private static final class RecordedAggregates {
        final long limit;final Set<String> metricWanted;final AggregateRow requested;
        final List<Evidence> values=new ArrayList<>(),formulas=new ArrayList<>();
        final Map<CellIdentity,Evidence> coordinates=new HashMap<>();final Map<Metric,Evidence> groups=new HashMap<>();
        long retained,matched;boolean conflict,uncertain,reduced;
        private record Metric(String table,long column,String header,AggregateRow kind){}
        private static final Set<String> REQUEST=Set.of("reported","report","reports","recorded","record","records","stated","state","states","shown","show","shows","listed","list","lists","declared","declare","declares","total","totals","subtotal","subtotals","sub-total","sub-totals","grand","sum","sums","table","value","values","figure","figures","amount","amounts");
        RecordedAggregates(String query,long grant){limit=Math.max(1024,grant);String q=folded(query);metricWanted=new LinkedHashSet<>(terms(query));metricWanted.removeAll(REQUEST);
            requested=q.matches("(?s).*\\b(?:subtotal|sub-total)\\b.*")?AggregateRow.SUBTOTAL:q.matches("(?s).*\\bgrand\\s+total\\b.*")?AggregateRow.GRAND_TOTAL:AggregateRow.TOTAL;}
        boolean applies(Cell c){
            if(c.aggregate()==AggregateRow.DETAIL||c.aggregate()==AggregateRow.AMBIGUOUS||c.header().isBlank())return false;
            if(requested==AggregateRow.SUBTOTAL&&c.aggregate()!=AggregateRow.SUBTOTAL||requested==AggregateRow.GRAND_TOTAL&&c.aggregate()!=AggregateRow.GRAND_TOTAL||requested==AggregateRow.TOTAL&&c.aggregate()==AggregateRow.SUBTOTAL)return false;
            return metricWanted.isEmpty()||terms(c.header()).containsAll(metricWanted);
        }
        private static boolean sameValue(Evidence a,Evidence b){
            String av=a.anchor().source(),bv=b.anchor().source();Cell ac=a.cell(),bc=b.cell();
            if(av.equals(bv)&&normalizedUnit(ac.unit()).equals(normalizedUnit(bc.unit())))return true;
            Matcher x=SIMPLE_QUANTITY.matcher(av),z=SIMPLE_QUANTITY.matcher(bv);if(!x.matches()||!z.matches())return false;
            String xu=x.group(1)!=null?x.group(1):x.group(3),zu=z.group(1)!=null?z.group(1):z.group(3);
            xu=normalizedUnit(xu==null?ac.unit():xu);zu=normalizedUnit(zu==null?bc.unit():zu);
            BigDecimal first=number(x.group(2)),last=number(z.group(2));
            if(first==null||last==null||!compatible(xu,zu))return false;
            try{return first.multiply(scale(xu).factor()).compareTo(last.multiply(scale(zu).factor()))==0;}catch(ArithmeticException unavailable){return false;}
        }
        void observe(Evidence row){Cell c=row.cell();if(c==null||c.aggregate()==AggregateRow.DETAIL)return;Anchor a=row.anchor();
            // A structural label cell is not itself an aggregate measurement.
            if(c.rowWitness()!=null&&c.rowWitness().equals(a)||c.column()==1&&a.source().equals(c.rowLabel()))return;
            if(c.aggregate()==AggregateRow.AMBIGUOUS){
                if(metricWanted.isEmpty()||terms(c.header()).containsAll(metricWanted))uncertain=true;
                return;
            }
            if(requested==AggregateRow.SUBTOTAL&&c.aggregate()!=AggregateRow.SUBTOTAL||requested==AggregateRow.GRAND_TOTAL&&c.aggregate()!=AggregateRow.GRAND_TOTAL||requested==AggregateRow.TOTAL&&c.aggregate()==AggregateRow.SUBTOTAL)return;
            // An aggregate with an unavailable metric could be another
            // matching column. A known neighboring aggregate is not proof
            // of uniqueness when that source context is missing.
            if(c.header().isBlank()){uncertain=true;return;}
            if(!applies(c))return;
            boolean formula=c.field().equals("formula");if(!formula&&!Set.of("value","empty_value","structured_empty","structured_whitespace").contains(c.field()))return;
            if(!Set.of("native_text","certified_rendered_text").contains(a.coverage())||c.headerWitness()==null||c.rowWitness()==null)uncertain=true;
            if(!formula){matched++;long cost=cost(row);CellIdentity key=new CellIdentity(c.table(),c.row(),c.column());Evidence sameCell=coordinates.get(key);
                // An actually retained identical literal is cheap to verify.
                // Never parse an unadmitted large decimal merely to compare
                // it with a previous source witness.
                boolean sameMetadata=sameCell!=null&&sameCell.cell().header().equals(c.header())&&sameCell.cell().rowLabel().equals(c.rowLabel())&&sameCell.cell().aggregate()==c.aggregate();
                if(sameMetadata&&sameCell.anchor().source().equals(a.source())&&sameCell.cell().unit().equals(c.unit()))return;
                if(cost>limit-retained){reduced=true;return;}
                if(sameCell!=null){if(sameMetadata&&sameValue(sameCell,row))return;conflict=true;}
                Metric metric=new Metric(c.table(),c.column(),folded(c.header()),c.aggregate());Evidence previous=groups.get(metric);
                if(previous!=null&&c.aggregate()!=AggregateRow.SUBTOTAL&&!sameValue(previous,row))conflict=true;
                retained+=cost;
                coordinates.putIfAbsent(key,row);groups.putIfAbsent(metric,row);values.add(row);
            }else{long cost=cost(row);if(cost>limit-retained){reduced=true;return;}retained+=cost;formulas.add(row);}
        }
        private static long cost(Evidence evidence){Cell c=evidence.cell();Anchor a=evidence.anchor();long size=768L+2L*(a.source().length()+a.title().length()+c.header().length()+c.rowLabel().length()+c.table().length()+c.unit().length());
            if(c.headerWitness()!=null)size+=256L+2L*(c.headerWitness().source().length()+c.headerWitness().title().length());
            if(c.rowWitness()!=null)size+=256L+2L*(c.rowWitness().source().length()+c.rowWitness().title().length());return size;}
        private static void citeRecorded(StringBuilder out,LinkedHashMap<Anchor,Integer> refs,Evidence e){
            Cell c=e.cell();out.append("• ").append(c.table()).append(" · ").append(c.rowLabel()).append(" · ").append(c.header()).append(": ");
            if(e.anchor().source().isEmpty())out.append("explicitly empty");else out.append(phrase(e.anchor().source()));
            if(!c.unit().isBlank()&&!e.anchor().source().isEmpty())out.append(" (column unit ").append(c.unit()).append(')');
            if(c.headerWitness()!=null)anchor(out,refs,c.headerWitness());if(c.rowWitness()!=null)anchor(out,refs,c.rowWitness());anchor(out,refs,e.anchor());out.append('\n');
        }
        void render(StringBuilder out,LinkedHashMap<Anchor,Integer> refs){
            if(values.isEmpty()&&formulas.isEmpty()){
                out.append("No matching recorded aggregate is established by the selected worksheet source. No detail values were recalculated.\n");
                if(uncertain||reduced)out.append("Source context or resource coverage is incomplete; further recorded values may exist.\n");return;
            }
            if(!values.isEmpty()){
                if(conflict)out.append("Different or conflicting recorded aggregate values; no unique total is established.\n");
                else if(values.size()>1||groups.size()>1)out.append("Multiple matching recorded aggregate rows; their scopes are not assumed to be identical.\n");
                else if(uncertain||reduced)out.append("Recorded aggregate evidence is incomplete; no unique total is established.\n");
                else out.append("Recorded aggregate (not recalculated):\n");
                for(Evidence row:values)citeRecorded(out,refs,row);
            }
            if(values.isEmpty()&&!formulas.isEmpty())out.append("No cached recorded aggregate value is present for the matching formula-only rows.\n");
            for(Evidence formula:formulas){Cell c=formula.cell();if(coordinates.containsKey(new CellIdentity(c.table(),c.row(),c.column())))continue;
                out.append("Stored aggregate formula (not evaluated):\n");citeRecorded(out,refs,formula);}
            if(uncertain)out.append("Some aggregate source addresses or text coverage are incomplete.\n");
            if(reduced)out.append("Recorded aggregate witnesses were reduced to the current resource grant; ").append(matched).append(" matching value observations were encountered, and further distinct values or conflicts may exist.\n");
            out.append("These are original recorded entries, not a recalculated or independently verified total.\n");
        }
    }
    private static final class Reading implements AutoCloseable {
        final String question,mode,nativeQuery;final Set<String> wanted,currentWanted,priorWanted;final boolean followup;final Retained relevant,bestBySection,relations;final Amounts amounts;final RecordedAggregates recorded;
        long points,units,uncertain;int sections,previousSection=-1;Fact champion;boolean sectionUncertain;
        final long contextGrant,reportGrant;final PositionEvidence positions;final boolean uncertaintyQuestion;Anchor contextStart,contextEnd;final StringBuilder contextLiteral=new StringBuilder();final Set<String> contextWords=new LinkedHashSet<>();
        final Set<String> requiredChoice,observedChoice=new HashSet<>();final NexusDocumentDialogue dialogue;
        final PriorityQueue<Reported> reports=new PriorityQueue<>(Comparator.comparingDouble(Reported::score).thenComparing((Reported r)->r.report().witness().section(),Comparator.reverseOrder()).thenComparing((Reported r)->r.report().witness().startCodePoint(),Comparator.reverseOrder()));long reportBytes;
        boolean missingChoice(){return !observedChoice.containsAll(requiredChoice);}
        Reading(String query,String prior,long grant,NexusDocumentMeasureLedger.Factory ledgerFactory,Runnable cancellation){question=query==null?"":query.strip();mode=qmode(question);
            currentWanted=terms(question);String lowered=folded(question);
            contextGrant=Math.max(1024L,grant/24);positions=new PositionEvidence(Math.max(1024L,grant/24));reportGrant=Math.max(1024L,grant/48);dialogue=new NexusDocumentDialogue(Math.max(1024L,grant/48),this::report);
            Matcher explicitChoice=EXPLICIT_CHOICE.matcher(question);requiredChoice=explicitChoice.find()?terms(explicitChoice.group(1)):Set.of();uncertaintyQuestion=lowered.matches("(?s).*\\b(unqualified|unverified|untested|uncertain|unknown|limitations?|missing|unavailable|not established|not proven|not tested|not verified)\\b.*");
            followup=!question.isBlank()&&prior!=null&&!prior.isBlank()&&(currentWanted.isEmpty()||lowered.matches("(?s).*\\b(it|they|them|that|those|this|these|their|its|then|also|instead|same|other|what about|how about)\\b.*"));
            priorWanted=followup?terms(prior):Set.of();wanted=new LinkedHashSet<>(currentWanted);wanted.addAll(priorWanted);
            // Native encoding may use the previous *question* as explicitly
            // scoped retrieval context, never as an answer or source fact.
            nativeQuery=followup?"Current question: "+question+"\nPrevious question (context only): "+prior:question;
            relevant=new Retained(grant/2);bestBySection=new Retained(grant/8);relations=new Retained(grant/8);amounts=new Amounts(grant/8,ledgerFactory,cancellation);recorded=mode.equals("reported_aggregate")?new RecordedAggregates(question,grant/8):null;}
        public void close()throws java.io.IOException{amounts.close();}
        void report(NexusDocumentDialogue.Report report){
            if(question.isBlank())return;
            Set<String> speaker=terms(report.speaker()),utterance=terms(report.utterance()),joint=new HashSet<>(speaker);joint.addAll(utterance);
            Set<String> spokenTarget=new HashSet<>(wanted);spokenTarget.removeAll(speaker);
            // Every literal component of the explicitly named speaker must
            // match the question; an independently matching spoken subject
            // is then a related quote witness, not a fully answered claim.
            if(speaker.isEmpty()||!wanted.containsAll(speaker)||Collections.disjoint(spokenTarget,utterance))return;
            Anchor a=report.witness();long cost=512L+2L*(a.source().length()+report.speaker().length()+report.utterance().length()+a.title().length());
            if(cost>reportGrant)return;Reported candidate=new Reported(report,score(joint),cost);
            if(reportBytes+cost>reportGrant&&!reports.isEmpty()&&reports.comparator().compare(candidate,reports.peek())<=0)return;
            while(reportBytes+cost>reportGrant&&!reports.isEmpty())reportBytes-=reports.remove().bytes();
            reports.add(candidate);reportBytes+=cost;
        }
        double score(Set<String> words){if(!followup||currentWanted.isEmpty()||priorWanted.isEmpty())return relevance(wanted,words);return .8*relevance(currentWanted,words)+.2*relevance(priorWanted,words);}
        boolean covers(Set<String> words){if(!followup||currentWanted.isEmpty()||priorWanted.isEmpty())return relevance(wanted,words)>=.6;
            return relevance(currentWanted,words)>=.6&&relevance(priorWanted,words)>0;}
        void closeSection(){if(previousSection>=0){sections++;if(sectionUncertain)uncertain++;if(champion!=null)bestBySection.add(champion,importance(champion));}champion=null;sectionUncertain=false;}
        private void clearContext(){contextStart=null;contextEnd=null;contextLiteral.setLength(0);contextWords.clear();}
        private void context(Fact f,boolean cell){
            Anchor a=f.anchor();if(question.isBlank()||cell||!Set.of("native_text","certified_rendered_text").contains(a.coverage())){clearContext();return;}
            // Consecutive exact source units in a paragraph may distribute
            // the subject, qualification and measured outcome over different
            // sentences. Retain the actual contiguous text as RELATED evidence,
            // never copy heading words into an asserted individual claim.
            boolean adjacent=contextEnd!=null&&contextEnd.section()==a.section()&&contextEnd.title().equals(a.title())&&contextEnd.coverage().equals(a.coverage())&&
                contextEnd.endCodePoint()==a.startCodePoint()&&!contextEnd.source().matches("(?s).*\\n\\s*\\n\\s*$")&&!a.source().matches("(?s)^\\s*\\n\\s*\\n.*");
            if(!adjacent||(long)(contextLiteral.length()+a.source().length())*2L>contextGrant)clearContext();
            if(a.source().length()*2L>contextGrant)return;
            if(contextStart==null)contextStart=a;
            double previous=score(contextWords),individual=score(f.words());contextLiteral.append(a.source());contextWords.addAll(f.words());contextEnd=a;
            double joint=score(contextWords);
            boolean explicitUncertainty=uncertaintyQuestion&&(!f.qualification().isEmpty()||folded(a.source()).matches("(?s).*\\b(no|not|never|unverified|unqualified|unavailable|uncertain|unknown|untested|unsupported|unresolved)\\b.*"));
            if(contextStart!=a&&previous>0&&(joint>Math.max(previous,individual)||explicitUncertainty)){
                String exact=contextLiteral.toString();Anchor bound=new Anchor(a.section(),a.title(),exact,contextStart.startCodePoint(),a.endCodePoint(),a.coverage());
                Fact related=new Fact(bound,"","",exact,f.qualification(),Kind.TEXT,new LinkedHashSet<>(contextWords));
                relevant.add(related,joint*15+(explicitUncertainty?2.5:0.25));
            }
        }
        void consume(Evidence row){Anchor a=row.anchor();if(a.section()!=previousSection){closeSection();previousSection=a.section();}
            points=Math.addExact(points,a.endCodePoint()-a.startCodePoint());
            if(!Set.of("native_text","certified_rendered_text","empty").contains(a.coverage()))sectionUncertain=true;
            if(a.coverage().equals("unconfirmed_grid_headers")||a.coverage().equals("unconfirmed_grid_text")){amounts.incompleteGrid=true;if(recorded!=null)recorded.uncertain=true;}
            if(row.cell()!=null&&row.cell().aggregate()==AggregateRow.AMBIGUOUS&&row.cell().field().equals("value")&&relevance(wanted,terms(row.cell().header()))>0)amounts.ambiguousAggregate=true;
            if(recorded!=null)recorded.observe(row);
            if(!question.isBlank()&&row.cell()==null)dialogue.accept(a);
            boolean explicitBlank=row.cell()!=null&&Set.of("structured_empty","structured_whitespace","empty_value").contains(row.cell().field());
            if(a.source().isBlank()&&!explicitBlank)return;units++;Fact fact=fact(row);double w=importance(fact);double evidence=score(fact.words());
            for(String key:requiredChoice)if(fact.words().contains(key))observedChoice.add(key);
            context(fact,row.cell()!=null);
            if(!question.isBlank()&&row.cell()==null&&evidence>0)positions.add(fact);
            if(champion==null||w>importance(champion))champion=fact;
            if(fact.kind()!=Kind.TEXT&&!fact.subject().isBlank())relations.add(fact,w+evidence);
            if(question.isBlank())relevant.add(fact,w);
            else if(evidence>0||wanted.isEmpty()){
                double boost=mode.equals("why")&&fact.kind()==Kind.CAUSE?3.5:mode.equals("when")&&fact.kind()==Kind.CHRONOLOGY?2.5:0.0;
                relevant.add(fact,evidence*15+Math.min(w,4)+boost);
                if(Set.of("sum","average","min","max","difference","percent","compare").contains(mode))for(Quantity q:quantities(row,fact,wanted,mode))amounts.add(q);
            }
        }
    }
    private static boolean directCoverage(Fact fact,Reading reading){
        if(reading.wanted.isEmpty()||reading.missingChoice())return false;
        // At least the principal term and most explicit requested terms must
        // occur in the proposition before it can support an answer. Missing
        // relations/polarity can never be inferred from mere word overlap.
        if(!reading.covers(fact.words()))return false;
        if(reading.mode.equals("why"))return fact.kind()==Kind.CAUSE;
        if(reading.mode.equals("when"))return fact.kind()==Kind.CHRONOLOGY||TIME.matcher(fact.anchor().source()).find();
        return fact.kind()!=Kind.TEXT;
    }
    private static String fingerprint(Fact fact){
        if(fact.predicate().equals("is recorded as")||fact.predicate().equals("contains stored formula"))
            return fact.anchor().section()+"\u0000"+fact.anchor().title()+"\u0000"+fact.subject()+"\u0000"+fact.anchor().source();
        return folded(fact.anchor().source().strip());
    }
    private static void anchor(StringBuilder out,LinkedHashMap<Anchor,Integer> citations,Anchor value){
        int number=citations.computeIfAbsent(value,ignored->citations.size()+1);out.append(" [").append(number).append(']');
    }
    private static String phrase(String value){String v=value.strip();if(v.isEmpty())return v;return v.replaceAll("\\s+", " ");}
    private static void statement(StringBuilder out,LinkedHashMap<Anchor,Integer> citations,Fact f){
        if(!Set.of("native_text","certified_rendered_text","empty").contains(f.anchor().coverage()))out.append("OCR/unconfirmed: ");
        out.append(phrase(f.rendering()));anchor(out,citations,f.anchor());
    }
    private static boolean arithmetic(Reading r,StringBuilder out,LinkedHashMap<Anchor,Integer> refs){
        int start=out.length();var prior=new LinkedHashMap<>(refs);
        try{return arithmeticExact(r,out,refs);}catch(ArithmeticException unsupported){
            out.setLength(start);refs.clear();refs.putAll(prior);
            out.append("Calculation not established: the exact decimal operation exceeds representable working precision. Source values remain available.\n");
            return false;
        }
    }
    private static boolean arithmeticExact(Reading r,StringBuilder out,LinkedHashMap<Anchor,Integer> refs){
        Amounts a=r.amounts;String m=r.mode;
        if(!Set.of("sum","average","min","max","difference","percent","compare").contains(m))return false;
        if(a.ambiguousAggregate){out.append("Calculation not established: a matching row may be an aggregate or a distinct detail measurement; its source role is ambiguous.\n");return false;}
        if(a.incompleteGrid){out.append("Calculation not established: one or more selected worksheet contexts could not be verified completely.\n");return false;}
        if(a.resourceLimited){out.append("Calculation not established: the resource grant cannot retain all exact distinct measures or decimal working values. Source statements remain available.\n");return false;}
        if(a.count==0)return false;
        if(a.conflict){out.append("Calculation not established: matching figures do not share an unambiguous unit or distinct measure.\n");return false;}
        if(a.qualified){out.append("Conditional or approximate figures were withheld from arithmetic.\n");}
        if(Set.of("difference","percent","compare").contains(m)){
            if(a.count!=2){out.append("A two-value comparison requires two uniquely identified figures; ").append(a.count).append(" are compatible with the request.\n");return false;}
            Quantity first=a.first,last=a.last;BigDecimal oldBase=baseValue(first),diff=baseValue(last).subtract(oldBase);
            out.append("Calculated from source figures:\n").append(first.label()).append(": ").append(a.original(first));for(Anchor context:first.context())anchor(out,refs,context);anchor(out,refs,first.anchor());
            out.append("\n").append(last.label()).append(": ").append(a.original(last));for(Anchor context:last.context())anchor(out,refs,context);anchor(out,refs,last.anchor());
            out.append("\nDifference (second minus first): ").append(a.unit!=null&&a.unit.equals("%")?
                a.decimal(diff)+" percentage points":a.fmt(diff)).append('.');
            if(m.equals("percent")){
                if(oldBase.signum()==0)out.append(" Relative percentage change is undefined because the first value is zero.");
                else out.append(" Relative change: ").append(a.decimal(divide(diff.multiply(BigDecimal.valueOf(100)),oldBase))).append("% (rounded only if division is nonterminating).");
            }
            if(a.converted)out.append(" Compatible physical units converted exactly to ").append(a.unit).append('.');
            return true;
        }
        if(a.count<2&&Set.of("sum","average").contains(m)){out.append("Only one clearly identified figure matches; no multi-value total or average is established.\n");return false;}
        if(a.unit!=null&&a.unit.equals("%")&&m.equals("sum")){out.append("Percentages cannot be added without an established common denominator.\n");return false;}
        String result=switch(m){case "sum"->"Sum: "+a.fmt(a.sum);case "average"->"Arithmetic mean: "+a.mean();case "min"->"Minimum: "+a.fmt(baseValue(a.min));default->"Maximum: "+a.fmt(baseValue(a.max));};
        out.append("Calculated from ").append(a.count).append(" matching distinct source values. ").append(result).append('.');
        if(a.tableMetric!=null)out.append(" This is arithmetic over recorded cells under the inferred matching column header, not a verified accounting total.");
        if(m.equals("average"))out.append(" Division is rounded only when nonterminating.");
        if(m.equals("min")||m.equals("max")){Quantity value=m.equals("min")?a.min:a.max;out.append(" Source: ").append(value.label());for(Anchor context:value.context())anchor(out,refs,context);anchor(out,refs,value.anchor());}
        else{
            for(Anchor witness:a.cite())anchor(out,refs,witness);
            if(a.proofs.size()<a.count)out.append(" Source rows were scanned completely; reference list is condensed to fit the response memory grant.");
        }
        if(a.converted)out.append(" Compatible physical units converted exactly to ").append(a.unit).append('.');
        if(a.duplicates)out.append(" Repeated descriptions of the same measure were not counted twice.");return true;
    }
    private static List<Fact> chooseSummary(Reading r,Detail detail,long grant){
        int goal=switch(detail){case BRIEF->5;case DETAILED->12;case COMPREHENSIVE->Integer.MAX_VALUE;};
        LinkedHashMap<Anchor,Fact> chosen=new LinkedHashMap<>();HashSet<String> subjects=new HashSet<>(),statements=new HashSet<>();
        List<Candidate> global=r.relevant.rows(),sections=r.bestBySection.rows();
        long used=0;long allowance=Math.max(8192L,grant/4);
        if(detail==Detail.COMPREHENSIVE){sections.sort(Comparator.comparingInt(c->c.fact().anchor().section()));for(Candidate candidate:sections){Fact f=candidate.fact();long n=512L+2L*f.anchor().source().length();if(used+n>allowance)break;chosen.put(f.anchor(),f);used+=n;subjects.add(folded(f.subject()));statements.add(folded(phrase(f.anchor().source())));}}
        for(int pass=0;pass<2&&chosen.size()<goal;pass++)for(Candidate candidate:global){Fact f=candidate.fact();if(chosen.containsKey(f.anchor())||statements.contains(folded(phrase(f.anchor().source()))))continue;
            String subject=folded(f.subject());if(pass==0&&(subject.isBlank()||subjects.contains(subject)))continue;
            long n=512L+2L*f.anchor().source().length();if(used+n>allowance)continue;
            chosen.put(f.anchor(),f);used+=n;subjects.add(subject);statements.add(folded(phrase(f.anchor().source())));if(chosen.size()>=goal)break;
        }
        ArrayList<Fact> result=new ArrayList<>(chosen.values());result.sort(SOURCE_ORDER);return result;
    }
    private record Causal(Fact fact,String cause,String effect) {}
    private static String proposition(String value){
        return folded(phrase(value)).replaceFirst("^(the|a|an)\\s+","").replaceAll("[.!?,;:]+$","").strip();
    }
    private static Causal causal(Fact fact){
        String connector=folded(fact.predicate());boolean reverse=Set.of("therefore","thus","consequently","resulted in","led to","caused").contains(connector);
        return new Causal(fact,proposition(reverse?fact.subject():fact.value()),proposition(reverse?fact.value():fact.subject()));
    }
    /** Follow explicit whole-proposition links. Equal words in unrelated
     * clauses do not imply this relation. A contradictory, quoted or modal
     * link is not promoted, and cycles/branches remain explicit uncertainty. */
    private static void causalSynthesis(List<Fact> supported,Reading reading,StringBuilder out,LinkedHashMap<Anchor,Integer> refs){
        Map<String,List<Causal>> byEffect=new HashMap<>();
        for(Candidate row:reading.relations.rows()){
            Fact f=row.fact();if(f.kind()!=Kind.CAUSE||!f.qualification().isEmpty()||!Set.of("native_text","certified_rendered_text").contains(f.anchor().coverage())||f.anchor().source().matches("(?s).*[\"“”].*"))continue;
            Causal c=causal(f);if(c.cause().isEmpty()||c.effect().isEmpty())continue;
            byEffect.computeIfAbsent(c.effect(),ignored->new ArrayList<>()).add(c);
        }
        Set<Anchor> used=new HashSet<>();boolean heading=false;
        for(Fact seed:supported){if(seed.kind()!=Kind.CAUSE||!seed.qualification().isEmpty())continue;Causal linked=causal(seed);
            Set<String> visited=new HashSet<>();visited.add(linked.effect());
            // Every hop preserves its witness; a branch with independent
            // explanations is not arbitrarily selected as a causal chain.
            while(visited.add(linked.cause())){
                List<Causal> options=byEffect.getOrDefault(linked.cause(),List.of());
                Set<String> causes=new HashSet<>();for(Causal alternative:options)causes.add(alternative.cause());
                if(causes.size()!=1)break;Causal next=options.get(0);
                if(!used.add(next.fact().anchor()))break;
                if(!heading){out.append("\nExplicit source-linked explanation (inference from matching stated events):\n");heading=true;}
                out.append("• ").append(phrase(linked.fact().rendering()));anchor(out,refs,linked.fact().anchor());
                out.append("; the source also states ").append(phrase(next.fact().rendering()));anchor(out,refs,next.fact().anchor());out.append('\n');linked=next;
                // The selected response grant already bounds retained graph
                // vertices and exact anchors, so this traversal is finite.
            }
        }
    }
    /** Exact nominal relationship traversal on literal propositions. This
     * is a conservative compositional inference: an object phrase repeated
     * as the subject of another stated relation connects evidence; mere term
     * overlap cannot establish a relationship or resolve an alias. */
    private static boolean relationalSynthesis(Reading reading,StringBuilder out,LinkedHashMap<Anchor,Integer> refs,long grant){
        if(reading.wanted.isEmpty())return false;
        Map<String,List<Fact>> subjects=new HashMap<>();List<Fact> rows=new ArrayList<>();
        for(Candidate c:reading.relations.rows()){
            Fact f=c.fact();if(!Set.of(Kind.RELATION,Kind.DIRECT,Kind.QUANTITY,Kind.CHRONOLOGY).contains(f.kind())||!f.qualification().isEmpty()||
                !Set.of("native_text","certified_rendered_text").contains(f.anchor().coverage()))continue;
            String key=proposition(f.subject());if(key.isBlank())continue;
            subjects.computeIfAbsent(key,ignored->new ArrayList<>()).add(f);rows.add(f);
        }
        record Chain(List<Fact> facts,Set<String> concepts,Set<String> visited,long cost){}
        Comparator<Chain> score=Comparator.<Chain>comparingDouble(c->relevance(reading.wanted,c.concepts())).reversed().thenComparingLong(Chain::cost);
        PriorityQueue<Chain> work=new PriorityQueue<>(score);Set<String> paths=new HashSet<>();long retained=0L;
        for(Fact f:rows){if(relevance(reading.wanted,f.words())<=0)continue;String subject=proposition(f.subject()),object=proposition(f.value());
            if(object.isBlank()||object.equals(subject)||!subjects.containsKey(object))continue;
            long cost=512L+f.words().stream().mapToLong(w->64L+2L*w.length()).sum();if(cost>grant-retained)continue;
            work.add(new Chain(List.of(f),new HashSet<>(f.words()),new HashSet<>(Set.of(subject)),cost));retained+=cost;
        }
        boolean answer=false;long emitted=0L;HashSet<Anchor> proven=new HashSet<>();
        while(!work.isEmpty()){
            Chain chain=work.remove();Fact last=chain.facts().get(chain.facts().size()-1);String object=proposition(last.value());
            if(chain.visited().contains(object))continue;
            for(Fact next:subjects.getOrDefault(object,List.of())){
                if(next.anchor().equals(last.anchor()))continue;
                ArrayList<Fact> facts=new ArrayList<>(chain.facts());facts.add(next);HashSet<String> words=new HashSet<>(chain.concepts());words.addAll(next.words());
                HashSet<String> visited=new HashSet<>(chain.visited());visited.add(object);
                String path=facts.stream().map(f->f.anchor().section()+":"+f.anchor().startCodePoint()).collect(java.util.stream.Collectors.joining("/"));
                long cost=512L+path.length()*2L+words.stream().mapToLong(w->64L+2L*w.length()).sum();
                if(cost>grant-retained||!paths.add(path))continue;retained+=cost;
                double coverage=relevance(reading.wanted,words),previous=relevance(reading.wanted,chain.concepts());
                if(coverage>=0.6&&coverage>previous){
                    long size=facts.stream().mapToLong(f->4L*f.anchor().source().length()+512).sum();
                    if(size<=grant-emitted&&facts.stream().anyMatch(f->!proven.contains(f.anchor()))){
                        if(!answer){out.append("Linked source evidence (inference from matching explicit noun phrases):\n");answer=true;}
                        for(Fact fact:facts){if(proven.add(fact.anchor())){out.append("• ");statement(out,refs,fact);out.append('\n');}}emitted+=size;
                    }
                }
                String target=proposition(next.value());if(!visited.contains(target)&&subjects.containsKey(target))work.add(new Chain(List.copyOf(facts),words,visited,cost));
            }
        }
        if(answer)out.append("The link is conditional on the repeated phrase denoting the same subject; no unstated identity or cause has been assumed.\n");return answer;
    }
    /** A literal value comparison is not an assertion about the world. Only
     * exact grammatical subjects and same predicate/tense are grouped; time,
     * conditions, attributed speech and unrelated possessions are not collapsed
     * into a false contradiction. Any unresolved comparison retains both spans. */
    private record StatedPosition(Fact fact,String value,boolean negative,Quantity amount){}
    private static StatedPosition position(Fact fact){
        if(fact.subject().isBlank()||fact.predicate().isBlank()||!Set.of("native_text","certified_rendered_text").contains(fact.anchor().coverage())||
            fact.kind()==Kind.CAUSE||fact.kind()==Kind.TEXT||TIME.matcher(fact.anchor().source()).find())return null;
        String value=phrase(fact.value()),lower=folded(value);boolean neg=lower.matches("(?s)^(not|never)\\s+.+");
        String qualification=folded(fact.qualification());if(!qualification.isBlank()&&(!neg||!Set.of("not","never").contains(qualification)))return null;
        if(neg)value=value.replaceFirst("(?i)^(not|never)\\s+","");
        String trimmed=phrase(value).replaceFirst("[.!?]+$","");if(trimmed.isBlank())return null;
        // Different objects of a non-exclusive relational predicate (e.g.
        // contains/owns/works with) need not contradict. A negative/positive
        // pair for the *same* object is still a stated opposition. Distinct
        // exact scalar values under equality are separate measured positions.
        Quantity amount=null;
        if(!neg&&Set.of("is","are","was","were","equals","equal").contains(folded(fact.predicate()))){Matcher exact=SIMPLE_QUANTITY.matcher(trimmed);
            if(exact.matches()){String explicit=exact.group(1)!=null?exact.group(1):exact.group(3);String unit=normalizedUnit(explicit);
                BigDecimal measured=number(exact.group(2));
                if(!unit.isBlank()&&measured!=null)try{
                    Quantity candidate=new Quantity(measured,unit,fact.anchor(),fact.subject(),"",false,List.of());baseValue(candidate);amount=candidate;
                }catch(ArithmeticException unsupported){/* no numeric opposition asserted */}}}
        return new StatedPosition(fact,folded(trimmed),neg,amount);
    }
    /** Query-relevant distinct stated positions are retained during the full
     * source scan, independent of response ranking. Repeated passages must
     * not fill the top-K evidence queue and conceal a late opposing witness.
     * This indexes literal positions only, not inferred semantic claims. */
    private static final class PositionEvidence {
        final long maximum;long used;boolean reduced;
        final LinkedHashMap<PositionKey,StatedPosition> distinct=new LinkedHashMap<>();
        PositionEvidence(long maximum){this.maximum=maximum;}
        void add(Fact fact){
            StatedPosition p=position(fact);if(p==null)return;
            PositionKey key=new PositionKey(folded(phrase(fact.subject())),folded(fact.predicate()),p.value(),p.negative());
            if(distinct.containsKey(key))return;
            long cost=768L+2L*(key.subject().length()+key.predicate().length()+key.value().length()+fact.anchor().source().length()+fact.anchor().title().length())+fact.words().stream().mapToLong(w->64L+2L*w.length()).sum();
            if(cost>maximum-used){reduced=true;return;}distinct.put(key,p);used+=cost;
        }
        record PositionKey(String subject,String predicate,String value,boolean negative){}
    }
    private static void sourceOppositions(List<Fact> supported,Reading r,StringBuilder out,LinkedHashMap<Anchor,Integer> refs,long grant){
        if(supported.isEmpty())return;Set<String> subjects=new HashSet<>();Map<String,List<StatedPosition>> groups=new LinkedHashMap<>();
        for(Fact fact:supported)subjects.add(folded(phrase(fact.subject()))+"\u0000"+folded(fact.predicate()));
        LinkedHashMap<Anchor,Fact> exact=new LinkedHashMap<>();
        // Scan-retained distinct witnesses precede response duplicates.
        for(StatedPosition p:r.positions.distinct.values())exact.putIfAbsent(p.fact().anchor(),p.fact());
        for(Fact fact:supported)exact.putIfAbsent(fact.anchor(),fact);
        for(Candidate c:r.relations.rows())exact.putIfAbsent(c.fact().anchor(),c.fact());for(Candidate c:r.relevant.rows())exact.putIfAbsent(c.fact().anchor(),c.fact());
        long retained=0L;Set<PositionEvidence.PositionKey> seen=new HashSet<>();boolean reduced=r.positions.reduced;for(Fact fact:exact.values()){
            String key=folded(phrase(fact.subject()))+"\u0000"+folded(fact.predicate());if(!subjects.contains(key))continue;
            StatedPosition position=position(fact);if(position==null)continue;long bytes=256L+2L*(key.length()+position.value().length()+fact.anchor().source().length());
            var distinct=new PositionEvidence.PositionKey(folded(phrase(fact.subject())),folded(fact.predicate()),position.value(),position.negative());
            if(!seen.add(distinct))continue;
            if(bytes>grant-retained){reduced=true;continue;}retained+=bytes;groups.computeIfAbsent(key,ignored->new ArrayList<>()).add(position);
        }
        boolean heading=false;Set<Anchor> shown=new HashSet<>();long compared=0,used=0;
        outer: for(List<StatedPosition> group:groups.values())for(int i=0;i<group.size();i++)for(int j=i+1;j<group.size();j++){
            if(++compared>grant/64){reduced=true;break outer;}StatedPosition a=group.get(i),z=group.get(j);
            boolean opposing=a.negative()!=z.negative()&&a.value().equals(z.value());boolean different=a.amount()!=null&&z.amount()!=null&&compatible(a.amount().unit(),z.amount().unit())&&baseValue(a.amount()).compareTo(baseValue(z.amount()))!=0;
            if(!opposing&&!different||shown.contains(a.fact().anchor())&&shown.contains(z.fact().anchor()))continue;
            long cost=512L+4L*(a.fact().anchor().source().length()+z.fact().anchor().source().length());if(cost>grant-used){reduced=true;break outer;}used+=cost;
            if(!heading){out.append("\nDifferent or opposing stated positions (same exact subject and predicate; chronology/identity not independently resolved):\n");heading=true;}
            out.append("• ");statement(out,refs,a.fact());out.append(" ↔ ");statement(out,refs,z.fact());out.append('\n');shown.add(a.fact().anchor());shown.add(z.fact().anchor());
        }
        if(heading)out.append("Neither statement is silently selected as the correct one. A source may describe different times, conditions or subjects with the same name.\n");
        if(reduced)out.append("\nOpposing-position comparison was resource-reduced; further contradictory statements may be present.\n");
    }
    private static String claimText(NativeClaim claim){
        StringBuilder text=new StringBuilder();
        if(claim.negative())text.append("negative ");text.append(claim.predicate()).append('(');
        for(int i=0;i<claim.arguments().size();i++){
            NativeArgument arg=claim.arguments().get(i);if(i>0)text.append(", ");text.append(arg.role()).append(": ");
            // Opaque proposition references are not displayed as invented
            // names; preserve their role without exposing an opaque digest.
            text.append(arg.form().equals("claim")?"referenced proposition":arg.value());
        }
        text.append(") · ").append(claim.commitment());if(claim.speaker()!=null)text.append(" by ").append(claim.speaker());
        return text.toString();
    }
    private static boolean witnessedEntity(NativeClaim claim,NativeArgument arg){
        if(!arg.form().equals("entity")||arg.value().isBlank())return false;
        String source=folded(claim.anchor().source()), entity=folded(arg.value());
        return Pattern.compile("(?<![\\p{L}\\p{N}])"+Pattern.quote(entity)+"(?![\\p{L}\\p{N}])").matcher(source).find();
    }
    /** Preserve native, source-bound predicates and roles separately from
     * literal attribution. This does not make the acquired parser's
     * interpretation true; explicit polarity/commitment and unresolved
     * cross-window reading remain visible. Exact witnessed operand edges
     * permit conditional compositional question evidence. */
    private static void nativeObservations(ContextEvidence evidence,Reading r,StringBuilder out,LinkedHashMap<Anchor,Integer> refs,long grant){
        if(evidence==null||evidence.claims().isEmpty())return;
        List<NativeClaim> claims=new ArrayList<>(new LinkedHashSet<>(evidence.claims()));
        claims.sort(Comparator.<NativeClaim>comparingDouble(c->relevance(r.wanted,c.terms())).reversed().thenComparingInt(c->c.anchor().section()).thenComparingLong(c->c.anchor().startCodePoint()));
        long emitted=0L;boolean printed=false;Set<NativeClaim> seen=new HashSet<>();
        for(NativeClaim claim:claims){
            if(!r.question.isBlank()&&relevance(r.wanted,claim.terms())==0)continue;
            String representation=claimText(claim);long size=512L+4L*(representation.length()+claim.anchor().source().length());if(size>grant-emitted)continue;
            if(!printed){out.append("\nAcquired E07 semantic readings of retained source passages (machine interpretations, not confirmed source facts):\n");printed=true;}
            out.append("• ");if(!Set.of("native_text","certified_rendered_text").contains(claim.anchor().coverage()))out.append("[OCR/unconfirmed] ");out.append(representation);if(claim.crossWindowUnknown())out.append(" · cross-window continuity unresolved");anchor(out,refs,claim.anchor());out.append('\n');
            emitted+=size;seen.add(claim);
        }
        if(r.question.isBlank())return;
        // The literal identity candidate may be the target of one relation
        // and the actor of another. Role equality isn't an identity test:
        // retain each role explicitly, while restricting the join to the
        // same acquired parser and scope and a literal witness in both texts.
        record Operand(NativeClaim claim,NativeArgument argument){}
        Map<String,List<Operand>> joined=new LinkedHashMap<>();long retained=0L;
        for(NativeClaim claim:claims){
            if(claim.negative()||!claim.commitment().equals("asserted")||claim.crossWindowUnknown()||!Set.of("native_text","certified_rendered_text").contains(claim.anchor().coverage()))continue;
            for(NativeArgument arg:claim.arguments())if(witnessedEntity(claim,arg)){
                String key=claim.parser()+"\u0000"+claim.scope()+"\u0000"+folded(arg.value());
                long n=256L+key.length()*2L+arg.role().length()*2L;if(n>grant-retained)continue;retained+=n;joined.computeIfAbsent(key,ignored->new ArrayList<>()).add(new Operand(claim,arg));
            }
        }
        boolean heading=false;Set<NativeClaim> linked=new HashSet<>();long compared=0;
        links: for(List<Operand> peers:joined.values())for(int i=0;i<peers.size();i++)for(int j=i+1;j<peers.size();j++){
            if(++compared>grant/64){out.append("\nAcquired relationship expansion reduced to the response work grant.");break links;}
            Operand left=peers.get(i),right=peers.get(j);NativeClaim a=left.claim(),z=right.claim();if(a.anchor().equals(z.anchor())||linked.contains(a)&&linked.contains(z))continue;
            Set<String> words=a.terms();words.addAll(z.terms());double joint=relevance(r.wanted,words);
            if(joint<0.6||joint<=Math.max(relevance(r.wanted,a.terms()),relevance(r.wanted,z.terms())))continue;
            String first=claimText(a),next=claimText(z);long size=1024L+4L*(first.length()+next.length()+a.anchor().source().length()+z.anchor().source().length());if(size>grant-emitted)continue;
            if(!heading){out.append("\nConditional E07 relationship evidence (shared literal-backed typed operand; identity not independently established):\n");heading=true;}
            out.append("• ").append(first);anchor(out,refs,a.anchor());out.append(" ↔ ").append(next);anchor(out,refs,z.anchor());
            out.append(" (shared ").append(left.argument().value()).append("; ").append(left.argument().role()).append(" ↔ ").append(right.argument().role()).append(")\n");
            emitted+=size;linked.add(a);linked.add(z);
        }
    }
    private static String title(Detail detail){return switch(detail){case BRIEF->"Brief summary";case DETAILED->"Detailed summary";case COMPREHENSIVE->"Comprehensive structured overview";};}
    private static void synthesizeSummary(Reading r,Detail detail,long grant,StringBuilder out,LinkedHashMap<Anchor,Integer> refs){
        List<Fact> selected=chooseSummary(r,detail,grant);out.append(title(detail)).append('\n');
        if(selected.isEmpty()){out.append("No readable statements were available in the selected material.");return;}
        // Exact-subject relation groups combine propositions. Unlike a raw
        // excerpt list they organize stated attributes by subject, explicitly
        // separating conditions/causes and preserving contradictory values.
        LinkedHashMap<String,List<Fact>> groups=new LinkedHashMap<>();ArrayList<Fact> relationships=new ArrayList<>(),timeline=new ArrayList<>(),unparsed=new ArrayList<>();
        for(Fact f:selected){switch(f.kind()){
            case CAUSE,CONDITION -> relationships.add(f);
            case CHRONOLOGY -> timeline.add(f);
            case TEXT -> unparsed.add(f);
            default -> groups.computeIfAbsent(folded(f.subject()),ignored->new ArrayList<>()).add(f);
        }}
        if(!groups.isEmpty()){
            out.append("\nKey stated information\n");for(List<Fact> group:groups.values()){
                Fact first=group.get(0);out.append("• ").append(phrase(first.subject())).append(": ");
                HashMap<String,String> values=new HashMap<>();boolean differing=false;
                for(int i=0;i<group.size();i++){Fact f=group.get(i);if(i>0)out.append("; ");String old=values.putIfAbsent(folded(f.predicate()),folded(f.value()));if(old!=null&&!old.equals(folded(f.value())))differing=true;
                    if(!Set.of("native_text","certified_rendered_text","empty").contains(f.anchor().coverage()))out.append("[OCR/unconfirmed] ");out.append(phrase(f.predicate())).append(' ').append(phrase(f.value()));anchor(out,refs,f.anchor());}
                if(differing)out.append(" (different values are stated; their context must not be conflated)");out.append('\n');
            }
        }
        if(!relationships.isEmpty()){out.append("\nRelationships, exceptions and conditions\n");for(Fact f:relationships){out.append("• ");statement(out,refs,f);out.append('\n');}}
        if(!timeline.isEmpty()){out.append("\nChronology in source order\n");for(Fact f:timeline){out.append("• ");statement(out,refs,f);out.append('\n');}}
        if(!unparsed.isEmpty()){out.append("\nOther source statements (interpretation unresolved)\n");for(Fact f:unparsed){out.append("• ");statement(out,refs,f);out.append('\n');}}
        int mentioned=selected.stream().map(Fact::anchor).map(Anchor::section).collect(java.util.stream.Collectors.toSet()).size();
        out.append("\nSource sections represented in this overview: ").append(mentioned).append(" of ").append(r.sections).append("; ").append(selected.size()).append(" selected source units of ").append(r.units).append(" scanned.");
    }
    static Output analyze(Scan scan,String question,String prior,Detail detail,long memory,ContextRanking context,Runnable cancellation)throws Exception{
        return analyze(scan,question,prior,detail,memory,context,cancellation,null);
    }
    static Output analyze(Scan scan,String question,String prior,Detail detail,long memory,ContextRanking context,Runnable cancellation,NexusDocumentMeasureLedger.Factory ledger)throws Exception{
        try(Reading r=new Reading(question,prior,Math.max(16384L,memory),ledger,cancellation)){
            scan.scan(row->{cancellation.run();r.consume(row);});r.closeSection();r.dialogue.finish();cancellation.run();
            return finish(r,detail,memory,context,ContextEvidence.empty(),cancellation);
        }
    }
    static Output analyzeProgressively(Scan scan,String question,String prior,Detail detail,long memory,ProgressiveContext context,Runnable cancellation)throws Exception{
        return analyzeProgressively(scan,question,prior,detail,memory,context,cancellation,null);
    }
    static Output analyzeProgressively(Scan scan,String question,String prior,Detail detail,long memory,ProgressiveContext context,Runnable cancellation,NexusDocumentMeasureLedger.Factory ledger)throws Exception{
        try(Reading r=new Reading(question,prior,Math.max(16384L,memory/2),ledger,cancellation)){
        Consumer<Evidence> projection=row->{cancellation.run();r.consume(row);};
        // Exact arithmetic requires only source math; a native pass would
        // neither verify a number nor improve unit conversion. For natural
        // language questions/summary the observer wraps this same single scan.
        ContextEvidence acquisition;
        if(context==null||Set.of("sum","average","min","max","percent","reported_aggregate").contains(r.mode)){scan.scan(projection);acquisition=ContextEvidence.empty();}
        else acquisition=context.evidence(r.nativeQuery,scan,projection);
        r.closeSection();r.dialogue.finish();cancellation.run();return finish(r,detail,memory,null,acquisition==null?ContextEvidence.empty():acquisition,cancellation);
        }
    }
    private static Output finish(Reading r,Detail detail,long memory,ContextRanking context,ContextEvidence acquisition,Runnable cancellation)throws Exception{
        LinkedHashMap<Anchor,Integer> citations=new LinkedHashMap<>();StringBuilder out=new StringBuilder();String method="source-bound discourse and quantity analysis";
        if(r.amounts.ledger!=null)method+="; private exact distinct-measure ledger";
        if(acquisition.coverage()!=null){method+="; progressive native evidence";if(!acquisition.claims().isEmpty())method+="; acquired E07 source-bound claims";if(!acquisition.ranks().isEmpty())method+="; acquired E07 contextual ranking";}
        if(r.question.isBlank()){
            synthesizeSummary(r,detail,memory,out,citations);
            if(context!=null&&!citations.isEmpty())try{
                acquisition=context.evidence("",new ArrayList<>(citations.keySet()));cancellation.run();
                if(acquisition!=null&&!acquisition.claims().isEmpty())method+="; acquired E07 source-bound claims";
            }catch(Exception unavailable){cancellation.run();method+="; acquired E07 source reading unavailable";}
        }
        else if(r.recorded!=null){r.recorded.render(out,citations);method+="; exact recorded source aggregate";}
        else if(!arithmetic(r,out,citations)){
            List<Candidate> ordered=r.relevant.rows();int responseLimit=detail==Detail.BRIEF?4:detail==Detail.DETAILED?8:Integer.MAX_VALUE;
            long responseBytes=0, responseGrant=Math.max(8192L,memory/4);
            if(context!=null){
                try{
                    LinkedHashMap<Anchor,Candidate> pool=new LinkedHashMap<>();
                    // Compatibility observer: all resource-retained evidence,
                    // not a response-detail-dependent candidate count. The
                    // Android production observer processes source windows
                    // progressively instead of using this retained-pool path.
                    for(Candidate c:ordered)pool.put(c.fact().anchor(),c);
                    for(Candidate c:r.bestBySection.rows())pool.putIfAbsent(c.fact().anchor(),new Candidate(c.fact(),0.0));
                    List<Anchor> candidates=new ArrayList<>(pool.keySet());
                    acquisition=context.evidence(r.nativeQuery,candidates);Map<Anchor,Double> ranks=acquisition==null?Map.of():acquisition.ranks();cancellation.run();
                    if(acquisition!=null&&!acquisition.claims().isEmpty())method+="; acquired E07 source-bound claims";
                    if(ranks!=null&&!ranks.isEmpty()){
                        Set<Anchor> held=new HashSet<>();for(Candidate c:ordered)held.add(c.fact().anchor());
                        for(Candidate c:pool.values())if(!held.contains(c.fact().anchor())&&ranks.getOrDefault(c.fact().anchor(),0.0)>0)ordered.add(c);
                        ordered.sort(Comparator.<Candidate>comparingDouble(c->c.score()+Math.max(0,Math.min(1,ranks.getOrDefault(c.fact().anchor(),0.0)))*2).reversed());
                        method+="; acquired E07 contextual ranking of retained candidates";
                    }
                }catch(Exception unavailable){cancellation.run();method+="; acquired E07 ranking unavailable";}
            }
            if(acquisition.coverage()!=null&&!acquisition.ranks().isEmpty()){
                final Map<Anchor,Double> ranks=acquisition.ranks();Map<Integer,List<Anchor>> bySection=new HashMap<>();
                for(Anchor contextAnchor:ranks.keySet())bySection.computeIfAbsent(contextAnchor.section(),ignored->new ArrayList<>()).add(contextAnchor);
                for(List<Anchor> windows:bySection.values())windows.sort(Comparator.comparingLong(Anchor::startCodePoint));
                Set<Anchor> held=new HashSet<>();ArrayList<Candidate> reranked=new ArrayList<>();
                for(Candidate row:ordered){Anchor a=row.fact().anchor();held.add(a);double score=ranks.getOrDefault(a,0.0);
                    // Progressively assembled exact windows may be wider
                    // than the source's discourse unit. Overlap transfers
                    // retrieval relevance only, not a fact or a proposition.
                    List<Anchor> windows=bySection.getOrDefault(a.section(),List.of());int lo=0,hi=windows.size();
                    while(lo<hi){int mid=lo+(hi-lo)/2;if(windows.get(mid).endCodePoint()<=a.startCodePoint())lo=mid+1;else hi=mid;}
                    for(int i=lo;i<windows.size();i++){Anchor window=windows.get(i);if(window.startCodePoint()>=a.endCodePoint())break;score=Math.max(score,ranks.getOrDefault(window,0.0));}
                    reranked.add(new Candidate(row.fact(),row.score()+Math.max(0,Math.min(1,score))*2));
                }
                for(Map.Entry<Anchor,Double> row:ranks.entrySet())if(!held.contains(row.getKey())&&row.getValue()>0){Anchor a=row.getKey();
                    // An E07-only hit is a related literal passage; do not
                    // parse a wider retrieved window into an asserted fact.
                    reranked.add(new Candidate(new Fact(a,"","",a.source(),qualification(a.source()),Kind.TEXT,terms(a.source())),row.getValue()*2));
                }
                reranked.sort(LOWEST.reversed());ordered=reranked;
            }
            final List<Fact> supported=ordered.stream().map(Candidate::fact).filter(f->directCoverage(f,r)).toList();
            boolean connected=supported.isEmpty()&&!r.missingChoice()&&!Set.of("why","sum","average","min","max","difference","percent","compare").contains(r.mode)&&relationalSynthesis(r,out,citations,Math.max(4096L,memory/8));
            if(supported.isEmpty()&&!connected)out.append("A directly supported answer to this question is not established by the readable source.\n");
            else if(r.mode.equals("why"))out.append("The source explicitly connects the following statements; this is its explanation, not independently established causation.\n");
            else if(!connected)out.append("Relevant stated information:\n");
            HashSet<String> fingerprints=new HashSet<>();int n=0;
            for(Fact f:supported){String key=fingerprint(f);if(!fingerprints.add(key))continue;
                long cost=512L+4L*f.anchor().source().length();if(cost>responseGrant-responseBytes)continue;responseBytes+=cost;
                out.append("• ");statement(out,citations,f);out.append('\n');if(++n>=responseLimit)break;}
            if(!r.missingChoice()&&!r.reports.isEmpty()){
                List<Reported> reported=new ArrayList<>(r.reports);reported.sort(r.reports.comparator().reversed());boolean heading=false;
                int shown=0;for(Reported value:reported){var report=value.report();if(citations.containsKey(report.witness()))continue;
                    if(value.bytes()>responseGrant-responseBytes)continue;responseBytes+=value.bytes();
                    if(!heading){out.append("\nExplicitly attributed source statements (direct speech, not independent assertions):\n");heading=true;}
                    out.append("• ").append(report.speaker()).append(" states: “").append(phrase(report.utterance())).append('”');anchor(out,citations,report.witness());out.append('\n');
                    if(++shown>=responseLimit)break;
                }
                if(heading){out.append("The named speaker is the explicitly attributed utterer of the outer quotation. Pronouns within quoted or hypothetical speech, other identities, and claim validity remain unverified.\n");method+="; exact dialogue attribution";}
            }
            if(r.missingChoice())out.append("The explicitly requested choice was not observed literally in the selected source. Similar wording alone does not establish it.\n");
            if(n==0&&!connected){int k=0;out.append("Related source passages (not an inferred answer):\n");for(Candidate row:ordered){Fact f=row.fact();if(!fingerprints.add(fingerprint(f)))continue;
                long cost=512L+4L*f.anchor().source().length();if(cost>responseGrant-responseBytes)continue;responseBytes+=cost;
                out.append("• ").append(phrase(f.anchor().source()));anchor(out,citations,f.anchor());out.append('\n');if(++k>=responseLimit)break;}}
            if(r.mode.equals("why")&&n>0)causalSynthesis(supported,r,out,citations);
            if(n>0)sourceOppositions(supported,r,out,citations,Math.max(4096L,memory/8));
            if(n>0&&supported.size()>n)out.append("Additional candidate statements occur in the selected source.\n");
        }
        if(acquisition.localCoverage()!=null&&!r.question.isBlank()){
            LocalCoverage v=acquisition.localCoverage();
            // Distributional resemblance is a retrieval cue, never an
            // acquired semantic assertion or a reason to reinterpret literal
            // source statements. Keep scores and coverage visibly separate.
            long localBytes=Math.max(1024L,memory/16);boolean heading=false;
            List<Map.Entry<Anchor,Double>> local=new ArrayList<>(acquisition.localRanks().entrySet());
            local.sort(Map.Entry.<Anchor,Double>comparingByValue().reversed().thenComparing(e->e.getKey().section()).thenComparing(e->e.getKey().startCodePoint()));
            for(var item:local){Anchor a=item.getKey();if(citations.containsKey(a))continue;
                long cost=512L+4L*a.source().length();if(cost>localBytes)continue;localBytes-=cost;
                if(!heading){out.append("\nRelated passages from this document's learned local wording (not an asserted answer or acquired semantic reading):\n");heading=true;}
                out.append("• ").append(phrase(a.source()));anchor(out,citations,a);out.append('\n');
            }
            if(!acquisition.localRanks().isEmpty())method+="; source-local distributional retrieval";
            out.append("\nSource-local context coverage: ").append(v.retainedPoints()).append(" of ").append(v.eligiblePoints()).append(" eligible exact source points retained.");
            if(!v.limitation().isBlank())out.append(' ').append(v.limitation()).append('.');
        }
        nativeObservations(acquisition,r,out,citations,Math.max(4096L,memory/8));
        if(acquisition.coverage()!=null){NativeCoverage v=acquisition.coverage();
            out.append("\nAcquired E07 coverage: ").append(v.windows()).append(" exact source windows traversed; ").append(v.sourcePoints()).append(" Unicode points, ").append(v.readablePoints()).append(" readable; parser readback (including unresolved) ").append(v.parserPoints()).append(" points; usable contextual encoding ").append(v.encoderPoints()).append(" points. ").append(v.retainedClaims()).append(" of ").append(v.observedClaims()).append(" machine claim observations retained.");
            if(!v.limitation().isBlank())out.append(" Resource/edition limitation: ").append(v.limitation()).append('.');
            if(v.parserPoints()<v.readablePoints()||!r.question.isBlank()&&v.encoderPoints()<v.readablePoints())out.append(" Acquired semantic coverage is incomplete; the source projection scan still covers the entire selected extent.");
        }
        boolean reduced=r.relevant.considered>r.relevant.queue.size()||r.bestBySection.considered>r.bestBySection.queue.size()||r.relations.considered>r.relations.queue.size()||r.recorded!=null&&r.recorded.reduced;
        if(r.uncertain>0)out.append("\nCoverage warning: ").append(r.uncertain).append(" section(s) contain OCR or otherwise incomplete textual evidence. Visual diagrams or text not present in the projection may remain unread.");
        out.append("\n\nProcessed ").append(r.sections).append(" section(s), ").append(r.points).append(" Unicode source points.");
        if(reduced)out.append(" The document was scanned across the selected extent; retained evidence was reduced to the response memory grant.");
        if(r.followup)out.append(" Prior question used as retrieval context only; pronoun or alternate-subject identity is not assumed to be resolved.");
        if(!r.question.isBlank())out.append(" No source statement is independently verified merely by this analysis.");
        return new Output(out.toString(),List.copyOf(citations.keySet()),r.sections,r.points,r.units,r.uncertain,reduced,method);
    }
}
