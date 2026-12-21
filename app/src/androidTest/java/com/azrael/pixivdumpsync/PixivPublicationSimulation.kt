package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.File
import java.util.UUID

/** Real SQLite upgrades and authorization races, isolated from every owner DB. */
internal object PixivPublicationSimulation {
    private class IsolatedContext(base:Context):ContextWrapper(base){
        private val prefix="pixiv-publication-test-"+UUID.randomUUID()+"-"
        private val root=File(base.cacheDir,prefix).apply{check(mkdirs())}
        private val preferences=linkedSetOf<String>()
        var foregroundStart:((Intent)->ComponentName)?=null
        override fun getApplicationContext():Context=this
        override fun getNoBackupFilesDir():File=root
        override fun startForegroundService(service:Intent):ComponentName{
            val intercept=checkNotNull(foregroundStart){"Fixture never sends a real Android service request"}
            return intercept(service)
        }
        override fun getDatabasePath(name:String):File=File(root,name)
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?):SQLiteDatabase=
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name),factory)
        override fun openOrCreateDatabase(name:String,mode:Int,factory:SQLiteDatabase.CursorFactory?,errorHandler:DatabaseErrorHandler?):SQLiteDatabase=
            SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath,factory,SQLiteDatabase.CREATE_IF_NECESSARY,errorHandler)
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences{
            val isolated=prefix+name;preferences.add(isolated)
            return baseContext.getSharedPreferences(isolated,mode)
        }
        fun dispose(){
            preferences.forEach{baseContext.deleteSharedPreferences(it)}
            check(root.deleteRecursively())
        }
    }
    private fun expectOwnerScopedResume(base:Context){
        val context=IsolatedContext(base)
        val current="777"
        val other="888"
        try{
            SessionStore.saveCookie(context,"PHPSESSID=777_fixture",verified=true)
            fun pending(owner:String,artist:String)=PixivBackfillRequests.enqueue(context,owner,artist,true)
            val active=pending(current,"501").also{PixivBackfillRequests.claim(context,it.id,current)}
            val held=pending(current,"502").also{
                PixivBackfillRequests.claim(context,it.id,current)
                PixivBackfillRequests.finish(context,it.id,current,completed=false)
            }
            pending(other,"503").also{
                PixivBackfillRequests.claim(context,it.id,other)
                PixivBackfillRequests.finish(context,it.id,other,completed=false)
            }
            check(PixivBackfillRequests.next(context,current)==null)
            var starts=0
            context.foregroundStart={wake->
                starts++
                check(wake.action==SyncForegroundService.ACTION_RECOVER_BACKFILLS)
                check(wake.getStringExtra(SyncForegroundService.EXTRA_PIXIV_ACCOUNT)==current)
                // Observe the journal *before* admitting the foreground wake.
                check(PixivBackfillRequests.next(context,current)?.id==held.id)
                check(PixivBackfillRequests.isRunning(context,active.id,current))
                check(PixivBackfillRequests.next(context,other)==null)
                ComponentName(context,SyncForegroundService::class.java)
            }
            PixivForegroundAdmission.resumeRetained(context,current)
            check(starts==1)
            SessionStore.saveCookie(context,"PHPSESSID=888_fixture",verified=true)
            check(runCatching{PixivForegroundAdmission.resumeRetained(context,current)}.isFailure)
            check(starts==1&&PixivBackfillRequests.next(context,other)==null)
            var xStarts=0
            context.foregroundStart={wake->
                xStarts++
                check(wake.component?.className==XPhotoService::class.java.name)
                check(XPhotoRun.read(wake)==XPhotoRun.LIVE)
                check(wake.getStringExtra("asterion_target_source")==null)
                ComponentName(context,XPhotoService::class.java)
            }
            com.asterion.nexus.NexusFollowingSources(context).syncXLive()
            check(xStarts==1)
        }finally{
            PixivBackfillRequests.cancel(context,current)
            PixivBackfillRequests.cancel(context,other)
            context.dispose()
        }
    }

    fun run(instrumentation:Instrumentation,status:(String)->Unit){
        expectOwnerScopedResume(instrumentation.targetContext)
        val context=IsolatedContext(instrumentation.targetContext)
        val scope=UUID.randomUUID().toString()
        val uri="content://"+context.packageName+".library/original/"+"a".repeat(64)
        val name="99887766_p0.jpg"
        try{
            createLegacyPixiv(context)
            createLegacyOutbox(context,scope,uri,name)
            // Fixture session only; no provider network request is performed.
            SessionStore.saveCookie(context,"PHPSESSID=777_fixture",verified=true)
            SessionStore.setAutoSync(context,true)
            SessionStore.setFollowingFeedEnabled(context,true)
            AppDb(context,"777").use{pixiv->NduCloudQueue(context).use{queue->
                check(!pixiv.isWorkDoneAndBookmarked("99887766")){"Unattributed legacy bookmark authorized this account"}
                pixiv.readableDatabase.rawQuery("SELECT bookmark_marked FROM works WHERE illust_id='99887766'",null).use{
                    check(it.moveToFirst()&&it.getInt(0)==1){"Upgrade lost existing historical bookmark state"}
                }
                pixiv.setWorkState("99887766","DONE",true)
                check(pixiv.isWorkDoneAndBookmarked("99887766"))
                check(pixiv.savedPageFilenames("99887766")==listOf(name)){"Upgrade lost saved pages"}
                check(queue.receiptForPublication(uri,scope,"kuroha",name)==null){"Metadata-only receipt was accepted as byte readback"}
                val historical=queue.nextBatchScoped(scope,10,true).single{it.name==name}
                val retained=checkNotNull(queue.retainedPublication(historical))
                check(retained.remote.fsId==7001L&&retained.remote.path=="/Art/Artworks/"+name){"Upgrade lost exact historical remote identity"}
                check(!retained.remote.fullReadbackVerified)
                // Synthetic receipt only: no remote operation is invoked by this fixture.
                val oldProof=retained.remote.copy(readbackSha256="a".repeat(64),readbackAt=System.currentTimeMillis())
                check(queue.reverified(historical,retained,oldProof))
                val oldReceipt=checkNotNull(queue.receiptForPublication(uri,scope,"kuroha",name))
                check(oldReceipt.fullReadbackVerified&&oldReceipt.fsId==7001L)
                check(queue.receiptForPublication(uri,UUID.randomUUID().toString(),"kuroha",name)==null)
                check(!pixiv.publicationAllowed(uri,scope,name)){"Upgrade invented legacy acquisition provenance"}

                pixiv.setPublicationSetting("account","777")
                pixiv.setPublicationSetting("authorized","1")
                pixiv.setPublicationSetting("automatic:777","1")
                pixiv.setPublicationSetting("feed:777","1")
                pixiv.addArtist("888","Fixture creator")
                fun follows(total:Int,vararg ids:String)=PixivApi.FollowPage(
                    ids.map{PixivApi.UserProfile(it,"Creator "+it,null)},total)
                val initial=pixiv.beginFollowImport("777")
                val firstPage=pixiv.commitFollowingObservation(initial,follows(6,"888","101")){}
                check(pixiv.beginFollowImport("777")==firstPage)
                check(firstPage.currentSeen==2&&firstPage.added==1)
                var guardCalls=0
                check(runCatching{
                    pixiv.commitFollowingObservation(firstPage,follows(6,"111","112")){
                        guardCalls++;check(guardCalls<3)
                    }
                }.isFailure)
                check(pixiv.beginFollowImport("777")==firstPage&&pixiv.artist("111")==null)
                var checks=0
                check(runCatching{pixiv.recordFollowingProblem(firstPage,PixivAccountIssue.DNS){
                    check(++checks<2){"Account changed before the receipt commit"}
                }}.isFailure)
                check(pixiv.latestFollowImport("777")==firstPage)
                val held=checkNotNull(pixiv.recordFollowingProblem(firstPage,PixivAccountIssue.DNS){})
                check(held==firstPage.copy(problem=PixivAccountIssue.DNS))
                AppDb(context,"777").use{reopened->
                    check(reopened.latestFollowImport("777")==held&&reopened.beginFollowImport("777")==held)
                    check(reopened.recordFollowingProblem(firstPage,PixivAccountIssue.ACCOUNT){}==null)
                }
                val secondPage=pixiv.commitFollowingObservation(held,follows(6,"101","102")){}
                check(secondPage.problem==null&&secondPage.offset==4&&secondPage.observed==3&&pixiv.artist("102")?.selected==false)
                check(pixiv.artist("101")?.liveEnabled==false&&pixiv.artist("888")?.selected==true)
                check(runCatching{pixiv.commitFollowingObservation(firstPage,follows(6,"105")){}}.isFailure)
                pixiv.removeArtist("101")
                val privatePage=pixiv.commitFollowingObservation(secondPage,follows(6,"103","104")){}
                check(privatePage.visibility=="hide"&&privatePage.publicChanged&&privatePage.currentSeen==0)
                val changed=pixiv.commitFollowingObservation(privatePage,follows(1,"106")){}
                check(changed.state=="changed"&&pixiv.artist("106")?.liveEnabled==false)
                val fresh=pixiv.beginFollowImport("777")
                check(fresh.id!=changed.id)
                val hidden=pixiv.commitFollowingObservation(fresh,follows(3,"888","101","102")){}
                check(pixiv.artist("101")==null)
                val complete=pixiv.commitFollowingObservation(hidden,follows(1,"106")){}
                check(complete.state=="complete"&&complete.observed==4&&complete.currentSeen==1&&complete.added==0)
                check(pixiv.latestFollowImport("777")==complete)
                val moved=pixiv.commitFollowingObservation(pixiv.beginFollowImport("777"),follows(1,"102")){}
                check(pixiv.commitFollowingObservation(moved,follows(1,"102")){}.state=="changed")
                val grant=PixivSourceGrant("888",PixivSourceOrigin.SELECTED_LIVE,"777",true)
                val pendingUri=Uri.parse(uri.replace("a".repeat(64),"b".repeat(64)))
                val pendingName="99887767_p0.jpg"
                check(pixiv.sourceAllowed(grant))
                pixiv.commitPublicationGrant(pendingUri.toString(),scope,pendingName,grant){
                    queue.enqueueScoped("kuroha",pendingName,pendingUri,scope)
                }
                check(pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName))
                var forbiddenSubmission=false
                pixiv.setArtistLiveEnabled("888",false)
                check(!pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName))
                check(runCatching{pixiv.commitPublicationGrant(pendingUri.toString(),scope,pendingName,grant){forbiddenSubmission=true}}.isFailure)
                check(!forbiddenSubmission){"Disabled source crossed final publication gate"}
                pixiv.setArtistLiveEnabled("888",true)
                check(pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName)){"Temporary source restriction stranded a valid grant"}
                val panel=AsterionAccountPanels.PixivPanelState()
                panel.bind("777");panel.artistExpanded="888";panel.feedExpanded=true
                panel.bind("777");check(panel.artistExpanded=="888"&&panel.feedExpanded)
                panel.bind("999");check(panel.artistExpanded==null&&!panel.feedExpanded)
                check(AsterionAccountPanels.artistPageKey("777")!=AsterionAccountPanels.artistPageKey("999"))
                SessionStore.setFollowingFeedCursor(context,"first-account-cursor","777")
                SessionStore.saveCookie(context,"PHPSESSID=999_fixture",verified=true)
                check(!pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName))
                AppDb(context,"999").use{second->
                    check(second.artist("888")==null){"First account's subscription leaked"}
                    check(second.latestFollowImport("999")==null)
                    check(runCatching{pixiv.latestFollowImport("777")}.isFailure)
                    check(!second.isWorkBookmarked("99887766")){"First account's bookmark leaked"}
                    second.addArtist("888","Second account",activate=false)
                    check(second.artist("888")?.liveEnabled==false)
                    check(!second.sourceAllowed(grant.copy(pixivAccount="999")))
                    second.setLiveCursor("888","second-cursor")
                    check(pixiv.artist("888")?.liveCursor!="second-cursor")
                    check(SessionStore.followingFeedCursor(context)==null)
                    check(!SessionStore.autoSync(context)&&!SessionStore.followingFeedEnabled(context))
                    check(runCatching{PixivApi(context,"777")}.isFailure){"A worker opened another account's cookie"}
                }
                check(runCatching{pixiv.setArtistSync("888",true)}.isFailure){"Stale UI action authorized another account"}
                SessionStore.saveCookie(context,"PHPSESSID=777_fixture",verified=true)
                check(SessionStore.followingFeedCursor(context)=="first-account-cursor")
                check(SessionStore.autoSync(context)&&SessionStore.followingFeedEnabled(context))
                pixiv.setPublicationSetting("authorized","0")
                check(!pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName))
                pixiv.setPublicationSetting("authorized","1")
                pixiv.setArtistSelected("888",false)
                check(!pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName))
                pixiv.setArtistSelected("888",true)
                check(pixiv.publicationAllowed(pendingUri.toString(),scope,pendingName))

                val job=queue.nextBatchScoped(scope,10,true).single{it.name==pendingName}
                fun shown()=queue.nexusPublications().single{it.uri==job.uri}
                queue.pinDestination(job,"/Art/Artworks")
                val firstShown=shown()
                check(queue.command(firstShown,NduCloudQueue.PublicationAction.PAUSE))
                queue.failed(job,"late worker failure")
                check(!queue.isRunnable(job))
                check(queue.command(shown(),NduCloudQueue.PublicationAction.RESUME))
                check(!queue.isRunnable(job))
                check(queue.isRunnable(queue.nextBatchScoped(scope,10,true).single{it.name==pendingName}))
                check(!queue.command(firstShown,NduCloudQueue.PublicationAction.CANCEL))
                check(queue.command(shown(),NduCloudQueue.PublicationAction.CANCEL))
                pixiv.setArtistLiveEnabled("888",false)
                pixiv.setArtistLiveEnabled("888",true)
                queue.enqueueScoped("kuroha",pendingName,pendingUri,scope)
                check(!queue.command(shown(),NduCloudQueue.PublicationAction.RETRY))
                queue.deferSource(job)
                queue.failed(job,"late worker failure")
                check(!queue.isRunnable(job)){"Source resume revived individually cancelled work"}
                val late=NduRemoteReceipt("/Art/Artworks/"+pendingName,400L,7002L,"b".repeat(32),System.currentTimeMillis())
                check(runCatching{queue.completed(job,late)}.isFailure){"Metadata alone accepted as complete readback"}
                check(!queue.completed(job,late.copy(readbackSha256="b".repeat(64),readbackAt=System.currentTimeMillis())))
                val cancelled=queue.nexusPublications().single{it.uri==job.uri}
                check(cancelled.state=="CANCELLED"&&cancelled.receiptValid){"Late receipt erased cancellation or evidence"}
                check(queue.receiptForPublication(job.uri,scope,"kuroha",pendingName)==null)
                check(queue.pendingNexus(scope)==0){"Held work kept an unnecessary active worker retry"}
                check(pixiv.isWorkDoneAndBookmarked("99887766"))
                check(queue.receiptForPublication(uri,scope,"kuroha",name)==oldReceipt)
            }}
            status("PIXIV_PUBLICATION_AUTHORIZATION_OK v4/v5/v7 migration / isolated subscriptions and bookmarks / source-account grants / reversible holds / durable cancellation")
            val first=PixivBackfillRequests.enqueue(context,"777","888",false)
            val second=PixivBackfillRequests.enqueue(context,"999","888",false)
            check(PixivBackfillRequests.claim(context,first.id,"777").state=="running")
            AppDb(context,"777").use{db->
                val plan=PixivBackfillPlan.open(db,first.id,"777",scope,"888",false,listOf("888")){}
                plan.recordManifest("888",listOf("100","200"))
                check(runCatching{plan.finishArtist("888",1)}.isFailure)
                check(runCatching{plan.recordManifest("888",listOf("200"))}.isFailure)
                check(!plan.allComplete())
            }
            AppDb(context,"777").use{db->
                val restored=PixivBackfillPlan.open(db,first.id,"777",scope,"888",false,emptyList()){}
                check(restored.artists==listOf("888")&&restored.manifest("888")==listOf("100","200"))
                check(runCatching{PixivBackfillPlan.open(db,first.id,"999",scope,"888",false,emptyList()) {}}.isFailure)
                check(runCatching{PixivBackfillPlan.open(db,first.id,"777","different-scope","888",false,emptyList()) {}}.isFailure)
                restored.finishArtist("888",2)
                check(restored.allComplete())
            }
            check(PixivOriginalSelection.isOriginal("https://i.pximg.net/img-original/img/2026/01/01/00/00/00/100_p0.png","100"))
            check(!PixivOriginalSelection.isOriginal("https://i.pximg.net/img-master/img/100_p0_master1200.jpg","100"))
            check(!PixivOriginalSelection.isOriginal("https://i.pximg.net/img-original/img/200_p0.png","100"))
            check(PixivOriginalSelection.isOriginal("https://i.pximg.net/img-original/img/100_p1.png","100",1))
            check(!PixivOriginalSelection.isOriginal("https://i.pximg.net/img-original/img/100_p1.png","100",0))
            check(PixivBackfillRequests.count(context,"777")==1){"Claim deleted the recoverable request"}
            check(PixivBackfillRequests.next(context,"777")==null)
            PixivBackfillRequests.recover(context,"777")
            check(PixivBackfillRequests.isRunning(context,first.id,"777")){"Recovery stole a live claim"}
            check(PixivBackfillRequests.enqueue(context,"777","888",false,true).state=="running")
            check(PixivBackfillRequests.next(context,"999")?.id==second.id)
            check(runCatching{PixivBackfillRequests.claim(context,first.id,"999")}.isFailure)
            PixivBackfillRequests.finish(context,first.id,"777",false)
            PixivBackfillRequests.recover(context,"777")
            check(PixivBackfillRequests.next(context,"777")?.id==first.id)
            PixivBackfillRequests.claim(context,first.id,"777")
            PixivBackfillRequests.finish(context,first.id,"777",false,retry=true)
            check(PixivBackfillRequests.next(context,"777")==null)
            check((PixivBackfillRequests.nextDelay(context,"777")?:0L)>0L)
            PixivBackfillRequests.recover(context,"777")
            PixivBackfillRequests.claim(context,first.id,"777")
            PixivBackfillRequests.finish(context,first.id,"777",true)
            check(PixivBackfillRequests.count(context,"777")==0)
            check(PixivBackfillRequests.count(context,"999")==1)
            status("PIXIV_BACKFILL_JOURNAL_OK durable claim / explicit recovery / account isolation")
            XRetainedFollowingSimulation.run(context)
            status("X_RETAINED_FOLLOWING_OK isolated account observations / paused public watch / incomplete import")
            openPlatform(context,status)
        }finally{context.dispose()}
    }
    private fun createLegacyPixiv(context:Context){
        context.openOrCreateDatabase("pixivdump.db",0,null).use{db->
            db.execSQL("CREATE TABLE artists(user_id TEXT PRIMARY KEY,label TEXT,enabled INTEGER NOT NULL DEFAULT 1,selected INTEGER NOT NULL DEFAULT 1,live_enabled INTEGER NOT NULL DEFAULT 1,live_cursor TEXT,archive_status TEXT NOT NULL DEFAULT 'NOT_STARTED',known_total INTEGER NOT NULL DEFAULT 0,last_sync_at INTEGER,last_error TEXT,avatar_url TEXT,preview_json TEXT)")
            db.execSQL("CREATE TABLE works(illust_id TEXT PRIMARY KEY,artist_id TEXT NOT NULL,title TEXT,state TEXT NOT NULL,page_count INTEGER NOT NULL DEFAULT 0,liked_marked INTEGER NOT NULL DEFAULT 0,bookmark_marked INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE pages(illust_id TEXT NOT NULL,page_index INTEGER NOT NULL,filename TEXT NOT NULL,saved INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(illust_id,page_index))")
            db.execSQL("INSERT INTO works VALUES('99887766','888','Owner retained bookmark','DONE',1,1,1,1000)")
            db.execSQL("INSERT INTO pages VALUES('99887766',0,'99887766_p0.jpg',1)")
            db.version=4
        }
    }
    private fun createLegacyOutbox(context:Context,scope:String,uri:String,name:String){
        context.openOrCreateDatabase("nocturne_ndus_queue.db",0,null).use{db->
            db.execSQL("CREATE TABLE jobs(category TEXT NOT NULL,name TEXT NOT NULL,content_uri TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'PENDING',attempts INTEGER NOT NULL DEFAULT 0,retry_after INTEGER NOT NULL DEFAULT 0,last_error TEXT,remote_path TEXT,remote_size INTEGER,remote_fs_id INTEGER,remote_md5 TEXT,verified_at INTEGER,account_scope TEXT NOT NULL DEFAULT '',destination_folder TEXT,PRIMARY KEY(category,content_uri,account_scope))")
            db.execSQL("INSERT INTO jobs(category,name,content_uri,state,remote_path,remote_size,remote_fs_id,remote_md5,verified_at,account_scope,destination_folder) VALUES('kuroha',?,?,'VERIFIED',?,400,7001,?,1000,?,'/Art/Artworks')",
                arrayOf(name,uri,"/Art/Artworks/"+name,"a".repeat(32),scope))
            db.version=5
        }
    }
    private fun openPlatform(context:Context,status:(String)->Unit){
        val name="99887768_p0.jpg"
        val folder="/From: Other Applications/Fixture"
        context.openOrCreateDatabase("kuroha_cloud_uploads.db",0,null).use{db->
            db.execSQL("CREATE TABLE uploads(filename TEXT PRIMARY KEY NOT NULL,state TEXT NOT NULL DEFAULT 'PENDING',remote_path TEXT,remote_size INTEGER,remote_fs_id INTEGER,remote_md5 TEXT,verified_at INTEGER,attempts INTEGER NOT NULL DEFAULT 0,last_attempt INTEGER NOT NULL DEFAULT 0,last_error TEXT)")
            db.execSQL("INSERT INTO uploads(filename,state,remote_path,remote_size,remote_fs_id,remote_md5,verified_at) VALUES(?,'VERIFIED',?,400,8001,?,1000)",arrayOf(name,folder+"/"+name,"a".repeat(32)))
            db.version=2
        }
        val accountA=UUID.randomUUID().toString();val accountB=UUID.randomUUID().toString()
        // These tokens never reach a connection: the revoked-client assertion
        // must fail at its authorization guard before resolving any source URI.
        val sessionA=TeraboxSettings.Session(accountA,"unused-test-token",folder)
        val sessionB=TeraboxSettings.Session(accountB,"unused-test-token",folder)
        CloudUploadQueue(context).use{queue->
            check(queue.visibleRows().single().accountScope.isBlank())
            check(queue.summary().pending==1&&queue.summary().uploaded==0)
            check(queue.summary().lastError?.contains("explicit Open Platform target")==true)
            queue.recordAuthorization(accountA,folder,true)
            check(queue.nextBatch(10,System.currentTimeMillis(),sessionA).isEmpty()){
                "Migration silently assigned old receipts to the connected token"
            }
            queue.enqueueAuthorized(name,accountA,folder)
            val first=queue.nextBatch(10,System.currentTimeMillis(),sessionA).single()
            check(first.state=="VERIFY_PENDING"&&!first.receiptValid)
            val proof=NduRemoteReceipt(folder+"/"+name,400L,8002L,"a".repeat(32),System.currentTimeMillis())
            check(runCatching{queue.uploaded(first,proof.copy(path=folder+"/Other/"+name))}.isFailure)
            check(runCatching{queue.uploaded(first,proof.copy(remoteMd5=null))}.isFailure)
            queue.uploaded(first,proof)
            check(queue.summary().uploaded==1&&queue.summary().pending==0)
            queue.recordAuthorization(accountB,folder,true)
            check(queue.nextBatch(10,System.currentTimeMillis(),sessionB).isEmpty())
            queue.enqueueAuthorized(name,accountB,folder)
            val second=queue.nextBatch(10,System.currentTimeMillis(),sessionB).single()
            check(!second.receiptValid){"Another account's receipt satisfied a new obligation"}
            queue.recordAuthorization(accountB,folder+"/Other",true)
            check(!queue.isRunnable(second))
            check(runCatching{queue.uploaded(second,proof)}.isFailure)
            queue.recordAuthorization(accountB,folder,false)
            check(!TeraboxSettings.stillAuthorized(context,sessionB))
            val revoked=runCatching{TeraboxUploader(context,sessionB).verifyHistoricalArtwork(name,folder+"/"+name)}.exceptionOrNull()
            check(revoked?.message?.contains("account or destination changed")==true)
            queue.recordAuthorization(accountB,folder,true)
            check(queue.isRunnable(second)){"Re-enabled identical target did not resume"}
            queue.cancel(second)
            queue.failed(second,"late failure")
            queue.enqueueAuthorized(name,accountB,folder)
            check(!queue.isRunnable(second))
            check(runCatching{queue.uploaded(second,proof)}.isFailure)
            queue.readableDatabase.rawQuery("SELECT state,remote_path,remote_fs_id,remote_md5 FROM uploads WHERE filename=? AND account_scope=''",arrayOf(name)).use{c->
                check(c.moveToFirst()&&c.getString(0)=="VERIFIED"&&c.getString(1)==folder+"/"+name&&c.getLong(2)==8001L&&c.getString(3)=="a".repeat(32))
            }
        }
        status("OPEN_PLATFORM_LEDGER_AUTHORIZATION_OK preserved legacy proof / explicit target / account isolation / hash and path / cancellation")
    }
}
