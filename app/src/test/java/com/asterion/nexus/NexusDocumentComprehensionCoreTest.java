package com.asterion.nexus;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

/** Exercises actual streaming discourse reducer on new non-training texts,
 * not claims about general model quality or Android/native availability. */
public class NexusDocumentComprehensionCoreTest {
    private static NexusDocumentComprehensionCore.Output read(List<String> pages,String question,String prior,String detail,long budget)throws Exception{
        return NexusDocumentComprehensionCore.analyze(target->{
            for(int i=0;i<pages.size();i++){
                String p=pages.get(i);var stream=new NexusDocumentComprehensionCore.Sentences(i,"Page "+(i+1),"native_text",target);
                for(int at=0;at<p.length();){int next=Math.min(p.length(),at+127);if(next<p.length()&&Character.isHighSurrogate(p.charAt(next-1)))next--;
                    stream.accept(p.substring(at,next));at=next;}
                stream.finish();
            }
        },question,prior,NexusDocumentComprehensionCore.Detail.parse(detail),budget,null,()->{});
    }
    @Test public void lateDistinctPositionSurvivesRepeatedEarlierClaimsWithBoundedMemory()throws Exception{
        List<String> pages=new ArrayList<>(Collections.nCopies(512,"Reservoir capacity is 14 kg."));
        pages.add("Reservoir capacity is 15 kg.");
        var answer=read(pages,"What is the reservoir capacity?",null,"brief",65536);
        assertEquals(513,answer.sections());
        assertTrue(answer.text(),answer.text().contains("Different or opposing stated positions"));
        assertTrue(answer.text(),answer.text().contains("Neither statement is silently selected"));
        var late=answer.citations().stream().filter(a->a.section()==512).findFirst().orElseThrow();
        assertEquals(pages.get(512),late.source());
    }
    @Test public void pairedMetricTransitionsRemainSeparateAndUsePercentagePoints()throws Exception{
        String literal="Precision 82.4%→82.2%, recall 47.9%→48.5%.";
        var recall=read(List.of(literal),"What is the difference in recall?",null,"detailed",1<<20);
        assertTrue(recall.text(),recall.text().contains("Difference (second minus first): 0.6 percentage points"));
        assertTrue(recall.citations().stream().anyMatch(a->a.source().equals("recall 47.9%→48.5%")));
        for(var a:recall.citations())assertEquals(a.source(),literal.substring(literal.offsetByCodePoints(0,(int)a.startCodePoint()),literal.offsetByCodePoints(0,(int)a.endCodePoint())));
        var both=read(List.of(literal),"Difference in precision and recall?",null,"detailed",1<<20);
        assertFalse(both.text(),both.text().contains("Difference (second minus first):"));
        var from=read(List.of("Completion increased from 20% to 30%."),"Percentage change in completion?",null,"detailed",1<<20);
        assertTrue(from.text(),from.text().contains("10 percentage points"));assertTrue(from.text(),from.text().contains("Relative change: 50%"));
        var range=read(List.of("Usual temperature 2 to 5 degrees."),"Difference in temperature?",null,"detailed",1<<20);
        assertFalse(range.text(),range.text().contains("Difference (second minus first):"));
    }
    @Test public void statedCausalChainCarriesIndependentWitnesses()throws Exception{
        var answer=read(List.of("The coastal workshop closed because the main pump stopped.","The main pump stopped because the motor overheated.","The storage shed is painted green."),"Why did the coastal workshop close?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("source-linked explanation"));assertTrue(answer.text(),answer.text().contains("motor overheated"));
        assertEquals(2,answer.citations().size());assertEquals(1,answer.citations().get(1).section());assertFalse(answer.text().contains("painted green"));
    }
    @Test public void conditionalAndNegativeEvidenceRemainsQualified()throws Exception{
        var answer=read(List.of("If the valve remains closed, the transfer may continue only at low pressure.","The valve is not certified for steam."),"",null,"comprehensive",1<<20);
        assertTrue(answer.text(),answer.text().contains("only at low pressure"));assertTrue(answer.text(),answer.text().contains("not certified"));
        assertTrue(answer.text(),answer.text().contains("conditions"));assertEquals(2,answer.citations().size());
    }
    @Test public void unsupportedQuestionDoesNotInventFromNearbyText()throws Exception{
        var answer=read(List.of("The blue reservoir is near the depot.","The reservoir contains 17 liters."),"Why did the reservoir fail?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("not established"));assertFalse(answer.text(),answer.text().contains("explicitly connects"));
    }
    @Test public void exactArithmeticAndFollowup()throws Exception{
        List<String> pages=List.of("North district revenue is 125.75 USD.","South district revenue is 74.25 USD.");
        var answer=read(pages,"What is the total district revenue?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("Sum: 200 USD"));assertEquals(2,answer.citations().size());
        var follow=read(pages,"What is the difference?","What is district revenue?","detailed",1<<20);
        assertTrue(follow.text(),follow.text().contains("-51.5 USD"));
    }
    @Test public void mixedCurrenciesCannotBeCombined()throws Exception{
        var answer=read(List.of("North district revenue is 125.75 USD.","South district revenue is 74.25 EUR."),"Total district revenue?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("Calculation not established"));assertFalse(answer.text(),answer.text().contains("Sum: 200"));
    }
    @Test public void exactDimensionalArithmeticPreservesOriginalUnitsAndWitnesses()throws Exception{
        var mass=read(List.of("North district shipment mass is 1.25 kg.","South district shipment mass is 750 g."),"Total district shipment mass?",null,"detailed",1<<20);
        assertTrue(mass.text(),mass.text().contains("Sum: 2000 g"));assertTrue(mass.text().contains("converted exactly"));assertEquals(2,mass.citations().size());
        var time=read(List.of("North operation duration is 1 minute.","South operation duration is 95 seconds."),"Difference in operation duration?",null,"detailed",1<<20);
        assertTrue(time.text(),time.text().contains("1 minute"));assertTrue(time.text(),time.text().contains("95 second"));assertTrue(time.text(),time.text().contains("35 second"));
        var conflict=read(List.of("North district measurement is 1 kg.","South district measurement is 700 m."),"Total district measurement?",null,"detailed",1<<20);
        assertTrue(conflict.text(),conflict.text().contains("Calculation not established"));
        var duplicate=read(List.of("North district shipment mass is 1 kg.","North district shipment mass is 1000 g.","South district shipment mass is 2 kg."),"Total district shipment mass?",null,"detailed",1<<20);
        assertTrue(duplicate.text(),duplicate.text().contains("Sum: 3 kg"));assertTrue(duplicate.text(),duplicate.text().contains("not counted twice"));
    }
    @Test public void terminatingArithmeticRetainsMoreThanThirtyFourDigits()throws Exception{
        var answer=read(List.of("North district mass is 123456789012345678901234567890123456789.5 kg.","South district mass is 0.5 kg."),"Average district mass?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("61728394506172839450617283945061728395 kg"));
    }
    @Test public void exactScientificNotationAndDistinctCellCoordinates()throws Exception{
        var scientific=read(List.of("North sample mass is 3e3 g.","South sample mass is 2.5e-1 kg."),"Total sample mass?",null,"detailed",1<<20);
        assertTrue(scientific.text(),scientific.text().contains("Sum: 3250 g"));
        var result=NexusDocumentComprehensionCore.analyze(target->{
            for(int row:new int[]{2,3,2}){
                String literal=row==2?"1.25e2":"2.75e2";
                var anchor=new NexusDocumentComprehensionCore.Anchor(row,"Costs · B"+row,literal,0,literal.length(),"native_text");
                target.accept(new NexusDocumentComprehensionCore.Evidence(anchor,new NexusDocumentComprehensionCore.Cell("Costs",row,2,"value","Expense USD","Same repeated display label","USD")));
            }
        },"Sum expense?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(result.text(),result.text().contains("Sum: 400 USD"));assertTrue(result.text().contains("2 matching distinct source values"));
    }
    @Test public void pressureCannotTurnUnretainedRepeatedCellsIntoNewAddends()throws Exception{
        var result=NexusDocumentComprehensionCore.analyze(target->{
            for(int repetition=0;repetition<2;repetition++)for(int row=0;row<300;row++){
                var a=new NexusDocumentComprehensionCore.Anchor(row,"Costs · B"+row,"1",0,1,"native_text");
                target.accept(new NexusDocumentComprehensionCore.Evidence(a,new NexusDocumentComprehensionCore.Cell("Costs",row,2,"value","Expense USD","Row "+row,"USD")));
            }
        },"Sum expense?",null,NexusDocumentComprehensionCore.Detail.DETAILED,32768,null,()->{});
        assertTrue(result.text(),result.text().contains("resource grant cannot retain all exact distinct measures"));assertFalse(result.text().contains("Sum:"));
        var extreme=read(List.of("North sample mass is 1e1000000000 kg.","South sample mass is 1 kg."),"Total sample mass?",null,"detailed",32768);
        assertTrue(extreme.text(),extreme.text().contains("resource grant"));assertFalse(extreme.text().contains("Sum:"));
    }
    @Test public void missingWorksheetContextCannotSilentlyCalculateOnlyTheKnownSubset()throws Exception{
        var result=NexusDocumentComprehensionCore.analyze(target->{
            for(int row=2;row<=4;row++){
                String coverage=row==4?"unconfirmed_grid_headers":"native_text";
                var a=new NexusDocumentComprehensionCore.Anchor(row,"Costs · B"+row,"10",0,2,coverage);
                target.accept(new NexusDocumentComprehensionCore.Evidence(a,new NexusDocumentComprehensionCore.Cell("Costs",row,2,"value","Expense USD","Row "+row,"USD")));
            }
        },"Sum expense?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(result.text(),result.text().contains("selected worksheet contexts could not be verified completely"));
        assertFalse(result.text().contains("Sum: 20"));
    }
    @Test public void exactGridArithmeticKeepsCellReferencesAndIgnoresFormula()throws Exception{
        var answer=NexusDocumentComprehensionCore.analyze(target->{
            var a=new NexusDocumentComprehensionCore.Anchor(0,"Accounts · B2","53.20",0,5,"native_text");
            var b=new NexusDocumentComprehensionCore.Anchor(1,"Accounts · B3","46.80",0,5,"native_text");
            var f=new NexusDocumentComprehensionCore.Anchor(2,"Accounts · B4","=SUM(B2:B3)",0,11,"native_text");
            target.accept(new NexusDocumentComprehensionCore.Evidence(a,new NexusDocumentComprehensionCore.Cell("Accounts",2,2,"value","Revenue (USD)","North","USD")));
            target.accept(new NexusDocumentComprehensionCore.Evidence(b,new NexusDocumentComprehensionCore.Cell("Accounts",3,2,"value","Revenue (USD)","South","USD")));
            target.accept(new NexusDocumentComprehensionCore.Evidence(f,new NexusDocumentComprehensionCore.Cell("Accounts",4,2,"formula","Revenue (USD)","Total","USD")));
        },"Sum revenue?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(answer.text(),answer.text().contains("Sum: 100 USD"));assertEquals(2,answer.citations().size());assertEquals("Accounts · B3",answer.citations().get(1).title());
    }
    @Test public void largeSourceScannedEvenWhenResponseMemoryIsSmall()throws Exception{
        var pages=new ArrayList<String>();for(int i=0;i<480;i++)pages.add("Ordinal "+i+" is recorded as ordinary data. ");
        pages.add("The northern inspection is approved after independent review. The final reference is cyan 🟦. ");
        var answer=read(pages,"What is the final reference?",null,"brief",32768);
        assertEquals(pages.size(),answer.sections());long expected=pages.stream().mapToLong(p->p.codePointCount(0,p.length())).sum();assertEquals(expected,answer.sourceCodePoints());
        assertTrue(answer.text(),answer.text().contains("cyan"));assertEquals(480,answer.citations().get(0).section());
        for(var ref:answer.citations()){
            String page=pages.get(ref.section());int start=page.offsetByCodePoints(0,Math.toIntExact(ref.startCodePoint()));int end=page.offsetByCodePoints(0,Math.toIntExact(ref.endCodePoint()));
            assertEquals(page.substring(start,end),ref.source());
        }
    }
    @Test public void ocrUnconfirmedValueIsNotSilentlyCalculated()throws Exception{
        var answer=NexusDocumentComprehensionCore.analyze(target->{
            target.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(0,"Scanned page","North district expense is 50.00 USD.",0,36,"ocr_unvalidated"),null));
            target.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(1,"Page 2","South district expense is 20.00 USD.",0,36,"native_text"),null));
        },"Sum district expense",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertFalse(answer.text(),answer.text().contains("Sum: 70"));assertTrue(answer.text(),answer.text().contains("Coverage warning"));
    }
    @Test public void tableArithmeticCitesWitnessedHeaderAndRefusesMixedMeasures()throws Exception{
        var header=new NexusDocumentComprehensionCore.Anchor(0,"Budget · B1","Revenue USD",0,11,"native_text");
        var a=new NexusDocumentComprehensionCore.Anchor(1,"Budget · B2","12.25",0,5,"native_text");
        var b=new NexusDocumentComprehensionCore.Anchor(2,"Budget · B3","87.75",0,5,"native_text");
        var other=new NexusDocumentComprehensionCore.Anchor(3,"Budget · C3","50",0,2,"native_text");
        NexusDocumentComprehensionCore.Evidence x=new NexusDocumentComprehensionCore.Evidence(a,new NexusDocumentComprehensionCore.Cell("Budget",2,2,"value","Revenue USD","North","USD",header,null));
        NexusDocumentComprehensionCore.Evidence y=new NexusDocumentComprehensionCore.Evidence(b,new NexusDocumentComprehensionCore.Cell("Budget",3,2,"value","Revenue USD","South","USD",header,null));
        var answer=NexusDocumentComprehensionCore.analyze(sink->{sink.accept(x);sink.accept(y);},"Total revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(answer.text(),answer.text().contains("Sum: 100 USD"));assertTrue(answer.citations().contains(header));
        var mixed=NexusDocumentComprehensionCore.analyze(sink->{sink.accept(x);sink.accept(y);sink.accept(new NexusDocumentComprehensionCore.Evidence(other,new NexusDocumentComprehensionCore.Cell("Budget",3,3,"value","Forecast revenue","South","USD")));},"Total revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(mixed.text(),mixed.text().contains("Calculation not established"));
    }
    @Test public void comprehensiveIsNotAFixedTwentySentenceAperture()throws Exception{
        StringBuilder text=new StringBuilder();for(int i=1;i<=45;i++)text.append("Independently listed location ").append(i).append(" is reserved for observation. ");
        var result=read(List.of(text.toString()),"",null,"comprehensive",4L<<20);
        assertTrue(result.text(),result.text().contains("location 45: is reserved"));assertEquals(45,result.citations().size());
    }
    @Test public void longUnicodeWithoutPunctuationRetainsEveryScalar()throws Exception{
        String literal="字🦉 ".repeat(9500)+"Final identifier is Lapis.";
        var result=read(List.of(literal),"What is the final identifier?",null,"brief",1<<20);
        assertEquals(literal.codePointCount(0,literal.length()),result.sourceCodePoints());
        assertTrue(result.text(),result.text().contains("Lapis"));
        for(var ref:result.citations())assertEquals(literal.substring(literal.offsetByCodePoints(0,Math.toIntExact(ref.startCodePoint())),literal.offsetByCodePoints(0,Math.toIntExact(ref.endCodePoint()))),ref.source());
    }
    @Test public void exactNominalLinkSupportsAComposedQuestionAcrossSections()throws Exception{
        var answer=read(List.of("The northern device is a pressure vessel.","The pressure vessel requires annual inspection.","A southern enclosure is decorative."),"What annual inspection applies to the northern device?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("Linked source evidence"));assertTrue(answer.text(),answer.text().contains("same subject"));
        assertTrue(answer.citations().stream().anyMatch(a->a.section()==0));assertTrue(answer.citations().stream().anyMatch(a->a.section()==1));
    }
    @Test public void typedNativeReadingsJoinOnlyExactWitnessedOperandsAndRemainUnconfirmed()throws Exception{
        var answer=NexusDocumentComprehensionCore.analyze(target->{
            target.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(0,"A","An amber relay supports the pump.",0,33,"native_text"),null));
            target.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(1,"B","The pump powers an auxiliary fan.",0,33,"native_text"),null));
        },"Amber relay auxiliary fan relationship",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,(question,candidates)->{
            var a=candidates.stream().filter(c->c.section()==0).findFirst().orElseThrow();var b=candidates.stream().filter(c->c.section()==1).findFirst().orElseThrow();String parser="a".repeat(64);
            var first=new NexusDocumentComprehensionCore.NativeClaim(a,parser,"supports","one",false,"asserted",null,List.of(
                new NexusDocumentComprehensionCore.NativeArgument("device","entity","amber relay"),new NexusDocumentComprehensionCore.NativeArgument("device","entity","pump")),false);
            var second=new NexusDocumentComprehensionCore.NativeClaim(b,parser,"powers","one",false,"asserted",null,List.of(
                new NexusDocumentComprehensionCore.NativeArgument("device","entity","pump"),new NexusDocumentComprehensionCore.NativeArgument("device","entity","auxiliary fan")),false);
            return new NexusDocumentComprehensionCore.ContextEvidence(Map.of(),List.of(first,second));
        },()->{});
        assertTrue(answer.text(),answer.text().contains("Conditional E07 relationship evidence"));assertTrue(answer.text(),answer.text().contains("machine interpretations, not confirmed source facts"));
        assertTrue(answer.method().contains("source-bound claims"));
    }
    @Test public void differentRoleLinksRemainExplicitAndCrossScopeHomonymsDoNotJoin()throws Exception{
        for(boolean sameScope:new boolean[]{true,false}){
        var answer=NexusDocumentComprehensionCore.analyze(target->{
            for(var a:List.of(new NexusDocumentComprehensionCore.Anchor(0,"A","The manager approved the courier.",0,33,"native_text"),
                new NexusDocumentComprehensionCore.Anchor(1,"B","The courier delivered the certificate.",0,38,"native_text"),
                new NexusDocumentComprehensionCore.Anchor(2,"C","The courier carried specimens.",0,30,"native_text")))target.accept(new NexusDocumentComprehensionCore.Evidence(a,null));
        },"Manager certificate courier relationship",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,(question,candidates)->{
            var a=candidates.stream().filter(c->c.section()==0).findFirst().orElseThrow();var b=candidates.stream().filter(c->c.section()==1).findFirst().orElseThrow();String parser="b".repeat(64);
            var first=new NexusDocumentComprehensionCore.NativeClaim(a,parser,"approved","one",false,"asserted",null,List.of(
                new NexusDocumentComprehensionCore.NativeArgument("actor","entity","manager"),new NexusDocumentComprehensionCore.NativeArgument("target","entity","courier")),false);
            var second=new NexusDocumentComprehensionCore.NativeClaim(b,parser,"delivered",sameScope?"one":"two",false,"asserted",null,List.of(
                new NexusDocumentComprehensionCore.NativeArgument("actor","entity","courier"),new NexusDocumentComprehensionCore.NativeArgument("target","entity","certificate")),false);
            return new NexusDocumentComprehensionCore.ContextEvidence(Map.of(),List.of(first,second));
        },()->{});
        assertEquals(answer.text(),sameScope,answer.text().contains("shared courier; target ↔ actor"));
        if(sameScope)assertTrue(answer.text().contains("identity not independently established"));
        }
    }
    @Test public void relatedParagraphPreservesSourceAndQualificationWithoutInventingAnswer()throws Exception{
        String passage="The coastal survey reports tidal pressure. Three gauges were calibrated. No winter reading has been verified.";
        var answer=read(List.of(passage,"A different survey has unknown staffing."),"What remains unverified for the coastal survey?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.citations().stream().anyMatch(a->a.source().equals(passage)));
        assertTrue(answer.text(),answer.text().contains("Related source passages (not an inferred answer)"));
        for(var citation:answer.citations())if(citation.section()==0){
            assertEquals(citation.source(),passage.substring((int)citation.startCodePoint(),(int)citation.endCodePoint()));
        }
    }
    @Test public void actualProgressiveWindowAssemblerCrossesFormerCandidateCeilingsExactly(){
        var emitted=new ArrayList<NexusDocumentComprehensionCore.SourceWindow>();var sizes=new ArrayList<Integer>();
        var windows=new NexusDocumentComprehensionCore.ProgressiveWindows(17,2048,batch->{sizes.add(batch.size());emitted.addAll(batch);});
        String literal="北🦉 The survey is planned. ".repeat(90)+"The late marker is violet.";
        int at=0;long scalar=0;while(at<literal.length()){
            int end=Math.min(literal.length(),at+31);if(end<literal.length()&&Character.isHighSurrogate(literal.charAt(end-1)))end--;
            String fragment=literal.substring(at,end);long count=fragment.codePointCount(0,fragment.length());
            windows.accept(new NexusDocumentComprehensionCore.Anchor(0,"Survey",fragment,scalar,scalar+count,"native_text"));at=end;scalar+=count;
        }
        windows.finish();assertTrue(emitted.size()>32);assertTrue(sizes.size()>1);assertEquals(scalar,windows.sourcePoints);
        assertEquals(literal,emitted.stream().map(w->w.anchor().source()).collect(java.util.stream.Collectors.joining()));
        long cursor=0;for(var w:emitted){assertEquals(cursor,w.anchor().startCodePoint());assertTrue(w.anchor().endCodePoint()-cursor<=17);cursor=w.anchor().endCodePoint();}
        assertTrue(emitted.stream().anyMatch(w->!w.leftBoundary()||!w.rightBoundary()));assertEquals(scalar,cursor);
    }
    @Test public void progressivePressureDoesNotRescanOrTruncateLaterText()throws Exception{
        int[] scans={0};var pages=new ArrayList<String>();for(int i=0;i<100;i++)pages.add("The inventory item "+i+" is present.");pages.add("The rare observation is a cobalt hinge.");
        NexusDocumentComprehensionCore.Scan scan=sink->{scans[0]++;for(int i=0;i<pages.size();i++){String p=pages.get(i);sink.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(i,"Section "+i,p,0,p.codePointCount(0,p.length()),"native_text"),null));}};
        var result=NexusDocumentComprehensionCore.analyzeProgressively(scan,"What is the rare observation?",null,NexusDocumentComprehensionCore.Detail.DETAILED,8192,(question,actual,projection)->{
            var accumulated=new NexusDocumentComprehensionCore.ProgressiveEvidence(question,4096);long[] admitted={0};
            var windows=new NexusDocumentComprehensionCore.ProgressiveWindows(64,2048,batch->{for(var w:batch){if(admitted[0]++<37){accumulated.parserRead(w.anchor(),List.of());accumulated.encoderRead(w.anchor(),.3);}else accumulated.limited("Tested resource pressure");}});
            actual.scan(row->{projection.accept(row);windows.accept(row.anchor());});windows.finish();return accumulated.finish(windows.windows,windows.sourcePoints,windows.readablePoints);
        },()->{});
        long expected=pages.stream().mapToLong(p->p.codePointCount(0,p.length())).sum();assertEquals(1,scans[0]);assertEquals(expected,result.sourceCodePoints());
        assertTrue(result.text(),result.text().contains("cobalt hinge"));assertTrue(result.text(),result.text().contains("Acquired semantic coverage is incomplete"));
        assertTrue(result.text(),result.text().contains("Tested resource pressure"));assertTrue(result.text(),result.text().contains("101 exact source windows"));
    }
    @Test public void progressiveSimilarityUsesCompleteCohortAndRetainsLateStrongerEvidence(){
        var accumulated=new NexusDocumentComprehensionCore.ProgressiveEvidence("late relevant item",8192);long points=0;
        for(int i=0;i<65;i++){String text="Window "+i+" evidence "+"z".repeat(80);long count=text.length();var anchor=new NexusDocumentComprehensionCore.Anchor(i,"Section "+i,text,0,count,"native_text");
            accumulated.encoderRead(anchor,i==64?.99:.1);points+=count;}
        var result=accumulated.finish(65,points,points);assertEquals(points,result.coverage().encoderPoints());assertTrue(result.ranks().keySet().stream().anyMatch(a->a.section()==64));
        assertTrue(result.ranks().size()<65);assertEquals(65,result.coverage().windows());
    }
    @Test public void progressiveClaimGrantAdmitsLateRelevantClaimAndKeepsTotalObservedCount(){
        var accumulated=new NexusDocumentComprehensionCore.ProgressiveEvidence("cobalt hinge",8192);long points=0;String parser="a".repeat(64);
        for(int i=0;i<90;i++){
            String literal=i==89?"The cobalt hinge is new.":"The routine label is present.";long n=literal.length();var anchor=new NexusDocumentComprehensionCore.Anchor(i,"Note "+i,literal,0,n,"native_text");
            var claim=new NexusDocumentComprehensionCore.NativeClaim(anchor,parser,"present","one",false,"asserted",null,List.of(new NexusDocumentComprehensionCore.NativeArgument("item","entity",i==89?"cobalt hinge":"routine label")),false);
            accumulated.parserRead(anchor,List.of(claim));points+=n;
        }
        var observed=accumulated.finish(90,points,points);assertEquals(90,observed.coverage().observedClaims());assertTrue(observed.coverage().retainedClaims()<90);
        assertTrue(observed.claims().stream().anyMatch(c->c.anchor().section()==89));assertEquals(points,observed.coverage().parserPoints());
    }
    @Test public void opposingLiteralPositionsArePreservedWithoutChoosingAWinner()throws Exception{
        var answer=read(List.of("The warehouse valve is locked.","The warehouse valve is not locked.","If maintenance is required, the warehouse valve may remain locked."),"Is the warehouse valve locked?",null,"detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("opposing stated positions"));assertTrue(answer.text(),answer.text().contains("Neither statement is silently selected"));
        assertTrue(answer.citations().stream().anyMatch(a->a.section()==0));assertTrue(answer.citations().stream().anyMatch(a->a.section()==1));
        var timed=read(List.of("At dawn, the warehouse valve is locked.","At dusk, the warehouse valve is not locked."),"Is the warehouse valve locked?",null,"detailed",1<<20);
        assertFalse(timed.text(),timed.text().contains("opposing stated positions"));
    }
    @Test public void alternateSubjectFollowupUsesPriorTopicButDoesNotResolveToOldSubject()throws Exception{
        var answer=read(List.of("North basin capacity is 20 liters.","South basin capacity is 42 liters.","South river is scenic."),"What about South?","What is North basin capacity?","detailed",1<<20);
        assertTrue(answer.text(),answer.text().contains("42 liters"));assertFalse(answer.text(),answer.text().contains("20 liters"));
        assertFalse(answer.text(),answer.text().contains("scenic"));assertTrue(answer.text(),answer.text().contains("Prior question used as retrieval context only"));
    }
}
