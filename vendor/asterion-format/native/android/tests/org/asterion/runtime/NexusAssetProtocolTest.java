package org.asterion.runtime;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;

/** Future Android parser counterexamples. These source fixtures use synthetic
 * identifiers, contain no acquired media, and have not been executed during
 * implementation. Real Binder/signer/grant behavior remains a device gate. */
public final class NexusAssetProtocolTest extends AndroidTestCase {
    private static final String ID="11111111-1111-4111-8111-111111111111";
    private static final String SHA="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private final NexusAssetReceiver.Caller caller=new NexusAssetReceiver.Caller("org.asterion.fixture.nexus",SHA);
    private JSONObject action(long now) throws Exception {
        return new JSONObject().put("contract_version","asterion.asset-action.v1").put("request_id",ID)
            .put("caller",caller.packageName+":"+caller.signer).put("target_capability","asset.import.native")
            .put("owner_approval_scope",ID).put("expires_at",Instant.ofEpochMilli(now+600000).toString()).put("idempotency_key",ID).put("trace_id",ID)
            .put("parameters",new JSONObject().put("byte_length",17)).put("asset_refs",new JSONArray().put(new JSONObject()
                .put("nexus_id",SHA).put("content_sha256",SHA).put("source_kind","NEXUS").put("media_kind","image/png")
                .put("location_ref","content://"+caller.packageName+".library/grant/"+ID)));
    }
    private void rejected(JSONObject action,long now) throws Exception {
        try{NexusAssetReceiver.Request.parse(action.toString(),caller,"asset.import.native",ID,now,true);fail("Changed authority or extent was admitted");}
        catch(java.io.IOException expected){assertTrue(expected.getMessage().startsWith("E_"));}
    }
    public void testExactSelectedOriginalAndCanonicalIdempotence() throws Exception {
        long now=1700000000000L;JSONObject original=action(now);
        NexusAssetReceiver.Request request=NexusAssetReceiver.Request.parse(original.toString(),caller,"asset.import.native",ID,now,true);
        assertEquals(17,request.bytes);assertEquals(SHA,request.sha256);assertEquals(ID,request.id);
        assertEquals(request.payload,NexusAssetReceiver.canonical(original));
        JSONObject reordered=new JSONObject();java.util.List<String> keys=new java.util.ArrayList<>();for(java.util.Iterator<String> it=original.keys();it.hasNext();)keys.add(it.next());
        java.util.Collections.reverse(keys);for(String key:keys)reordered.put(key,original.get(key));
        assertEquals(NexusAssetReceiver.digest(request.payload),NexusAssetReceiver.digest(NexusAssetReceiver.canonical(reordered)));
    }
    public void testApprovalCallerGrantAndExpiryAreIndependentBindings() throws Exception {
        long now=1700000000000L;
        rejected(action(now).put("owner_approval_scope","another-scope"),now);
        rejected(action(now).put("caller","org.other.app:"+SHA),now);
        rejected(action(now).put("idempotency_key","another-id"),now);
        rejected(action(now).put("expires_at",Instant.ofEpochMilli(now).toString()),now);
        JSONObject uri=action(now);uri.getJSONArray("asset_refs").getJSONObject(0).put("location_ref","content://"+caller.packageName+".library/original/"+SHA);rejected(uri,now);
        JSONObject assets=action(now);assets.getJSONArray("asset_refs").put(assets.getJSONArray("asset_refs").getJSONObject(0));rejected(assets,now);
    }
    public void testNoInjectedConstructionOrFractionalExtent() throws Exception {
        long now=1700000000000L;rejected(action(now).put("construction",new JSONObject().put("edit",true)),now);
        JSONObject fractional=action(now);fractional.getJSONObject("parameters").put("byte_length",17.5);rejected(fractional,now);
        JSONObject text=action(now);text.getJSONObject("parameters").put("byte_length","17");rejected(text,now);
        JSONObject zero=action(now);zero.getJSONObject("parameters").put("byte_length",0);rejected(zero,now);
    }
    public void testExpiredRequestsAreOnlyReadableForOutcomeRecovery() throws Exception {
        long now=1700000000000L;JSONObject expired=action(now);
        rejected(expired,now+700000);
        NexusAssetReceiver.Request recovery=NexusAssetReceiver.Request.parse(expired.toString(),caller,"asset.import.native",ID,now+700000,false);
        assertEquals(now+600000,recovery.expiresAt);
        // Recovery preserves the old action exactly; it does not extend its
        // grant or permit the worker to reacquire the source.
        assertEquals(NexusAssetReceiver.canonical(expired),recovery.payload);
    }
}
