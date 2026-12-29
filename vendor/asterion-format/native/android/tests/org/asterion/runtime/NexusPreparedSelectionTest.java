package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.io.IOException;
import org.json.JSONObject;

/** Future receipt reconciliation fixtures; no real corpus or provider. */
public final class NexusPreparedSelectionTest extends AndroidTestCase {
    private JSONObject frontier()throws Exception{
        String sha="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        return new JSONObject().put("protocol","asterion.embedded-selection-frontier/1").put("complete",true)
            .put("intelligenceExecuted",false).put("stage","selection-admitted").put("snapshotId","snapshot")
            .put("inventory",new JSONObject().put("inventoryId","inventory").put("compatibleOriginalsVerified",true)
                .put("nextOrdinal",10).put("counts",new JSONObject().put("verified",3)))
            .put("admission",new JSONObject().put("inventoryId","inventory").put("snapshotId","snapshot").put("revision","revision")
                .put("count",3).put("nextObserved",10).put("digest",sha).put("complete",true).put("claimsCanonicalTruth",false));
    }
    public void testPhasePlanStagingDoesNotTouchUnselectedBanks()throws Exception{
        JSONObject bindings=new JSONObject().put("audio","audio-snapshot").put("stills","stills-snapshot")
            .put("unavailable","unselected-snapshot");
        org.json.JSONArray selected=new org.json.JSONArray().put("stills").put("audio");
        assertEquals(java.util.Arrays.asList("audio","stills"),NexusAcquisition.selectPhaseIndexes(selected,bindings));
        assertTrue(NexusAcquisition.selectPhaseIndexes(new org.json.JSONArray(),bindings).isEmpty());
        for(org.json.JSONArray invalid:new org.json.JSONArray[]{
            new org.json.JSONArray().put("audio").put("audio"),
            new org.json.JSONArray().put("unbound"),
            new org.json.JSONArray().put(7)}){
            try{NexusAcquisition.selectPhaseIndexes(invalid,bindings);fail("Unknown or duplicate phase bank accepted");}
            catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_AUTHORITY:"));}
        }
    }
    public void testReadySelectionMustStillNameTheDurableSnapshotAndSubset()throws Exception{
        JSONObject frontier=frontier(),binding=NexusAcquisition.preparedBinding(frontier),admission=frontier.getJSONObject("admission");
        NexusAcquisition.requirePreparedSelection(binding,admission);
        admission.put("count",4);
        try{NexusAcquisition.requirePreparedSelection(binding,admission);fail("Changed selected population accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_STALE:"));}
    }
    public void testPendingOrRetargetedFrontierCannotBecomeNativeOpening()throws Exception{
        JSONObject pending=frontier().put("stage","selection-admission");
        try{NexusAcquisition.preparedBinding(pending);fail("Pending frontier accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_PENDING:"));}
        JSONObject another=frontier().put("snapshotId","another-snapshot");
        try{NexusAcquisition.preparedBinding(another);fail("Retargeted frontier accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_INTEGRITY:"));}
    }
    public void testVerifiedProviderQueryMustBindTheExactInventoryCollection()throws Exception{
        JSONObject observed=new JSONObject().put("collectionId","collection-A");
        JSONObject query=new JSONObject().put("collectionId","collection-A").put("verifiedOnly",true)
            .put("snapshotRequestId","321b90c7-6aa6-4d00-930d-d3d2c2d7b75a").put("mime","image/*");
        JSONObject pin=new JSONObject().put("queryDigest",NexusCorpusClient.sha256(query))
            .put("purposes",new org.json.JSONArray().put("library_read"));
        NexusCorpusStore.validateObservedQuery(observed,pin,query);
        JSONObject other=new JSONObject(observed.toString()).put("collectionId","collection-B");
        try{NexusCorpusStore.validateObservedQuery(other,pin,query);fail("Overlapping second collection accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_SCOPE:"));}
        JSONObject weakened=new JSONObject(query.toString()).put("verifiedOnly",false);
        pin.put("queryDigest",NexusCorpusClient.sha256(weakened));
        try{NexusCorpusStore.validateObservedQuery(observed,pin,weakened);fail("Unverified snapshot admitted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_SCOPE:"));}
    }
    public void testOwnerRatingZeroIsNotAnUnverifiedOrSubstitutedRating()throws Exception{
        String digest="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        JSONObject asset=new JSONObject().put("assetId","asset").put("sourceRevision","source-a")
            .put("originalSha256",digest).put("ratingStatus","owner-rated").put("ratingScale","asterion.personal-rating.signed/1").put("effectiveOwnerRating",0)
            .put("ratings",new org.json.JSONArray().put(new JSONObject().put("score",0).put("kind","owner").put("ratingScale","asterion.personal-rating.signed/1")));
        asset.put("metadataRevision",NexusCorpusClient.sha256(asset));
        NexusCorpusClient.validateOwnerMetadata(asset,"asset","source-a",false);
        try{NexusCorpusClient.validateOwnerMetadata(asset,"asset","source-b",false);fail("Metadata retargeted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_STALE:"));}
        asset.put("effectiveOwnerRating",1);
        try{NexusCorpusClient.validateOwnerMetadata(asset,"asset","source-a",false);fail("Metadata revision did not bind rating");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_INTEGRITY:"));}
        asset.remove("metadataRevision");asset.put("metadataRevision",NexusCorpusClient.sha256(asset));
        try{NexusCorpusClient.validateOwnerMetadata(asset,"asset","source-a",false);fail("Unwitnessed rating accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_EVIDENCE:"));}
    }
    public void testPreparedOpeningRenewsOnlyItsExistingNearExpiryReadLease()throws Exception{
        JSONObject pin=new JSONObject().put("expiresAtEpochMs",60001);
        assertFalse(NexusAcquisition.needsReadLeaseRenewal(pin,30000));
        assertTrue(NexusAcquisition.needsReadLeaseRenewal(pin,30001));
        assertTrue(NexusAcquisition.needsReadLeaseRenewal(pin,70000));
        assertTrue(NexusAcquisition.needsReadLeaseRenewal(pin,Long.MAX_VALUE));
    }
    private JSONObject registeredObservation()throws Exception{
        String id="registry-location:42",sha="a".repeat(64),collection="collection-A";
        String revision=NexusCorpusClient.sha256Text(id+":"+sha+":4096:");
        return new JSONObject().put("assetId",id).put("sourceRevision",revision).put("assetRevision",revision)
            .put("collectionId",collection).put("providerIdentity","42").put("originalSha256",sha)
            .put("originalBytes",4096).put("mime","image/png").put("sourceKind","pixiv")
            .put("relativePath",JSONObject.NULL).put("modified",JSONObject.NULL).put("providerMd5",JSONObject.NULL)
            .put("digestEvidence","retained-registry-byte-proof").put("verificationStatus","not-verified-by-this-inventory")
            .put("donorKindStatus","captured-with-inventory").put("sourceGroups",new org.json.JSONArray().put(
                new JSONObject().put("collectionId",collection).put("kind","registry-all").put("sourceIdentity",id)));
    }
    public void testRegisteredHistoricalShaAdmitsDiscoveryButNotFreshVerification()throws Exception{
        JSONObject observed=registeredObservation();
        assertTrue(NexusCorpusClient.validateObservedInventoryAsset(observed,"collection-A"));
        assertTrue(NexusCorpusStore.hasStableVerificationPin(observed));
        JSONObject receipt=new JSONObject().put("assetId",observed.getString("assetId"))
            .put("sourceRevision",observed.getString("sourceRevision")).put("originalSha256",observed.getString("originalSha256")).put("state","READY");
        JSONObject actual=new JSONObject().put("assetId",observed.getString("assetId")).put("assetRevision",observed.getString("assetRevision"))
            .put("originalSha256",observed.getString("originalSha256")).put("originalBytes",4096).put("mime","image/png")
            .put("sourceGroups",observed.getJSONArray("sourceGroups"))
            .put("metadata",new JSONObject().put("sourceKind","pixiv").put("locationIdentity","42"));
        NexusCorpusStore.requireExactObservedPromotion("collection-A",observed.getString("assetId"),observed,receipt,actual);
        receipt.put("state","PENDING");
        try{NexusCorpusStore.requireExactObservedPromotion("collection-A",observed.getString("assetId"),observed,receipt,actual);fail("Historical SHA substituted for READY verification");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_STALE:"));}
        receipt.put("state","READY");actual.getJSONObject("metadata").put("sourceKind","x");
        try{NexusCorpusStore.requireExactObservedPromotion("collection-A",observed.getString("assetId"),observed,receipt,actual);fail("Changed donor accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_STALE:"));}
        observed.put("originalSha256","b".repeat(64));
        try{NexusCorpusClient.validateObservedInventoryAsset(observed,"collection-A");fail("Unbound digest accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_INTEGRITY:"));}
    }

    public void testStructuredSourceGroupsAreNotInventedWorkLineage()throws Exception{
        JSONObject pin=new JSONObject().put("sourceGroups",new org.json.JSONArray().put(new JSONObject()
            .put("collectionId","collection-A").put("kind","registry-all").put("sourceIdentity","registry-location:42")));
        assertNull(NexusResearch.researchGroup(pin,true));
        pin.put("provenance",new JSONObject().put("sourceWork","actual-work"));
        pin.put("groups",new org.json.JSONArray().put("actual-subject"));
        assertEquals("actual-work",NexusResearch.researchGroup(pin,true));
        assertEquals("registry-all",pin.getJSONArray("sourceGroups").getJSONObject(0).getString("kind"));
    }

    public void testCachedPreparationCannotUseAnotherOriginalOrRetainForeignDependencies()throws Exception{
        JSONObject original=new JSONObject().put("namespace","original-owner").put("revision","pinned-original").put("object","input");
        JSONObject permitted=new JSONObject(original.toString()).put("leaseOperation","query");
        org.json.JSONArray dependencies=new org.json.JSONArray().put(permitted);
        assertTrue(NexusCorpusStore.reusablePreparationDependencies(dependencies,original));
        assertTrue(NexusCorpusStore.reusablePreparationDependencies(new org.json.JSONArray(),original));
        assertFalse(NexusCorpusStore.reusablePreparationDependencies(null,original));
        assertFalse(NexusCorpusStore.reusablePreparationDependencies(new org.json.JSONArray()
            .put(new JSONObject(permitted.toString()).put("revision","another-revision")),original));
        assertFalse(NexusCorpusStore.reusablePreparationDependencies(new org.json.JSONArray()
            .put(new JSONObject(permitted.toString()).put("leaseOperation","invoke")),original));
        JSONObject omitted=new JSONObject(permitted.toString());omitted.remove("object");
        assertFalse(NexusCorpusStore.reusablePreparationDependencies(new org.json.JSONArray().put(omitted),original));
    }
}
