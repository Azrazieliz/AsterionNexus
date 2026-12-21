package com.ailm.android.runtime

import android.content.Context
import java.util.UUID

/** Exercise the real keyset and count against isolated SQLite rows.
 * Neither original bytes nor connected accounts are opened. */
object AutomationOutageFixture {
    fun verify(context: Context) {
        val name = "offline-automation-" + UUID.randomUUID() + ".sqlite"
        try {
            LocalDatabase(context, name).use { database ->
                val db = database.writableDatabase
                val store = FusionResolutionStore(database)
                for (id in 1..7) {
                    val uri = when (id) {
                        1, 3 -> "content://com.asterion.nexus.terabox.documents/document/$id"
                        5 -> "terabox://open?path=fixture"
                        else -> "content://fixture/item/$id"
                    }
                    db.execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,
                        modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,'fixture',99,10,7,10)""",
                        arrayOf(id, uri, "fixture-$id.jpg"))
                    if (id <= 5) store.markAutomationState(id, "retry_required", false, false, false)
                }
                db.execSQL("UPDATE images SET active=0 WHERE image_id=7")
                for ((force, failed) in listOf(false to false, true to false, false to true)) {
                    var pass = AutomationSourcePolicy.Cursor(AutomationSourcePolicy.Key(-1L, 0))
                    fun batch(others: Boolean) = store.automationImageBatch(force, pass.main.order,
                        pass.main.id, 16, failed, pass.independent, others).map { it.imageId }
                    check(batch(false).first() == 1)
                    check(batch(true) == if (failed) listOf(2, 4) else listOf(2, 4, 6))
                    for (id in listOf(2, 4))
                        pass = pass.advance(AutomationSourcePolicy.Key(7L, id), true, false)
                    val after = if (failed) listOf(1, 3, 5) else listOf(1, 3, 5, 6)
                    check(batch(false) == after)
                    check(store.countAutomationImages(force, failed, pass = pass) == after.size)
                    for (id in after) {
                        check(batch(false).first() == id)
                        pass = pass.advance(AutomationSourcePolicy.Key(7L, id), false, id % 2 == 1)
                    }
                    check(batch(false).isEmpty())
                    check(store.countAutomationImages(force, failed, pass = pass) == 0)
                }
                // The ordinary pass can bypass one held account without
                // granting it, revoking it, or marking any sibling attempted.
                val held="11111111-1111-1111-1111-111111111111"
                val ready="22222222-2222-2222-2222-222222222222"
                for(account in listOf(held,ready))
                    db.execSQL("INSERT INTO nexus_artwork_catalog_accounts(account,authorized) VALUES(?,1)",arrayOf(account))
                for((id,account) in listOf(1 to held,3 to ready))
                    db.execSQL("""INSERT INTO nexus_artwork_catalog_bindings(image_id,account,path,remote_id,checksum)
                        VALUES(?,?,'/selected',?,?)""",arrayOf(id,account,id,"a".repeat(32)))
                val mask=setOf(ready)
                fun page(after:Int,allowed:Set<String>?)=store.automationImageBatch(false,7L,after,16,
                    false, checkedAccounts=allowed).map{it.imageId}
                check(page(0,mask)==listOf(2,3,4,6))
                check(page(3,mask)==listOf(4,6))
                check(1 in page(0,null) && 5 in page(0,null))
                check(runCatching{store.automationImageBatch(true,7L,0,16,false,checkedAccounts=mask)}.isFailure)
                check(runCatching{store.automationImageBatch(false,7L,0,16,true,checkedAccounts=mask)}.isFailure)

                // A previous attempt at this import position is not a new
                // revision. Durable intake then changes the same original
                // with the same import key; only the healthy account wakes.
                val cursor=AutomationSourcePolicy.Key(7L,4)
                check(!store.hasChangedCheckedPrefix(cursor,mask))
                store.markAutomationState(1,"pending",false,false,false)
                check(!store.hasChangedCheckedPrefix(cursor,mask))
                db.execSQL("UPDATE images SET modified_at_ms=11 WHERE image_id=3")
                db.execSQL("UPDATE nexus_artwork_catalog_bindings SET checksum=? WHERE image_id=3",arrayOf("b".repeat(32)))
                store.markAutomationState(3,"pending",false,false,false)
                check(store.hasChangedCheckedPrefix(cursor,mask))
                check(3 !in page(cursor.id,mask))
                check(3 in page(0,mask))
                store.markAutomationState(3,"retry_required",false,false,true)
                check(!store.hasChangedCheckedPrefix(cursor,mask))
                check(1 in page(0,null))
                // Interruption after the independent SQLite Review save,
                // before progressing the separate preferences cursor.
                val before=AutomationSourcePolicy.Cursor(AutomationSourcePolicy.Key(7L,2))
                val after=before.advance(AutomationSourcePolicy.Key(7L,3),independentOnly=false,cloud=true)
                val step=AutomationSourcePolicy.CompletionStep(before,after)
                val ticket=CoreArtworkFallbackPolicy.Ticket(
                    CoreArtworkFallbackPolicy.Pin("a".repeat(64),"b".repeat(64)),revision=3L,generation=11L)
                val observedRevision="c".repeat(64)
                val referred=CoreAutomationCompletionStore.bindRevision(observedRevision,ticket,reviewed=true)
                check(referred!=CoreAutomationCompletionStore.bindRevision(observedRevision,ticket))
                check(referred!=CoreAutomationCompletionStore.bindRevision(observedRevision,ticket.copy(revision=4L),reviewed=true))
                check(referred==CoreAutomationCompletionStore.bindRevision(observedRevision,ticket.copy(generation=12L),reviewed=true))
                store.markAutomationState(3,"review_pending",true,false,true)
                CoreAutomationCompletionStore.save(db,11L,step,referred)
                val recovered=checkNotNull(CoreAutomationCompletionStore.pending(db,11L,before))
                check(recovered.reviewed && recovered.revision==referred && recovered.step==step)
                check(CoreAutomationCompletionStore.pending(db,12L,before)==null)
                check(CoreAutomationCompletionStore.pending(db,11L,after)==null)
                store.markAutomationState(3,"complete",true,true,false)
                val mislabeled=checkNotNull(CoreAutomationCompletionStore.pending(db,11L,before))
                check(!mislabeled.reviewed)
                check(mislabeled.revision!=CoreAutomationCompletionStore.bindRevision(observedRevision,ticket,mislabeled.reviewed))

            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
