package org.asterion.runtime;

import android.test.AndroidTestCase;
import org.json.JSONObject;

/** Retained source-specific cursor rules; no provider/network invocation. */
public final class MixedResearchDiscoveryTest extends AndroidTestCase {
    private static final String QUERY="one-pinned-query";
    private static JSONObject nexus(int index,long ordinal)throws Exception{
        return new JSONObject().put("queryDigest",QUERY).put("snapshotIndex",index).put("ordinal",ordinal);
    }
    private static JSONObject web(int index,long offset)throws Exception{
        return new JSONObject().put("queryDigest",QUERY).put("transport","web").put("webProviderIndex",index)
            .put("webContinue",new JSONObject().put("gsroffset",offset));
    }
    public void testLargeLocalFrontierDoesNotDelayWebAndEachSideResumesExactly()throws Exception{
        NexusResearch.MixedDiscovery a=NexusResearch.MixedDiscovery.open(QUERY,nexus(8,900));
        assertEquals("web",a.active);assertEquals(900,a.nexus.getLong("ordinal"));
        NexusResearch.MixedDiscovery b=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject((String)a.advance(web(1,43))));
        assertEquals("nexus",b.active);assertEquals(900,b.nexus.getLong("ordinal"));assertEquals(43,b.web.getJSONObject("webContinue").getLong("gsroffset"));
        NexusResearch.MixedDiscovery c=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject((String)b.advance(nexus(8,964))));
        assertEquals("web",c.active);assertEquals(964,c.nexus.getLong("ordinal"));
        NexusResearch.MixedDiscovery d=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject((String)c.advance(null)));
        assertEquals("nexus",d.active);assertNull(d.web);
        NexusResearch.MixedDiscovery e=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject((String)d.advance(nexus(8,1028))));
        assertEquals("nexus",e.active);assertNull(e.web);
        assertSame(JSONObject.NULL,e.advance(null));
    }
    public void testUnavailableSelectedSideDoesNotLoseItsUnadvancedFrontier()throws Exception{
        NexusResearch.MixedDiscovery start=NexusResearch.MixedDiscovery.open(QUERY,nexus(8,900));
        NexusResearch.MixedDiscovery fallback=start.peer();assertEquals("nexus",fallback.active);
        NexusResearch.MixedDiscovery retry=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject((String)fallback.advance(nexus(8,964))));
        assertEquals("web",retry.active);assertFalse(retry.web.has("webContinue"));
        assertEquals(0,retry.web.getInt("webProviderIndex"));assertEquals(964,retry.nexus.getLong("ordinal"));
        NexusResearch.MixedDiscovery afterWeb=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject((String)retry.advance(null)));
        assertNull(afterWeb.peer());
    }
    public void testPeerPageUsesNativeReceiptKeysAndPreservesFailedCursor()throws Exception{
        NexusResearch.MixedDiscovery start=NexusResearch.MixedDiscovery.open(QUERY,nexus(8,900));
        JSONObject page=NexusResearch.discoverAuthorizedPage(start,side->{
            if("web".equals(side.active))throw new java.net.SocketTimeoutException();
            return new JSONObject().put("status","ok").put("hits",new org.json.JSONArray().put("real-peer-hit"))
                .put("expires",123).put("continuation",side.advance(nexus(8,964)));
        });
        assertEquals(5,page.length());assertEquals("ok",page.getString("status"));assertEquals(123,page.getLong("expires"));
        assertEquals("real-peer-hit",page.getJSONArray("hits").getString(0));
        assertEquals("deferred-discovery:web",page.getString("reason"));
        NexusResearch.MixedDiscovery retry=NexusResearch.MixedDiscovery.open(QUERY,new JSONObject(page.getString("continuation")));
        assertEquals("web",retry.active);assertEquals(964,retry.nexus.getLong("ordinal"));
        assertEquals(NexusCorpusClient.canonicalJson(start.web),NexusCorpusClient.canonicalJson(retry.web));
        for(String error:new String[]{"E_INTEGRITY: original changed","E_SCOPE: wrong cursor","E_CANCELLED: paused"}){
            java.io.IOException denied=new java.io.IOException(error);int[] calls={0};
            try{NexusResearch.discoverAuthorizedPage(start,side->{calls[0]++;throw denied;});fail(error);}
            catch(java.io.IOException actual){assertSame(denied,actual);}
            assertEquals(1,calls[0]);
        }
    }
    public void testCursorCannotRetargetOrRepeatOneSource()throws Exception{
        NexusResearch.MixedDiscovery start=NexusResearch.MixedDiscovery.open(QUERY,null);
        try{start.advance(nexus(0,1));fail("Web slice accepted a local continuation");}
        catch(java.io.IOException expected){}
        try{start.advance(start.web);fail("Selected side repeated its cursor");}
        catch(java.io.IOException expected){}
        JSONObject wrong=web(1,1).put("queryDigest","other-query");
        try{start.advance(wrong);fail("Other query was accepted");}
        catch(java.io.IOException expected){}
        JSONObject done=new JSONObject((String)start.advance(null)).put("next","web");
        try{NexusResearch.MixedDiscovery.open(QUERY,done);fail("Exhausted side restarted");}
        catch(java.io.IOException expected){}
    }
}
