package com.asterion.nexus;

import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual delimited source parser and typed evidence, with original cell
 * coordinates. Recorded source aggregates are not arithmetic operands. */
public class NexusDocumentRecordedAggregateTest {
    private NexusDocumentComprehensionCore.Output answer(String source,String question,long memory)throws Exception{
        var rows=new ArrayList<NexusStructuredProjection.Fact>();
        NexusStructuredProjection.parse(NexusStructuredProjection.Format.CSV,new StringReader(source),rows::add,()->false);
        int pageSize=5,last=(rows.size()-1)/pageSize;
        return NexusDocumentComprehensionCore.analyze(target->NexusStructuredTableEvidence.scan(page->{
            int start=(int)(page*pageSize);return rows.subList(Math.min(start,rows.size()),Math.min(start+pageSize,rows.size()));
        },0,last,target,()->{},1<<20),question,null,NexusDocumentComprehensionCore.Detail.DETAILED,memory,null,()->{});
    }
    private static boolean cited(NexusDocumentComprehensionCore.Output result,String value,String address){return result.citations().stream().anyMatch(a->a.source().equals(value)&&a.title().contains(address));}
    @Test public void actualDetailRecalculationAndRecordedTotalHaveSeparateExactCitations()throws Exception{
        String csv="District,Revenue (USD)\r\nNorth,40\r\nSouth,60\r\nSubtotal,100\r\nTotal,100\r\n";
        var sum=answer(csv,"Calculate total revenue",1<<20);
        assertTrue(sum.text(),sum.text().contains("Sum: 100 USD"));assertTrue(sum.text().contains("2 matching distinct source values"));
        assertTrue(cited(sum,"40","row 2, column 2"));assertTrue(cited(sum,"60","row 3, column 2"));
        assertFalse(cited(sum,"100","row 4, column 2"));assertFalse(cited(sum,"100","row 5, column 2"));
        var recorded=answer(csv,"What total revenue is reported?",1<<20);
        assertTrue(recorded.text(),recorded.text().contains("Recorded aggregate (not recalculated)"));assertFalse(recorded.text().contains("Sum:"));
        assertTrue(cited(recorded,"100","row 5, column 2"));assertTrue(cited(recorded,"Revenue (USD)","row 1, column 2"));assertTrue(cited(recorded,"Total","row 5, column 1"));
        assertFalse(cited(recorded,"40","row 2, column 2"));assertFalse(cited(recorded,"100","row 4, column 2"));
        var subtotal=answer(csv,"What subtotal is recorded?",1<<20);
        assertTrue(cited(subtotal,"100","row 4, column 2"));assertFalse(cited(subtotal,"100","row 5, column 2"));
    }
    @Test public void inconsistentReportedTotalIsPreservedNotRecalculatedOrSilentlyChosen()throws Exception{
        String csv="District,Revenue (USD)\nNorth,40\nSouth,60\nTotal,100\nTotal,110\n";
        var recorded=answer(csv,"What is the reported total revenue?",1<<20);
        assertTrue(recorded.text(),recorded.text().contains("Different or conflicting recorded aggregate values; no unique total is established"));
        assertTrue(cited(recorded,"100","row 4, column 2"));assertTrue(cited(recorded,"110","row 5, column 2"));assertFalse(recorded.text().contains("Sum:"));
        var calculated=answer(csv,"Sum of reported revenue",1<<20);
        assertTrue(calculated.text(),calculated.text().contains("Sum: 100 USD"));assertFalse(cited(calculated,"110","row 5, column 2"));
    }
    @Test public void sameLabelDistinctDetailRowsAndOrdinaryEntityContainingTotalAreNotRemoved()throws Exception{
        String csv="District,Revenue (USD)\nTotal Energy,40\nTotal Energy,60\nGrand Total,100\n";
        var sum=answer(csv,"Sum revenue",1<<20);
        assertTrue(sum.text(),sum.text().contains("Sum: 100 USD"));assertTrue(sum.text().contains("2 matching distinct source values"));
        assertTrue(cited(sum,"40","row 2, column 2"));assertTrue(cited(sum,"60","row 3, column 2"));
        var recorded=answer(csv,"What is the recorded grand total revenue?",1<<20);
        assertTrue(cited(recorded,"100","row 4, column 2"));assertFalse(cited(recorded,"40","row 2, column 2"));
    }
    @Test public void qualifiedTotalMatchingMetricIsUnresolvedButUnrelatedEntityIsDetail()throws Exception{
        String csv="District,Revenue USD,Expense USD\nNorth,40,15\nSouth,60,25\nTotal Revenue,100,10\nTotal Energy,20,50\n";
        var sum=answer(csv,"Sum revenue",1<<20);
        assertTrue(sum.text(),sum.text().contains("source role is ambiguous"));assertFalse(sum.text().contains("Sum:"));
        var recorded=answer(csv,"What total revenue is reported?",1<<20);
        assertTrue(recorded.text(),recorded.text().contains("No matching recorded aggregate is established"));
        assertTrue(recorded.text(),recorded.text().contains("Source context or resource coverage is incomplete"));
        assertFalse(recorded.text().contains("Recorded aggregate (not recalculated)"));
        var expense=answer(csv,"Sum expense",1<<20);
        assertTrue(expense.text(),expense.text().contains("Sum: 100"));assertTrue(cited(expense,"50","row 5, column 3"));
        var withRecorded=answer(csv+"Total,120,100\n","What total revenue is reported?",1<<20);
        assertTrue(withRecorded.text(),withRecorded.text().contains("no unique total is established"));
        assertFalse(withRecorded.text().contains("Recorded aggregate (not recalculated)"));
    }
    @Test public void reportedAggregateDoesNotInventFromDetailsWhenNoRecordedTotal(){
        try{var recorded=answer("District,Revenue (USD)\nNorth,40\nSouth,60\n","What total is reported?",1<<20);
            assertTrue(recorded.text(),recorded.text().contains("No matching recorded aggregate is established"));assertFalse(recorded.text().contains("Sum:"));assertTrue(recorded.citations().isEmpty());}
        catch(Exception unexpected){throw new AssertionError(unexpected);}
    }
}
