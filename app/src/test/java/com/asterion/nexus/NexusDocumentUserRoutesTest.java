package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusDocumentUserRoutesTest {
    @Test public void actualPdfCountDoesNotImposeAnArtificialCeiling(){
        assertFalse(NexusPdfSession.supportsPages(0));
        assertFalse(NexusPdfSession.supportsPages(-1));
        assertTrue(NexusPdfSession.supportsPages(1));
        assertTrue(NexusPdfSession.supportsPages(1_000_001));
    }
    @Test public void HtmlAndStructuredRoutesRecognizeActualFormatsNotContradictoryMedia(){
        assertTrue(NexusOfflineHtmlActivity.supports("text/html","saved report.html"));
        assertTrue(NexusOfflineHtmlActivity.supports("application/octet-stream","page.mhtml"));
        assertFalse(NexusOfflineHtmlActivity.supports("video/mp4","not a document.html"));
        assertTrue(NexusStructuredFileActivity.supports("application/json","data.json"));
        assertTrue(NexusStructuredFileActivity.supports("application/octet-stream","linked.db"));
        assertFalse(NexusStructuredFileActivity.supports("video/mp4","not a document.json"));
        assertFalse(NexusStructuredFileActivity.supports("application/xhtml+xml","website.xhtml"));
    }
}
