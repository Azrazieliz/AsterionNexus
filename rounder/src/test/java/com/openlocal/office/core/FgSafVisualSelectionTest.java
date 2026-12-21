package com.openlocal.office.core;

import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class FgSafVisualSelectionTest {
    private JSONObject row() throws Exception {
        return new JSONObject().put("size",2048L).put("isdir",0).put("fs_id","9007199254740993")
            .put("server_mtime","1797751060").put("md5","0123456789abcdef0123456789abcdef");
    }

    @Test public void selectedStudyImageCarriesTheActualScopedListingRevision() throws Exception {
        String image="/Library/Scene.PNG";
        JSONObject details=row().put("path",image);
        String extent=FgSafPackageSelection.listedExtent(image,"Scene.PNG",2048,details);
        FgCloudRevision.Selection selected=FgSafPackageSelection.openRevision(image,extent);
        assertNotNull(selected);
        selected.requireDetails(details);
        try {
            selected.requireDetails(row().put("path",image).put("fs_id",31337));
            fail("same path and extent cannot substitute another image");
        } catch (IOException expected) {}
    }

    @Test public void missingStudyWitnessDoesNotInventACloudRevision() throws Exception {
        String image="/Library/missing.jpg";
        JSONObject details=row().put("path",image).put("server_mtime",0);
        String extent=FgSafPackageSelection.listedExtent(image,"missing.jpg",2048,details);
        assertEquals("2048",extent);
        assertNull(FgSafPackageSelection.openRevision(image,extent));
    }
}
