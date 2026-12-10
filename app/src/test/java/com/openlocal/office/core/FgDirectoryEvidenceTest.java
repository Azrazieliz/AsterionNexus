package com.openlocal.office.core;

import java.io.IOException;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class FgDirectoryEvidenceTest {
    private JSONObject row(String path,int dir,long id)throws Exception{
        return new JSONObject().put("path",path).put("isdir",dir).put("fs_id",id);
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
