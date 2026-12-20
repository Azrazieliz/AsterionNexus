package com.openlocal.office.core;

import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class FgSafPackageSelectionTest {
    private static final String PATH="/Knowledge/selected.asterion";
    private static final String CLOCK="1797751060";
    private static final String MD5="0123456789abcdef0123456789abcdef";
    private static final String ID="9007199254740993";
    private static final String OWNER="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String OTHER="bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

    private JSONObject row()throws org.json.JSONException{
        return new JSONObject().put("path",PATH).put("isdir",0).put("size","2048").put("fs_id",ID)
            .put("server_mtime",CLOCK).put("md5",MD5.toUpperCase(java.util.Locale.ROOT));
    }

    @Test public void copiedIdPreservesLosslessObjectClockSizeAndChecksum()throws Exception{
        String encoded=FgSafPackageSelection.listedExtent(PATH,"Selected.ASTERION",2048,row());
        assertEquals("2048~"+ID+"~1797751060000~"+MD5,encoded);
        FgCloudRevision.Selection pin=FgSafPackageSelection.openRevision(PATH,encoded);
        assertEquals(9_007_199_254_740_993L,pin.objectId);
        assertEquals(2048,FgSafPackageSelection.length(encoded,true));
        assertEquals(MD5,pin.md5);
        pin.requireDetails(row());
        for(JSONObject changed:new JSONObject[]{row().put("fs_id","9007199254740992"),
            row().put("path","/Other/selected.asterion"),row().put("server_mtime","1797751061"),
            row().put("size",2049),row().put("md5","1123456789abcdef0123456789abcdef"),row().put("md5",JSONObject.NULL)})
            assertThrows(IOException.class,()->pin.requireDetails(changed));
    }

    @Test public void missingOrMalformedEvidenceIsStillVisibleButCannotOpen()throws Exception{
        for(JSONObject changed:new JSONObject[]{row().put("fs_id",JSONObject.NULL),row().put("fs_id","9223372036854775808"),
            row().put("server_mtime",0),row().put("server_mtime","9223372036854775807"),row().put("size",JSONObject.NULL),
            row().put("md5","unsupported checksum"),row().put("path","/Other/selected.asterion")}){
            String unsafelyUnversioned=FgSafPackageSelection.listedExtent(PATH,"selected.asterion",2048,changed);
            assertEquals(2048,FgSafPackageSelection.length(unsafelyUnversioned,true));
            assertThrows(IOException.class,()->FgSafPackageSelection.openRevision(PATH,unsafelyUnversioned));
            assertThrows(IllegalArgumentException.class,()->FgSafPackageSelection.length(unsafelyUnversioned,false));
        }
        String optional=FgSafPackageSelection.listedExtent(PATH,"selected.asterion",2048,row().put("md5",JSONObject.NULL));
        FgCloudRevision.Selection noChecksum=FgSafPackageSelection.openRevision(PATH,optional);
        assertEquals(9_007_199_254_740_993L,noChecksum.objectId);
        assertNull(noChecksum.md5);
        noChecksum.requireDetails(row().put("md5",JSONObject.NULL));
    }

    @Test public void accountFenceKeepsTheSameBundleOutOfAnotherTree()throws Exception{
        String extent=FgSafPackageSelection.listedExtent(PATH,"selected.asterion",2048,row());
        String leaf="dGVzdA."+extent;
        assertTrue(FgTeraboxDocumentsProvider.sameDocumentAccount("tb3:"+OWNER+":Lw.-1","tb3:"+OWNER+":"+leaf));
        assertFalse(FgTeraboxDocumentsProvider.sameDocumentAccount("tb3:"+OTHER+":Lw.-1","tb3:"+OWNER+":"+leaf));
        assertFalse(FgTeraboxDocumentsProvider.sameDocumentAccount("tb:/","tb3:"+OWNER+":"+leaf));
    }

    @Test public void nonpackageAndHistoricalBrowsingRetainTheOrdinaryFormat()throws Exception{
        String plain=FgSafPackageSelection.listedExtent("/notes.txt","notes.txt",2048,row());
        assertEquals("2048",plain);
        assertEquals(2048,FgSafPackageSelection.length(plain,false));
        assertEquals(-1,FgSafPackageSelection.length("-1",true));
        assertNull(FgSafPackageSelection.openRevision(PATH,"2048"));
        assertTrue(FgTeraboxDocumentsProvider.sameDocumentAccount("tb:/","tb2:dGVzdA.2048"));
    }
}
