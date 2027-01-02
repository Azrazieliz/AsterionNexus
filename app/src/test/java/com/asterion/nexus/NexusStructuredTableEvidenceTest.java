package com.asterion.nexus;

import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusStructuredTableEvidenceTest {
    private List<NexusStructuredProjection.Fact> facts(String source)throws Exception{
        var rows=new ArrayList<NexusStructuredProjection.Fact>();
        NexusStructuredProjection.parse(NexusStructuredProjection.Format.CSV,new StringReader(source),rows::add,()->false);
        return rows;
    }
    private NexusDocumentComprehensionCore.Output answer(String source,int pageSize,int first,int last)throws Exception{
        var rows=facts(source);
        return NexusDocumentComprehensionCore.analyze(target->NexusStructuredTableEvidence.scan(page->{
            int start=(int)(page*pageSize);return rows.subList(Math.min(start,rows.size()),Math.min(start+pageSize,rows.size()));
        },first,last,target,()->{},1<<20),"What is the sum of revenue?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
    }
    @Test public void actualDelimitedDecimalsUseNamedColumnAndSkipSubtotal()throws Exception{
        var result=answer("District,Revenue (USD),Cost (USD)\r\nNorth,12.25,2\r\nSouth,87.75,3\r\nSubtotal,100,5\r\n",5,0,3);
        assertTrue(result.text(),result.text().contains("Sum: 100 USD"));
        assertTrue(result.citations().stream().anyMatch(a->a.title().contains("row 1, column 2")&&a.source().equals("Revenue (USD)")));
        assertTrue(result.citations().stream().anyMatch(a->a.source().equals("87.75")));
        assertFalse(result.text().contains("Calculated from 3 matching distinct"));
    }
    @Test public void ambiguousDuplicateHeaderDoesNotCreateATotal(){
        try{var result=answer("District,Revenue,Revenue\nA,10,20\nB,30,40\n",7,0,1);assertFalse(result.text(),result.text().contains("Sum:"));}
        catch(Exception unexpected){throw new AssertionError(unexpected);}
    }
    @Test public void scopedRowsRetainOriginalHeaderLocatedBeforeScope()throws Exception{
        var result=answer("District,Revenue (USD)\nFirst,999\nSecond,10.25\nThird,20.75\n",3,2,3);
        assertTrue(result.text(),result.text().contains("Sum: 31 USD"));
        assertTrue(result.citations().stream().anyMatch(a->a.section()==0&&a.source().equals("Revenue (USD)")));
        assertFalse(result.text().contains("999"));
    }
}
