package com.asterion.nexus;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
public class NexusCjkTermsTest {
    private Set<String> terms(String s){return new HashSet<>(Arrays.asList(s.split(" ")));}
    @Test public void japaneseSubstring(){
        assertTrue(terms(NexusCjkTerms.index("私は魔法使いです").text)
            .containsAll(terms(NexusCjkTerms.query("魔法使い"))));
    }
    @Test public void koreanAndSupplementaryHan(){
        String s="한국어\uD840\uDC00";
        assertTrue(NexusCjkTerms.contains(s));
        assertTrue(NexusCjkTerms.index(s).text.contains("c20000"));
        assertTrue(terms(NexusCjkTerms.index(s).text)
            .containsAll(terms(NexusCjkTerms.query("한국"))));
    }
    @Test public void punctuationDoesNotJoinTerms(){
        assertFalse(terms(NexusCjkTerms.index("魔 法").text)
            .containsAll(terms(NexusCjkTerms.query("魔法"))));
    }
    @Test public void segmentedInputPreservesSupplementaryBigramsAndScriptEvidence(){
        NexusCjkTerms.Builder b=new NexusCjkTerms.Builder();
        b.append("한𠀀");
        b.append("국문あカ");
        var actual=b.finish();
        assertEquals(NexusCjkTerms.index("한𠀀국문あカ").text,actual.text);
        assertEquals("한𠀀あカ",actual.scripts);
        var old=new NexusCjkTerms.Scripts();
        assertTrue(old.legacy(actual.text));
        assertEquals(actual.scripts,old.text());
        assertFalse(old.legacy("cz"));
    }
    @Test public void scriptsRemainVisibleAfterPostingListIsFull(){
        StringBuilder text=new StringBuilder();
        for(int cp=0x4e00;cp<=0x9fff;cp++)text.appendCodePoint(cp);
        for(int cp=0x20000;cp<0x23000;cp++)text.appendCodePoint(cp);
        text.append("かな한글");
        var actual=NexusCjkTerms.index(text.toString());
        assertFalse(actual.complete);
        assertFalse(actual.text.contains("c304b"));
        assertEquals("一か한",actual.scripts);
    }
    @Test public void aSinglePrivateLibraryLetterUsesExistingCjkUnigrams(){
        for(String word:Arrays.asList("猫","あ","ア","한","𠮷")){
            assertTrue(word,NexusCjkTerms.singleLibraryLetter(word));
            assertEquals("c"+Integer.toHexString(word.codePointAt(0)),NexusCjkTerms.query(word));
        }
        for(String unsupported:Arrays.asList(null,""," ","A","1","%","。","・","猫犬","\uD842"))
            assertFalse(unsupported,NexusCjkTerms.singleLibraryLetter(unsupported));
    }
    @Test public void ftsSyntaxNeverPassedThrough(){
        String q=NexusCjkTerms.query("漢 OR * \"字\"");
        assertTrue(q.matches("[a-z0-9 ]+"));
        assertFalse(q.contains("OR"));
        assertFalse(NexusCjkTerms.contains("ordinary text"));
    }
    @Test public void emptyInput(){
        assertEquals("",NexusCjkTerms.index(null).text);
        assertTrue(NexusCjkTerms.index("").complete);
    }
}
