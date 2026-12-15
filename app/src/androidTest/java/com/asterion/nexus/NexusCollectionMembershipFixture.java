package com.asterion.nexus;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;

/** In-memory selection-change fixture. No owner originals or providers. */
public final class NexusCollectionMembershipFixture {
    private static void check(boolean value){if(!value)throw new AssertionError("Collection mutation guard");}
    private static void rejected(Runnable write){
        try{write.run();throw new AssertionError("Stale membership was accepted");}
        catch(IllegalStateException expected){}
    }
    public static void run(){
        try(SQLiteDatabase db=SQLiteDatabase.create(null)){
            db.execSQL("CREATE TABLE collection_members(collection_id TEXT,sha256 TEXT,added_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(collection_id,sha256))");
            NexusCollectionRevision.install(db);
            String sha="a".repeat(64);
            db.execSQL("INSERT INTO collection_members(collection_id,sha256) VALUES ('album',?)",new Object[]{sha});
            String initial=NexusCollectionRevision.stamp(db);
            // An owner can remove and re-add the same original while the old card is visible.
            db.execSQL("DELETE FROM collection_members");
            db.execSQL("INSERT INTO collection_members(collection_id,sha256) VALUES ('album',?)",new Object[]{sha});
            String current=NexusCollectionRevision.stamp(db);
            rejected(()->NexusRegistry.removeCurrentCollectionMember(db,"album",sha,initial,true));
            rejected(()->NexusRegistry.removeCurrentCollectionMember(db,"album",null,initial,false));
            rejected(()->NexusRegistry.removeCurrentCollectionMember(db,"album","b".repeat(64),current,true));
            check(DatabaseUtils.queryNumEntries(db,"collection_members")==1);
            check(current.equals(NexusRegistry.removeCurrentCollectionMember(db,"album",null,current,false)));
            // Any unrelated effect in this transaction invalidates the count and rolls back.
            db.execSQL("CREATE TRIGGER extra AFTER DELETE ON collection_members BEGIN UPDATE collection_view_revision SET revision=revision+1; END");
            rejected(()->NexusRegistry.removeCurrentCollectionMember(db,"album",sha,current,true));
            check(DatabaseUtils.queryNumEntries(db,"collection_members")==1);
            check(current.equals(NexusCollectionRevision.stamp(db)));
            db.execSQL("DROP TRIGGER extra");
            String after=NexusRegistry.removeCurrentCollectionMember(db,"album",sha,current,true);
            check(!after.equals(current)&&DatabaseUtils.queryNumEntries(db,"collection_members")==0);
            db.execSQL("INSERT INTO collection_members(collection_id,sha256,selected_location) VALUES ('album',?,27)",new Object[]{sha});
            NexusCollectionRevision.install(db);
            String bound=NexusCollectionRevision.stamp(db);
            rejected(()->NexusRegistry.removeCurrentCollectionMember(db,"album",sha,bound,true,13L));
            check(bound.equals(NexusRegistry.removeCurrentCollectionMember(db,"album",sha,bound,false)));
            check(DatabaseUtils.queryNumEntries(db,"collection_members")==1);
            NexusRegistry.removeCurrentCollectionMember(db,"album",sha,bound,true,27L);
            check(DatabaseUtils.queryNumEntries(db,"collection_members")==0);
        }
    }
}
