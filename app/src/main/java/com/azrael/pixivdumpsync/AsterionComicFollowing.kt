package com.azrael.pixivdumpsync

import android.app.Activity
import android.net.Uri
import android.widget.*
import com.azrael.galleryflow.SiteLoginActivity
import android.content.Intent
import com.azrael.galleryflow.SiteSession

/** Kuroha-style comic series archive list, reusing original ZIP download and retry queue. */
object AsterionComicFollowing {
    private val ui=NocturneDesign
    private fun allowed(link:String):Boolean=BookEntryPolicy.series(link.trim())
    fun render(a:Activity,parent:LinearLayout,refresh:()->Unit){
        val tasks=ChapterQueue(a).use{it.list().filterNot{job->
            !BookEntryPolicy.series(job.url)
        }}
        parent.addView(ui.text(a,"Comics · ZIP archives",21f,ui.white,true),ui.lp(a,13))
        val inputCard=ui.card(a)
        val input=EditText(a).apply{
            hint="Complete series URL"
            setSingleLine(true);textSize=14f
            setTextColor(ui.white);setHintTextColor(ui.secondary)
        }
        inputCard.addView(ui.text(a,"Toonily · MangaRead · Sushi-Scan · MangaDex",12f,ui.secondary))
        inputCard.addView(input,ui.lp(a,6))
        inputCard.addView(ui.action(a,"FOLLOW SERIES & BACKFILL",true){
            val address=input.text.toString().trim()
            if(!allowed(address)) {
                Toast.makeText(a,"Choose a complete supported series, not a single chapter or listing",
                    Toast.LENGTH_LONG).show()
                return@action
            }
            val title=Uri.parse(address).pathSegments.lastOrNull().orEmpty()
                .replace('-', ' ').replace('_',' ').ifBlank{"Comic series"}
            val added=ChapterQueue(a).use{it.enqueue(address,title,follow=true)}
            if(added){ChapterRecovery.ensure(a);ChapterArchives.start(a);refresh()}
            else Toast.makeText(a,"Already in your comics archive",Toast.LENGTH_SHORT).show()
        },ui.lp(a,8))
        parent.addView(inputCard,ui.lp(a,8))
        if(tasks.isEmpty())return
        parent.addView(ui.text(a,tasks.size.toString()+" series in your library",
            13f,ui.secondary),ui.lp(a,14))
        for(task in tasks.take(35)){
            val card=ui.card(a)
            val row=ui.row(a)
            val picture=ImageView(a).apply{
                scaleType=ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.ic_source_toonily)
            }
            row.addView(picture,LinearLayout.LayoutParams(ui.px(a,84),ui.px(a,104)))
            CreatorPreviews.sourceThumbnail(a,picture,task.url)
            val info=LinearLayout(a).apply{
                orientation=LinearLayout.VERTICAL
                setPadding(ui.px(a,13),0,0,0)
            }
            info.addView(ui.text(a,task.title,16f,ui.white,true))
            info.addView(ui.text(a,task.state.uppercase()+" · "+task.progress+"%",12f,
                if(task.state=="error")ui.danger else ui.secondary),ui.lp(a,5))
            if(!task.error.isNullOrBlank())
                info.addView(ui.text(a,task.error.take(135),11f,ui.danger),ui.lp(a,5))
            row.addView(info,LinearLayout.LayoutParams(0,-2,1f))
            card.addView(row)
            val live=Switch(a).apply{
                text="Sync new chapters";textSize=12f
                setTextColor(ui.white)
                isChecked=task.syncEnabled
                setOnCheckedChangeListener{_,enabled->
                    runCatching{
                        ChapterQueue(a).use{it.setSync(task.id,enabled)}
                        if(enabled)ChapterRecovery.ensure(a)
                    }.onFailure{
                        Toast.makeText(a,"The series changed. Check Downloads before retrying.",Toast.LENGTH_LONG).show()
                        refresh()
                    }
                }
            }
            card.addView(live,ui.lp(a,5))
            if(task.lastCheck>0L)card.addView(ui.text(a,
                "Last chapter-list check: "+
                java.text.DateFormat.getDateTimeInstance()
                    .format(java.util.Date(task.lastCheck)),
                11f,ui.secondary),ui.lp(a,3))
            val left=ui.action(a,if(task.state=="done")"BACKFILL AGAIN"
                else if(task.state=="error")"RETRY ZIP" else "CHECK / RESUME",false){
                if(task.state in setOf("done","paused","error"))ChapterArchives.resume(a,task.id)
                else ChapterArchives.start(a)
                refresh()
            }
            val host=BookEntryPolicy.host(task.url)
            if(host!=null)card.addView(ui.text(a,host+" · "+bookSession(a,task.url),
                12f,ui.secondary),ui.lp(a,5))
            val right=ui.action(a,if(host!=null&&SiteSession.bound(a,task.url))"Session" else "Sign in",false){
                a.startActivity(Intent(a,SiteLoginActivity::class.java)
                    .putExtra(SiteLoginActivity.EXTRA_URL,task.url))
            }
            if(host!=null)card.addView(ui.weighted(a,left,right),ui.lp(a,9))
            else card.addView(left,ui.lp(a,9))
            parent.addView(card,ui.lp(a,9))
        }
    }
}
