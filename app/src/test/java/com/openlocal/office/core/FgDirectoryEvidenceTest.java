package com.openlocal.office.core;

import java.io.IOException;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class FgDirectoryEvidenceTest {
    @Test public void exactIdsSurviveIndexAndDirectoryReadbackWithoutFloatingPointCoercion()throws Exception{
        long id=9_007_199_254_740_993L;
        JSONObject row=row("/picture",0,id).put("size","1024").put("server_mtime",1700000000L);
        FgCloudRevision.Selection expected=new FgCloudRevision.Selection("/picture",id,1024,1700000000000L);
        expected.requireDetails(row);
        assertEquals(id,FgCloudRevision.number(row.put("fs_id",Long.toString(id)),"fs_id",-1));
        expected.requireDetails(row);
        row.put("fs_id",Long.toString(id-1));
        assertThrows(IOException.class,()->expected.requireDetails(row));
        assertEquals(Long.MAX_VALUE,FgCloudRevision.number(row.put("fs_id",Long.toString(Long.MAX_VALUE)),"fs_id",-1));
        for(Object invalid:new Object[]{"9223372036854775808",1.0,1.5,"1.0","1e9","+3"," 5","", -1L,JSONObject.NULL}){
            assertEquals(-1L,FgCloudRevision.number(row.put("fs_id",invalid),"fs_id",-1));
            assertThrows(IOException.class,()->expected.requireDetails(row));
        }
    }

    private JSONObject row(String path,int dir,long id)throws Exception{
        return new JSONObject().put("path",path).put("isdir",dir).put("fs_id",id);
    }

    @Test public void selectedFileNeverUsesAnAmbiguousOrFailedObservation()throws Exception{
        String path="/Série/Été.txt";
        JSONObject target=row(path,0,9_007_199_254_740_993L);
        JSONObject reply=new JSONObject().put("errno",0).put("info",new JSONArray().put(target));
        assertSame(target,FgDirectoryEvidence.selectedFileRow(reply,path));
        assertThrows(IOException.class,()->FgDirectoryEvidence.selectedFileRow(reply,"/Série/été.txt"));
        reply.getJSONArray("info").put(target);
        assertThrows(IOException.class,()->FgDirectoryEvidence.selectedFileRow(reply,path));
        reply.put("info",new JSONArray());
        assertThrows(IOException.class,()->FgDirectoryEvidence.selectedFileRow(reply,path));
        reply.put("info",new JSONArray().put(target));
        for(Object bad:new Object[]{JSONObject.NULL,-9,"bad",false,0.5}){
            target.put("errno",bad);
            assertThrows(IOException.class,()->FgDirectoryEvidence.selectedFileRow(reply,path));
        }
        target.put("errno","0").put("isdir",1);
        assertThrows(IOException.class,()->FgDirectoryEvidence.selectedFileRow(reply,path));
        target.put("isdir","0");
        assertSame(target,FgDirectoryEvidence.selectedFileRow(reply,path));
        reply.remove("errno");
        assertThrows(IOException.class,()->FgDirectoryEvidence.selectedFileRow(reply,path));
    }

    @Test public void metadataRequiresOneExactSuccessfulRow()throws Exception{
        JSONObject target=row("/Art/Artworks",1,17);
        assertSame(target,FgDirectoryEvidence.exactMetadataRow(new JSONArray().put(target),"/Art/Artworks"));
        assertNull(FgDirectoryEvidence.exactMetadataRow(new JSONArray().put(target).put(row("/Art/Artworks",0,18)),"/Art/Artworks"));
        assertNull(FgDirectoryEvidence.exactMetadataRow(new JSONArray().put(row("/Art/Other",1,17)),"/Art/Artworks"));
        assertNull(FgDirectoryEvidence.exactMetadataRow(new JSONArray().put(row("/Art/Artworks",1,17).put("errno",7)),"/Art/Artworks"));
        assertNull(FgDirectoryEvidence.exactMetadataRow(new JSONArray(),"/Art/Artworks"));
    }

    @Test public void entirePageValidatedBeforeMatch()throws Exception{
        JSONObject target=row("/Art/Artworks",1,17);
        assertSame(target,FgDirectoryEvidence.checkedChildPage(new JSONArray().put(target).put(row("/Art/Other",0,18)),"/Art","/Art/Artworks",new HashSet<>()));
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedChildPage(new JSONArray().put(target).put(row("/Art/Artworks",0,18)),"/Art","/Art/Artworks",new HashSet<>()));
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedChildPage(new JSONArray().put(target).put(row("/Other/Foreign",1,19)),"/Art","/Art/Artworks",new HashSet<>()));
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedChildPage(new JSONArray().put(target).put(row("/Art/Other/Nested",1,19)),"/Art","/Art/Artworks",new HashSet<>()));
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedChildPage(new JSONArray().put(target).put(JSONObject.NULL),"/Art","/Art/Artworks",new HashSet<>()));
    }

    @Test public void pageContinuationRejectsDuplicatesAndRetainsAbsenceSemantics()throws Exception{
        HashSet<String> seen=new HashSet<>();
        assertNull(FgDirectoryEvidence.checkedChildPage(new JSONArray().put(row("/Books",1,8)),"/","/Art",seen));
        assertThrows(IOException.class,()->FgDirectoryEvidence.checkedChildPage(new JSONArray().put(row("/Art",1,9)).put(row("/Books",1,8)),"/","/Art",seen));
        assertNull(FgDirectoryEvidence.checkedChildPage(new JSONArray(),"/","/Art",new HashSet<>()));
    }
}
