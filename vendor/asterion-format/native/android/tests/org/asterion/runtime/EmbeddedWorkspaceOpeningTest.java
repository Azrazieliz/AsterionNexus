package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.io.IOException;
import org.json.JSONObject;

/** Future Android source fixtures; no Nexus provider or execution required. */
public final class EmbeddedWorkspaceOpeningTest extends AndroidTestCase {
    public void testWasmConfirmationDoesNotImplyNativeComputeOrPersistToOptions()throws Exception{
        JSONObject options=new JSONObject().put("wasm",true).put("edit",true);
        JSONObject admitted=DocumentWorkspaceActivity.checkedWorkspaceOpening(options,true,false);
        assertFalse(admitted.has("wasm"));
        assertTrue(options.getBoolean("wasm"));
        assertTrue(admitted.getBoolean("edit"));
        assertFalse(admitted.has("compute"));
    }

    public void testSelectedUriRemainsReadOnlyAndCreateIsNotTakenFromHostOptions()throws Exception{
        try{
            DocumentWorkspaceActivity.checkedWorkspaceOpening(new JSONObject().put("edit",true),false,false);
            fail("URI options allowed editing");
        }catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_PERMISSION:"));}
        try{
            DocumentWorkspaceActivity.checkedWorkspaceOpening(new JSONObject().put("create",new JSONObject()),true,false);
            fail("Open options allowed creation");
        }catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_PERMISSION:"));}
        JSONObject allowed=DocumentWorkspaceActivity.checkedWorkspaceOpening(new JSONObject().put("compute",true),false,false);
        assertTrue(allowed.getBoolean("compute"));
        assertFalse(allowed.has("edit"));
    }
}
