package com.asterion.nexus;

import java.util.*;
import java.util.function.Consumer;

/** Typed evidence from an already decoded ordinary spreadsheet viewport.
 * Do not turn rendered HTML column headings, formula labels or repeated
 * navigation into source data. The optional metric/row label must be an
 * actual stored cell visible in the selected page, not an inferred header
 * obtained from an unselected source extent. */
final class NexusSpreadsheetDocumentProjection {
    private NexusSpreadsheetDocumentProjection(){}
    static void scan(int section,NexusSpreadsheetGrid.Page page,List<NexusSpreadsheetGrid.Cell> cells,long firstStoredRow,
                     Consumer<NexusDocumentComprehensionCore.Evidence> consume){
        Objects.requireNonNull(page);Objects.requireNonNull(cells);Objects.requireNonNull(consume);
        var headers=new HashMap<Long,NexusDocumentComprehensionCore.Anchor>();
        var labels=new HashMap<Long,NexusDocumentComprehensionCore.Anchor>();
        for(var cell:cells){
            String value=cell.text();if(value.isBlank())continue;
            if(cell.row()==firstStoredRow&&value.codePoints().anyMatch(Character::isLetter))headers.put(cell.col(),anchor(section,page,cell,"value",value));
            else if(cell.col()==1)labels.put(cell.row(),anchor(section,page,cell,"value",value));
        }
        // Every selected viewport appears in coverage even if it is empty.
        consume.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(section,NexusSpreadsheetGrid.label(page),"",0,0,"native_text"),null));
        for(var cell:cells){
            var header=cell.row()==firstStoredRow?null:headers.get(cell.col());var label=labels.get(cell.row());
            String metric=header==null?"":header.source().strip();String rowLabel=label==null?"":label.source().strip();
            if(rowLabel.toLowerCase(Locale.ROOT).matches(".*\\b(total|subtotal|grand total|sum)\\b.*"))metric="";
            String unit=metric.matches("(?i).*\\(USD\\).*")?"USD":metric.matches("(?i).*\\(EUR\\).*")?"EUR":metric.matches("(?i).*\\(GBP\\).*")?"GBP":metric.contains("%")?"%":"";
            emit(section,page,cell,"value",cell.text(),metric,rowLabel,unit,header,label,consume);
            emit(section,page,cell,"formula",cell.formula(),metric,rowLabel,unit,header,label,consume);
        }
    }
    private static NexusDocumentComprehensionCore.Anchor anchor(int section,NexusSpreadsheetGrid.Page page,NexusSpreadsheetGrid.Cell cell,String field,String value){
        String title=page.name()+" · "+NexusSpreadsheetGrid.column(cell.col())+cell.row()+(field.equals("formula")?" · stored formula":"");
        return new NexusDocumentComprehensionCore.Anchor(section,title,value,0,value.codePointCount(0,value.length()),"native_text");
    }
    private static void emit(int section,NexusSpreadsheetGrid.Page page,NexusSpreadsheetGrid.Cell cell,String field,String value,String header,String label,String unit,
            NexusDocumentComprehensionCore.Anchor head,NexusDocumentComprehensionCore.Anchor row,Consumer<NexusDocumentComprehensionCore.Evidence> consume){
        if(value.isEmpty())return;
        consume.accept(new NexusDocumentComprehensionCore.Evidence(anchor(section,page,cell,field,value),
            new NexusDocumentComprehensionCore.Cell(page.name(),cell.row(),cell.col(),field,header,label,unit,head,row)));
    }
}
