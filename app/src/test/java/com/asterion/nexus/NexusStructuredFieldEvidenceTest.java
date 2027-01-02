package com.asterion.nexus;

import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusStructuredFieldEvidenceTest {
    @Test public void actualFieldIdentitySupportsIndependentQuestionsWithoutInventingSum()throws Exception{
        String raw="{\"state\":{\"release_ready\":false,\"elapsed\":12.50},\"other\":{\"elapsed\":99},\"unknown\":null}";
        var facts=new ArrayList<NexusStructuredProjection.Fact>();NexusStructuredProjection.parse(NexusStructuredProjection.Format.JSON,new StringReader(raw),facts::add,()->false);
        NexusDocumentComprehensionCore.Scan scan=target->NexusStructuredFieldEvidence.scan(page->facts,0,0,target,()->{});
        var answer=NexusDocumentComprehensionCore.analyze(scan,"What is the release ready value?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(answer.text(),answer.text().contains("Relevant stated information"));
        assertTrue(answer.citations().stream().anyMatch(a->a.title().contains("/state/release_ready")&&a.source().equals("false")));
        var sum=NexusDocumentComprehensionCore.analyze(scan,"What is the sum of elapsed?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertFalse(sum.text(),sum.text().contains("Sum: 111.5"));
    }
    @Test public void actualEmptyWhitespaceAndNullFieldsStayDifferent(){
        try{
            String raw="{\"setting_empty\":\"\",\"setting_spaces\":\"  \",\"setting_null\":null}";
            var facts=new ArrayList<NexusStructuredProjection.Fact>();NexusStructuredProjection.parse(NexusStructuredProjection.Format.JSON,new StringReader(raw),facts::add,()->false);
            var output=NexusDocumentComprehensionCore.analyze(target->NexusStructuredFieldEvidence.scan(page->facts,0,0,target,()->{}),"What is setting?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
            assertTrue(output.text(),output.text().contains("an explicitly empty value"));assertTrue(output.text(),output.text().contains("whitespace-only value (2 characters)"));
            assertTrue(output.citations().stream().anyMatch(a->a.title().contains("setting_null")&&a.source().equals("null")));
            assertTrue(output.citations().stream().anyMatch(a->a.title().contains("setting_empty")&&a.source().isEmpty()));
        }catch(Exception failure){throw new AssertionError(failure);}
    }
}
