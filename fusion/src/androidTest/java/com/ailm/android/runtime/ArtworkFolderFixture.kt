package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal

/** Isolated fixture for an authorized Android validation phase. No provider,
 * user data, decoded originals or model sessions are required. */
object ArtworkFolderFixture {
    fun verify(){
        SQLiteDatabase.create(null).use{db->
            db.execSQL("CREATE TABLE fusion_collection_revision(id INTEGER,epoch TEXT,revision INTEGER)")
            db.execSQL("INSERT INTO fusion_collection_revision VALUES(1,'private',1)")
            db.execSQL("CREATE TABLE library_folders(folder_uri TEXT PRIMARY KEY,enabled INTEGER,added_at_ms INTEGER)")
            db.execSQL("CREATE TABLE nexus_artwork_catalog_accounts(account TEXT,authorized INTEGER)")
            db.execSQL("CREATE TABLE nexus_artwork_catalog_roots(folder_uri TEXT,account TEXT,path TEXT)")
            db.execSQL("CREATE TABLE nexus_artwork_catalog_exclusions(image_id INTEGER)")
            db.execSQL("CREATE TABLE nexus_artwork_catalog_bindings(image_id INTEGER,authorized INTEGER,conflicted INTEGER,account TEXT,path TEXT)")
            db.execSQL("CREATE TABLE images(image_id INTEGER PRIMARY KEY,folder_uri TEXT,active INTEGER,filename TEXT,uri TEXT)")
            val base="content://fixture/art/"
            repeat(68){i->
                val label=if(i==67)"Rain%20forest" else "Folder%20$i"
                db.execSQL("INSERT INTO library_folders VALUES(?,?,?)",arrayOf(base+label,if(i==1)0 else 1,i))
            }
            db.execSQL("INSERT INTO nexus_artwork_catalog_roots VALUES(?,'offline','/')",arrayOf(base+"Folder%202"))
            db.execSQL("INSERT INTO nexus_artwork_catalog_accounts VALUES('offline',0),('live',1)")
            val forest=base+"Rain%20forest"
            repeat(5){n->
                db.execSQL("INSERT INTO images VALUES(?,?,?,?,?)",
                    arrayOf(n+1,forest,if(n==1)0 else 1,if(n==2)".private" else "public",base+"image$n"))
            }
            db.execSQL("INSERT INTO nexus_artwork_catalog_exclusions VALUES(4)")
            db.execSQL("INSERT INTO nexus_artwork_catalog_bindings VALUES(5,1,1,'live','/photo')")
            val first=ArtworkFolderPage.read(db,"",1,30,null,null,CancellationSignal())
            check(first.rows.size==30&&first.hasNext)
            check(first.rows.none{it.uri==base+"Folder%201"||it.uri==base+"Folder%202"})
            val last=ArtworkFolderPage.read(db,"",3,30,first.stamp,{it+"-preview"},CancellationSignal())
            check(!last.hasNext&&last.rows.size==6)
            val cover=last.rows.last()
            check(cover.uri==forest&&cover.count==1&&cover.original==base+"image0")
            check(cover.preview==base+"image0-preview")
            val found=ArtworkFolderPage.read(db,"RAIN forest",1,30,first.stamp,null,CancellationSignal())
            check(found.rows.single().uri==forest&&found.rows.single().original==null)
            db.execSQL("UPDATE fusion_collection_revision SET revision=2")
            check(runCatching{ArtworkFolderPage.read(db,"",2,30,first.stamp,null,CancellationSignal())}.isFailure)
        }
    }
}
