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
}
