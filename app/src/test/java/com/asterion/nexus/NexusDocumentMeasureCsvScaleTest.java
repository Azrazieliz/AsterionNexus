package com.asterion.nexus;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** A genuine delimited source interpreted through the original parser,
 * existing bounded disk-backed structured page store and exact table
 * reducer, not 100k mocked arithmetic events alone. */
public class NexusDocumentMeasureCsvScaleTest {
    @Test public void actualStreamedCsvSelectionOfOverOneHundredThousandCells()throws Exception{
        File fixture=Files.createTempDirectory("document-measure-csv-").toFile();File scratch=new File(fixture,"projection");File measures=new File(fixture,"measures");
        assertTrue(scratch.mkdir());assertTrue(measures.mkdir());File csv=new File(fixture,"original.csv");
        // Each data row emits ROW + two cells. Existing 36-fact pages
        // contain exactly 12 rows, and header plus 11 unrelated values
        // occupy the first page. The last unrelated page must not enter.
        int selected=100_008;long firstPage=1,lastPage=selected/12;
        try{
            try(BufferedWriter writer=Files.newBufferedWriter(csv.toPath(),StandardCharsets.UTF_8)){
                writer.write("District,Revenue (USD)\r\n");
                for(int i=0;i<11;i++)writer.write("outside-before,99999999\r\n");
                for(int i=0;i<selected;i++)writer.write("same label,1.25\r\n");
                for(int i=0;i<12;i++)writer.write("outside-after,99999999\r\n");
            }
            AtomicInteger opened=new AtomicInteger(),closed=new AtomicInteger();
            try(var store=new NexusStructuredStore(scratch);Reader source=Files.newBufferedReader(csv.toPath(),StandardCharsets.UTF_8)){
                NexusStructuredProjection.parse(NexusStructuredProjection.Format.CSV,source,store::append,()->false);
                assertEquals(lastPage+2,store.pages());
                var answer=NexusDocumentComprehensionCore.analyzeProgressively(target->
                    NexusStructuredTableEvidence.scan(store::page,Math.toIntExact(firstPage),Math.toIntExact(lastPage),target,()->{},4096),
                    "Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,32768,null,()->{},(memory,cancel)->{
                        opened.incrementAndGet();return NexusDocumentMeasureLedger.open(measures,()->measures.getUsableSpace(),memory,cancel,closed::incrementAndGet);});
                assertTrue(answer.text(),answer.text().contains("100008 matching distinct source values"));
                assertTrue(answer.text(),answer.text().contains("Sum: 125010 USD"));assertFalse(answer.text(),answer.text().contains("99999999"));
                assertTrue(answer.method().contains("private exact distinct-measure ledger"));
                assertEquals(lastPage,answer.sections());assertEquals(1,opened.get());assertEquals(1,closed.get());
                assertTrue(answer.citations().stream().anyMatch(a->a.section()==0&&a.source().equals("Revenue (USD)")));
                assertTrue(answer.citations().stream().anyMatch(a->a.source().equals("1.25")));
            }
            try(var files=Files.list(measures.toPath())){assertEquals(0,files.count());}
        }finally{
            try(var paths=Files.walk(fixture.toPath())){for(var p:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
}
