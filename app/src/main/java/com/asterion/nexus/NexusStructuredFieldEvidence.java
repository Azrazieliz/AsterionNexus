package com.asterion.nexus;

import java.io.IOException;
import java.util.function.Consumer;

/** Exact parsed field values with their real source path and position. This
 * provides source-bound context for arbitrary JSON/JSONL/XML keys without
 * converting a generated presentation string into an asserted proposition.
 * A field is not a summable column: array/schema/duplicate-key semantics
 * must be separately established before numerical aggregation is admitted. */
final class NexusStructuredFieldEvidence {
    static void scan(NexusStructuredTableEvidence.Pages pages,int first,int last,Consumer<NexusDocumentComprehensionCore.Evidence> target,Runnable cancel)throws IOException{
        for(int page=first;page<=last;page++){
            cancel.run();target.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(page,"Structured section "+(page+1),"",0,0,"native_text"),null));
            for(var fact:pages.page(page)){
                cancel.run();if(fact.structural()||fact.kind()==NexusStructuredProjection.Kind.FIELD||fact.kind()==NexusStructuredProjection.Kind.COMMENT||fact.kind()==NexusStructuredProjection.Kind.NOTICE)continue;
                String value=fact.value(),path=fact.path(),parent=path.contains("/")?path.substring(0,path.lastIndexOf('/')):"";
                String title=(path.isEmpty()?"Root value":path)+" · "+fact.source().display()+(fact.part()>1?" · part "+fact.part():"");
                boolean complete=fact.part()==1&&fact.last();
                var anchor=new NexusDocumentComprehensionCore.Anchor(page,title,value,0,value.codePointCount(0,value.length()),complete?"native_text":"unconfirmed_grid_text");
                // Empty, whitespace-only and missing are distinct. A typed
                // field indicator permits a faithful explanation without
                // altering or manufacturing a nonempty source literal.
                String kind=value.isEmpty()?"structured_empty":value.isBlank()?"structured_whitespace":"structured_field";
                target.accept(new NexusDocumentComprehensionCore.Evidence(anchor,new NexusDocumentComprehensionCore.Cell(parent,Math.max(0,fact.source().offset()),1,kind,fact.label(),path,"")));
            }
        }
    }
}
