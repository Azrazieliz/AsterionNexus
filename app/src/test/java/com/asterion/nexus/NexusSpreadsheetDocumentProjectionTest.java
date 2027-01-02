package com.asterion.nexus;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusSpreadsheetDocumentProjectionTest {
    @Test public void worksheetRecordedAggregateUsesCachedValueAndNeverExecutesFormula()throws Exception{
        var page=new NexusSpreadsheetGrid.Page(2,"Accounts",5,1,8,2);
        var cells=List.of(new NexusSpreadsheetGrid.Cell(5,1,"District",""),new NexusSpreadsheetGrid.Cell(5,2,"Revenue (USD)",""),
            new NexusSpreadsheetGrid.Cell(6,1,"North",""),new NexusSpreadsheetGrid.Cell(6,2,"40",""),
            new NexusSpreadsheetGrid.Cell(7,1,"South",""),new NexusSpreadsheetGrid.Cell(7,2,"60",""),
            new NexusSpreadsheetGrid.Cell(8,1,"Total",""),new NexusSpreadsheetGrid.Cell(8,2,"110","=SUM(B6:B7)"));
        var recorded=NexusDocumentComprehensionCore.analyze(target->NexusSpreadsheetDocumentProjection.scan(17,page,cells,5,target),
            "What total revenue is shown?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(recorded.text(),recorded.text().contains("Recorded aggregate (not recalculated)"));
        assertTrue(recorded.citations().stream().anyMatch(a->a.title().equals("Accounts · B8")&&a.source().equals("110")));
        assertFalse(recorded.text().contains("Sum: 100"));assertFalse(recorded.text().contains("=SUM"));
        var sum=NexusDocumentComprehensionCore.analyze(target->NexusSpreadsheetDocumentProjection.scan(17,page,cells,5,target),
            "Calculate total revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(sum.text(),sum.text().contains("Sum: 100 USD"));assertFalse(sum.citations().stream().anyMatch(a->a.title().equals("Accounts · B8")));
        var withoutCache=new ArrayList<>(cells);withoutCache.set(7,new NexusSpreadsheetGrid.Cell(8,2,"","=SUM(B6:B7)"));
        var formula=NexusDocumentComprehensionCore.analyze(target->NexusSpreadsheetDocumentProjection.scan(17,page,withoutCache,5,target),
            "What total revenue is shown?",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(formula.text(),formula.text().contains("No cached recorded aggregate value"));assertTrue(formula.text().contains("not evaluated"));
        assertFalse(formula.text().contains("Sum: 100"));assertTrue(formula.citations().stream().anyMatch(a->a.source().equals("=SUM(B6:B7)")));
    }
    @Test public void actualViewportFieldsKeepHeaderCoordinateAndCachedValueWithoutExecutingFormula()throws Exception{
        var page=new NexusSpreadsheetGrid.Page(2,"Accounts",5,1,8,2);
        var cells=List.of(new NexusSpreadsheetGrid.Cell(5,1,"District",""),new NexusSpreadsheetGrid.Cell(5,2,"Revenue (USD)",""),
            new NexusSpreadsheetGrid.Cell(6,1,"North",""),new NexusSpreadsheetGrid.Cell(6,2,"12.25","=8+4.25"),
            new NexusSpreadsheetGrid.Cell(7,1,"South",""),new NexusSpreadsheetGrid.Cell(7,2,"87.75",""),
            new NexusSpreadsheetGrid.Cell(8,1,"Total",""),new NexusSpreadsheetGrid.Cell(8,2,"100","=SUM(B6:B7)"));
        var out=NexusDocumentComprehensionCore.analyze(target->NexusSpreadsheetDocumentProjection.scan(17,page,cells,5,target),
            "Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(out.text(),out.text().contains("Sum: 100 USD"));assertFalse(out.text(),out.text().contains("Sum: 200 USD"));
        assertTrue(out.citations().stream().anyMatch(a->a.title().equals("Accounts · B5")&&a.source().equals("Revenue (USD)")));
        assertTrue(out.citations().stream().anyMatch(a->a.title().equals("Accounts · B6")&&a.source().equals("12.25")));
        assertTrue(out.citations().stream().allMatch(a->a.section()==17));
    }
    @Test public void laterViewportUsesExactSameSheetContextWithoutAddingUnselectedHeaderOrTotal()throws Exception{
        var page=new NexusSpreadsheetGrid.Page(2,"Accounts",50,3,52,3);
        var header=new NexusDocumentComprehensionCore.Anchor(2,"Accounts · C5","Revenue (USD)",0,13,"native_text");
        var north=new NexusDocumentComprehensionCore.Anchor(11,"Accounts · A50","North",0,5,"native_text");
        var south=new NexusDocumentComprehensionCore.Anchor(11,"Accounts · A51","South",0,5,"native_text");
        var total=new NexusDocumentComprehensionCore.Anchor(11,"Accounts · A52","Total",0,5,"native_text");
        var metadata=new NexusSpreadsheetDocumentProjection.Context(Map.of(3L,header),Map.of(50L,north,51L,south,52L,total),true);
        var cells=List.of(new NexusSpreadsheetGrid.Cell(50,3,"25",""),new NexusSpreadsheetGrid.Cell(51,3,"75",""),new NexusSpreadsheetGrid.Cell(52,3,"100","=SUM(C50:C51)"));
        var out=NexusDocumentComprehensionCore.analyze(target->NexusSpreadsheetDocumentProjection.scan(17,page,cells,5,metadata,target),
            "Sum revenue",null,NexusDocumentComprehensionCore.Detail.DETAILED,1<<20,null,()->{});
        assertTrue(out.text(),out.text().contains("Sum: 100 USD"));assertFalse(out.text(),out.text().contains("Sum: 200 USD"));
        assertEquals(1,out.sections());assertTrue(out.citations().contains(header));assertTrue(out.citations().contains(north));assertTrue(out.citations().contains(south));
        assertTrue(out.citations().stream().anyMatch(a->a.section()==17&&a.title().equals("Accounts · C50")));
        var wrong=new NexusSpreadsheetDocumentProjection.Context(Map.of(3L,new NexusDocumentComprehensionCore.Anchor(2,"Other · C5","Revenue (USD)",0,13,"native_text")),Map.of(),true);
        assertThrows(IllegalArgumentException.class,()->NexusSpreadsheetDocumentProjection.scan(17,page,cells,5,wrong,ignored->{}));
    }
    @Test public void aViewportBelowTheActualFirstStoredRowDoesNotInventHeaders(){
        var page=new NexusSpreadsheetGrid.Page(2,"Accounts",50,3,51,3);
        var actual=List.of(new NexusSpreadsheetGrid.Cell(50,3,"Revenue (USD)",""),new NexusSpreadsheetGrid.Cell(51,3,"42",""));
        var fields=new ArrayList<NexusDocumentComprehensionCore.Evidence>();NexusSpreadsheetDocumentProjection.scan(8,page,actual,5,fields::add);
        assertTrue(fields.stream().filter(e->e.cell()!=null).allMatch(e->e.cell().header().isEmpty()));
    }
}
