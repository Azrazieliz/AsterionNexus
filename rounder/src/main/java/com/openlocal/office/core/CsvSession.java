package com.openlocal.office.core;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** Lossless field parsing for UTF-8 and BOM-marked UTF-16 CSV. Invalid
 * encodings/quoting cannot silently become a differently parsed edited file. */
public final class CsvSession {
    private static final int MAX_ROWS=1_048_576,MAX_COLUMNS=16_384;
    private static final long MAX_CELLS=2_000_000;
    private final List<List<String>> rows;
    private final List<String> separators;
    private final Charset charset;
    private final byte[] bom;
    private final String preferredSeparator;
    private long cellCount;
    private CsvSession(List<List<String>> rows,List<String> separators,Charset charset,
                       byte[] bom,String preferredSeparator,long cellCount){
        this.rows=rows;this.separators=separators;this.charset=charset;this.bom=bom;
        this.preferredSeparator=preferredSeparator;this.cellCount=cellCount;
    }
    public static CsvSession parse(byte[] bytes){
        Charset charset=StandardCharsets.UTF_8;int offset=0;
        if(bytes.length>=3&&(bytes[0]&255)==239&&(bytes[1]&255)==187&&(bytes[2]&255)==191)offset=3;
        else if(bytes.length>=2&&(bytes[0]&255)==255&&(bytes[1]&255)==254){charset=StandardCharsets.UTF_16LE;offset=2;}
        else if(bytes.length>=2&&(bytes[0]&255)==254&&(bytes[1]&255)==255){charset=StandardCharsets.UTF_16BE;offset=2;}
        String text;
        try{text=charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes,offset,bytes.length-offset)).toString();}
        catch(CharacterCodingException error){throw new IllegalArgumentException("CSV encoding is invalid or unsupported",error);}
        List<List<String>> rows=new ArrayList<>();
        List<String> separators=new ArrayList<>();
        List<String> row=new ArrayList<>();
        StringBuilder field=new StringBuilder();
        boolean quoted=false,closedQuote=false,started=false;
        long cells=0;
        String preferred=null;
        for(int i=0;i<text.length();i++){
            if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException("CSV opening cancelled");
            char c=text.charAt(i);
            if(quoted){
                if(c=='"'){
                    if(i+1<text.length()&&text.charAt(i+1)=='"'){field.append('"');i++;}
                    else{quoted=false;closedQuote=true;}
                }else field.append(c);
                continue;
            }
            if(closedQuote&&c!=','&&c!='\r'&&c!='\n')throw new IllegalArgumentException("Unexpected text after CSV quoted field");
            if(c=='"'){
                if(started||field.length()!=0)throw new IllegalArgumentException("Quote inside unquoted CSV field");
                quoted=true;started=true;continue;
            }
            if(c==','||c=='\r'||c=='\n'){
                row.add(field.toString());field.setLength(0);started=false;closedQuote=false;
                if(++cells>MAX_CELLS||row.size()>MAX_COLUMNS)throw new IllegalArgumentException("CSV table exceeds memory budget");
                if(c==',')continue;
                String separator=String.valueOf(c);
                if(c=='\r'&&i+1<text.length()&&text.charAt(i+1)=='\n'){separator="\r\n";i++;}
                if(preferred==null)preferred=separator;
                rows.add(row);separators.add(separator);row=new ArrayList<>();
                if(rows.size()>MAX_ROWS)throw new IllegalArgumentException("CSV row limit exceeded");
            }else{field.append(c);started=true;}
        }
        if(quoted)throw new IllegalArgumentException("CSV quoted field is not closed");
        if(started||closedQuote||!row.isEmpty()){
            row.add(field.toString());rows.add(row);separators.add("");
            if(++cells>MAX_CELLS||row.size()>MAX_COLUMNS||rows.size()>MAX_ROWS)
                throw new IllegalArgumentException("CSV table exceeds memory budget");
        }
        return new CsvSession(rows,separators,charset,Arrays.copyOf(bytes,offset),preferred==null?"\r\n":preferred,cells);
    }
    public int rowCount(){return rows.size();}
    public int columnsInRow(int row){return rows.get(row).size();}
    public int columnCount(){int max=0;for(List<String> row:rows)max=Math.max(max,row.size());return max;}
    public String get(int row,int col){
        if(row<0||row>=rows.size())return "";
        List<String> fields=rows.get(row);return col<0||col>=fields.size()?"":fields.get(col);
    }
    public void set(int row,int col,String value){
        if(row<0||row>=MAX_ROWS||col<0||col>=MAX_COLUMNS)throw new IllegalArgumentException("CSV cell outside table limits");
        long needed=Math.max(0,row-rows.size())+Math.max(0,col+1-(row<rows.size()?rows.get(row).size():0));
        if(needed>MAX_CELLS-cellCount)throw new IllegalArgumentException("CSV table exceeds memory budget");
        boolean terminal=!separators.isEmpty()&&!separators.get(separators.size()-1).isEmpty();
        while(rows.size()<=row){
            if(!separators.isEmpty()&&separators.get(separators.size()-1).isEmpty())
                separators.set(separators.size()-1,preferredSeparator);
            rows.add(new ArrayList<>(List.of("")));cellCount++;separators.add(terminal?preferredSeparator:"");
        }
        List<String> fields=rows.get(row);
        while(fields.size()<=col){fields.add("");cellCount++;}
        fields.set(col,value==null?"":value);
    }
    public byte[] serialize(){
        StringBuilder text=new StringBuilder();
        for(int r=0;r<rows.size();r++){
            List<String> row=rows.get(r);
            if(row.isEmpty())text.append("\"\"");
            else for(int c=0;c<row.size();c++){
                if(c>0)text.append(',');appendField(text,row.get(c),row.size()==1);
            }
            text.append(separators.get(r));
        }
        try{
            ByteBuffer encoded=charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text));
            byte[] result=Arrays.copyOf(bom,bom.length+encoded.remaining());encoded.get(result,bom.length,encoded.remaining());
            return result;
        }catch(CharacterCodingException error){throw new IllegalArgumentException("CSV edit cannot be encoded",error);}
    }
    private static void appendField(StringBuilder out,String value,boolean sole){
        boolean quote=(sole&&value.isEmpty())||value.indexOf(',')>=0||value.indexOf('"')>=0||
            value.indexOf('\n')>=0||value.indexOf('\r')>=0;
        if(!quote){out.append(value);return;}
        out.append('"');
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c=='"')out.append('"');out.append(c);}
        out.append('"');
    }
}
