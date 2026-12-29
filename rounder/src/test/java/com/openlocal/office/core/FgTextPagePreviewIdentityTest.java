package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class FgTextPagePreviewIdentityTest {
    @Test public void exactChecksumSurvivesCatalogueLagButNotContradiction(){
        String a="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",b="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        assertEquals(a,FgTextPagePreview.retainedChecksum(a,null,false));
        assertEquals(a,FgTextPagePreview.retainedChecksum(a,b,false));
        assertEquals(a,FgTextPagePreview.retainedChecksum(a,a,true));
        assertNull(FgTextPagePreview.retainedChecksum(a,b,true));
        assertNull(FgTextPagePreview.retainedChecksum(null,b,false));
        assertEquals(b,FgTextPagePreview.retainedChecksum(null,b,true));
    }
    @Test public void verifiedContentKeyIsNotChangedByMoveOrMetadataClock(){
        String a="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",b="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        String first=FgDerivedPreviewCache.cloudPreparedIdentity("account","/old/document.txt","9007199254740993",12,1000,FgTextPagePreview.KIND,a);
        assertEquals(first,FgDerivedPreviewCache.cloudPreparedIdentity("account","/new/document.txt","9007199254740993",12,2000,FgTextPagePreview.KIND,a));
        assertNotEquals(first,FgDerivedPreviewCache.cloudPreparedIdentity("account","/new/document.txt","9007199254740993",12,2000,FgTextPagePreview.KIND,b));
        assertNotEquals(first,FgDerivedPreviewCache.cloudPreparedIdentity("another","/new/document.txt","9007199254740993",12,2000,FgTextPagePreview.KIND,a));
    }
}
