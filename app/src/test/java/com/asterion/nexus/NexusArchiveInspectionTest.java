package com.asterion.nexus;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class NexusArchiveInspectionTest {
    @Test public void searchFindsEveryMatchingFileAcrossARealContinuation(){
        var files=new ArrayList<NexusArchiveSession.Member>();
        for(int i=0;i<100;i++)
            files.add(new NexusArchiveSession.Member((i%2==0?"A":"B")+"/page-"+i+".png",i,0,null));
        var plan=new NexusArchiveSession.Plan("zip",files,List.of("empty"),4950);
        var first=NexusArchiveInspection.page(plan,0,1,"a/",()->false);
        var second=NexusArchiveInspection.page(plan,first.next(),1,"a/",()->false);
        assertEquals(36,first.rows().size());
        assertEquals(14,second.rows().size());
        assertEquals(-1,second.next());
        assertEquals("A/page-72.png",second.rows().get(0).path());
        assertTrue(NexusArchiveInspection.page(plan,0,2,"",()->false).rows().get(0).folder());
        assertTrue(NexusArchiveInspection.page(plan,0,0,"",()->true).rows().isEmpty());
    }

    @Test public void visibleDirectionalCharactersNeverChangeDisplayedPathOrder(){
        assertEquals("a\\u{202E}b",NexusArchiveInspection.literal("a\u202Eb"));
    }
}
