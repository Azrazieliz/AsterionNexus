package com.openlocal.office.core;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class FgSafFolderGroupTest {
    private static JSONArray page(String... names) throws JSONException{
        JSONArray rows=new JSONArray();
        for(String name:names)rows.put(new JSONObject().put("path",name).put("isdir",0).put("size",5));
        return rows;
    }
    private static List<String> paths(List<JSONObject> rows) throws JSONException{
        List<String> result=new ArrayList<>();
        for(JSONObject row:rows)result.add(row.getString("path"));
        return result;
    }

    @Test public void rereadingPageOneAfterAFailedPageDoesNotConsumeTheGroupTwice()throws Exception{
        FgSafFolderGroup interrupted=new FgSafFolderGroup("/library",2);
        interrupted.append(page("/library/a","/library/b"));
        ArrayList<JSONObject> visible=interrupted.visible(0,false);

        FgSafFolderGroup retried=new FgSafFolderGroup("/library",2);
        retried.append(page("/library/a","/library/b"));
        visible=retried.visible(visible.size(),false);
        retried.append(page("/library/c","/library/d"));
        visible=retried.visible(visible.size(),true);

        assertEquals(List.of("/library/a","/library/b","/library/c","/library/d"),paths(visible));
    }

    @Test public void partialRetryDoesNotShrinkTheVisiblePrefixButACompletedFolderMay()throws Exception{
        FgSafFolderGroup replacement=new FgSafFolderGroup("/library",2);
        replacement.append(page("/library/a"));
        assertNull(replacement.visible(4,false));
        assertEquals(List.of("/library/a"),paths(replacement.visible(4,true)));
    }

    @Test public void overlappingOrForeignPageCannotPolluteTheRetainedWindow()throws Exception{
        FgSafFolderGroup accepted=new FgSafFolderGroup("/library",2);
        accepted.append(page("/library/a","/library/b"));
        assertThrows(IOException.class,()->accepted.append(page("/library/c","/outside/b")));
        assertThrows(IOException.class,()->accepted.append(page("/library/b","/library/c")));
        assertEquals(List.of("/library/a","/library/b"),paths(accepted.visible(0,false)));
        accepted.append(page("/library/c","/library/d"));
        assertEquals(4,accepted.visible(0,true).size());
    }

    @Test public void pickerObserverRetryNeverBeatsProviderCooldownOrLoopsOnRejectedCredentials(){
        long epoch=1_800_000_000_000L;
        FgSafFolderGroup.Retry held=FgSafFolderGroup.after(new FgProviderRateGate.RateLimitedException(epoch+120_000L),
            null,50_000L,epoch);
        assertEquals(170_000L,held.notBefore);
        assertTrue(held.automatic);
        FgSafFolderGroup.Retry rejected=FgSafFolderGroup.after(new FgTeraboxClient.MetadataFailure("directory listing",-6),
            null,50_000L,epoch);
        assertFalse(rejected.automatic);
        FgSafFolderGroup.Retry transientFailure=null;
        for(int i=1;i<=4;i++){
            transientFailure=FgSafFolderGroup.after(new SocketTimeoutException(),transientFailure,50_000L,epoch);
            assertEquals(50_000L+(5_000L<<(i-1)),transientFailure.notBefore);
            assertEquals(i<4,transientFailure.automatic);
        }
    }
}
