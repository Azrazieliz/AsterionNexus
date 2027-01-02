package com.asterion.nexus;

import org.junit.Test;
import java.io.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class NexusDocumentMeasureLedgerTest {
    private static NexusDocumentComprehensionCore.Evidence row(int section,long coordinate,String amount){
        var a=new NexusDocumentComprehensionCore.Anchor(section,"Ledger · B"+coordinate,amount,0,amount.codePointCount(0,amount.length()),"native_text");
        return new NexusDocumentComprehensionCore.Evidence(a,new NexusDocumentComprehensionCore.Cell("Ledger",coordinate,2,"value","Revenue (USD)","same label","USD"));
    }
    private static NexusDocumentMeasureLedger.Factory factory(File scratch,AtomicInteger opened,AtomicInteger closed){return (memory,cancel)->{
        opened.incrementAndGet();var ledger=NexusDocumentMeasureLedger.open(scratch,()->scratch.getUsableSpace(),memory,cancel,closed::incrementAndGet);
        // A live ledger's two open descriptors are already unlinked.
        try(var files=Files.list(scratch.toPath())){assertEquals(0,files.count());}
        return ledger;
    };}
    @Test public void actualHundredThousandSelectedRowsRemainExactAtSmallGrant()throws Exception{
        File scratch=Files.createTempDirectory("document-measure-test-").toFile();AtomicInteger opened=new AtomicInteger(),closed=new AtomicInteger();
        try{
            int selected=100_000;long firstRow=15_001;var source=(NexusDocumentComprehensionCore.Scan)sink->{
                // The selected scope is a proper subset of the source rows.
                // Never include a preceding or succeeding unrelated cell.
                for(int i=0;i<selected;i++)sink.accept(row(i,firstRow+i,"1.25"));
                sink.accept(row(selected,firstRow,"1.250"));
                sink.accept(row(selected+1,firstRow+selected-1,"1.2500"));
            };
            long memory=32768;
            var answer=NexusDocumentComprehensionCore.analyzeProgressively(source,"Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,memory,null,()->{},factory(scratch,opened,closed));
            assertTrue(answer.text(),answer.text().contains("Sum: 125000 USD"));assertTrue(answer.text(),answer.text().contains("100000 matching distinct source values"));
            assertTrue(answer.text(),answer.text().contains("Repeated descriptions of the same measure were not counted twice"));
            assertTrue(answer.text(),answer.text().contains("reference list is condensed"));
            assertTrue(answer.method().contains("private exact distinct-measure ledger"));
            assertEquals(selected+2,answer.sections());assertEquals(1,opened.get());assertEquals(1,closed.get());
            assertTrue(answer.citations().stream().allMatch(a->a.title().startsWith("Ledger · B")));assertTrue(answer.citations().stream().anyMatch(a->a.title().equals("Ledger · B"+firstRow)));
            assertTrue(answer.citations().stream().anyMatch(a->a.title().equals("Ledger · B"+(firstRow+selected-1))));
            try(var files=Files.list(scratch.toPath())){assertEquals(0,files.count());}
        }finally{assertTrue(scratch.delete());}
    }
    @Test public void conflictingRepeatAfterSpillCannotBecomeAnAddendOrPartialAnswer()throws Exception{
        File scratch=Files.createTempDirectory("document-measure-test-").toFile();AtomicInteger opened=new AtomicInteger(),closed=new AtomicInteger();
        try{
            var answer=NexusDocumentComprehensionCore.analyzeProgressively(sink->{for(int i=0;i<2048;i++)sink.accept(row(i,1L+i,"1.25"));sink.accept(row(2048,1,"2.50"));},
                "Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,32768,null,()->{},factory(scratch,opened,closed));
            assertTrue(answer.text(),answer.text().contains("Calculation not established"));assertFalse(answer.text(),answer.text().contains("Sum:"));assertEquals(1,closed.get());
        }finally{assertTrue(scratch.delete());}
    }
    @Test public void leaseCancellationAndStorageUnavailabilityDoNotRetainOrInventMeasures()throws Exception{
        File scratch=Files.createTempDirectory("document-measure-test-").toFile();AtomicInteger opened=new AtomicInteger(),closed=new AtomicInteger();
        try{
            AtomicInteger checks=new AtomicInteger();Runnable cancel=()->{if(checks.incrementAndGet()>1000)throw new CancellationException("Cancelled");};
            assertThrows(CancellationException.class,()->NexusDocumentComprehensionCore.analyzeProgressively(sink->{for(int i=0;i<5000;i++)sink.accept(row(i,1L+i,"1"));},
                "Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,32768,null,cancel,factory(scratch,opened,closed)));
            assertEquals(1,opened.get());assertEquals(1,closed.get());
            var limited=NexusDocumentComprehensionCore.analyzeProgressively(sink->{for(int i=0;i<100;i++)sink.accept(row(i,1L+i,"1"));},
                "Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,32768,null,()->{},(memory,stop)->NexusDocumentMeasureLedger.open(scratch,()->0,memory,stop,closed::incrementAndGet));
            assertEquals(100,limited.sections());assertTrue(limited.text(),limited.text().contains("Calculation not established"));assertFalse(limited.text(),limited.text().contains("Sum:"));assertEquals(2,closed.get());
            try(var files=Files.list(scratch.toPath())){assertEquals(0,files.count());}
        }finally{assertTrue(scratch.delete());}
    }
    @Test public void exactIdentityAndScientificDecimalDistinguishCellAndProse()throws Exception{
        File scratch=Files.createTempDirectory("document-measure-test-").toFile();
        try(var ledger=NexusDocumentMeasureLedger.open(scratch,()->scratch.getUsableSpace(),4096,()->{},()->{})){
            assertEquals(NexusDocumentMeasureLedger.Entry.NEW,ledger.observe("Ledger",1,2,"",new BigDecimal("1.0E-100"),"mass"));
            assertEquals(NexusDocumentMeasureLedger.Entry.DUPLICATE,ledger.observe("Ledger",1,2,"",new BigDecimal("1.00E-100"),"mass"));
            assertEquals(NexusDocumentMeasureLedger.Entry.CONFLICT,ledger.observe("Ledger",1,2,"",new BigDecimal("1.0E-100"),"length"));
            assertEquals(NexusDocumentMeasureLedger.Entry.NEW,ledger.observe("Ledger",2,2,"",new BigDecimal("1.0E-100"),"mass"));
            assertEquals(NexusDocumentMeasureLedger.Entry.NEW,ledger.observe(null,0,0,"Ledger",new BigDecimal("1.0E-100"),"mass"));
            assertEquals(NexusDocumentMeasureLedger.Entry.NEW,ledger.observe(null,0,0,"Ledger\u0000",new BigDecimal("1.0E-100"),"mass"));
            assertEquals(4,ledger.count());
        }finally{assertTrue(scratch.delete());}
    }
}
