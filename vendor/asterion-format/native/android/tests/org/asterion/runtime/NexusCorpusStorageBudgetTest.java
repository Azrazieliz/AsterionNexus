package org.asterion.runtime;

import android.database.sqlite.SQLiteDatabase;
import android.test.AndroidTestCase;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future fixtures: dedicated metadata only; no Nexus provider or originals. */
public final class NexusCorpusStorageBudgetTest extends AndroidTestCase {
    private static final long GRANT=2L*1024*1024;
    private File file;

    @Override protected void setUp()throws Exception{
        super.setUp();
        file=File.createTempFile("asterion-corpus-budget-", ".db",getContext().getCacheDir());
    }

    @Override protected void tearDown()throws Exception{
        try{
            if(file!=null){
                SQLiteDatabase.deleteDatabase(file);
                new File(file.getPath()+".asterion-owner").delete();
            }
        }finally{super.tearDown();}
    }

    private static JSONObject snapshot(String id,String padding)throws Exception{
        return new JSONObject().put("id",id).put("queryDigest","query").put("revision","revision")
            .put("taxonomyRevision","taxonomy").put("canonicalAuthority","authority").put("authorityEpoch","epoch")
            .put("assetCount",1).put("purposes",new JSONArray().put("library_read")).put("fixturePadding",padding);
    }

    public void testGrantCoversMainPlusRollbackNotOnlyLogicalPages()throws Exception{
        for(long page:new long[]{512,4096,65536}){
            long admitted=NexusCorpusStore.admittedPages(GRANT,page);
            assertTrue(admitted*page+2L*65536+admitted*(page+8)<=GRANT);
            assertTrue((admitted+1)*(2*page+8)+2L*65536>GRANT);
        }
    }

    public void testGrowthRefusalRetainsPriorSnapshotAndAllowsSmallerRetry()throws Exception{
        char[] chars=new char[(int)(GRANT*3/4)];java.util.Arrays.fill(chars,'x');
        try(NexusCorpusStore store=new NexusCorpusStore(getContext(),file,GRANT)){
            store.retain(snapshot("prior","prior-row"));
            long before=file.length();
            try{
                store.retain(snapshot("candidate",new String(chars)));
                fail("A main extent within the raw grant cannot consume the rollback reserve");
            }catch(IOException expected){
                assertEquals(before,file.length());
            }
            assertEquals("prior-row",store.snapshot("prior").getString("fixturePadding"));
            store.retain(snapshot("candidate","small-retry"));
        }
        try(NexusCorpusStore reopened=new NexusCorpusStore(getContext(),file,GRANT)){
            assertEquals("small-retry",reopened.snapshot("candidate").getString("fixturePadding"));
        }
    }

    public void testOversizedRecoveryOverlapRejectedWithoutOpeningOrDeletingEvidence()throws Exception{
        try(NexusCorpusStore ignored=new NexusCorpusStore(getContext(),file,GRANT)){}
        File journal=new File(file.getPath()+"-journal");
        try(RandomAccessFile abandoned=new RandomAccessFile(journal,"rw")){
            abandoned.setLength(4096);
            abandoned.writeLong(0xd9d505f920a163d7L);
            abandoned.seek(16);
            abandoned.writeInt(511); // 511 * 4096 + 4096 is exactly grant
            abandoned.writeInt(4096);
            abandoned.writeInt(4096);
            abandoned.setLength(4097); // one byte too large while replaying
        }
        long mainBytes=file.length();
        try(NexusCorpusStore unexpected=new NexusCorpusStore(getContext(),file,GRANT)){
            fail("Rollback's possible restored main extent must count before SQLite opens");
        }catch(IOException expected){
            assertTrue(expected.getMessage().contains("database plus rollback journal"));
            assertEquals(mainBytes,file.length());
            assertEquals(4097,journal.length());
        }
    }

