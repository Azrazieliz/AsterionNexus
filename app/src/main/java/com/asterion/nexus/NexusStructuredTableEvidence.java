package com.asterion.nexus;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** A delimited document is exact decoded source cells, not generated prose.
 * Read the first row as the tentative column roster, then the selected pages
 * directly. Rows with unavailable labels, multipart cells or subtotal labels
 * cannot be silently included in numeric synthesis. */
final class NexusStructuredTableEvidence {
    interface Pages {List<NexusStructuredProjection.Fact> page(long section)throws IOException;}
    private static String title(NexusStructuredProjection.Fact f,long row,long col){return "Delimited row "+(row+1)+", column "+(col+1)+" · "+f.source().display();}
    private static NexusDocumentComprehensionCore.Anchor anchor(int page,NexusStructuredProjection.Fact f,long row,long col,String coverage){
        return new NexusDocumentComprehensionCore.Anchor(page,title(f,row,col),f.value(),0,f.value().codePointCount(0,f.value().length()),coverage);
    }
    private static long[] cell(NexusStructuredProjection.Fact f){
        if(f.kind()!=NexusStructuredProjection.Kind.STRING&&f.kind()!=NexusStructuredProjection.Kind.EMPTY)return null;
        String[] parts=f.path().split("/");if(parts.length!=3)return null;
        try{return new long[]{Long.parseLong(parts[1]),Long.parseLong(parts[2])};}catch(NumberFormatException malformed){return null;}
    }
    static void scan(Pages pages,int first,int last,Consumer<NexusDocumentComprehensionCore.Evidence> target,Runnable cancel,long budget)throws IOException{
        Map<Long,NexusDocumentComprehensionCore.Anchor> headers=new LinkedHashMap<>();Map<String,Long> byTitle=new HashMap<>();Set<Long> ambiguous=new HashSet<>();
        boolean complete=true;long retained=0;
        // Header discovery stops at the second row, even if the table has
        // millions of subsequent rows. Do not retain oversized fragments.
        header:for(int page=0;page<=last;page++){
            cancel.run();for(var f:pages.page(page)){
                if(f.kind()==NexusStructuredProjection.Kind.ROW&&!f.path().equals("/0"))break header;
                long[] address=cell(f);if(address==null||address[0]!=0||f.part()!=1||!f.last()||!f.value().codePoints().anyMatch(Character::isLetter))continue;
                long bytes=512L+4L*f.value().length();if(bytes>budget-retained){complete=false;headers.clear();break header;}retained+=bytes;
                String normalized=f.value().strip().toLowerCase(Locale.ROOT);Long prior=byTitle.putIfAbsent(normalized,address[1]);
                if(prior!=null){ambiguous.add(prior);ambiguous.add(address[1]);}
                headers.put(address[1],anchor(page,f,address[0],address[1],"native_text"));
            }
        }
        for(long col:ambiguous)headers.remove(col);
        NexusDocumentComprehensionCore.Anchor rowWitness=null;long currentRow=-1;boolean labelKnown=false;
        for(int page=Math.max(0,first-1);page<=last;page++){
            cancel.run();boolean emit=page>=first;
            if(emit)target.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(page,"Delimited section "+(page+1),"",0,0,"native_text"),null));
            for(var f:pages.page(page)){
                long[] address=cell(f);if(address==null)continue;long row=address[0],col=address[1];
                if(row!=currentRow){currentRow=row;rowWitness=null;labelKnown=false;}
                boolean multipart=f.part()!=1||!f.last();var literal=anchor(page,f,row,col,multipart?"unconfirmed_grid_text":"native_text");
                if(col==0&&!multipart){rowWitness=literal;labelKnown=true;}
                if(!emit)continue;
                var header=complete&&row>0&&!multipart&&labelKnown?headers.get(col):null;
                String rowLabel=rowWitness==null?"":rowWitness.source();
                if(rowLabel.toLowerCase(Locale.ROOT).matches(".*\\b(total|subtotal|grand total|sum)\\b.*"))header=null;
                String name=header==null?"":header.source();String symbol=name.matches("(?i).*\\(USD\\).*")?"USD":name.matches("(?i).*\\(EUR\\).*")?"EUR":name.matches("(?i).*\\(GBP\\).*")?"GBP":name.contains("%")?"%":"";
                target.accept(new NexusDocumentComprehensionCore.Evidence(literal,new NexusDocumentComprehensionCore.Cell("Delimited table",row+1,col+1,literal.source().isEmpty()?"empty_value":literal.source().isBlank()?"structured_whitespace":"value",name,rowLabel,symbol,header,rowWitness)));
            }
        }
    }
}
