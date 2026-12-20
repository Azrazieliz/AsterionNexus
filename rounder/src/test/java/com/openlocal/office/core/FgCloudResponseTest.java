package com.openlocal.office.core;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public class FgCloudResponseTest {
    @Test public void serviceUnavailableWithRetryAfterDefersOnEitherAttempt(){
        for(int status:new int[]{429,502,503,504}){
            assertEquals(FgCloudResponse.Action.DEFER,FgCloudResponse.beforeBody(status,"120",true,true));
            assertEquals(FgCloudResponse.Action.DEFER,FgCloudResponse.beforeBody(status,"120",false,true));
            assertEquals(FgCloudResponse.Action.DEFER,FgCloudResponse.beforeBody(status,"120",true,false));
        }
        // The shared gate preserves the provider delay rather than replacing
        // it with the older generic socket/HTTP recovery timing.
        assertEquals(120_000L,FgProviderRateGate.retryDelayMillis("120",1_800_000_000_000L,1));
        assertEquals(FgCloudResponse.Action.DEFER,FgCloudResponse.beforeBody(429,null,false,false));
    }

    @Test public void temporaryEdgeWithoutDeadlineRetriesOnlyAnExactReadAndOnce(){
        for(int status:new int[]{502,503,504}){
            assertEquals(FgCloudResponse.Action.RETRY_ROUTE,FgCloudResponse.beforeBody(status,null,true,true));
            assertEquals(FgCloudResponse.Action.VALIDATE,FgCloudResponse.beforeBody(status,null,false,true));
            assertEquals(FgCloudResponse.Action.VALIDATE,FgCloudResponse.beforeBody(status,null,true,false));
        }
    }

    @Test public void failedPreconditionsAndRangeErrorsNeverGetAReplacement(){
        for(int status:new int[]{200,206,412,416,500}){
            assertEquals(FgCloudResponse.Action.VALIDATE,FgCloudResponse.beforeBody(status,null,true,true));
            assertEquals(FgCloudResponse.Action.VALIDATE,FgCloudResponse.beforeBody(status,"120",true,true));
        }
        for(int status:new int[]{401,403,404,410}){
            assertEquals(FgCloudResponse.Action.REFRESH_LINK,FgCloudResponse.beforeBody(status,null,true,true));
            assertEquals(FgCloudResponse.Action.VALIDATE,FgCloudResponse.beforeBody(status,null,false,true));
        }
    }

    @Test public void refreshStillRequiresTheSameObjectAtTheSelectedPath()throws Exception{
        assertEquals(FgCloudResponse.Action.RETRY_ROUTE,FgCloudResponse.beforeBody(503,null,true,true));
        long id=9_007_199_254_740_993L;
        FgCloudRevision.Selection original=new FgCloudRevision.Selection("/library/sample.mp4",id,10,1_800_000_000_000L);
        JSONObject details=new JSONObject().put("path",original.path).put("fs_id",Long.toString(id))
            .put("server_mtime",1_800_000_000L).put("isdir",0).put("size",10);
        original.requireDetails(details);
        assertThrows(java.io.IOException.class,()->original.requireDetails(details.put("fs_id",Long.toString(id-1))));
    }
}
