package org.asterion.runtime;

import android.database.sqlite.SQLiteDatabase;
import android.test.AndroidTestCase;
import java.io.File;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future fixtures with synthetic observed rows only. */
public final class NexusVerificationSchedulingTest extends AndroidTestCase {
    private File file;
    private SQLiteDatabase db;

    @Override protected void setUp()throws Exception{
        super.setUp();
        file=File.createTempFile("asterion-verification-", ".db", getContext().getCacheDir());
        try(NexusCorpusStore ignored=new NexusCorpusStore(getContext(),file,4*1024*1024)){}
        db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
        db.execSQL("INSERT INTO observed_runs(id,collection_id,collection_policy,authority_epoch) VALUES('run','collection','[]','epoch')");
    }

    @Override protected void tearDown()throws Exception{
        try{if(db!=null)db.close();if(file!=null)SQLiteDatabase.deleteDatabase(file);}
        finally{super.tearDown();}
    }

    private void asset(long ordinal,String state)throws Exception{
        String id="source-"+ordinal;
        db.execSQL("INSERT INTO observed_assets(run,asset,ordinal,source_revision,payload,state) VALUES('run',?,?,'rev',?,?)",
            new Object[]{id,ordinal,new JSONObject().put("assetId",id).put("sourceRevision","rev").toString(),state});
    }

    public void testSaturatedPendingLaneStillGivesFreshOriginalAFirstAttempt()throws Exception{
        for(int ordinal=0;ordinal<64;ordinal++)asset(ordinal,"pending");
        asset(64,"unrequested");asset(65,"failed");
        JSONArray batch=NexusCorpusStore.verificationBatch(db,"run",64,1,64);
        assertEquals(64,batch.length());
        assertEquals("unrequested",batch.getJSONObject(0).getString("state"));
        assertEquals(64L,batch.getJSONObject(0).getLong("ordinal"));
        assertEquals(62L,batch.getJSONObject(63).getLong("ordinal"));
    }

