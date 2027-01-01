package com.openlocal.office.core;

import java.io.*;
import java.util.Locale;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.DocumentEntry;
import org.apache.poi.poifs.filesystem.Entry;

/**
 * Offline legacy Microsoft Office readers. Does not alter the original file.
 * DOC uses the Word text model; XLS emits sheet/row/cell values as readable TSV.
 * Only editable OpenXML sessions (DOCX/XLSX) retain round-trip editing.
 */
public final class LegacyOfficeReader {
    private LegacyOfficeReader(){}

    @FunctionalInterface public interface TextSink { void write(String text)throws IOException; }

    /** File-backed, read-only POI model; the original is not copied into a
     * byte array and the output is delivered incrementally to the reader.
     * DOC/HSSF still construct their established in-memory native models.
     * Admission depends on the actual OLE stream sizes and currently
     * available heap, not an arbitrary input or output character ceiling. */
    public static void project(File original,String kind,TextSink sink)throws Exception{
        if(original==null||!original.isFile()||original.length()==0)throw new IOException("Empty legacy document");
        if(!"doc".equals(kind)&&!"xls".equals(kind))throw new IOException("Unsupported legacy document format");
        try(POIFSFileSystem fs=new POIFSFileSystem(original,true)){
            admit(fs.getRoot(),kind,original.length());
            projectModel(fs,kind,sink);
        }
    }
    /** Actual BIFF worksheet projection for the native grid. A callback
     * receives the original stored coordinate and cached value separately
     * from the literal formula. No formula evaluator (or external link) is
     * invoked. Keep the existing file-backed, resource-admitted OLE model. */
    public interface SpreadsheetSink {
        void sheet(String name)throws IOException;
        void cell(int row,int column,String value,String formula)throws IOException;
    }
    public static void projectSpreadsheet(File original,SpreadsheetSink sink)throws Exception{
        if(original==null||!original.isFile()||original.length()==0)throw new IOException("Empty legacy spreadsheet");
        try(POIFSFileSystem fs=new POIFSFileSystem(original,true)){
            admit(fs.getRoot(),"xls",original.length());
            try(HSSFWorkbook wb=new HSSFWorkbook(fs)){
                DataFormatter formatter=new DataFormatter(Locale.ROOT);
                formatter.setUseCachedValuesForFormulaCells(true);
                for(int s=0;s<wb.getNumberOfSheets();s++){
                    active();Sheet sheet=wb.getSheetAt(s);
                    sink.sheet(sheet.getSheetName()+(wb.isSheetHidden(s)||wb.isSheetVeryHidden(s)?" (hidden)":""));
                    for(Row row:sheet){
                        active();
                        // Physically stored cells only. Sparse coordinates,
                        // multiline values and BIFF formula text remain exact.
                        for(Cell cell:row){
                            active();String formula=cell.getCellType()==CellType.FORMULA?cell.getCellFormula():"";
                            String value=formatter.formatCellValue(cell);
                            if(!value.isEmpty()||!formula.isEmpty())sink.cell(row.getRowNum()+1,cell.getColumnIndex()+1,value,formula);
                        }
                    }
                }
            }
        }
    }
    private static void projectModel(POIFSFileSystem fs,String kind,TextSink sink)throws Exception{
        if("doc".equals(kind)){
            // Keep exactly the established POI WordExtractor semantics,
            // including its document-level text model. No partial
            // paragraph approximation or speculative binary decoding.
            try(WordExtractor extractor=new WordExtractor(new HWPFDocument(fs))){
                String text=extractor.getText();
                if(text==null||text.isBlank())throw new IOException("Legacy DOC has no readable body text");
                for(int offset=0;offset<text.length();){
                    active();int size=Math.min(8192,text.length()-offset);
                    sink.write(text.substring(offset,offset+size));offset+=size;
                }
            }
        }else{
            try(HSSFWorkbook wb=new HSSFWorkbook(fs)){
                DataFormatter fmt=new DataFormatter(Locale.ROOT);
                if(wb.getNumberOfSheets()==0)sink.write("The workbook contains no readable cells");
                for(int s=0;s<wb.getNumberOfSheets();s++){
                    active();Sheet sheet=wb.getSheetAt(s);
                    sink.write((s==0?"":"\n\n")+"SHEET: "+sheet.getSheetName()+"\n");
                    for(Row row:sheet){
                        active();int first=Math.max(0,row.getFirstCellNum()),last=Math.max(first,row.getLastCellNum());
                        // The BIFF workbook model enforces its own actual
                        // format dimensions. Never silently truncate rows,
                        // cells, formula text or total extracted characters.
                        for(int c=first;c<last;c++){
                            if(c>first)sink.write("\t");
                            Cell cell=row.getCell(c);
                            if(cell!=null)sink.write(fmt.formatCellValue(cell)
                                .replace("\t"," ").replace("\r"," ").replace("\n"," "));
                        }
                        sink.write("\n");
                    }
                }
            }
        }
    }
    private static long stream(DirectoryEntry root,String name)throws IOException{
        if(!root.hasEntry(name))return 0;
        Entry entry=root.getEntry(name);
        return entry instanceof DocumentEntry document?document.getSize():0;
    }
    private static void admit(DirectoryEntry root,String kind,long physical)throws IOException{
        long bytes;
        if("doc".equals(kind)){
            bytes=Math.addExact(stream(root,"WordDocument"),Math.addExact(stream(root,"0Table"),stream(root,"1Table")));
            bytes=Math.addExact(bytes,stream(root,"Data"));
        }else bytes=Math.max(stream(root,"Workbook"),stream(root,"Book"));
        if(bytes<=0)bytes=physical;
        Runtime vm=Runtime.getRuntime();long free=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
        // POI expands binary records to objects and, for Word, constructs a
        // text tree/string. This is a conservative current resource grant,
        // not an asserted exact model cost or permanent file-size limit.
        long reserve=Math.max(8L<<20,free/5),factor="doc".equals(kind)?6:10;
        if(free<=reserve||bytes>(free-reserve)/factor)
            throw new IOException("Not enough working memory for the legacy Office parser; close other work and retry");
    }
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Legacy Office reading cancelled");
    }

    /** Small scratch-less compatibility path. The caller deliberately
     * admits a complete in-memory source; use the same actual model and
     * charge output growth to available heap rather than fixed text limits. */
    public static String read(byte[] original,String kind)throws Exception{
        if(original==null||original.length==0)throw new IOException("Empty legacy document");
        if(!"doc".equals(kind)&&!"xls".equals(kind))throw new IOException("Unsupported legacy document format");
        Runtime vm=Runtime.getRuntime();long free=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
        if(original.length>free/4)throw new IOException("Not enough working memory for the legacy Office parser; close other work and retry");
        StringBuilder text=new StringBuilder();
        try(POIFSFileSystem fs=new POIFSFileSystem(new ByteArrayInputStream(original))){
            admit(fs.getRoot(),kind,original.length);
            projectModel(fs,kind,value->{
                long count=(long)text.length()+value.length();
                long available=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
                // The builder may resize, and the final String also needs
                // space. Reliable bounded admission, not a document ceiling.
                if(count>Integer.MAX_VALUE-8L||count*4L>available)
                    throw new IOException("Not enough working memory for the legacy Office text; retry with temporary reader space");
                text.append(value);
            });
        }
        String result=text.toString();return "xls".equals(kind)?result.trim():result;
    }
}
