package com.asterion.nexus;

import org.junit.Test;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import static org.junit.Assert.*;
import static com.asterion.nexus.NexusStructuredProjection.*;

public final class NexusStructuredProjectionTest {
    private List<Fact> parse(Format format,String input)throws Exception{
        List<Fact> rows=new ArrayList<>();
        NexusStructuredProjection.parse(format,new StringReader(input),rows::add,()->false);
        return rows;
    }
    private Fact get(List<Fact> rows,String path,Kind kind){
        return rows.stream().filter(f->f.path().equals(path)&&f.kind()==kind).findFirst().orElseThrow();
    }
    @Test public void exactJSONNumbersUnfamiliarFieldsAndDuplicateKeys()throws Exception{
        String raw="{\r\n \"precision\":-123456789012345678901.2300e+12,\"u/~/field\":null,\"u/~/field\":\"\",\"nil\":{},\"empty\":[],\"text\":\"\\u65e5\\u672c\\nA\"}";
        List<Fact> rows=parse(Format.JSON,raw);
        assertEquals("-123456789012345678901.2300e+12",get(rows,"/precision",Kind.NUMBER).value());
        assertEquals("null",get(rows,"/u~1~0~1field",Kind.NULL).value());
        assertEquals("",get(rows,"/u~1~0~1field",Kind.STRING).value());
        assertNotEquals(get(rows,"/u~1~0~1field",Kind.NULL).source().offset(),get(rows,"/u~1~0~1field",Kind.STRING).source().offset());
        assertEquals("{}",raw.substring((int)get(rows,"/nil",Kind.OBJECT).source().offset(),(int)get(rows,"/nil",Kind.END).source().offset()+1));
        assertEquals("[]",raw.substring((int)get(rows,"/empty",Kind.ARRAY).source().offset(),(int)get(rows,"/empty",Kind.END).source().offset()+1));
        assertEquals("日本\nA",get(rows,"/text",Kind.STRING).value());
        assertEquals(2,get(rows,"/precision",Kind.NUMBER).source().line());
    }
    @Test public void jsonlRecordShapeAndChronology()throws Exception{
        var rows=parse(Format.JSONL,"{\"who\":\"X\",\"when\":\"2025-01-01\",\"unknown\":1}\n{\"when\":\"2024-01-01\",\"who\":\"Y\",\"other\":2}\n");
        assertEquals("X",get(rows,"/0/who",Kind.STRING).value());
        assertEquals("Y",get(rows,"/1/who",Kind.STRING).value());
        assertEquals(Layout.CHRONOLOGICAL,interpret(rows,Format.JSONL).layout());
        assertTrue(get(rows,"/0/when",Kind.STRING).source().offset()<get(rows,"/1/when",Kind.STRING).source().offset());
    }
    @Test public void malformedJSONLDoesNotHideLaterRecords()throws Exception{
        var rows=parse(Format.JSONL,"{\"a\":1}\n{\"bad\":\"unterminated\n{\"b\":2}\r\n");
        assertEquals("1",get(rows,"/0/a",Kind.NUMBER).value());
        assertTrue(rows.stream().anyMatch(f->f.path().equals("/1")&&f.kind()==Kind.NOTICE));
        assertEquals("2",get(rows,"/2/b",Kind.NUMBER).value());
        assertEquals(3,get(rows,"/2/b",Kind.NUMBER).source().line());
    }
    @Test public void strictNumericAndJSONSyntax()throws Exception{
        for(String invalid:List.of("01","[1,]","{\"x\":01}","{\"x\":1e}","{\"x\":truefalse}")){
            try{parse(Format.JSON,invalid);fail("Accepted "+invalid);}catch(IOException expected){}
        }
    }
    @Test public void bigValueRetainedAcrossChunksAndRawRoundTrip()throws Exception{
        String text="あ😀".repeat(9000);
        String original="{ \"undocumented\":\""+text+"\" , \"end\":null }\r\n";
        File folder=Files.createTempDirectory("structured-roundtrip").toFile();
        try(NexusStructuredStore store=new NexusStructuredStore(folder)){
            Reader captured=store.capture(new StringReader(original));
            NexusStructuredProjection.parse(Format.JSON,captured,store::append,()->false);
            StringBuilder values=new StringBuilder();int parts=0;
            for(long p=0;p<store.pages();p++)for(Fact f:store.page(p))
                if(f.path().equals("/undocumented")&&f.kind()==Kind.STRING){assertEquals(++parts,f.part());values.append(f.value());}
            assertEquals(text,values.toString());assertTrue(parts>1);
            StringBuilder raw=new StringBuilder();
            for(long offset=0;offset<store.rawCount();){String s=store.rawPage(offset);raw.append(s);offset+=s.length();}
            assertEquals(original,raw.toString());
        } finally {for(File f:Objects.requireNonNull(folder.listFiles()))assertTrue(f.delete());assertTrue(folder.delete());}
    }
    @Test public void csvQuotedNewlinesExactEmptyAndNoInventedHeader()throws Exception{
        var rows=parse(Format.CSV,"name,amount,extra\r\n\"A,B\",\"001.20\",\"x\r\ny\"\r\n,last,\r\n");
        assertEquals("name",get(rows,"/0/0",Kind.STRING).value());
        assertEquals("A,B",get(rows,"/1/0",Kind.STRING).value());
        assertEquals("001.20",get(rows,"/1/1",Kind.STRING).value());
        assertEquals("x\r\ny",get(rows,"/1/2",Kind.STRING).value());
        assertEquals("",get(rows,"/2/0",Kind.EMPTY).value());
        assertEquals("",get(rows,"/2/2",Kind.EMPTY).value());
        assertEquals(Layout.TABLE,interpret(rows,Format.CSV).layout());
    }
    @Test public void csvLongEscapedCellIsNeverDropped()throws Exception{
        String value="\"".repeat(24000);
        var rows=parse(Format.CSV,"\""+value.replace("\"","\"\"")+"\"\n");
        StringBuilder reconstructed=new StringBuilder();
        for(Fact f:rows)if(f.kind()==Kind.STRING)reconstructed.append(f.value());
        assertEquals(value,reconstructed.toString());
        assertTrue(rows.size()>3);
    }
    @Test public void xmlAttributesNamespaceMixedContentAndDTDRejection()throws Exception{
        var rows=parse(Format.XML,"<f:r xmlns:f=\"urn:test\" empty=\"\"><a>left<b/>right</a><!-- unknown --></f:r>");
        assertEquals("",get(rows,"/f:r[1]/@empty",Kind.ATTRIBUTE).value());
        assertEquals("urn:test",get(rows,"/f:r[1]/@xmlns:f",Kind.ATTRIBUTE).value());
        assertTrue(rows.stream().anyMatch(f->f.kind()==Kind.COMMENT&&f.value().contains("unknown")));
        String all=rows.stream().filter(f->f.kind()==Kind.TEXT).map(Fact::value).reduce("",String::concat);
        assertEquals("leftright",all);
        try{parse(Format.XML,"<!DOCTYPE x [<!ENTITY file SYSTEM \"file:///etc/passwd\">]><x>&file;</x>");fail("DTD interpreted");}
        catch(org.xml.sax.SAXException expected){}
    }
    @Test public void configScopesAndUnresolvedExpressions()throws Exception{
        var rows=parse(Format.YAML,"a:\n  b: null\n  c: 1.230\n  d: &x [1,2]\n  e: *x\n");
        assertEquals("null",get(rows,"/a/b",Kind.NULL).value());
        assertEquals("1.230",get(rows,"/a/c",Kind.NUMBER).value());
        assertEquals("&x [1,2]",get(rows,"/a/d",Kind.EXPRESSION).value());
        assertEquals("*x",get(rows,"/a/e",Kind.EXPRESSION).value());
        assertEquals("a.b",get(parse(Format.INI,"[custom]\nunknown=a.b\n"),"/[custom]/unknown",Kind.EXPRESSION).value());
        assertEquals("0.001",get(parse(Format.TOML,"[custom]\nunknown=0.001\n"),"/[custom]/unknown",Kind.NUMBER).value());
    }
    @Test public void nestedConfigFlowPreservesLexemesAndCoordinates()throws Exception{
        String raw="settings: {limits: [1.230, null, {flag: true}], note: 'x,y'}\n";
        var rows=parse(Format.YAML,raw);
        assertEquals("1.230",get(rows,"/settings/limits/0",Kind.NUMBER).value());
        assertEquals("null",get(rows,"/settings/limits/1",Kind.NULL).value());
        Fact flag=get(rows,"/settings/limits/2/flag",Kind.BOOLEAN);
        assertEquals("true",raw.substring((int)flag.source().offset(),(int)flag.source().offset()+4));
        assertEquals("'x,y'",get(rows,"/settings/note",Kind.EXPRESSION).value());
        assertEquals("false",get(parse(Format.TOML,"[custom]\noptions={ enabled=false, debts=[1,2.50] }\n"),"/[custom]/options/enabled",Kind.BOOLEAN).value());
        var ambiguous=parse(Format.YAML,"value: [1, {bad: 2]\n");
        assertEquals("[1, {bad: 2]",get(ambiguous,"/value",Kind.EXPRESSION).value());
        assertFalse(ambiguous.stream().anyMatch(x->x.path().startsWith("/value/")));
    }
    @Test public void blockScalarsAndRepeatedTableInstancesRemainDistinct()throws Exception{
        var rows=parse(Format.YAML,"summary: |\n  name: not a mapping\n  second line\nnext: true\n");
        assertEquals("  name: not a mapping",get(rows,"/summary/line@2",Kind.TEXT).value());
        assertFalse(rows.stream().anyMatch(x->x.path().equals("/name")||x.path().equals("/summary/name")));
        assertEquals("true",get(rows,"/next",Kind.BOOLEAN).value());
        var tables=parse(Format.TOML,"[[entry]]\nname='one'\n[[entry]]\nname='two'\n");
        assertEquals("'one'",get(tables,"/[[entry]]/item@1/name",Kind.EXPRESSION).value());
        assertEquals("'two'",get(tables,"/[[entry]]/item@3/name",Kind.EXPRESSION).value());
    }
    @Test public void mimeExplicitMediaIsNotReinterpretedFromMisleadingSuffix(){
        assertNull(resolve("video/mp4","misleading.json"));
        assertNull(resolve("application/pdf","misleading.xml"));
        assertNull(resolve("application/xhtml+xml","misleading.xml"));
        assertEquals(Format.JSON,resolve("application/octet-stream","report.json"));
        assertEquals(Format.CSV,resolve("application/vnd.ms-excel","table.csv"));
    }
    @Test public void sparseRawLineAndPageIndex()throws Exception{
        File folder=Files.createTempDirectory("structured-page-index").toFile();
        try(NexusStructuredStore s=new NexusStructuredStore(folder)){
            String source=("a\r\nb\rc\n").repeat(3000);
            Reader r=s.capture(new StringReader(source));char[] b=new char[31];while(r.read(b)>=0){}
            for(long i=0;i<10000;i++)
                s.append(new Fact("/"+i,"record",Kind.NUMBER,Long.toString(i),new Position(i,i+1,1),1,true));
            assertEquals(10000,s.factCount());assertEquals("9999",s.page(s.pages()-1).get((int)((10000-1)%NexusStructuredStore.FACTS)).value());
            assertEquals("a\r\n",s.rawPage(s.lineOffset(1)).substring(0,3));
            assertEquals('b',s.rawPage(s.lineOffset(2)).charAt(0));
            assertEquals('c',s.rawPage(s.lineOffset(3)).charAt(0));
            assertEquals('b',s.rawPage(s.lineOffset(260)).charAt(0));
        }finally{for(File f:Objects.requireNonNull(folder.listFiles()))assertTrue(f.delete());assertTrue(folder.delete());}
    }
}
