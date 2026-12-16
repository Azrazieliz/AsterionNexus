package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.azrael.pixivdumpsync.NocturneDesign as Design
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** A SHA-only job from before source_location is not authority to choose
 * among Library copies. No automatic title, newest or local preference. */
internal object NexusTranslationCopies {
    fun soleId(db:SQLiteDatabase,sha:String):Long =
        db.rawQuery("SELECT id FROM locations WHERE sha256=? LIMIT 2",arrayOf(sha)).use{
            if(!it.moveToFirst())0L else {
                val id=it.getLong(0)
                if(id>0 && !it.moveToNext())id else 0L
            }
        }

    fun resolve(registry:NexusRegistry,sha:String,location:Long):NexusRegistry.Item?{
        val id=when{
            location>0->location
            location==0L->registry.retainedResultIndex().use{soleId(it.readableDatabase,sha)}
            else->0L
        }
        return if(id>0)registry.findLocation(id,sha) else null
    }

    fun selected(context:Context,uri:Uri):NexusRegistry.Item {
        val item=NexusLibraryProvider.selectedOriginal(context,uri)
        if(uri.getQueryParameter("location")==null){
            check(resolve(NexusRegistry(context),item.sha256,0L)?.locationId==item.locationId){
                "Open the intended Library copy to translate or review this book."
            }
        }
        return item
    }

    /** Called under the existing queue transaction, before an owner action
     * resumes a legacy job. Never edit a previously issued pairing. */
    fun retain(db:SQLiteDatabase,sha:String,location:Long){
        check(db.inTransaction() && location>0)
        db.execSQL("UPDATE jobs SET source_location=? WHERE sha=? AND source_location IS NULL",
            arrayOf(location,sha))
        check(db.rawQuery("SELECT 1 FROM jobs WHERE sha=? AND source_location=?",
            arrayOf(sha,location.toString())).use{it.moveToFirst()}){
            "Reopen the original used for this translation."
        }
    }

    data class Copy(val id:Long,val title:String,val kind:String,val account:String)
    fun choices(db:SQLiteDatabase,sha:String,anchor:Long):List<Copy>{
        require(anchor!=Long.MIN_VALUE)
        val order=if(anchor<0L)"id<? ORDER BY id DESC" else "id>? ORDER BY id"
        return db.rawQuery("""SELECT id,display_name,source_kind,account_key FROM locations
            WHERE sha256=? AND $order LIMIT 13""",arrayOf(sha,kotlin.math.abs(anchor).toString())).use{c->
            buildList{while(c.moveToNext())add(Copy(c.getLong(0),c.getString(1),c.getString(2),c.getString(3)))}
        }
    }

    /** Picking a row only opens its panel. Retry, resume or a language
     * decision there is what actually selects it for the next run. */
    fun choose(activity:Activity,sha:String){
        val app=activity.applicationContext
        val reader=Executors.newSingleThreadExecutor()
        val closed=AtomicBoolean(false)
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=Design.px(activity,16)
            setPadding(pad,pad/2,pad,pad)
            setBackgroundColor(Design.surface)
        }
        val scroll=ScrollView(activity).apply{addView(body)}
        val dialog=AlertDialog.Builder(activity).setTitle("Choose the original")
            .setView(scroll).setNegativeButton("Close",null).create()
        dialog.setOnDismissListener{closed.set(true);reader.shutdownNow()}
        fun live()=!closed.get() && dialog.isShowing && !activity.isFinishing && !activity.isDestroyed
        var busy=false
        fun load(anchor:Long,choice:Copy?=null){
            if(busy||!live())return
            busy=true
            reader.execute{
                val current=runCatching{
                    val job=checkNotNull(NexusTranslationQueue(app).cursorState(sha))
                    val registry=NexusRegistry(app)
                    if(job.location>0L) {
                        check(choice==null || choice.id==job.location)
                        // A missing bound copy is not an unbound job.
                        emptyList()
                    }else if(choice==null)registry.retainedResultIndex().use{choices(it.readableDatabase,sha,anchor)}
                    else{
                        val item=checkNotNull(registry.findLocation(choice.id,sha))
                        check(item.displayName==choice.title && item.sourceKind==choice.kind && item.accountKey==choice.account)
                        listOf(choice)
                    }
                }
                activity.runOnUiThread{
                    if(!live())return@runOnUiThread
                    busy=false
                    val page=current.getOrElse{
                        Toast.makeText(activity,"Translation changed. Refresh the list.",Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                        return@runOnUiThread
                    }
                    if(choice!=null){
                        dialog.dismiss()
                        NexusTranslationBrowser.open(activity,sha,choice.id)
                        return@runOnUiThread
                    }
                    if(page.isEmpty() && anchor==0L){
                        dialog.dismiss()
                        activity.startActivity(Intent(activity,NexusRecoveryActivity::class.java).putExtra("sha256",sha))
                        return@runOnUiThread
                    }
                    val rows=page.take(12).let{if(anchor<0)it.reversed() else it}
                    body.removeAllViews()
                    body.addView(Design.text(activity,"This earlier job didn’t record the copy. Open one below, then choose whether to resume. Nothing starts here.",
                        14f,Design.secondary))
                    fun action(label:String,run:()->Unit){
                        body.addView(Design.action(activity,label,false){run()},Design.lp(activity,6))
                    }
                    if(rows.isEmpty())action("Refresh copies"){load(0L)}
                    if(rows.isNotEmpty() && (anchor>0 || anchor<0 && page.size>12))
                        action("Previous copies"){load(-rows.first().id)}
                    rows.forEach{copy->
                        val source=if(copy.kind=="cloud-verified")"TeraBox" else "Library"
                        action(copy.title+"\n"+source+" · Copy #"+copy.id){load(anchor,copy)}
                    }
                    if(rows.isNotEmpty() && (anchor<0 || page.size>12))
                        action("More copies"){load(rows.last().id)}
                    scroll.scrollTo(0,0)
                }
            }
        }
        dialog.show()
        load(0L)
    }
}
