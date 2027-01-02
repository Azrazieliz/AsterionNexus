package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusDocumentPassageLocationTest {
    @Test public void locateExactUnicodeAcrossArbitraryChunks(){
        String source="Title 😀\n東京で雨が降る。";
        String literal="東京で雨";
        var location=new NexusDocumentPassageLocation(literal,null);
        for(int i=0;i<source.length();i++)location.accept(source.substring(i,i+1));
        assertEquals(source.indexOf(literal),location.result().utf16Offset());
        assertEquals(source.codePointCount(0,source.indexOf(literal)),location.result().codePointOffset());
    }
    @Test public void actualSelectionDisambiguatesIdenticalPassages(){
        String source="😀The same line.\n\nThe same line.";String literal="The same line.";
        var typed=new NexusDocumentPassageLocation(literal,null);
        typed.accept(source);assertNull(typed.result());assertTrue(typed.ambiguous());
        var selected=new NexusDocumentPassageLocation(literal,(long)source.lastIndexOf(literal));
        selected.accept(source.substring(0,17));selected.accept(source.substring(17));
        assertEquals(source.lastIndexOf(literal),selected.result().utf16Offset());
        assertEquals(source.codePointCount(0,source.lastIndexOf(literal)),selected.result().codePointOffset());
        var moved=new NexusDocumentPassageLocation(literal,1L);moved.accept(source);assertNull(moved.result());
    }
    @Test public void codePointCitationUsesExactDuplicateOccurrence(){
        String text="😀Repeated quote.\nRepeated quote.";String quote="Repeated quote.";
        int utf16=text.lastIndexOf(quote);var locator=NexusDocumentPassageLocation.atCodePoint(quote,text.codePointCount(0,utf16));
        locator.accept(text.substring(0,1));locator.accept(text.substring(1));assertEquals(utf16,locator.result().utf16Offset());
        var wrong=NexusDocumentPassageLocation.atCodePoint(quote,2);wrong.accept(text);assertNull(wrong.result());
    }
    @Test public void overlappingOccurrencesAreNotSilentlyCollapsed(){
        var location=new NexusDocumentPassageLocation("aba",null);location.accept("ab");location.accept("aba");
        assertTrue(location.ambiguous());assertNull(location.result());
    }
}
