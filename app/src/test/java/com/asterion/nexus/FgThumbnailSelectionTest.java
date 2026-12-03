package com.asterion.nexus;
import com.openlocal.office.core.FgTeraboxClient;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
public class FgThumbnailSelectionTest {
    @Test public void choosesNonemptyActualVariant()throws Exception{
        JSONObject values=new JSONObject().put("url3","").put("url2","https://fixture.invalid/middle").put("url1","https://fixture.invalid/small");
        assertEquals("https://fixture.invalid/middle",FgTeraboxClient.bestThumbnail(values));
        values.put("url3","http://fixture.invalid/unsafe");
        assertEquals("https://fixture.invalid/middle",FgTeraboxClient.bestThumbnail(values));
        assertEquals("",FgTeraboxClient.bestThumbnail(new JSONObject()));
    }
}
