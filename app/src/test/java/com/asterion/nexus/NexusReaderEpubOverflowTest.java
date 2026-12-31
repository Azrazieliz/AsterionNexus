package com.asterion.nexus;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class NexusReaderEpubOverflowTest {
    private static final String BASE="https://fg-assets.invalid/";
    private static final String ROOT_STYLE="color:#123; overflow:hidden!important";
    private static final String BODY_STYLE="font-family:serif; overflow:hidden!important";
    private static final String CHAPTER="<html style='"+ROOT_STYLE+"'><head>"+
        "<style>html,body{overflow-y:hidden!important}</style></head>"+
        "<body style='"+BODY_STYLE+"'><main>"+"<p>Chapter line</p>".repeat(120)+
        "</main></body></html>";

    @Test public void verticalReflowOwnsDocumentScrollDespitePublisherClipping(){
        Document reading=Jsoup.parse(NexusReaderActivity.epubReadingHtml(CHAPTER,BASE,false,false));
        assertEquals(ROOT_STYLE+";overflow-x:hidden!important;overflow-y:auto!important;",
            reading.selectFirst("html").attr("style"));
        assertEquals(BODY_STYLE+";overflow:visible!important;",reading.body().attr("style"));
        assertEquals(120,reading.select("main p").size());
    }

    @Test public void leavesFixedAndHorizontalOverflowPathsAlone(){
        for(boolean fixed:new boolean[]{false,true}){
            Document reading=Jsoup.parse(NexusReaderActivity.epubReadingHtml(CHAPTER,BASE,fixed,true));
            assertEquals(ROOT_STYLE,reading.selectFirst("html").attr("style"));
            assertEquals(BODY_STYLE,reading.body().attr("style"));
            assertEquals(!fixed,reading.outerHtml().contains("overflow-x:auto!important;overflow-y:hidden!important"));
            assertTrue(reading.selectFirst("style").data().contains("overflow-y:hidden!important"));
        }
    }
    @Test public void ordinaryProseUsesQuietLiteraryPaletteWithoutChangingFixedArt(){
        String prose=NexusReaderActivity.epubReadingHtml(CHAPTER,BASE,false,false);
        assertTrue(prose.contains("background:#0e1013!important"));
        assertTrue(prose.contains("font-family:Georgia,serif!important"));
        String fixed=NexusReaderActivity.epubReadingHtml(CHAPTER,BASE,true,false);
        assertTrue(!fixed.contains("font-family:Georgia,serif!important"));
        assertEquals(120,Jsoup.parse(fixed).select("main p").size());
    }
}
