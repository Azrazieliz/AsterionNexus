package com.asterion.nexus;
import com.openlocal.office.core.FgFilenameSearch;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusFilenameSearchTest {
    @Test public void preparedFolderPredicateUsesIndexWordsButKeepsExplicitMetadataLiteral(){
        FgFilenameSearch.Prepared matcher=new FgFilenameSearch.Prepared("épisode 07");
        String candidate="Ｅ\u0301pisode_０７.mp4";
        assertEquals(3,matcher.rank(candidate));
        assertEquals(matcher.rank(candidate),matcher.rankFolded(FgFilenameSearch.needle(candidate)));
        assertEquals(-1,matcher.rank("Épisode_０８.mp4"));
        java.util.List<String> args=new java.util.ArrayList<>();
        var field=FgFilenameSearch.Field.DEVICE_FOLDER;
        assertTrue(field.match("épisode 07",args).contains(" OR "));
        assertEquals("instr(folded,?)>0",field.literal(" _Ａ 07",args));
        assertEquals(java.util.List.of("épisode 07","épisode","07"," _a 07"),args);
    }
    @Test public void actualFilenameAndSeparatorVariantsRank() {
        assertEquals(0,FgFilenameSearch.rank("A File.mp4","a file.MP4"));
        assertEquals(1,FgFilenameSearch.rank("A File.mp4","a file"));
        assertEquals(3,FgFilenameSearch.rank("A_File-2026.mp4","a file 2026"));
        assertEquals(-1,FgFilenameSearch.rank("Unrelated.zip","a file 2026"));
        assertEquals(0,FgFilenameSearch.rank("漫画.png","漫画.PNG"));
        assertEquals(-1,FgFilenameSearch.rank("file.png","%"));
    }
    @Test public void unicodeLiteralAndSeparatorSemanticsAgree() {
        assertEquals(0,FgFilenameSearch.rank("Ｅ\u0301pisode ０７","épisode 07"));
        assertEquals(3,FgFilenameSearch.rank("ÉPISODE_０７% #1","épisode 07"));
        assertEquals(-1,FgFilenameSearch.rank("ÉPISODE_０７% #1","07_"));
        assertEquals(" α_σ% ",FgFilenameSearch.fold(" Α_ς% "));
        assertEquals("σ",FgFilenameSearch.fold("Σ"));
    }
    @Test public void longSeparatorTolerantSearchKeepsEveryTokenWithTwoBinds(){
        java.util.List<String> terms=new java.util.ArrayList<>();
        for(int i=0;i<1200;i++)terms.add(new String(Character.toChars(0x4e00+i)));
        String query=String.join(" ",terms),name=String.join("_",terms);
        assertEquals(1200,FgFilenameSearch.tokens(query).size());
        assertEquals(3,FgFilenameSearch.rank(name,query));
        assertEquals(-1,FgFilenameSearch.rank(name.replace(terms.get(1150),""),query));
        java.util.List<String> args=new java.util.ArrayList<>();
        String predicate=FgFilenameSearch.Field.DEVICE_FOLDER.match(query,args);
        assertTrue(predicate.contains("WITH RECURSIVE"));
        assertEquals(2,args.size());
        assertEquals(query,args.get(0));
        assertTrue(args.get(1).contains(terms.get(1199)));
    }
}
