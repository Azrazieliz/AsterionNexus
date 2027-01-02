package com.asterion.nexus;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusSpreadsheetDocumentProjectionTest {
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
    @Test public void aViewportBelowTheActualFirstStoredRowDoesNotInventHeaders(){
        var page=new NexusSpreadsheetGrid.Page(2,"Accounts",50,3,51,3);
        var actual=List.of(new NexusSpreadsheetGrid.Cell(50,3,"Revenue (USD)",""),new NexusSpreadsheetGrid.Cell(51,3,"42",""));
        var fields=new ArrayList<NexusDocumentComprehensionCore.Evidence>();NexusSpreadsheetDocumentProjection.scan(8,page,actual,5,fields::add);
        assertTrue(fields.stream().filter(e->e.cell()!=null).allMatch(e->e.cell().header().isEmpty()));
    }
}
