package com.openlocal.office.core;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class FgBrowseContinuationTest {
    private static JSONArray page(String file,String revision)throws JSONException{
        return new JSONArray().put(new JSONObject().put("path","/library/"+file).put("md5",revision));
    }

    private static String stamp(JSONArray rows,boolean checksum)throws JSONException{
        return checksum?rows.toString():rows.getJSONObject(0).getString("path");
    }

    @Test public void stableLivePagesDoNotRequireAnyCatalogue()throws Exception{
        JSONArray previous=page("one.mp4","old"),next=page("two.mp4","current");
        List<Integer> reads=new ArrayList<>();
        int[] folderProofs={0};
        JSONArray result=FgDirectoryEvidence.checkedContinuation("/library",2,1,stamp(previous,true),true,
            ordinal->{reads.add(ordinal);return ordinal==1?previous:next;},
            FgBrowseContinuationTest::stamp,()->folderProofs[0]++);
        assertSame(next,result);
        assertEquals(List.of(1,2,1),reads);
        assertEquals(1,folderProofs[0]);
    }

    @Test public void changedSavedBoundaryDoesNotReadTheNextPage()throws Exception{
        JSONArray changed=page("one.mp4","replaced");
        List<Integer> reads=new ArrayList<>();
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedContinuation("/library",2,1,
            stamp(page("one.mp4","old"),true),true,ordinal->{reads.add(ordinal);return changed;},
            FgBrowseContinuationTest::stamp,()->fail("proof after stale boundary")));
        assertEquals(List.of(1),reads);
    }

    @Test public void legacyBoundaryStillRejectsChecksumChangeDuringContinuation()throws Exception{
        JSONArray previous=page("one.mp4","old"),changed=page("one.mp4","new");
        int[] reads={0};
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedContinuation("/library",2,1,
            stamp(previous,false),false,ordinal->switch(reads[0]++){
                case 0->previous;
                case 1->page("two.mp4","current");
                default->changed;
            },FgBrowseContinuationTest::stamp,()->{}));
        assertEquals(3,reads[0]);
    }

    @Test public void partlyOverlappingAndOutOfFolderPagesAreRejected()throws Exception{
        JSONArray previous=page("one.mp4","old").put(page("earlier.mp4","older").getJSONObject(0));
        JSONArray repeated=page("one.mp4","different");
        repeated.put(page("two.mp4","good").getJSONObject(0));
        JSONArray outside=new JSONArray().put(new JSONObject().put("path","/sibling/one.mp4"));
        for(JSONArray next:List.of(repeated,outside)){
            assertThrows(IOException.class,()->FgDirectoryEvidence.checkedContinuation("/library",2,2,
                stamp(previous,true),true,ordinal->ordinal==1?previous:next,FgBrowseContinuationTest::stamp,
                ()->fail("must not accept an invalid continuation")));
        }
    }

    @Test public void selectedFolderProofFailureCannotReturnAnotherOriginal()throws Exception{
        JSONArray previous=page("one.mp4","old"),next=page("two.mp4","current");
        IOException replaced=new IOException("selected folder changed");
        assertSame(replaced,assertThrows(IOException.class,()->FgDirectoryEvidence.checkedContinuation(
            "/library",2,1,stamp(previous,true),true,ordinal->ordinal==1?previous:next,
            FgBrowseContinuationTest::stamp,()->{throw replaced;})));
    }
}
