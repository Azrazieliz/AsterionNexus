package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.Toast
import com.asterion.videoflow.NetworkRoute
import com.asterion.videoflow.Scheduling
import com.asterion.videoflow.VideoCatalogScan
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoWatchCommands
import com.asterion.videoflow.VideoDiagnosticsReport
import com.asterion.videoflow.VideoEngine
import com.asterion.videoflow.WebDiscovery
import kotlin.concurrent.thread

/** First-class VideoFlow commands. Its original VideoDb, yt-dlp,
 * downloader services, cookies and transfer state remain untouched.
 * Shared by the primary shell and private compatibility destinations.
 */
internal object UnifiedVideoFlowFeatures {
    private val ui=NocturneDesign
    private fun notice(a:Activity,s:String){
        if(!a.isFinishing&&!a.isDestroyed)Toast.makeText(a,s,Toast.LENGTH_LONG).show()
    }
    private fun edit(a:Activity,hint:String,value:String="")=EditText(a).apply {
        this.hint=hint;setText(value);textSize=14f;minHeight=ui.px(a,48)
        setTextColor(ui.white);setHintTextColor(ui.secondary)
        background=ui.shape(a,ui.raised,12)
        setPadding(ui.px(a,12),ui.px(a,10),ui.px(a,12),ui.px(a,10))
    }
    private fun action(a:Activity,p:LinearLayout,label:String,click:()->Unit){
        p.addView(ui.action(a,label,false,click),ui.lp(a,8))
    }
    private fun pair(a:Activity,p:LinearLayout,left:String,right:String,
                     l:()->Unit,r:()->Unit){
        val row=ui.row(a)
        row.addView(ui.action(a,left,false,l),LinearLayout.LayoutParams(0,-2,1f))
        row.addView(ui.action(a,right,false,r),
            LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=ui.px(a,8)})
        p.addView(row,ui.lp(a,7))
    }
    fun urlEntry(a:Activity,p:LinearLayout,initial:String="",onDraft:(String)->Unit={},onAccepted:()->Unit={}){
        val card=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        card.addView(ui.text(a,"One video",18f,ui.white,true))
        card.addView(ui.text(a,"Enter the public video page. A saved receipt requires the complete original. Reviewing a link never enables monitoring.",
            13f,ui.secondary),ui.lp(a,5))
        val url=edit(a,"Video page or file link",initial).apply{
            setSingleLine(true)
            isSaveEnabled=false
            addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
                override fun afterTextChanged(s:android.text.Editable?){onDraft(s.toString())}
            })
        }
        card.addView(url,ui.lp(a,10))
        var submitting=false
        pair(a,card,"Review link","Paste",{
            val selected=url.text.toString().trim()
            if(selected.isBlank())url.error="Enter a link"
            else if(!submitting){
                if(a is com.asterion.nexus.NexusPremiumHomeActivity)a.reviewLink(selected)
                else a.startActivity(com.asterion.nexus.NexusSharedLink.forward(a,
                    Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT,selected)))
            }
        },{
            if(!submitting){
                val text=runCatching{
                    val clipboard=a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.primaryClip?.takeIf{it.itemCount>0}?.getItemAt(0)?.text?.toString()
                }.getOrNull()
                if(text.isNullOrBlank())notice(a,"No text available to paste")else url.setText(text.trim())
            }
        })
        action(a,card,"Queue this public video page"){
            val link=url.text.toString().trim()
            if(submitting)return@action
            val route=com.asterion.nexus.NexusSelectedLink.plan(link)
            if(route.route!=com.asterion.nexus.NexusSelectedLink.Route.NATIVE||route.kind!="video"){
                url.error="Use Review link for direct files, signed links or a different source."
                return@action
            }
            submitting=true;url.isEnabled=false
            val app=a.applicationContext
            thread(name="nexus-video-admit"){
                val result=runCatching{
                    val added=VideoDb(app).use{it.addVideo(link,link)}
                    val feedback=when{
                        !added->"Video not added. Check existing jobs in Video history."
                        !AppPower.enabled(app)->"Video queued. Resume Nexus to download."
                        VideoEngine.launch(app,false)->"Video queued; worker requested."
                        else->"Video queued; worker scheduling unavailable."
                    }
                    added to feedback
                }
                a.runOnUiThread{
                    submitting=false;url.isEnabled=true
                    if(!card.isAttachedToWindow||a.isFinishing||a.isDestroyed)return@runOnUiThread
                    result.onSuccess{(added,note)->
                        notice(a,note)
                        if(added){if(url.text.toString().trim()==link)url.text.clear();onAccepted()}
                    }.onFailure{notice(a,"Admission could not be confirmed. Inspect Video history before retrying.")}
                }
            }
        }
        action(a,card,"Browse video job history"){a.startActivity(com.asterion.videoflow.MainActivity.history(a))}
        p.addView(card,ui.lp(a,10))
    }

    private fun editSchedule(a:Activity,app:Context,done:()->Unit){
        thread(name="nexus-video-wake-recovery"){
            val result=runCatching{
                Scheduling.ensure(app)
                Scheduling.monitorState(app)
            }
            a.runOnUiThread{
                if(a.isFinishing||a.isDestroyed)return@runOnUiThread
                notice(a,when{
                    !AppPower.enabled(app)->"Nexus is paused. Existing page settings were kept."
                    !app.getSharedPreferences("video_options",0).getBoolean("auto",true)->"The automatic schedule is off. Existing page settings were kept."
                    result.getOrNull()?.scheduled==true->"Scheduled checks restored. Android decides when they run."
                    else->"The schedule could not be restored. Existing page settings were kept."
                })
                done()
            }
        }
    }

    fun sources(a:Activity,p:LinearLayout,refresh:()->Unit) {
        val card=ui.card(a,12)
        card.addView(ui.text(a,"Video pages",
            17f,ui.white,true))
        val auto=Switch(a).apply{
            text="Schedule checks for enabled pages";textSize=14f;setTextColor(ui.white)
            isChecked=a.getSharedPreferences("video_options",0).getBoolean("auto",true)
        }
        card.addView(auto,ui.lp(a,8))
        val summary=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        card.addView(summary,ui.lp(a,4))
        val host=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        var busy=false
        val app=a.applicationContext
        fun readSummary(db:VideoDb)=VideoMonitorSummary.read(
            {after->db.watchPage(after,VideoMonitorSummary.WINDOW,videoPanel=true)},
            {watch->VideoCatalogScan.eligible(app,watch,null)},
            {watch->VideoWatchCommands.active(app,watch)})
        var summaryTimer:Runnable?=null
        fun refreshSummary(){
            summaryTimer?.let(summary::removeCallbacks)
            summaryTimer=null
            summary.removeAllViews()
            val text=ui.text(a,"Checking enabled pages…",13f,ui.secondary)
            summary.addView(text)
            AsterionAccountPanels.readWhileAttached(text,{
                VideoDb(app).use{readSummary(it)} to Scheduling.monitorState(app)
            }){result->
                if(a.isFinishing||a.isDestroyed)return@readWhileAttached
                val state=result.getOrNull()
                text.text=state?.let{(pages,wake)->pages.describe(AppPower.enabled(app),auto.isChecked,wake.scheduled,wake.running)}
                    ?:"Could not check which pages are enabled."
                if(state!=null&&AppPower.enabled(app)&&auto.isChecked&&state.first.eligible>0&&state.second.scheduled==false){
                    summary.addView(ui.action(a,"Recover scheduled checks",false){
                        editSchedule(a,app,::refreshSummary)
                    },ui.lp(a,4))
                }
                // A request accepted by Android can start after this first
                // snapshot. Re-read local state while the panel is visible;
                // never start a provider scan just to update its status.
                val next=object:Runnable{
                    override fun run(){
                        if(!summary.isAttachedToWindow||a.isFinishing||a.isDestroyed)return
                        if(summary.windowVisibility==View.VISIBLE&&summary.isShown)refreshSummary()
                        else summary.postDelayed(this,5_000L)
                    }
                }
                summaryTimer=next
                summary.postDelayed(next,5_000L)
            }
        }
        summary.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){refreshSummary()}
            override fun onViewDetachedFromWindow(view:View){
                summaryTimer?.let(summary::removeCallbacks)
                summaryTimer=null
            }
        })
        auto.setOnCheckedChangeListener{_,on->
            Scheduling.configure(a,on)
            refreshSummary()
        }
        fun <T> editSource(work:(VideoDb)->T,done:(T)->Unit){
            if(busy){notice(a,"Source list is updating");return}
            busy=true
            thread(name="nexus-video-source-edit"){
                val result=runCatching{VideoDb(app).use{work(it)}}
                a.runOnUiThread{
                    busy=false
                    if(!host.isAttachedToWindow||a.isFinishing||a.isDestroyed)return@runOnUiThread
                    result.onSuccess(done).onFailure{notice(a,"Source could not be updated · try again")}
                }
            }
        }
        pair(a,card,"Add page","Check enabled",{
            val address=edit(a,"Monitored page URL").apply{setSingleLine(true)}
            val dialog=AlertDialog.Builder(a).setTitle("Monitor a video page")
                .setMessage("Check this exact listing for new video cards. This does not download every video or enable older-page checks.")
                .setView(address).setNegativeButton("Cancel",null).setPositiveButton("Add",null).create()
            dialog.setOnShowListener{
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                    val url=address.text.toString().trim()
                    if(!WebDiscovery.isUrl(url)){address.error="Enter a valid website URL";return@setOnClickListener}
                    if(!RegistrationMedia.videoWatchAddress(url)){
                        address.error=RegistrationMedia.PICTURE_WEBSITE
                        return@setOnClickListener
                    }
                    if(!VideoWatchCommands.listing(url)){
                        address.error="Choose a stable HTTPS listing. Use Add a link for a single video."
                        return@setOnClickListener
                    }
                    editSource({db->
                        VideoWatchCommands.save(app,db,url,Uri.parse(url).host.orEmpty(),monitor=true)
                        true
                    }){
                        dialog.dismiss()
                        notice(a,when{
                            !AppPower.enabled(app)->"Page enabled. Nexus is paused."
                            !auto.isChecked->"Page enabled. The automatic schedule is off."
                            else->"New video checks enabled for this page."
                        })
                        refresh()
                    }
                }
            }
            dialog.show()
        },{
            val power=AppPower.ticket(app)
            if(!AppPower.current(app,power))notice(a,"Resume the app before scanning")
            else editSource({db->
                when{
                    readSummary(db).eligible==0->"No enabled pages to check. Choose ⋯ on a page to turn on checks."
                    !AppPower.current(app,power)->"Nexus power changed. Tap Check enabled again."
                    !VideoEngine.launch(app,true)->"Unable to schedule video source scan"
                    else->"Source check requested"
                }
            }){message->
                notice(a,message)
                refreshSummary()
            }
        })
        p.addView(card,ui.lp(a,8))
        p.addView(host,ui.lp(a,4))
        fun showPage(after:Long,previous:List<Long>):Unit{
            if(busy)return
            refreshSummary()
            busy=true
            val loading=ui.text(a,"Reading monitored sources…",12f,ui.secondary)
            host.addView(loading,ui.lp(a,4))
            AsterionAccountPanels.readWhileAttached(loading,{
                VideoDb(app).use{it.watchPage(after,videoPanel=true)}
            }){result->
                busy=false
                if(a.isFinishing||a.isDestroyed)return@readWhileAttached
                val batch=result.getOrElse{
                    loading.text="Monitored sources unavailable · Retry"
                    loading.setOnClickListener{host.removeView(loading);showPage(after,previous)}
                    return@readWhileAttached
                }
                host.removeAllViews()
                val rows=batch.take(24)
                if(rows.isEmpty())host.addView(ui.text(a,
                    if(previous.isEmpty())"No monitored pages" else "No more monitored pages",13f,ui.secondary))
                for(watch in rows){
                    val row=ui.row(a).apply{minimumHeight=ui.px(a,48)}
                    val info=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
                    val uri=Uri.parse(watch.address)
                    val label=watch.label.takeUnless{it.isBlank()||it.contains("://")}?:uri.host?:"Video source"
                    val title=label+" · #"+watch.id
                    info.addView(ui.text(a,title,14f,ui.white,true).apply{
                        maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
                    })
                    val live=watch.enabled&&SiteControls.sync(app,watch.address)
                    val history=watch.enabled&&SiteControls.backfill(app,watch.address)
                    val activity=when{
                        live&&history&&!watch.backfillComplete->"New and older videos"
                        live->"New videos"
                        history&&watch.backfillComplete->"Older pages complete"
                        history->"Older pages"
                        else->"Paused"
                    }
                    val last=if(watch.lastCheck<=0L)"Not checked" else
                        android.text.format.DateUtils.getRelativeTimeSpanString(watch.lastCheck).toString()
                    val issue=!watch.error.isNullOrBlank()
                    info.addView(ui.text(a,activity+" · "+last+(if(issue)" · Check failed" else ""),
                        12f,if(issue)ui.danger else ui.secondary))
                    row.addView(info,LinearLayout.LayoutParams(0,-2,1f))
                    val more=ui.action(a,"⋯",false){}
                    more.contentDescription="Source actions for "+title
                    row.addView(more,LinearLayout.LayoutParams(ui.px(a,48),-2))
                    fun details(){
                        AlertDialog.Builder(a).setTitle(title)
                            .setMessage(watch.address+(if(issue)"\n\nLast check: "+watch.error else ""))
                            .setPositiveButton("Close",null).show()
                    }
                    fun change(liveChoice:Boolean?=null,historyChoice:Boolean?=null,remove:Boolean=false){
                        editSource({db->VideoWatchCommands.update(app,db,watch,liveChoice,historyChoice,remove)}){changed->
                            if(!changed)notice(a,"Source changed · list refreshed")
                            showPage(after,previous)
                        }
                    }
                    info.setOnClickListener{details()}
                    more.setOnClickListener{
                        val menu=android.widget.PopupMenu(a,more)
                        menu.menu.add("Page details").setOnMenuItemClickListener{details();true}
                        menu.menu.add(if(live)"Pause new videos" else "Check for new videos automatically")
                            .setOnMenuItemClickListener{change(liveChoice=!live);true}
                        menu.menu.add(if(history)"Pause older pages" else "Index older pages automatically")
                            .setOnMenuItemClickListener{change(historyChoice=!history);true}
                        menu.menu.add("Index older pages now").setOnMenuItemClickListener{
                            editSource({db->VideoWatchCommands.backfill(app,db,watch)}){started->
                                notice(a,if(started)"History scan requested. Select originals to download."
                                    else "Check the source status or resume Nexus and retry.")
                                showPage(after,previous)
                            }
                            true
                        }
                        menu.menu.add("Remove page").setOnMenuItemClickListener{
                            AlertDialog.Builder(a).setTitle("Remove "+title+"?")
                                .setMessage("Saved original files and other subscriptions stay intact.")
                                .setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->
                                    change(remove=true)
                                }.show()
                            true
                        }
                        menu.show()
                    }
                    host.addView(row,ui.lp(a,3))
                }
                if(previous.isNotEmpty()||batch.size>rows.size){
                    val nav=ui.row(a)
                    if(previous.isNotEmpty())nav.addView(ui.action(a,"Previous",false){
                        showPage(previous.last(),previous.dropLast(1))
                    },LinearLayout.LayoutParams(0,-2,1f))
                    if(batch.size>rows.size)nav.addView(ui.action(a,"Next sources",false){
                        showPage(rows.last().id,previous+after)
                    },LinearLayout.LayoutParams(0,-2,1f))
                    host.addView(nav,ui.lp(a,4))
                }
            }
        }
        showPage(0L,emptyList())
    }
    fun settings(a:Activity,p:LinearLayout){
        if(a is com.asterion.nexus.NexusPremiumHomeActivity){
            // The dedicated host owns the original document-picker callback.
            action(a,p,"Video settings & diagnostics"){
                a.startActivity(com.asterion.videoflow.MainActivity.settings(a))
            }
            return
        }
        val details=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE}
        val toggle=ui.action(a,"Video settings & diagnostics",false){}
        toggle.setOnClickListener{
            if(details.childCount==0)settingsBody(a,details)
            details.visibility=if(details.visibility==View.VISIBLE)View.GONE else View.VISIBLE
            toggle.text=if(details.visibility==View.VISIBLE)"Close video settings" else "Video settings & diagnostics"
        }
        p.addView(toggle,ui.lp(a,8));p.addView(details,ui.lp(a,0))
    }
    internal fun settingsBody(a:Activity,p:LinearLayout) {
        val options=a.getSharedPreferences("video_options",0)
        val prefs=ui.card(a,13)
        prefs.addView(ui.text(a,"Video download settings",18f,ui.white,true))
        val maxNew=edit(a,"Maximum new videos per source",
            options.getInt("max_new",3).toString()).apply{
                inputType=android.text.InputType.TYPE_CLASS_NUMBER}
        prefs.addView(maxNew,ui.lp(a,9))
        val quality=Spinner(a).apply{
            adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,
                listOf("Compatible MP4 preferred","Best available"))
            setSelection(if(options.getString("quality","")=="best")1 else 0)
        }
        prefs.addView(quality,ui.lp(a,8))
        action(a,prefs,"SAVE VIDEO PREFERENCES"){
            options.edit()
                .putInt("max_new",maxNew.text.toString().toIntOrNull()?.coerceIn(1,20)?:3)
                .putString("quality",if(quality.selectedItemPosition==1)"best"
                    else "best[ext=mp4]/best").apply()
            notice(a,"Video preferences saved")
        }
        p.addView(prefs,ui.lp(a,12))

        val network=ui.card(a,13)
        network.addView(ui.text(a,"Video site network routes",18f,ui.white,true))
        network.addView(ui.text(a,"New acquisitions use an authorized Android VPN by default. Choose a site before changing its route.",13f,ui.secondary),ui.lp(a,6))
        val host=edit(a,"Publisher site URL")
        network.addView(host,ui.lp(a,8))
        val mode=Spinner(a).apply{
            adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,
                listOf("Android VPN for acquisitions","Android VPN for all site requests","HTTP proxy","SOCKS5 proxy"))
        }
        network.addView(mode,ui.lp(a,8))
        val proxy=edit(a,"Proxy hostname or address")
        network.addView(proxy,ui.lp(a,7))
        val port=edit(a,"Proxy port").apply{
            inputType=android.text.InputType.TYPE_CLASS_NUMBER
        }
        network.addView(port,ui.lp(a,7))
        pair(a,network,"LOAD SITE ROUTE","SAVE SITE ROUTE",
            {
                val route=runCatching{
                    require(NetworkRoute.siteKey(host.text.toString()).isNotBlank())
                    NetworkRoute.configured(a,host.text.toString())
                }.getOrElse{
                    notice(a,"Check the source address, then load the saved route.")
                    return@pair
                }
                mode.setSelection(when(route?.mode){"vpn"->1;"http"->2;"socks5"->3;else->0})
                proxy.setText(route?.host.orEmpty())
                port.setText(route?.port?.takeIf{it>0}?.toString().orEmpty())
            },{
                runCatching{
                    NetworkRoute.save(a,host.text.toString(),
                        when(mode.selectedItemPosition){
                            1->"vpn";2->"http";3->"socks5";else->"direct"
                        },proxy.text.toString().trim(),port.text.toString().toIntOrNull()?:0)
                }.onSuccess{notice(a,"Site route saved")}
                    .onFailure{notice(a,"Site route invalid: "+it.message)}
            })
        pair(a,network,"ANDROID VPN SETTINGS","VERIFY EXIT",
            {runCatching{a.startActivity(Intent("android.settings.VPN_SETTINGS"))}
                .onFailure{notice(a,"Open Android VPN Settings")}},
            {
                val address=host.text.toString()
                if(NetworkRoute.siteKey(address).isBlank()){notice(a,"Choose a source first");return@pair}
                thread(name="asterion-video-vpn-verify"){
                    val result=runCatching{
                        NetworkRoute.verifyVpnExit(a.applicationContext,address)
                    }.getOrElse{it.message?:"VPN unavailable"}
                    a.runOnUiThread{if(host.isAttachedToWindow&&host.text.toString()==address)notice(a,result)}
                }
            })
        action(a,network,"TEST SELECTED SITE EXIT IP"){
            val address=host.text.toString()
            if(NetworkRoute.siteKey(address).isBlank()){notice(a,"Choose a source first");return@action}
            thread(name="asterion-video-route-check"){
                val result=runCatching{
                    NetworkRoute.compareExitIp(a.applicationContext,address)
                }.getOrElse{"Exit not verified: "+it.message.orEmpty()}
                a.runOnUiThread{if(host.isAttachedToWindow&&host.text.toString()==address)notice(a,result)}
            }
        }
        p.addView(network,ui.lp(a,9))

        val auth=ui.card(a,11)
        auth.addView(ui.text(a,"Authenticated video sessions",17f,ui.white,true))
        auth.addView(ui.text(a,
            "Import your own Netscape-format cookies.txt. The file stays private to Nexus; diagnostics never export it.",
            11f,ui.secondary),ui.lp(a,6))
        action(a,auth,"IMPORT AUTHORIZED COOKIE FILE"){
            @Suppress("DEPRECATION")
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                type="*/*";addCategory(Intent.CATEGORY_OPENABLE)
            },551)
        }
        p.addView(auth,ui.lp(a,9))

        val cloud=ui.card(a,11)
        cloud.addView(ui.text(a,"Video cloud handoff",17f,ui.white,true))
        val toggle=Switch(a).apply{
            text="Request Round Sync after completed videos"
            setTextColor(ui.white);isChecked=options.getBoolean("cloud_after",false)
        }
        cloud.addView(toggle,ui.lp(a,8))
        val taskId=edit(a,"Round Sync COPY task ID",
            options.getInt("cloud_task",-1).takeIf{it>=0}?.toString().orEmpty())
        cloud.addView(taskId,ui.lp(a,8))
        action(a,cloud,"Save video cloud settings"){
            val selected=taskId.text.toString().toIntOrNull()
            if(toggle.isChecked&&(selected==null||selected<0)){
                taskId.error="Choose the existing COPY task before enabling handoff"
                return@action
            }
            options.edit().putBoolean("cloud_after",toggle.isChecked)
                .putInt("cloud_task",selected?:-1).apply()
            notice(a,"Cloud handoff settings saved")
        }
        p.addView(cloud,ui.lp(a,9))

        val diagnostics=ui.card(a,11)
        diagnostics.addView(ui.text(a,"Crash and transfer diagnostics",17f,ui.white,true))
        action(a,diagnostics,"Read device diagnostics"){
            val body=ui.text(a,"Reading the device and transfer records…",13f,ui.white).apply{
                setTextIsSelectable(true)
                setPadding(ui.px(a,16),ui.px(a,16),ui.px(a,16),ui.px(a,16))
            }
            val dialog=AlertDialog.Builder(a).setTitle("Video download diagnostics")
                .setView(ScrollView(a).apply{addView(body)})
                .setPositiveButton("Copy report",null).setNegativeButton("Close",null).show()
            val copy=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            copy.isEnabled=false
            val app=a.applicationContext
            val reader=thread(name="nexus-video-diagnostics"){
                val result=runCatching{VideoDiagnosticsReport.create(app)}
                a.runOnUiThread{
                    if(!dialog.isShowing||a.isFinishing||a.isDestroyed)return@runOnUiThread
                    result.onFailure{body.text="Could not read diagnostics. Close and try again."}
                        .onSuccess{report->
                            body.text=report
                            copy.isEnabled=true
                            copy.setOnClickListener{
                                runCatching{
                                    val clipboard=a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Video download diagnostic report",report))
                                }.onSuccess{notice(a,"Report copied")}.onFailure{notice(a,"Could not copy report")}
                            }
                        }
                }
            }
            dialog.setOnDismissListener{reader.interrupt()}
        }
        p.addView(diagnostics,ui.lp(a,9))
    }
}