    public void testSingleCallHonorsRetainedPreferenceAndPollWrap()throws Exception{
        asset(0,"pending");asset(1,"pending");asset(2,"pending");asset(3,"unrequested");
        assertEquals(3L,NexusCorpusStore.verificationBatch(db,"run",1,1,3).getJSONObject(0).getLong("ordinal"));
        db.execSQL("UPDATE observed_runs SET prefer_pending=1,last_poll_ordinal=1 WHERE id='run'");
        db.close();db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE);
        assertEquals(2L,NexusCorpusStore.verificationBatch(db,"run",1,1,3).getJSONObject(0).getLong("ordinal"));
        JSONArray wrapped=NexusCorpusStore.verificationBatch(db,"run",3,1,3);
        assertEquals(2L,wrapped.getJSONObject(1).getLong("ordinal"));
        assertEquals(0L,wrapped.getJSONObject(2).getLong("ordinal"));
    }

    public void testOnlyExactQueueRefusalBecomesBackpressure()throws Exception{
        assertTrue(NexusCorpusStore.isVerificationQueueFull(new IOException("E_PARTNER_RESOURCE: Verification queue is full")));
        assertFalse(NexusCorpusStore.isVerificationQueueFull(new IOException("E_PARTNER_RESOURCE: Reply cannot hold next complete inventory entry")));
        assertFalse(NexusCorpusStore.isVerificationQueueFull(new IOException("E_PARTNER_STALE: Selected provider revision changed")));
    }

    public void testObservedCountsTrackStateTransitionAndRollback()throws Exception{
        asset(0,"pending");asset(1,"excluded-by-mime-policy");asset(2,"pending");
        JSONObject counts=NexusCorpusStore.observedCounts(db,"run",3);
        assertEquals(2L,counts.getLong("pending"));
        assertEquals(1L,counts.getLong("excluded-by-mime-policy"));
        db.execSQL("UPDATE observed_assets SET state='verified' WHERE asset='source-0'");
        db.beginTransaction();try{
            db.execSQL("UPDATE observed_assets SET state='failed' WHERE asset='source-2'");
            assertEquals(1L,NexusCorpusStore.observedCounts(db,"run",3).getLong("failed"));
        }finally{db.endTransaction();}
        counts=NexusCorpusStore.observedCounts(db,"run",3);
        assertEquals(1L,counts.getLong("verified"));
        assertEquals(1L,counts.getLong("pending"));
        assertFalse(counts.has("failed"));
        db.execSQL("DELETE FROM observed_assets WHERE asset='source-1'");
        counts=NexusCorpusStore.observedCounts(db,"run",2);
        assertFalse(counts.has("excluded-by-mime-policy"));
        try{
            NexusCorpusStore.observedCounts(db,"run",3);
            fail("A damaged acquisition frontier must not report completion");
        }catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_INTEGRITY:"));}
    }

    public void testVersionFiveBackfillsExistingRows()throws Exception{
        asset(0,"pending");asset(1,"verified");asset(2,"unavailable");
        db.execSQL("UPDATE observed_runs SET next_ordinal=3,enumerated=1 WHERE id='run'");
        for(String suffix:new String[]{"insert","update","delete"})db.execSQL("DROP TRIGGER observed_count_"+suffix);
        db.execSQL("DROP TABLE observed_counts");
        db.setVersion(5);db.close();db=null;
        try(NexusCorpusStore migrated=new NexusCorpusStore(getContext(),file,4*1024*1024)){
            JSONObject progress=migrated.observedProgress("run"),counts=progress.getJSONObject("counts");
            assertEquals(1L,counts.getLong("pending"));
            assertEquals(1L,counts.getLong("verified"));
            assertEquals(1L,counts.getLong("unavailable"));
            assertFalse(progress.getBoolean("compatibleOriginalsVerified"));
        }
    }

    public void testTerminalFailureNeverLooksLikeProgressOrDisappearsFromSelection()throws Exception{
        JSONObject counts=new JSONObject().put("verified",5).put("failed",1);
        JSONObject progress=new JSONObject().put("enumerated",true).put("counts",counts);
        assertTrue(NexusCorpusStore.observedVerificationBlocked(progress));
        counts.put("pending",1);
        assertFalse(NexusCorpusStore.observedVerificationBlocked(progress));
        counts.put("pending",0).put("failed",0).put("unavailable",1);
        assertTrue(NexusCorpusStore.observedVerificationBlocked(progress));
        progress.put("enumerated",false);
        assertFalse(NexusCorpusStore.observedVerificationBlocked(progress));
    }
    private JSONObject providerPage(String state,String error,long first,long count,boolean complete,boolean awaiting)throws Exception{
        return new JSONObject().put("inventory",new JSONObject().put("state",state).put("errorCode",error)
            .put("observedAssetCount",count)).put("first",first).put("complete",complete).put("awaitingMore",awaiting)
            .put("next",complete?JSONObject.NULL:"retained-cursor");
    }

    public void testFailedProviderTailPreservesCursorAndDoesNotSealPartialSelection()throws Exception{
        JSONObject partial=providerPage("FAILED","UNAVAILABLE",4,10,false,false);
        NexusCorpusClient.validateInventoryPageFrontier(partial,2);
        assertNull(NexusCorpusClient.inventoryDiscoveryFailure(partial,2));
        NexusCorpusClient.validateInventoryPageFrontier(partial,6);
        assertTrue(NexusCorpusClient.inventoryDiscoveryFailure(partial,6).getBoolean("resumeAvailable"));
        JSONObject retained=providerPage("FAILED","STALE",10,10,false,false);
        NexusCorpusClient.validateInventoryPageFrontier(retained,0);
        assertFalse(NexusCorpusClient.inventoryDiscoveryFailure(retained,0).getBoolean("resumeAvailable"));
        assertEquals("retained-cursor",retained.getString("next"));
        try{
            NexusCorpusClient.validateInventoryPageFrontier(providerPage("FAILED","STALE",10,10,true,false),0);
            fail("An incomplete failed discovery cannot seal the selection");
        }catch(IOException expected){assertTrue(expected.getMessage().startsWith("E_INTEGRITY:"));}
    }

    public void testRunningAndReadyProviderTailsAreNotDiscoveryFailures()throws Exception{
        JSONObject running=providerPage("SCANNING","",8,8,false,true);
        NexusCorpusClient.validateInventoryPageFrontier(running,0);
        assertNull(NexusCorpusClient.inventoryDiscoveryFailure(running,0));
        JSONObject ready=providerPage("READY","",8,8,true,false);
        NexusCorpusClient.validateInventoryPageFrontier(ready,0);
        assertNull(NexusCorpusClient.inventoryDiscoveryFailure(ready,0));
    }
}
