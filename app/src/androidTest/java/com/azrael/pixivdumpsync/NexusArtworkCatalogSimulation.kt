package com.azrael.pixivdumpsync

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.provider.DocumentsContract
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.FusionSmartCollections
import com.ailm.android.runtime.LocalRepository
import com.ailm.android.runtime.NexusArtworkCatalogEntry
import com.ailm.android.runtime.NexusArtworkCatalogStore
import com.ailm.android.runtime.ScanMetadata
import com.ailm.android.runtime.StorageNode
import com.asterion.nexus.NexusNamingCharacters
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException

/** Real account-index → Core SQLite intake. These originals do not exist:
 * metadata registration must not need a resolver read, network or image file. */
internal object NexusArtworkCatalogSimulation {
    private class FixtureContext(base: Context) : ContextWrapper(base) {
        private val prefix = "nexus-catalogue-test-" + java.util.UUID.randomUUID() + "-"
        private val preferences = mutableSetOf<String>()
        private val databases = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String) = baseContext.getDatabasePath(prefix + name)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            preferences += prefix + name
            return baseContext.getSharedPreferences(prefix + name, mode)
        }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase {
            databases += prefix + name
            return baseContext.openOrCreateDatabase(prefix + name, mode, factory)
        }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase {
            databases += prefix + name
            return baseContext.openOrCreateDatabase(prefix + name, mode, factory, errorHandler)
        }
        fun dispose() {
            databases.forEach { baseContext.deleteDatabase(it) }
            preferences.forEach { baseContext.deleteSharedPreferences(it) }
        }
    }

    fun run(instrumentation: Instrumentation, status: (String) -> Unit) {
        val context = FixtureContext(instrumentation.targetContext)
        val accounts = listOf("12d452cd-0000-4000-8000-000000000001", "12d452cd-0000-4000-8000-000000000002")
        val a = accounts[0]; val b = accounts[1]
        var core = LocalDatabase(context, "catalogue-core.db")
        try {
            for (account in accounts) {
                context.getSharedPreferences("fg_terabox_account_slots", 0).edit().putString(account, "Fixture").commit()
                context.getSharedPreferences("fg_terabox_secure_" + account, 0).edit()
                    .putString("preview_scope", account).putString("ndus", "fixture").putString("iv", "fixture").commit()
            }
            fun root(account: String, path: String = "/") = FgTeraboxDocumentsProvider.folderUriForAccount(account, path).toString()
            fun uri(account: String, path: String, size: Long = 1234) = FgTeraboxDocumentsProvider.uriForAccount(account, path, size).toString()
            fun index(account: String) = FgTeraboxSearchIndex(context, FgTeraboxClient.forScope(context, account), account, null)
            index(a).use { fixture ->
                val db = fixture.writableDatabase
                db.beginTransaction()
                try {
                    for (account in accounts) {
                        db.execSQL("INSERT INTO accounts(scope,active,building,indexed,completed_at) VALUES(?,1,0,?,?)",
                            arrayOf(account, if (account == a) 612 else 3, System.currentTimeMillis()))
                        val paths = if (account == a) (0 until 600).map { "/Art/" + it.toString().padStart(4, '0') + ".jpg" } +
                            listOf("/Art/\uE000.jpg", "/Art/😀.jpg") + (0 until 10).map { "/Hidden/$it.jpg" }
                        else (0 until 3).map { "/Art/" + it.toString().padStart(4, '0') + ".jpg" }
                        for ((position, path) in paths.withIndex()) db.execSQL(
                            "INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,fs_id) VALUES(?,1,?,?,?,'image',0,1234,1000,?,?,?)",
                            arrayOf(account, path, path.substringAfterLast('/'), path.lowercase(), path.substringBeforeLast('/'), "a".repeat(32), position + 10))
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            // The Home sample is taken from the same real SQLite metadata,
            // not from registry originals or fabricated content.
            val homeA=FgTeraboxSearchIndex.cachedHomeMedia(context,FgTeraboxClient.forScope(context,a),"image",6)
            val homeB=FgTeraboxSearchIndex.cachedHomeMedia(context,FgTeraboxClient.forScope(context,b),"image",6)
            check(homeA.size==6&&homeB.size==3){"Home selection is empty or unbounded"}
            check(homeA.all{it.scope==a&&it.uri()==FgTeraboxDocumentsProvider.uriForAccount(a,it.path,it.size)})
            check(homeB.all{it.scope==b&&it.uri()==FgTeraboxDocumentsProvider.uriForAccount(b,it.path,it.size)})
            check(FgTeraboxSearchIndex.cachedHomeMedia(context,FgTeraboxClient.forScope(context,b),"video",4).isEmpty()){"Home invented missing videos"}
            status("HOME_CATALOGUE_SCOPE_OK bounded real metadata selection, exact account URI and no invented media")
            // Full folder browsing must use its saved keyset rather than
            // issuing provider requests for every expired page.
            index(a).use{fixture->
                check(fixture.retainedDirectoryPage("/Art","",100,0)==null)
                fixture.writableDatabase.execSQL("INSERT INTO directory_checks(scope,path,checked_at) VALUES(?,?,?)",
                    arrayOf(a,"/Art",System.currentTimeMillis()))
            }
            val retainedPaths=mutableListOf<String>()
            var retainedAfter=""
            var retainedGeneration=0
            do{
                val page=index(a).use{fixture->
                    checkNotNull(fixture.retainedDirectoryPage("/Art",retainedAfter,100,retainedGeneration))
                }
                check(page.rows.all{it.scope==a&&it.parent=="/Art"})
                retainedPaths+=page.rows.map{it.path}
                retainedGeneration=page.generation
                retainedAfter=page.nextAfter?:""
            }while(retainedAfter.isNotEmpty())
            check(retainedPaths.size==602&&retainedPaths.distinct().size==602)
            check(retainedPaths.takeLast(2)==listOf("/Art/\uE000.jpg","/Art/😀.jpg"))
            index(b).use{fixture->
                check(fixture.retainedDirectoryPage("/Art","",100,0)==null)
            }
            index(a).use{fixture->
                val gen=fixture.queueRetainedDirectoryRefresh("/Art")
                check(gen==retainedGeneration)
                fixture.writableDatabase.execSQL("UPDATE pending SET page=4 WHERE scope=? AND generation=? AND path=?",
                    arrayOf(a,gen,"/Art"))
                check(fixture.queueRetainedDirectoryRefresh("/Art")==gen)
                fixture.readableDatabase.rawQuery("SELECT page FROM pending WHERE scope=? AND generation=? AND path=?",
                    arrayOf(a,gen.toString(),"/Art")).use{c->check(c.moveToFirst()&&c.getInt(0)==4)}
                checkNotNull(fixture.retainedDirectoryPage("/Art","",100,0))
                fixture.writableDatabase.execSQL("DELETE FROM pending WHERE scope=? AND generation=? AND path=?",
                    arrayOf(a,gen,"/Art"))
                fixture.writableDatabase.execSQL("UPDATE accounts SET building=0 WHERE scope=?",arrayOf(a))
            }
            status("DIRECTORY_RETAINED_KEYSET_OK 602 saved folder entries across reopened databases; refresh retains pending cursor and baseline")
            val initialRepository = LocalRepository(core)
            initialRepository.registerFolder(root(a, "/Hidden"), false)
            val oldDirect = android.net.Uri.parse(uri(a, "/Art/0000.jpg", 1000))
            val tree = DocumentsContract.buildTreeDocumentUri(FgTeraboxDocumentsProvider.AUTHORITY,
                DocumentsContract.getDocumentId(android.net.Uri.parse(root(a))))
            val oldUri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(oldDirect)).toString()
            val originalId = initialRepository.upsertImage(StorageNode(oldUri, "0000.jpg", false, 1000, 900, root(a)), root(a), 10, 10,
                ScanMetadata(null, null, null, 900, 1000, "jpg", "image/jpeg", null, null, null, "Art", "/Art/0000.jpg", 10),
                tagsText = "owner-correction", detectRename = false).imageId
            core.writableDatabase.execSQL("UPDATE images SET rating=87 WHERE image_id=?", arrayOf(originalId))
            core.writableDatabase.execSQL("INSERT INTO review_items(image_uri,image_id,status,review_type,reason,last_updated_ms) VALUES(?,?,'pending','visual_observation_review','Fixture',1)", arrayOf(oldUri, originalId))
            var store = NexusArtworkCatalogStore(core)
            store.connectedAccounts(accounts)
            fun entries(account: String, rows: List<FgTeraboxSearchIndex.ArtworkMetadata>) = rows.map {
                NexusArtworkCatalogEntry(account, it.path, it.fsId, uri(account, it.path, it.size), root(account),
                    root(account, it.parent), it.name, "image/jpeg", it.size, it.modified, it.checksum,
                    intakeRevision=it.revision, removed=it.removed)
            }
            index(a).use { source ->
                val generation = source.prepareArtworkCatalog { true }
                check(generation == 1)
                val cursor = store.beginAccount(a, generation)
                val page = entries(a, source.artworkMetadataPage(generation, cursor, 256))
                check(page.size == 256)
                var checks = 0
                val stopped = runCatching { store.importPage(a, generation, cursor, page) { ++checks < 7 } }.exceptionOrNull()
                check(stopped is InterruptedIOException)
                check((store.statistics()["core_total_images"] as Number).toInt() == 1) { "Interrupted page committed partial identities" }
                check(store.beginAccount(a, generation).isEmpty()) { "Interrupted page advanced its durable cursor" }
                val first = store.importPage(a, generation, cursor, page)
                check(first.registered == 255)
                core.close()
                core = LocalDatabase(context, "catalogue-core.db")
                store = NexusArtworkCatalogStore(core)
                check(store.beginAccount(a, generation) == first.cursor) { "Process restart lost the committed intake cursor" }
                var after = first.cursor
                var pageCount = 1
                while (true) {
                    val next = source.artworkMetadataPage(generation, after, 256)
                    if (next.isEmpty()) break
                    after = store.importPage(a, generation, after, entries(a, next)).cursor
                    pageCount++
                    check(pageCount <= 4)
                }
                check(pageCount == 3) { "Metadata intake stopped at the visible search-page cap" }
                store.finishAccount(a, generation)
            }
            fun consume(account: String) = index(account).use { source ->
                val generation = source.prepareArtworkCatalog { true }
                var cursor = store.beginAccount(account, generation)
                while (true) {
                    val page = source.artworkMetadataPage(generation, cursor, 256)
                    if (page.isEmpty()) break
                    cursor = store.importPage(account, generation, cursor, entries(account, page)).cursor
                }
                store.finishAccount(account, generation)
            }
            consume(b)
            check((store.statistics()["core_total_images"] as Number).toInt() == 605)
            check((store.statistics()["core_eligible_pending"] as Number).toInt() == 605)
            fun imageId(account: String, path: String) = core.readableDatabase.rawQuery(
                "SELECT image_id FROM nexus_artwork_catalog_bindings WHERE account=? AND path=?", arrayOf(account, path),
            ).use { check(it.moveToFirst()); it.getInt(0) }
            check(imageId(a, "/Art/0000.jpg") == originalId)
            check(imageId(b, "/Art/0000.jpg") != originalId) { "Identical bytes in another account inherited a Core identity" }
            val repository = LocalRepository(core)
            val selected = repository.getImageRecordsByIds(listOf(originalId)).single()
            check(selected.uri == uri(a, "/Art/0000.jpg") && selected.tagsText == "owner-correction")
            check(repository.reviewQueue().first()["uri"] == selected.uri)
            // Real Core metadata in a rolled-back fixture transaction. No
            // cloud request, move, deletion or extra grant is performed.
            val dbMove=core.writableDatabase
            dbMove.beginTransaction()
            try{
                dbMove.execSQL("INSERT INTO fusion_series(series_code,canonical_title,aliases_json,created_at_ms,updated_at_ms) VALUES('fixture-search','Main series','[\"Searchable series alias\"]',1,1)")
                for(number in 100..128){
                    val key="pick-$number"
                    dbMove.execSQL("INSERT INTO fusion_characters(character_id,primary_series_code,canonical_name,localized_name,romaji_name,created_at_ms,updated_at_ms) VALUES(?,'fixture-search',?,?,?,1,1)",
                        arrayOf(key,"Twin","同名$number","Futari$number"))
                    dbMove.execSQL("INSERT INTO fusion_character_aliases(character_id,alias_value) VALUES(?,?)",
                        arrayOf(key,"Étoile %_$number"))
                }
                val firstPage=NexusNamingCharacters.page(dbMove,"searchable series alias")
                check(firstPage.entries.size==24&&firstPage.next&&!firstPage.previous)
                val lastPage=NexusNamingCharacters.page(dbMove,"searchable series alias",firstPage.entries.last().id)
                check(lastPage.entries.size==5&&lastPage.previous&&!lastPage.next)
                check(NexusNamingCharacters.page(dbMove,"searchable series alias",lastPage.entries.first().id,true)==firstPage)
                for(term in listOf("Ｅ\u0301toile %_107","同名107","futari107","PICK-107"))
                    check(NexusNamingCharacters.page(dbMove,term).entries.single().id=="pick-107")
                check(NexusNamingCharacters.page(dbMove,"%_X").entries.isEmpty())
                // A representation can change under the same path, length
                // and modification date. Old cards must cease to authorize it.
                val collections=FusionSmartCollections(core)
                val album=collections.create("Card proof",null)
                collections.add(album,originalId)
                val card=collections.page(album).entries.single()
                check(card.cloud==FusionSmartCollections.Cloud(a,"/Art/0000.jpg",10L,"a".repeat(32)))
                check(collections.manualCover(album,originalId)==card&&collections.stillVisible(card))
                fun setChecksum(value:String)=dbMove.execSQL(
                    "UPDATE nexus_artwork_catalog_bindings SET checksum=? WHERE image_id=?",arrayOf(value,originalId))
                setChecksum("c".repeat(32))
                check(!collections.stillVisible(card))
                check(collections.directEntry(selected.uri)?.cloud?.md5=="c".repeat(32))
                setChecksum("")
                check(collections.manualCover(album,originalId)==null&&collections.page(album).entries.isEmpty())
                setChecksum("a".repeat(32))
                check(collections.stillVisible(card)&&collections.manualCover(album,originalId)==card)
                dbMove.execSQL("UPDATE images SET filename=? WHERE image_id=?",arrayOf("ＣＡＦÉ-ΟΣ%_.jpg",originalId))
                val literal=com.ailm.android.runtime.FusionCollectionOrder.View("Name A–Z","cafe\u0301-οσ%_",null,null)
                check(collections.page(album,view=literal).entries.single().imageId==originalId)
                check(collections.visibleCount(collections.list().single{it.id==album},literal)==1L)
                dbMove.execSQL("UPDATE images SET filename=? WHERE image_id=?",arrayOf(card.filename,originalId))
                val sha="d".repeat(64)
                dbMove.execSQL("INSERT OR REPLACE INTO fusion_image_fingerprints(image_id,sha256,source_size_bytes,source_modified_ms,updated_at_ms) VALUES(?,?,1234,1000,1)",
                    arrayOf(originalId,sha))
                val copy=NexusArtworkCatalogStore.Relocation(originalId,a,10,1234,"a".repeat(32),sha,
                    selected.uri,uri(a,"/Filed/Name 1.jpg"),root(a,"/Filed"),root(a,"/Filed"))
                check(store.permitsRelocation(copy))
                check(!store.permitsRelocation(copy.copy(objectId=11)))
                check(!store.permitsRelocation(copy.copy(sha="a".repeat(64))))
                check(!store.permitsRelocation(copy.copy(newUri=uri(a,"/Hidden/Name 1.jpg"),
                    folderUri=root(a,"/Hidden"),parentUri=root(a,"/Hidden"))))
                check(!store.permitsRelocation(copy.copy(newUri=uri(a,"/Art/0001.jpg"),
                    folderUri=root(a,"/Art"),parentUri=root(a,"/Art"))))
                check(store.reconcileRelocation(copy,"Name 1.jpg",2000))
                check(!store.permitsRelocation(copy))
                check(imageId(a,"/Filed/Name 1.jpg")==originalId)
                check(store.reconcileRelocation(copy,"Name 1.jpg",2000))
                val reverse=copy.copy(oldUri=copy.newUri,newUri=selected.uri,
                    folderUri=root(a),parentUri=root(a,"/Art"))
                check(store.permitsRelocation(reverse))
                check(store.reconcileRelocation(reverse,selected.relativePath,3000))
                check(imageId(a,"/Art/0000.jpg")==originalId)
                val restored=repository.getImageRecordsByIds(listOf(originalId)).single()
                check(restored.uri==selected.uri&&restored.modifiedAtMs==3000L&&
                    restored.tagsText=="owner-correction"&&store.permitsRelocation(copy))
            }finally{dbMove.endTransaction()}
            check(core.readableDatabase.rawQuery("SELECT rating FROM images WHERE image_id=?", arrayOf(originalId.toString())).use { it.moveToFirst(); it.getInt(0) } == 87)
            for ((path, state) in listOf("/Art/0001.jpg" to "complete", "/Art/0002.jpg" to "failed",
                "/Art/0003.jpg" to "retry_required", "/Art/0004.jpg" to "complete")) {
                val id = imageId(a, path)
                core.writableDatabase.execSQL("INSERT OR REPLACE INTO fusion_image_fingerprints(image_id,source_size_bytes,updated_at_ms) VALUES(?,1234,1000)", arrayOf(id))
                core.writableDatabase.execSQL("INSERT OR REPLACE INTO fusion_automation_state(image_id,state,source_modified_at_ms,updated_at_ms) VALUES(?,?,1000,1000)", arrayOf(id, state))
            }
            check((store.statistics()["core_eligible_pending"] as Number).toInt() == 603)
            NexusCatalogueEligibilityFixture.verify(core)
            consume(a)
            check((store.statistics()["core_total_images"] as Number).toInt() == 605) { "Repeated intake duplicated original records" }
            store.connectedAccounts(listOf(a))
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 602) { "Disconnected account remained eligible" }
            NexusCatalogueEligibilityFixture.verify(core)
            store.connectedAccounts(accounts)
            repository.setFolderEnabled(root(a), false)
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 3) { "Disabled account root remained eligible" }
            NexusCatalogueEligibilityFixture.verify(core)
            repository.setFolderEnabled(root(a), true)
            index(a).use { source ->
                // A provider replacing one path cannot transfer old recognition
                // to that object, nor block the other 601 authorized originals.
                source.writableDatabase.execSQL("UPDATE objects SET fs_id=90000 WHERE scope=? AND path='/Art/0000.jpg'", arrayOf(a))
            }
            consume(a)
            check((store.statistics()["catalogue_conflicts"] as Number).toInt() == 1)
            check(store.hasSourceConflict(originalId))
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 604)
            NexusCatalogueEligibilityFixture.verify(core)
            check(repository.reviewQueue().first()["uri"] == "") { "Review opened a replaced object as the old original" }
            check(repository.getImageRecordsByIds(listOf(originalId)).single().tagsText == "owner-correction")
            index(a).use { source ->
                source.writableDatabase.execSQL("UPDATE objects SET fs_id=10,size=4096,checksum=? WHERE scope=? AND path='/Art/0000.jpg'", arrayOf("b".repeat(32), a))
            }
            consume(a)
            check((store.statistics()["catalogue_conflicts"] as Number).toInt() == 0)
            check(!store.hasSourceConflict(originalId))
            check(imageId(a, "/Art/0000.jpg") == originalId)
            check(repository.reviewQueue().first()["uri"] == uri(a, "/Art/0000.jpg", 4096))
            check(core.readableDatabase.rawQuery("SELECT state FROM fusion_automation_state WHERE image_id=?", arrayOf(originalId.toString())).use { it.moveToFirst(); it.getString(0) } == "pending")
            // A newly disabled child scope must affect the next batch without
            // waiting for another metadata scan or changing account-root rows.
            repository.registerFolder(root(a, "/Art"), false)
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 3)
            repository.setFolderEnabled(root(a, "/Art"), true)
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 605)
            val disconnected = "12d452cd-0000-4000-8000-000000000003"
            fun legacy(account: String, path: String, bytes: Long): Int {
                val location = uri(account, path, bytes)
                return repository.upsertImage(StorageNode(location, path.substringAfterLast('/'), false, bytes, 1000, root(account)),
                    root(account), 20, 20, ScanMetadata(null, null, null, 1000, bytes, "jpg", "image/jpeg", null, null, null, "Legacy", path, 20),
                    tagsText = "retained-legacy-correction", detectRename = false).imageId
            }
            val firstLegacy = legacy(a, "/Art/duplicate-legacy.jpg", 2000)
            val secondLegacy = legacy(a, "/Art/duplicate-legacy.jpg", 2001)
            val revokedLegacy = legacy(disconnected, "/Private/0.jpg", 2000)
            store.connectedAccounts(accounts)
            check(store.hasSourceConflict(firstLegacy) && store.hasSourceConflict(secondLegacy))
            check((store.statistics()["core_total_images"] as Number).toInt() == 608)
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 605) { "Ambiguous or disconnected legacy rows bypassed scope exclusion" }
            index(a).use { source ->
                source.writableDatabase.execSQL("INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,fs_id) VALUES(?,1,'/Art/duplicate-legacy.jpg','duplicate-legacy.jpg','duplicate-legacy.jpg','image',0,2000,1000,'/Art',?,99000)", arrayOf(a, "c".repeat(32)))
            }
            consume(a)
            check(store.hasSourceConflict(firstLegacy) && store.hasSourceConflict(secondLegacy))
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 605) { "One ambiguous legacy source blocked unrelated originals" }
            check(repository.getImageRecordsByIds(listOf(firstLegacy, secondLegacy, revokedLegacy)).all { it.tagsText == "retained-legacy-correction" })
            store.connectedAccounts(emptyList())
            check((store.statistics()["core_eligible_all"] as Number).toInt() == 0) { "No connected accounts still admitted scoped cloud rows" }
            store.connectedAccounts(accounts)
            NexusCatalogueEligibilityFixture.verify(core)
            status("CATALOGUE_CORE_INTAKE_OK 605 scoped originals; full Unicode keyset paging; atomic cancellation/restart; selected-image adoption; disabled/disconnected exclusion; replacement isolation; current Review URI")
            // Partial and complete intake may observe the same provider
            // generation. A vanished row from the partial pass cannot count
            // as proof of presence in the later completed snapshot.
            val vanishedId = imageId(b, "/Art/0002.jpg")
            fun bindingAuthorized(id: Int) = core.readableDatabase.rawQuery(
                "SELECT authorized FROM nexus_artwork_catalog_bindings WHERE image_id=?", arrayOf(id.toString()),
            ).use { check(it.moveToFirst()); it.getInt(0) == 1 }
            index(b).use { source ->
                val generation = source.prepareArtworkCatalog { true }
                val partialCursor = store.beginAccount(b, generation, partial = true)
                check(partialCursor.isEmpty())
                val page = entries(b, source.artworkMetadataPage(generation, partialCursor, 256))
                check(page.size == 3)
                store.importPage(b, generation, partialCursor, page)
                check(runCatching { store.finishAccount(b, generation) }.isFailure) {
                    "A partial generation was allowed to finalize reconciliation"
                }
                check(bindingAuthorized(vanishedId))
                source.writableDatabase.execSQL("DELETE FROM objects WHERE scope=? AND generation=? AND path='/Art/0002.jpg'",
                    arrayOf(b, generation))
                val completeCursor = store.beginAccount(b, generation)
                check(completeCursor.isEmpty()) { "Complete intake reused the partial cursor" }
                check(bindingAuthorized(vanishedId)) { "Beginning complete intake prematurely revoked an unseen binding" }
                val remaining = entries(b, source.artworkMetadataPage(generation, completeCursor, 256))
                check(remaining.size == 2)
                store.importPage(b, generation, completeCursor, remaining)
                store.finishAccount(b, generation)
            }
            check(!bindingAuthorized(vanishedId)) { "Partial evidence falsely survived complete reconciliation" }
            check(bindingAuthorized(imageId(b, "/Art/0000.jpg")) && bindingAuthorized(imageId(b, "/Art/0001.jpg")))
            check(repository.getImageRecordsByIds(listOf(vanishedId)).size == 1) { "Reconciliation deleted the prior original record" }
            status("CATALOGUE_PARTIAL_RECONCILIATION_OK partial completion refused, absent original revoked only after complete intake, historical identity preserved")
            // No provider access is required by this fixture: every pending
            // directory task is durably deferred beyond the current clock.
            index(b).use{source->
                val db=source.writableDatabase
                db.beginTransactionNonExclusive()
                try{
                    db.execSQL("UPDATE accounts SET building=2,intake_revision=1,error='Folder retry pending' WHERE scope=?",arrayOf(b))
                    db.execSQL("INSERT INTO pending(scope,generation,path,page,attempts,retry_at,error) VALUES(?,2,'/Blocked',3,2,?,'Fixture directory failure')",
                        arrayOf(b,System.currentTimeMillis()+600_000L))
                    db.execSQL("INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,fs_id,intake_revision) VALUES(?,2,'/Art/Z.jpg','Z.jpg','z.jpg','image',0,1234,1000,'/Art',?,77001,1)",
                        arrayOf(b,"d".repeat(32)))
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                val partial=source.prepareArtworkCatalogSlice{true}
                check(partial.generation==2&&!partial.complete&&partial.reason.contains("awaiting retry"))
                check(source.currentGeneration()==1&&!source.artworkCatalogComplete(2))
                val firstCursor=store.beginDeltaAccount(b,2)
                val first=entries(b,source.artworkMetadataDeltaPage(2,firstCursor.revision,firstCursor.path,256))
                check(first.size==1&&first.single().path=="/Art/Z.jpg")
                val result=store.importDeltaPage(b,2,firstCursor,first)
                val saved=NexusArtworkCatalogStore.DeltaCursor.parse(result.cursor)
                check(saved.revision==1L&&saved.path=="/Art/Z.jpg")
                // A later committed page contains an earlier filename.
                db.execSQL("UPDATE accounts SET intake_revision=2 WHERE scope=?",arrayOf(b))
                db.execSQL("INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,fs_id,intake_revision) VALUES(?,2,'/Art/A.jpg','A.jpg','a.jpg','image',0,1234,1000,'/Art',?,77002,2)",
                    arrayOf(b,"e".repeat(32)))
                check(store.beginDeltaAccount(b,2)==saved){"Partial cursor lost on next preparation"}
                val later=entries(b,source.artworkMetadataDeltaPage(2,saved.revision,saved.path,256))
                check(later.size==1&&later.single().path=="/Art/A.jpg")
                val next=NexusArtworkCatalogStore.DeltaCursor.parse(store.importDeltaPage(b,2,saved,later).cursor)
                check(source.artworkMetadataDeltaPage(2,next.revision,next.path,256).isEmpty())
                check(runCatching{store.finishAccount(b,2)}.isFailure)
                check(bindingAuthorized(imageId(b,"/Art/0000.jpg"))){"Deferred catalogue revoked previous recognized artwork"}
                var finalized=false
                check(!source.finalizeArtworkCatalog(2,partial.revision){finalized=true}&&!finalized)
            }
            status("CATALOGUE_DELTA_RETRY_OK deferred page retained, prior generation searchable, earlier-sorting late row imported once, incomplete finalization rejected")
            // The production stable-generation path must persist its high-water
            // cursor even after a completed intake and a Core database reopen.
            index(a).use { source ->
                val gen=source.currentGeneration()
                check(gen==1)
                var cursor=store.beginStableDeltaAccount(a,gen)
                while(true){
                    val page=source.artworkMetadataChangesPage(gen,cursor.revision,cursor.path,256)
                    if(page.isEmpty()) break
                    cursor=NexusArtworkCatalogStore.DeltaCursor.parse(store.importDeltaPage(a,gen,cursor,entries(a,page)).cursor)
                }
                val db=source.writableDatabase
                val revision=db.rawQuery("SELECT intake_revision FROM accounts WHERE scope=?",arrayOf(a)).use {
                    check(it.moveToFirst()); it.getLong(0)
                }
                check(source.finalizeArtworkCatalog(gen,revision){store.finishStableDeltaAccount(a,gen,revision)})
                core.close()
                core=LocalDatabase(context,"catalogue-core.db")
                store=NexusArtworkCatalogStore(core)
                check(store.stableDeltaAlreadyComplete(a,gen,revision))
                val after=store.beginStableDeltaAccount(a,gen)
                check(source.artworkMetadataChangesPage(gen,after.revision,after.path,256).isEmpty()){
                    "Unchanged catalogue replayed on reopen"
                }
                val added="/Art/0-new.jpg"
                db.beginTransactionNonExclusive()
                try{
                    db.execSQL("UPDATE accounts SET intake_revision=?,indexed=indexed+1 WHERE scope=?",arrayOf(revision+1,a))
                    db.execSQL("INSERT INTO objects(scope,generation,path,name,needle,kind,folder,size,modified,parent,checksum,fs_id,intake_revision) VALUES(?,? ,?,'0-new.jpg','0-new.jpg','image',0,1234,1000,'/Art',?,88001,?)",
                        arrayOf(a,gen,added,"f".repeat(32),revision+1))
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                val one=source.artworkMetadataChangesPage(gen,after.revision,after.path,256)
                check(one.size==1&&one.single().path==added&&!one.single().removed)
                val next=NexusArtworkCatalogStore.DeltaCursor.parse(store.importDeltaPage(a,gen,after,entries(a,one)).cursor)
                val newId=imageId(a,added)
                check(bindingAuthorized(newId))
                // Simulate the confirmed deletion callback, not an absent or failed listing.
                source.noteDeleted(a,added)
                val removal=source.artworkMetadataChangesPage(gen,next.revision,next.path,256)
                check(removal.size==1&&removal.single().removed&&removal.single().fsId==88001L)
                store.importDeltaPage(a,gen,next,entries(a,removal))
                check(!bindingAuthorized(newId))
                check(LocalRepository(core).getImageRecordsByIds(listOf(newId)).size==1)
                check(bindingAuthorized(imageId(a,"/Art/0001.jpg")))
                check(source.currentGeneration()==gen)
            }
            status("CATALOGUE_STABLE_REVISION_OK restart skips unchanged records, new earlier-sorting record ingested once, confirmed deletion preserves history")
            index(a).use { source ->
                val db=source.writableDatabase
                val gen=source.currentGeneration()
                fun accountStats()=db.rawQuery("SELECT intake_revision,indexed,active FROM accounts WHERE scope=?",arrayOf(a)).use {
                    check(it.moveToFirst()); Triple(it.getLong(0),it.getLong(1),it.getInt(2))
                }
                val incoming="/Art/new-incoming.webp"
                val row=org.json.JSONObject().put("path",incoming).put("server_filename","new-incoming.webp")
                    .put("isdir",0).put("size",1234L).put("server_mtime",1700000000L).put("fs_id",99001L).put("md5","c".repeat(32))
                val listing=org.json.JSONArray().put(row)
                val before=accountStats()
                check(source.ingestIncoming("/Art",-1,listing)==1)
                val inserted=accountStats()
                check(inserted.first==before.first+1&&inserted.second==before.second+1&&inserted.third==gen)
                check(source.ingestIncoming("/Art",-1,listing)==0&&accountStats()==inserted)
                check(source.ingestIncoming("/Art",3,listing)==0)
                check(source.ingestIncoming("/Art",-1,listing)==0&&accountStats()==inserted)
                db.rawQuery("SELECT listing_page FROM objects WHERE scope=? AND generation=? AND path=?",arrayOf(a,gen.toString(),incoming)).use{
                    check(it.moveToFirst()&&it.getInt(0)==3){"Incoming order overwrote folder page hint"}
                }
                source.noteMoved(a,incoming,"/Art/new-incoming.bin")
                val removed=source.artworkMetadataChangesPage(gen,inserted.first,"\uFFFF",256)
                check(removed.size==1&&removed.single().removed&&removed.single().path==incoming)
                db.rawQuery("SELECT kind,fs_id FROM objects WHERE scope=? AND generation=? AND path=?",arrayOf(a,gen.toString(),"/Art/new-incoming.bin")).use{
                    check(it.moveToFirst()&&it.getString(0)=="file"&&it.getLong(1)==99001L)
                }
                check(accountStats().second==inserted.second&&source.currentGeneration()==gen)
            }
            status("CATALOGUE_LIVE_INTAKE_OK fresh observations deduplicate, incoming page order isolated, changed file type retires old artwork location")
        } finally { core.close(); context.dispose() }
    }
}