    public void testSelectedProjectionChecksAggregateBeforeDelivery()throws Exception{
        long grant=16L<<20;
        try(NexusCorpusStore ignored=new NexusCorpusStore(getContext(),file,grant)){}
        char[] chars=new char[1100*1024];java.util.Arrays.fill(chars,'x');
        String padding=new String(chars);
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            db.execSQL("INSERT INTO snapshots(id,pin,query_digest) VALUES('fixture-snapshot','{}','fixture')");
            db.execSQL("INSERT INTO observed_runs(id,collection_id,collection_policy,authority_epoch) VALUES('fixture-run','fixture','[]','fixture')");
            db.execSQL("INSERT INTO observed_admissions(run,snapshot,revision,next_observed,selected_count,chain,complete) VALUES('fixture-run','fixture-snapshot','fixture',3,3,'fixture',1)");
            for(int ordinal=0;ordinal<3;ordinal++){
                String id="selected-"+ordinal;
                String payload=new JSONObject().put("assetId",id).put("padding",ordinal<2?padding:"").toString();
                db.execSQL("INSERT INTO assets(snapshot,id,ordinal,payload) VALUES('fixture-snapshot',?,?,?)",new Object[]{id,ordinal,payload});
                db.execSQL("INSERT INTO observed_selection(run,snapshot,ordinal,asset) VALUES('fixture-run','fixture-snapshot',?,?)",new Object[]{ordinal,id});
            }
        }
        try(NexusCorpusStore store=new NexusCorpusStore(getContext(),file,grant)){
            try{
                store.withSelectedAssets("fixture-run","fixture-snapshot",0,2,page->{
                    fail("Over-budget aggregate selection reached the native page consumer");
                    return null;
                });
                fail("An aggregate retained selection over the byte ceiling was admitted");
            }catch(IOException expected){
                assertTrue(expected.getMessage().contains("bounded retained metadata page"));
            }
            assertEquals("selected-2",store.withSelectedAssets("fixture-run","fixture-snapshot",2,1,
                page->page.getJSONObject(0).getString("assetId")));
        }
    }

    public void testOrdinaryIndexDeliveryRejectsShiftedOrReboundRowsBeforeConsumer()throws Exception{
        try(NexusCorpusStore ignored=new NexusCorpusStore(getContext(),file,GRANT)){}
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)){
            db.execSQL("INSERT INTO snapshots(id,pin,query_digest,asset_count) VALUES('fixture-snapshot','{}','fixture',4)");
            for(Object[] fixture:new Object[][]{{"asset-0",0,"asset-0"},{"asset-2",2,"asset-2"},{"asset-3",3,"another-id"}}){
                String payload=new JSONObject().put("assetId",fixture[2]).toString();
                db.execSQL("INSERT INTO assets(snapshot,id,ordinal,payload) VALUES('fixture-snapshot',?,?,?)",
                    new Object[]{fixture[0],fixture[1],payload});
            }
        }
        try(NexusCorpusStore store=new NexusCorpusStore(getContext(),file,GRANT)){
            for(int first:new int[]{0,3}){
                try{
                    store.withAssets("fixture-snapshot",first,2,page->{
                        fail("A shifted or rebound ordinary page reached the index consumer");
                        return null;
                    });
                    fail("An invalid ordinary retained population was admitted");
                }catch(IOException expected){
                    assertTrue(expected.getMessage().contains(first==0?"ordinal gap":"identity differs"));
                }
            }
            assertEquals("asset-2",store.withAssets("fixture-snapshot",2,1,page->page.getJSONObject(0).getString("assetId")));
        }
    }

    public void testSamePathCannotOpenUnderSecondGrantWhileOwned()throws Exception{
        try(NexusCorpusStore ignored=new NexusCorpusStore(getContext(),file,GRANT)){
            try(NexusCorpusStore unexpected=new NexusCorpusStore(getContext(),file,GRANT*2)){
                fail("The active pager cannot admit a second writer under another grant");
            }catch(IOException expected){
                assertTrue(expected.getMessage().contains("already owned"));
            }
        }
        try(NexusCorpusStore reopened=new NexusCorpusStore(getContext(),file,GRANT)){}
    }
}
