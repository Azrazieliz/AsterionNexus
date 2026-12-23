package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.io.IOException;
import java.util.Arrays;
import org.json.JSONObject;

public final class NexusObservedCloudBindingTest extends AndroidTestCase {
    private static final String INVENTORY="12345678-4321-1234-5432-987654321012";
    private static final String REVISION="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String BYTES="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    private JSONObject asset(String id)throws Exception{
        return new JSONObject().put("assetId",id).put("originalSha256",BYTES)
            .put("assetRevision","same-asset").put("metadataRevision","same-metadata")
            .put("metadata",new JSONObject().put("sourceKind","terabox"));
    }
    private JSONObject reconciliation(JSONObject asset,Object clock)throws Exception{
        String id=asset.getString("assetId");
        return new JSONObject().put("verifiedAsset",asset).put("observed",new JSONObject().put("assetId",id)
            .put("sourceRevision",REVISION).put("modified",clock))
            .put("verification",new JSONObject().put("assetId",id).put("sourceRevision",REVISION)
                .put("originalSha256",BYTES).put("state","READY"));
    }
    public void testPagedSourceKeepsItsOwnWitnessAfterReopen()throws Exception{
        // Native opening binds per immutable ordinal, not per lesson size.
        for(int ordinal=0;ordinal<21;ordinal++){
            JSONObject asset=asset("exact-"+ordinal);
            JSONObject retained=reconciliation(asset,1_798_000_000L+ordinal);
            if(ordinal>=16)retained=new JSONObject(retained.toString());
            JSONObject witness=NexusAcquisition.observedCloudBinding(INVENTORY,asset,retained);
            assertEquals(INVENTORY,witness.getString("inventoryId"));
            assertEquals(REVISION,witness.getString("sourceRevision"));
        }
    }
    public void testMissingClockMismatchedMetadataOrUnverifiedObservationFails()throws Exception{
        JSONObject a=asset("exact");
        rejected(a,reconciliation(a,JSONObject.NULL));
        rejected(a,reconciliation(a,"1798000000"));
        rejected(a,reconciliation(a,0L));
        rejected(a,reconciliation(a,1_798_000_000L).put("verifiedAsset",asset("other").put("metadataRevision","changed")));
        JSONObject pending=reconciliation(a,1_798_000_000L);
        pending.getJSONObject("verification").put("state","PENDING");
        rejected(a,pending);
    }
    private void rejected(JSONObject asset,JSONObject retained)throws Exception{
        try{NexusAcquisition.observedCloudBinding(INVENTORY,asset,retained);fail("Unexpected unverified observed opening");}
        catch(IOException expected){}
    }
    public void testOriginalResponseMustBindTheWitnessInTheDescriptor()throws Exception{
        JSONObject binding=NexusAcquisition.observedCloudBinding(INVENTORY,asset("exact"),reconciliation(asset("exact"),1_798_000_000L));
        JSONObject reply=new JSONObject().put("observedSource",binding);
        NexusCorpusClient.requireObservedOriginalGrant(reply,binding,
            Arrays.asList("original","snapshot","17","library_read","expiry",INVENTORY,REVISION,"token"));
        for(String[] path:new String[][]{
            {"original","snapshot","17","library_read","expiry","token"},
            {"original","snapshot","17","library_read","expiry",INVENTORY,"different","token"},
            {"original","snapshot","17","research","expiry",INVENTORY,REVISION,"token"}
        }){
            try{NexusCorpusClient.requireObservedOriginalGrant(reply,binding,Arrays.asList(path));fail("Unexpected weaker descriptor grant");}
            catch(IOException expected){}
        }
    }
}
