package com.asterion.nexus;

import java.util.*;
import java.util.function.Consumer;

/** Typed evidence from an already decoded ordinary spreadsheet viewport.
 * Do not turn rendered HTML column headings, formula labels or repeated
 * navigation into source data. Metric/row-label context is an actual stored
 * same-sheet cell with its true source page, never an invented visible-row
 * header or an extra addend from outside the selected extent. */
final class NexusSpreadsheetDocumentProjection {
    private NexusSpreadsheetDocumentProjection(){}
    record Context(Map<Long,NexusDocumentComprehensionCore.Anchor> headers,Map<Long,NexusDocumentComprehensionCore.Anchor> labels,boolean complete){
        Context{headers=Map.copyOf(headers);labels=Map.copyOf(labels);}
        static Context empty(){return new Context(Map.of(),Map.of(),true);}
    }
    static void scan(int section,NexusSpreadsheetGrid.Page page,List<NexusSpreadsheetGrid.Cell> cells,long firstStoredRow,
                     Consumer<NexusDocumentComprehensionCore.Evidence> consume){scan(section,page,cells,firstStoredRow,Context.empty(),consume);}
    static void scan(int section,NexusSpreadsheetGrid.Page page,List<NexusSpreadsheetGrid.Cell> cells,long firstStoredRow,Context context,
                     Consumer<NexusDocumentComprehensionCore.Evidence> consume){
        Objects.requireNonNull(page);Objects.requireNonNull(cells);Objects.requireNonNull(consume);
        var headers=new HashMap<>(context.headers());var labels=new HashMap<>(context.labels());
        // Metadata supports selected cells but is not an extra selected
        // addend. Require its exact same-sheet named cell address, including
        // its true page, not a header fabricated from a nearby visual row.
        for(var e:headers.entrySet())if(e.getKey()<page.firstCol()||e.getKey()>page.lastCol()||!e.getValue().title().equals(page.name()+" · "+NexusSpreadsheetGrid.column(e.getKey())+firstStoredRow))throw new IllegalArgumentException("Unbound sheet header");
        for(var e:labels.entrySet())if(e.getKey()<page.firstRow()||e.getKey()>page.lastRow()||!e.getValue().title().equals(page.name()+" · A"+e.getKey()))throw new IllegalArgumentException("Unbound sheet row label");
        for(var cell:cells){
            String value=cell.text();if(value.isBlank())continue;
            if(cell.row()==firstStoredRow&&value.codePoints().anyMatch(Character::isLetter))headers.put(cell.col(),anchor(section,page,cell,"value",value));
            else if(cell.col()==1)labels.put(cell.row(),anchor(section,page,cell,"value",value));
        }
        // Every selected viewport appears in coverage even if it is empty.
        String coverage=context.complete()?"native_text":"unconfirmed_grid_headers";
        consume.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(section,NexusSpreadsheetGrid.label(page),"",0,0,coverage),null));
        for(var cell:cells){
            var header=cell.row()==firstStoredRow?null:headers.get(cell.col());var label=labels.get(cell.row());
            String metric=header==null?"":header.source().strip();String rowLabel=label==null?"":label.source().strip();
            if(rowLabel.toLowerCase(Locale.ROOT).matches(".*\\b(total|subtotal|grand total|sum)\\b.*"))metric="";
            String unit=metric.matches("(?i).*\\(USD\\).*")?"USD":metric.matches("(?i).*\\(EUR\\).*")?"EUR":metric.matches("(?i).*\\(GBP\\).*")?"GBP":metric.contains("%")?"%":"";
            emit(section,page,cell,"value",cell.text(),metric,rowLabel,unit,header,label,coverage,consume);
            emit(section,page,cell,"formula",cell.formula(),metric,rowLabel,unit,header,label,coverage,consume);
        }
    }
    private static NexusDocumentComprehensionCore.Anchor anchor(int section,NexusSpreadsheetGrid.Page page,NexusSpreadsheetGrid.Cell cell,String field,String value){return anchor(section,page,cell,field,value,"native_text");}
    private static NexusDocumentComprehensionCore.Anchor anchor(int section,NexusSpreadsheetGrid.Page page,NexusSpreadsheetGrid.Cell cell,String field,String value,String coverage){
        String title=page.name()+" · "+NexusSpreadsheetGrid.column(cell.col())+cell.row()+(field.equals("formula")?" · stored formula":"");
        return new NexusDocumentComprehensionCore.Anchor(section,title,value,0,value.codePointCount(0,value.length()),coverage);
    }
    private static void emit(int section,NexusSpreadsheetGrid.Page page,NexusSpreadsheetGrid.Cell cell,String field,String value,String header,String label,String unit,
            NexusDocumentComprehensionCore.Anchor head,NexusDocumentComprehensionCore.Anchor row,String coverage,Consumer<NexusDocumentComprehensionCore.Evidence> consume){
        if(value.isEmpty())return;
        consume.accept(new NexusDocumentComprehensionCore.Evidence(anchor(section,page,cell,field,value,coverage),
            new NexusDocumentComprehensionCore.Cell(page.name(),cell.row(),cell.col(),field,header,label,unit,head,row)));
    }
}
