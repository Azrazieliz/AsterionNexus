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
    @Test public void rawNominalNavigationReconstructsSupplementaryCharactersInBothDirections()throws Exception{
        int width=NexusStructuredStore.RAW;
        String raw="x".repeat(width-1)+"😀"+"y".repeat(width-2)+"𐐷"+"tail";
        File folder=Files.createTempDirectory("raw-window").toFile();
        try(NexusStructuredStore store=new NexusStructuredStore(folder)){
            char[] chars=raw.toCharArray();store.raw(chars,0,width); // first high surrogate arrives before low
            var partial=store.rawWindow(0,width,false);
            assertEquals(width-1,partial.end());assertEquals("x".repeat(width-1),partial.text());
            store.raw(chars,width,chars.length-width);
            assertEquals(width-1,store.rawAnchor(width));
            var first=store.rawWindow(0,width,true);
            var second=store.rawWindow(width,2L*width,true);
            var third=store.rawWindow(2L*width,3L*width,true);
            assertEquals(first.end(),second.start());assertEquals(second.end(),third.start());
            assertEquals(raw,first.text()+second.text()+third.text());
            assertEquals(first,store.rawWindow(0,width,true));
            assertEquals(second,store.rawWindow(width,2L*width,true));
            var previousAtCitation=store.rawWindow(0,37,true);
            var citation=store.rawWindow(37,37L+width,true);
            assertEquals(previousAtCitation.end(),citation.start());
            assertEquals(raw.substring(0,(int)citation.end()),previousAtCitation.text()+citation.text());
        }finally{for(File f:Objects.requireNonNull(folder.listFiles()))f.delete();folder.delete();}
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
    @Test public void unfamiliarNarrativeFieldsAreDiscoveredAcrossDistantPages()throws Exception{
        StringBuilder json=new StringBuilder();
        for(int i=0;i<16;i++)json.append("{\"kappa\":\"").append(i%2==0?"North":"South").append("\",\"mu\":\"This unique observation describes the sequence number ").append(i).append(" with a specific outcome.\",\"other\":").append(i).append("}\n");
        var rows=parse(Format.JSONL,json.toString());
        File dir=java.nio.file.Files.createTempDirectory("structured-narrative").toFile();
        try(NexusStructuredStore store=new NexusStructuredStore(dir)){
            for(Fact f:rows)store.append(f);
            var inferred=store.interpretation(Format.JSONL);
            assertEquals(Layout.NARRATIVE,inferred.layout());assertEquals("/*/kappa",inferred.headingShape());assertEquals("/*/mu",inferred.proseShape());
            assertTrue(store.pages()>2);assertEquals("North",get(store.page(0),"/0/kappa",Kind.STRING).value());
            assertEquals(rows.size(),store.factCount());
        }finally{for(File f:dir.listFiles())f.delete();dir.delete();}
        var invalid=parse(Format.JSONL,"{\"when\":\"2025-99-99\"}\n{\"when\":\"2024-02-31\"}\n");
        assertNotEquals(Layout.CHRONOLOGICAL,interpret(invalid,Format.JSONL).layout());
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
    @Test public void yamlIndentlessSequencesPreserveTheirMappingOwnerAndNestedItems()throws Exception{
        String raw="records:\n- name: first\n  values:\n  - 1.230\n  - null\n- name: second\n  values:\n  - true\noutside: 8\nother: &ref\n- west\ncopy: *ref\n";
        var rows=parse(Format.YAML,raw);
        assertEquals("first",get(rows,"/records/item@2/name",Kind.EXPRESSION).value());
        var first=get(rows,"/records/item@2/values/item@4",Kind.NUMBER);
        assertEquals("1.230",first.value());
        assertEquals(raw.indexOf("1.230"),first.source().offset());
        assertEquals("null",get(rows,"/records/item@2/values/item@5",Kind.NULL).value());
        assertEquals("second",get(rows,"/records/item@6/name",Kind.EXPRESSION).value());
        assertEquals("true",get(rows,"/records/item@6/values/item@8",Kind.BOOLEAN).value());
        assertEquals("8",get(rows,"/outside",Kind.NUMBER).value());
        assertEquals("west",get(rows,"/other/item@11",Kind.EXPRESSION).value());
        assertTrue(get(rows,"/copy",Kind.NOTICE).value().contains("/other"));
        assertFalse(rows.stream().anyMatch(x->x.path().startsWith("/item@")));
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
    @Test public void multilineCollectionAndQuoteCoordinatesSurviveMixedNewlines()throws Exception{
        String yaml="data: [\r\n  1, # comment [ignored]\n  {answer: true, text: \'x,y\'},\r  null\n]\nnext: false\n";
        var rows=parse(Format.YAML,yaml);
        Fact answer=get(rows,"/data/1/answer",Kind.BOOLEAN);
        assertEquals("true",yaml.substring((int)answer.source().offset(),(int)answer.source().offset()+4));
        assertEquals(3,answer.source().line());assertEquals(12,answer.source().column());
        assertEquals("null",get(rows,"/data/2",Kind.NULL).value());
        assertEquals("false",get(rows,"/next",Kind.BOOLEAN).value());
        String toml="description = \"\"\"\nNot a mapping: {a}\"\nname = [not a table]\n\"\"\"\nnext = true\n";
        var text=parse(Format.TOML,toml);
        assertEquals("\"\"\"\nNot a mapping: {a}\"\nname = [not a table]\n\"\"\"",get(text,"/description",Kind.EXPRESSION).value());
        assertFalse(text.stream().anyMatch(x->x.path().equals("/name")));
        assertEquals("true",get(text,"/next",Kind.BOOLEAN).value());
    }
    @Test public void aliasesBindExactAnchorAndDoNotExpandOrCrossDocument()throws Exception{
        String yaml="defaults: &a\n  timeout: 1.20\ncopy: *a\nagain: &a [3,4]\ncopy2: *a\n---\ncopy3: *a\n";
        var rows=parse(Format.YAML,yaml);
        assertEquals("1.20",get(rows,"/defaults/timeout",Kind.NUMBER).value());
        assertEquals("3",get(rows,"/again/0",Kind.NUMBER).value());
        assertTrue(get(rows,"/copy",Kind.NOTICE).value().contains("/defaults"));
        assertTrue(get(rows,"/copy2",Kind.NOTICE).value().contains("/again"));
        assertTrue(get(rows,"/copy3",Kind.NOTICE).value().contains("Unresolved alias"));
        assertFalse(rows.stream().anyMatch(x->x.path().startsWith("/copy/")));
    }
    @Test public void repeatedTomlParentsBindOnlyTheirOwnNestedTables()throws Exception{
        String toml="[[entry]]\nid=1\n[entry.detail]\nname='one'\n[[entry]]\nid=2\n[entry.detail]\nname='two'\n[other]\nlimits.max=3.0\nlimits.\"literal.dot\"=true\n";
        var rows=parse(Format.TOML,toml);
        assertEquals("'one'",get(rows,"/[[entry]]/item@1/[entry.detail]/name",Kind.EXPRESSION).value());
        assertEquals("'two'",get(rows,"/[[entry]]/item@5/[entry.detail]/name",Kind.EXPRESSION).value());
        assertEquals("3.0",get(rows,"/[other]/limits/max",Kind.NUMBER).value());
        assertEquals("true",get(rows,"/[other]/limits/\"literal.dot\"",Kind.BOOLEAN).value());
    }
    @Test public void equivalentTomlKeySpellingsBindToCurrentArrayMember()throws Exception{
        String toml="[[entry]]\nid=1\n[\"entry\".detail]\nname='one'\n[[\"entr\\u0079\"]]\nid=2\n[entry.detail]\nname='two'\n[\"entry.detail\"]\nname='unrelated'\n";
        var rows=parse(Format.TOML,toml);
        assertEquals("'one'",get(rows,"/[[entry]]/item@1/[\"entry\".detail]/name",Kind.EXPRESSION).value());
        assertEquals("'two'",get(rows,"/[[\"entr\\u0079\"]]/item@5/[entry.detail]/name",Kind.EXPRESSION).value());
        assertEquals("'unrelated'",get(rows,"/[\"entry.detail\"]/name",Kind.EXPRESSION).value());
    }
    @Test public void inlineTomlDottedKeysRetainExactSpellingAndHierarchy()throws Exception{
        String raw="options = { window.size=4, window.\"literal.dot\"=true }\n";
        var rows=parse(Format.TOML,raw);
        var size=get(rows,"/options/window/size",Kind.NUMBER);
        assertEquals("4",size.value());
        assertEquals(raw.indexOf("4"),size.source().offset());
        assertEquals("true",get(rows,"/options/window/\"literal.dot\"",Kind.BOOLEAN).value());
    }
    @Test public void duplicateSemanticInlineTomlKeysDoNotCreateMisleadingChildren()throws Exception{
        for(String invalid:new String[]{"{a=1, \"a\"=2}","{a.b=1, a=2}","{a=1, a.b=2}","{a=1, \"\\u0061\"=2}"}){
            var rows=parse(Format.TOML,"options = "+invalid+"\nnext = true\n");
            assertEquals(invalid,get(rows,"/options",Kind.EXPRESSION).value());
            assertFalse(rows.stream().anyMatch(x->x.path().startsWith("/options/")&&x.kind()==Kind.NUMBER));
            assertEquals("true",get(rows,"/next",Kind.BOOLEAN).value());
        }
        var valid=parse(Format.TOML,"options={a.x=1, \"a\".y=2}\n");
        assertEquals("1",get(valid,"/options/a/x",Kind.NUMBER).value());
        assertEquals("2",get(valid,"/options/\"a\"/y",Kind.NUMBER).value());
        assertEquals("a.x",get(valid,"/options/a/x",Kind.FIELD).value());
    }
    @Test public void explicitYamlComplexKeysRemainPairedWithTheirOwnValues()throws Exception{
        String raw="? [Detroit, Chicago]\n: 234\n?\n  name: west\n  region: north\n:\n  amount: 18.5\nordinary: true\n";
        var rows=parse(Format.YAML,raw);
        assertEquals("Detroit",get(rows,"/entry@1/key/0",Kind.EXPRESSION).value());
        var number=get(rows,"/entry@1/value",Kind.NUMBER);assertEquals("234",number.value());assertEquals(raw.indexOf("234"),number.source().offset());
        assertEquals("west",get(rows,"/entry@3/key/name",Kind.EXPRESSION).value());
        assertEquals("18.5",get(rows,"/entry@3/value/amount",Kind.NUMBER).value());assertEquals("true",get(rows,"/ordinary",Kind.BOOLEAN).value());
    }
    @Test public void largeMultilineValueExactSourceRemainsReadable()throws Exception{
        String body="line = [ignored] 😀\r\n".repeat(220000);
        String raw="body = \'\'\'\n"+body+"\'\'\'\nnext = 4\n";
        List<Fact> rows=new ArrayList<>();
        parse(Format.TOML,raw).forEach(rows::add);
        String reconstructed=rows.stream().filter(f->f.path().equals("/body")&&f.kind()==Kind.EXPRESSION).map(Fact::value).reduce("",String::concat);
        assertEquals("\'\'\'\n"+body+"\'\'\'",reconstructed);
        assertEquals("4",get(rows,"/next",Kind.NUMBER).value());
        assertTrue(rows.stream().filter(f->f.path().equals("/body")&&f.kind()==Kind.EXPRESSION).allMatch(f->f.value().length()<=CHUNK+1));
    }
    @Test public void flowAliasCorrespondenceIsTransactionalAndScoped()throws Exception{
        var rows=parse(Format.YAML,"flow: [&first {count: 2}, *first]\nvalid: *first\nbad: [&invalid {x: 1}, bad}\nfailed: *invalid\n--- # next document\nnew: *first\n");
        assertEquals("2",get(rows,"/flow/0/count",Kind.NUMBER).value());
        assertTrue(get(rows,"/flow/1",Kind.NOTICE).value().contains("/flow/0"));
        assertTrue(get(rows,"/valid",Kind.NOTICE).value().contains("/flow/0"));
        assertTrue(get(rows,"/failed",Kind.NOTICE).value().contains("Unresolved alias"));
        assertTrue(get(rows,"/new",Kind.NOTICE).value().contains("Unresolved alias"));
    }
    @Test public void longInitialMultilineExpressionDoesNotInventFields()throws Exception{
        String body="x".repeat(CHUNK*3);
        String raw="body = \'\'\'"+body+"\nnotAField = 99\n\'\'\'\nnext=6\n";
        var rows=parse(Format.TOML,raw);
        assertFalse(rows.stream().anyMatch(f->f.path().equals("/notAField")));
        assertEquals("6",get(rows,"/next",Kind.NUMBER).value());
        assertEquals("body = \'\'\'"+body+"\nnotAField = 99\n\'\'\'",rows.stream().filter(f->f.kind()==Kind.EXPRESSION&&f.path().equals("/line/1")).map(Fact::value).reduce("",String::concat));
    }
    @Test public void tomlMultilineStringsInsideArraysAndTableComments()throws Exception{
        String raw="[[items]] # first\nvalues=[1_000, \"\"\"\n[not a table], x\n\"\"\", 0xFE, # trailing\n true,\n]\n[[items]] # second\nvalue=0b101\n";
        var rows=parse(Format.TOML,raw);
        assertEquals("1_000",get(rows,"/[[items]]/item@1/values/0",Kind.NUMBER).value());
        assertEquals("\"\"\"\n[not a table], x\n\"\"\"",get(rows,"/[[items]]/item@1/values/1",Kind.EXPRESSION).value());
        assertEquals("0xFE",get(rows,"/[[items]]/item@1/values/2",Kind.NUMBER).value());
        assertEquals("true",get(rows,"/[[items]]/item@1/values/3",Kind.BOOLEAN).value());
        assertEquals("0b101",get(rows,"/[[items]]/item@7/value",Kind.NUMBER).value());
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
