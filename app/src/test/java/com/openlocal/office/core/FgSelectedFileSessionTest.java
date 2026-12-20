package com.openlocal.office.core;

import static org.junit.Assert.*;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class FgSelectedFileSessionTest {
    private static final String ORIGINAL="/library/movie.mp4";

    private static JSONObject row(String path,String marker)throws JSONException{
        return new JSONObject().put("path",path).put("isdir",0).put("returned",marker);
    }
    private static JSONObject metadata(JSONObject file)throws JSONException{
        return new JSONObject().put("errno",0).put("info",new JSONArray().put(file));
    }

    @Test public void delayedExpiryAfterSameAccountRenewalReadsExactOriginalOnceMore()throws Exception{
        AtomicReference<String> session=new AtomicReference<>("prior");
        List<String> requests=new ArrayList<>();
        JSONObject latest=row(ORIGINAL,"fresh exact reply");
        JSONObject result=FgDirectoryEvidence.currentSelectedFile(ORIGINAL,session::get,credential->{
            requests.add(credential);
            if(credential.equals("prior")){
                session.set("renewed");
                throw new FgTeraboxClient.MetadataFailure("file metadata",-6);
            }
            return metadata(latest);
        });
        assertSame(latest,result);
        assertEquals(List.of("prior","renewed"),requests);
    }

    @Test public void evenSuccessfulStaleReplyCannotStandForAnotherPath()throws Exception{
        AtomicReference<String> session=new AtomicReference<>("prior");
        List<String> requests=new ArrayList<>();
        IOException denied=assertThrows(IOException.class,()->FgDirectoryEvidence.currentSelectedFile(
            ORIGINAL,session::get,credential->{
                requests.add(credential);
                if(credential.equals("prior")){
                    session.set("renewed");
                    return metadata(row(ORIGINAL,"stale reply"));
                }
                return metadata(row("/library/copy.mp4","different original"));
            }));
        assertEquals("Selected file metadata is missing or ambiguous",denied.getMessage());
        assertEquals(List.of("prior","renewed"),requests);
    }

    @Test public void renewedPathDoesNotReplaceTheSelectedObjectRevision()throws Exception{
        AtomicReference<String> session=new AtomicReference<>("prior");
        long seconds=1_800_000_000L;
        FgCloudRevision.Selection selected=new FgCloudRevision.Selection(ORIGINAL,41,12,
            FgCloudRevision.fromProviderSeconds(seconds));
        JSONObject actual=FgDirectoryEvidence.currentSelectedFile(ORIGINAL,session::get,credential->{
            if(credential.equals("prior")){
                session.set("renewed");
                throw new FgTeraboxClient.MetadataFailure("file metadata",-6);
            }
            return metadata(row(ORIGINAL,"replacement").put("fs_id",42).put("size",12).put("server_mtime",seconds));
        });
        assertThrows(IOException.class,()->selected.requireDetails(actual));
    }

    @Test public void currentExpiryAndProviderRateLimitDoNotRetry()throws Exception{
        List<String> requests=new ArrayList<>();
        for(IOException problem:List.of(new FgTeraboxClient.MetadataFailure("file metadata",-6),
                new FgProviderRateGate.RateLimitedException(10))){
            assertSame(problem,assertThrows(IOException.class,()->FgDirectoryEvidence.currentSelectedFile(
                ORIGINAL,()->"current",credential->{requests.add(credential);throw problem;})));
        }
        assertEquals(List.of("current","current"),requests);
    }

    @Test public void lostScopeOrCancellationCannotReturnAnOldSuccess()throws Exception{
        for(IOException problem:List.of(new IOException("Account disconnected"),new InterruptedIOException())){
            List<String> requests=new ArrayList<>();
            assertSame(problem,assertThrows(IOException.class,()->FgDirectoryEvidence.currentSelectedFile(
                ORIGINAL,()->{
                    if(!requests.isEmpty())throw problem;
                    return "prior";
                },credential->{
                    requests.add(credential);
                    return metadata(row(ORIGINAL,"stale result"));
                })));
            assertEquals(List.of("prior"),requests);
        }
    }

    @Test public void aSecondRenewalDoesNotTurnAReadIntoAnUnboundedLoop()throws Exception{
        AtomicReference<String> session=new AtomicReference<>("first");
        List<String> requests=new ArrayList<>();
        assertThrows(IOException.class,()->FgDirectoryEvidence.currentSelectedFile(ORIGINAL,session::get,credential->{
            requests.add(credential);
            session.set(credential.equals("first")?"second":"third");
            return metadata(row(ORIGINAL,"superseded"));
        }));
        assertEquals(List.of("first","second"),requests);
    }
}
