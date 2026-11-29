package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusContinuousLayoutTest {
    @Test public void arbitrarilyLongBooksUseWindowedNativeAspectDocument(){
        String vertical=NexusContinuousLayout.html(120001,119999,false);
        assertTrue(vertical.contains("total=120001, horizontal=false"));
        assertTrue(vertical.contains("jump(119999)"));
        assertTrue(vertical.contains("while(best-first>9)"));
        assertTrue(vertical.contains("while(last-best>11)"));
        assertTrue(vertical.contains("width:100%;height:auto"));
        assertTrue(vertical.contains("default-src 'none'"));
        assertFalse(vertical.contains("__COUNT__"));
        assertTrue(vertical.length()<12000);
        String horizontal=NexusContinuousLayout.html(120001,0,true);
        assertTrue(horizontal.contains("horizontal=true"));
        assertTrue(horizontal.contains("width:auto;height:100%"));
    }
    @Test(expected=IllegalArgumentException.class)
    public void rejectInvalidPosition(){NexusContinuousLayout.html(3,3,false);}
}
