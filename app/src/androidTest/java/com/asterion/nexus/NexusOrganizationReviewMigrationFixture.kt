package com.asterion.nexus

import android.content.Context
import android.content.ContextWrapper
import com.openlocal.office.core.FgCloudRevision
import java.io.File

/** Reopen an isolated v24 with its history marker already installed but
 * without revision evidence. Never inspect or change the owner's Library. */
object NexusOrganizationReviewMigrationFixture {
    fun verify(base:Context){
        val area=java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(),"organization-review-").toFile()
        try{
            val files=File(area,"files").apply{check(mkdir())}
            val app=object:ContextWrapper(base){
                override fun getApplicationContext():Context=this
                override fun getFilesDir()=files
                override fun getDatabasePath(name:String):File{
                    require(name==File(name).name)
                    return File(area,name)
                }
            }
            val registry=NexusRegistry(app)
            registry.retainedResultIndex().use{helper->
                val db=helper.writableDatabase
                check(File(db.path).canonicalFile.parentFile==area.canonicalFile)
                check(db.version==24&&NexusCollectionRevision.installed(db))
                db.execSQL("ALTER TABLE organization_review RENAME TO fixture_empty_current_review")
                db.execSQL("CREATE TABLE organization_review(account TEXT NOT NULL,path TEXT NOT NULL,"+
                    "fs_id INTEGER NOT NULL,bytes INTEGER NOT NULL,reason TEXT NOT NULL,proposed_folder TEXT NOT NULL,"+
                    "state TEXT NOT NULL DEFAULT 'pending',updated_at INTEGER NOT NULL,PRIMARY KEY(account,path))")
                db.execSQL("INSERT INTO organization_review VALUES('one','/in/item',9007199254740993,824,'Why','/out','pending',42)")
                db.execSQL("INSERT INTO organization_review VALUES('two','/in/item',9007199254740993,824,'Why','/out','dismissed',43)")
                check(NexusCollectionRevision.installed(db))
            }
            fun notices()=registry.organizationReviews(setOf("one","two"),51,0)
            val legacy=notices().single()
            check(legacy.account()=="one"&&legacy.updatedAt()==42L&&legacy.selected()==null)
            val path=legacy.path()
            val id=9007199254740993L
            val clock=1766010000000L
            val weak=FgCloudRevision.Selection(path,id,824L,clock)
            val pin=FgCloudRevision.Selection(path,id,824L,clock,"ab".repeat(16))
            val changed=FgCloudRevision.Selection(path,id,824L,clock,"cd".repeat(16))
            check(!registry.bindOrganizationReview(legacy,FgCloudRevision.Selection(path,id-1L,824L,clock)))
            check(registry.bindOrganizationReview(legacy,pin))
            check(!registry.pendingOrganizationReview(legacy)&&!registry.dismissOrganizationReview(legacy))
            val replacement=notices().single()
            check(replacement.observedRevision()==pin.suffix()&&replacement.updatedAt()>legacy.updatedAt())
            check(!registry.bindOrganizationReview(replacement,changed))
            check(registry.dismissOrganizationReview(replacement)&&!registry.dismissOrganizationReview(replacement))
            fun observe(value:FgCloudRevision.Selection?)=
                registry.noteOrganizationReview("one",path,id,824L,"Why","/out",value)
            observe(null);observe(weak);observe(pin)
            check(notices().isEmpty())
            observe(changed)
            val newer=notices().single()
            check(newer.selected().md5==changed.md5&&!registry.dismissOrganizationReview(replacement))
            registry.resolveOrganizationReview("one",path,id)
            registry.resolveOrganizationReview("one",path,id,824L,pin.suffix())
            check(notices().single()==newer)
            registry.resolveOrganizationReview("one",path,id,824L,changed.suffix())
            check(notices().isEmpty())
            registry.retainedResultIndex().use{helper->
                val db=helper.readableDatabase
                check(db.version==24&&NexusCollectionRevision.installed(db))
                db.rawQuery("SELECT state,updated_at,observed_revision FROM organization_review WHERE account='two'",null).use{
                    check(it.moveToFirst()&&it.getString(0)=="dismissed"&&it.getLong(1)==43L&&it.isNull(2))
                }
            }
        }finally{area.deleteRecursively()}
    }
}
