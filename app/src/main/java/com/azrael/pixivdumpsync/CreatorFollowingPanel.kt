package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Use actual available width, including split-screen, not the display size. */
internal object CreatorPresentation {
    data class Geometry(val columns:Int,val posterDp:Int,val stack:Boolean)
    fun summary(total:Int,selected:Int,power:Boolean):String=when{
        total==0->"No saved names yet"
        selected==0->"$total saved · New checks off"
        !power->"$total saved · Downloads paused"
        else->"$total saved · New checks selected for $selected"
    }

    fun newChecks(watch:NameWatch,power:Boolean,permitted:Boolean,site:Boolean):String=when{
        !watch.enabled->"Paused"
        !permitted->"Verify this name or source"
        !watch.live->"New checks off"
        !power->"New checks paused · Downloads off"
        !site->"New checks paused · Website off"
        else->"New checks · Every 6 hours"
    }

    fun referenceOnly(watch:NameWatch)=PublicCreatorEvidence.isPublisherPage(watch.source)&&
        !PerformerIdentity.isProfileUrl(watch.name,watch.source)

    fun reviewScope(watch:NameWatch):String=if(watch.source.isBlank())
        "Title matches across sites. Review each before downloading."
    else "Titles across sites. Neither the publisher nor the name proves who appears in these videos."

    fun measure(widthDp:Int,fontScale:Float,large:Boolean):Geometry {
        val size=fontScale.coerceAtLeast(1f)
        val minimum=(if(large)330 else 285)+(110*(size-1f)).toInt()
        val columns=(widthDp/minimum).coerceIn(1,3)
        val cell=(widthDp-6*(columns-1))/columns
        val stacked=cell<240 || size>1.4f
        val poster=if(stacked)(cell-16).coerceIn(1,280)
            else if(large)118 else 90
        return Geometry(columns,poster,stacked)
    }

    fun preview(state:RemotePreviewState?)=when(state){
        null->"Previews hidden"
        RemotePreviewState.LOADING->"Loading preview"
        RemotePreviewState.UNAVAILABLE->"Preview unavailable"
        RemotePreviewState.READY->""
    }

    fun source(watch:NameWatch):String {
        val host=SiteControls.key(watch.source)
        return when{
            ProviderRetirement.isRetired(watch.source)->"Inactive source"
            PerformerIdentity.isProfileUrl(watch.name,watch.source)->"Profile · "+host
            PublicCreatorEvidence.isPublisherPage(watch.source)->"Publisher · "+host
            else->"Tracked name · Review only"
        }
    }
}

/** The Models specialist is a directory first. No search poster appears as
 * a person's portrait. Results, poster reads and exact actions belong only
 * to the currently opened record; opening the directory fetches no media. */
internal class CreatorFollowingPanel(private val a:Activity,private val retry:()->Unit){
    private val ui=NocturneDesign
    private val app=a.applicationContext
    private val root=column()
    private val entry=column()
    private val feed=column()
    private val subtitle=label("",13f)
    private val operation=column()
    private val selectedAction=column()
    private var expandedId:Long?=null
    private val perPage=12
    private var index=0
    private var expanded:LinearLayout?=null
    private var closeExpanded:(()->Unit)?=null
    private val dense=ui.compact(a)
    private val previews=ui.showPreviews(a)
    private val large=ui.largeCovers(a)

    private fun column()=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
    private fun px(dp:Int)=ui.px(a,dp)
    private fun label(value:String,sp:Float=13f,heavy:Boolean=false)=
        ui.text(a,value,sp,if(heavy)ui.white else ui.secondary,heavy)
    private fun stretch()=LinearLayout.LayoutParams(0,-2,1f)
    private fun toast(value:String)=Toast.makeText(a,value,Toast.LENGTH_SHORT).show()
    private fun alive(view:View)=view.isAttachedToWindow&&!a.isFinishing&&!a.isDestroyed
    private fun note(target:LinearLayout,value:String){
        target.removeAllViews()
        target.addView(label(value).apply{accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE},ui.lp(a,6))
    }
    private fun button(value:String,primary:Boolean=false,go:()->Unit)=
        ui.action(a,value,primary,go).apply{
            setPadding(px(12),px(8),px(12),px(8))
            minHeight=px(48)
        }
    private fun <T> read(slot:LinearLayout,message:String,work:()->T,done:(T)->Unit){
        note(slot,message)
        val owner=slot.getChildAt(0)
        AsterionAccountPanels.readWhileAttached(owner,work){result->
            if(alive(owner)){
                slot.removeAllViews()
                result.onSuccess(done).onFailure{
                    note(slot,"Could not finish. Check the source and try again.")
                }
            }
        }
    }
    private fun show(owner:View,builder:AlertDialog.Builder){
        if(!alive(owner))return
        val dialog=builder.create()
        val subscription=object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:View)=Unit
            override fun onViewDetachedFromWindow(v:View){dialog.dismiss()}
        }
        owner.addOnAttachStateChangeListener(subscription)
        dialog.setOnDismissListener{owner.removeOnAttachStateChangeListener(subscription)}
        dialog.show()
    }

    fun attach(parent:LinearLayout){
        val title=ui.row(a)
        title.addView(column().apply{
            addView(label("Names and profiles",21f,true).apply{isAccessibilityHeading=true})
            addView(subtitle,ui.lp(a,2))
        },stretch())
        title.addView(button("Add",true){if(entry.childCount==0)form() else entry.removeAllViews()}.apply{
            contentDescription="Add a name or profile"
        })
        root.addView(title,ui.lp(a,12))
        root.addView(label("Find people and follow public profiles."),ui.lp(a,6))
        root.addView(entry)
        root.addView(operation)
        root.addView(selectedAction)
        root.addView(feed)
        parent.addView(root,ui.lp(a))
        directory(0)
    }

    private fun directory(target:Int,focus:Long?=null){
        closeExpanded?.invoke()
        feed.removeAllViews()
        val loading=label("Opening profiles…")
        feed.addView(loading,ui.lp(a,10))
        AsterionAccountPanels.readWhileAttached(loading,{NameWatchDb(app).use{it.page(target,perPage)}}){result->
            if(!alive(loading))return@readWhileAttached
            feed.removeAllViews()
            val page=result.getOrNull()
            if(page==null){
                feed.addView(button("Retry opening profiles",go=retry),ui.lp(a,8))
                return@readWhileAttached
            }
            index=page.index
            subtitle.text=CreatorPresentation.summary(page.total,page.liveSelected,AppPower.enabled(app))
            if(page.total==0 && entry.childCount==0)form()
            for(watch in page.rows)card(watch,watch.id==focus,watch.id in page.variants)
            if(page.total>perPage)pager(feed,index,(index+1)*perPage<page.total){directory(it)}
        }
    }

    private fun form(){
        val box=ui.card(a,12)
        val field=CreatorNames.input(a,"Artist or model name","PERFORMERS")
        field.minHeight=px(48)
        val submit=button("Find profile",true){
            val name=field.text.toString().trim()
            if(!PerformerFollowPolicy.permittedName(name))field.error="Enter a distinctive name"
            else verify(name,null,field)
        }
        field.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        field.setOnEditorActionListener{_,action,_->
            if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)submit.performClick() else false
        }
        box.addView(field,ui.lp(a))
        box.addView(submit,ui.lp(a,8))
        entry.addView(box,ui.lp(a,10))
    }

    private fun verify(name:String,original:NameWatch?,field:TextView?=null,exact:String?=null){
        if(exact!=null&&!PerformerIdentity.supportedLocator(name,exact)){
            note(operation,"Use a supported public profile or publisher page for this name.")
            return
        }
        read(operation,"Checking profiles…",{
            PerformerIdentity.lookupAll(name,app,exact)
        }){result->
            fun current()=field==null||alive(field)&&searchQueryKey(field.text.toString())==searchQueryKey(name)
            if(!current())return@read
            val partial=if(result.complete)"" else " Some sources could not be checked."
            fun confirm(proof:PerformerIdentity.Proof){
                show(root,AlertDialog.Builder(a).setTitle(proof.displayName)
                    .setMessage(proof.profileUrl+"\n\n"+(if(proof.videoProfile)
                        "Check this source about every six hours and download only videos it attributes to the profile. Older pages and title searches stay separate."
                    else "This publisher confirms a name, not video ownership. Search titles once for manual review.")+partial)
                    .setNeutralButton("View source"){_,_->visit(proof.profileUrl)}
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton(if(proof.videoProfile)"Follow profile" else "Track for review"){_,_->
                        if(current())save(name,proof,original)
                    })
            }
            fun specify(){
                val input=android.widget.EditText(a).apply{
                    hint="https://…";setSingleLine(true)
                    inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                }
                show(root,AlertDialog.Builder(a).setTitle("Check a profile for "+name)
                    .setMessage("Use the exact public profile or publisher reference, not a post, search or signed link.")
                    .setView(input).setNegativeButton("Cancel",null).setPositiveButton("Verify"){_,_->
                        if(current())verify(name,original,field,input.text.toString().trim())
                    })
            }
            val dialog=AlertDialog.Builder(a).setTitle(name).setNegativeButton("Cancel",null)
            if(result.matches.isNotEmpty()){
                val labels=result.matches.map{
                    (if(it.videoProfile)"Profile" else "Reference")+" · "+it.provider+"\n"+java.net.URI(it.profileUrl).rawPath
                }.toTypedArray()
                dialog.setTitle(if(result.complete)"Choose a source for "+name else "Available matches · some checks incomplete")
                    .setItems(labels){_,which->if(current())confirm(result.matches[which])}
            }else{
                dialog.setMessage(if(result.complete)
                    "No supported profile confirmed. Title matches do not verify identity."
                    else "Not all sources could be checked. Try again or check an exact link.")
                if(original==null&&PerformerFollowPolicy.canTrackUnverified(name))
                    dialog.setPositiveButton("Save & search titles"){_,_->if(current())save(name,null,null)}
            }
            dialog.setNeutralButton("Check exact link"){_,_->specify()}
            show(root,dialog)
        }
    }

    private fun save(name:String,proof:PerformerIdentity.Proof?,original:NameWatch?){
        read(operation,"Saving…",{
            NameWatchDb(app).use{db->
                if(original!=null)check(db.current(original))
                val id=if(proof!=null)db.addVerified(proof.displayName,proof.profileUrl)
                else{
                    check(PerformerFollowPolicy.canTrackUnverified(name))
                    db.add(name)
                    val match=db.list().first{it.source.isBlank()&&searchQueryKey(it.name)==searchQueryKey(name)}
                    if(!match.enabled)check(db.change(match,true))
                    match.id
                }
                val current=checkNotNull(db.row(id))
                CreatorNames.remember(app,name,"PERFORMERS",true)
                val destination=db.pageFor(current,perPage)
                if(current.live||current.history)SourceIndex.scheduleCatchup(app)
                destination to current
            }
        }){(destination,watch)->
            entry.removeAllViews()
            directory(destination)
            if(AppPower.enabled(app))checkSource(watch,operation,follow=proof?.videoProfile==true)
            else note(operation,"Saved. Resume downloads to check this source.")
        }
    }

    private fun checkSource(watch:NameWatch,slot:LinearLayout,titlesOnly:Boolean=false,follow:Boolean=false){
        if(!watch.enabled){toast("Resume this watch first.");return}
        if(!AppPower.enabled(app)){toast("Resume downloads before checking.");return}
        read(slot,"Checking "+watch.name+"…",{
            val notice=java.util.concurrent.atomic.AtomicReference<String?>()
            val request=NameCrawler.startCreator(app,watch.id,watch,notice::set,titlesOnly,follow)
            if(request==null)"Source is paused or has changed."
            else try{
                request.get(75,TimeUnit.SECONDS)
                val current=NameWatchDb(app).use{it.row(watch.id)}
                when{
                    current==null || !current.enabled || current.source!=watch.source ||
                        current.revision!=watch.revision->"The source changed during this check."
                    titlesOnly->notice.get()?:"Open the saved title matches to review."
                    current.lastCheck<=watch.lastCheck->"No new check recorded."
                    current.lastError!=null->"Check incomplete. Saved results are available."
                    else->"Source checked."
                }
            }catch(_:TimeoutException){"Still checking. Reopen results shortly."}
        }){message->
            toast(message)
            directory(index,expandedId)
        }
    }

    private fun card(watch:NameWatch,focus:Boolean,variants:Boolean) {
        val box=ui.card(a,if(dense)10 else 15)
        val headline=ui.row(a)
        val actions=column()
        val detail=column()
        val profile=PerformerIdentity.isProfileUrl(watch.name,watch.source) &&
            !ProviderRetirement.isRetired(watch.source)
        val retired=ProviderRetirement.isRetired(watch.source)
        val power=AppPower.enabled(app)
        val permitted=!retired&&PerformerFollowPolicy.permittedName(watch.name)&&
            (profile||PublicCreatorEvidence.isPublisherPage(watch.source)||
                watch.source.isBlank()&&PerformerFollowPolicy.canTrackUnverified(watch.name))
        val site=!profile||SiteControls.sync(app,watch.source,default=true)
        val source=CreatorPresentation.source(watch)
        fun offerNewChecks(){
            show(box,AlertDialog.Builder(a).setTitle("Turn on new checks?")
                .setMessage((if(profile)"Check this profile about every six hours and queue only the new videos it attributes to this name."
                    else "Search titles across enabled sites about every six hours. Matches stay for manual review. Nothing is downloaded.")+
                    when{
                        !power->" Checks will wait until you resume downloads."
                        !site->" Checks will wait until you enable this website."
                        else->""
                    })
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Turn on"){_,_->changeLanes(watch,actions,live=true)})
        }
        val name=column().apply{
            minimumHeight=px(48)
            gravity=Gravity.CENTER_VERTICAL
            isFocusable=true
            background=ui.touch(a,ui.surface,12,ui.surface)
            setPadding(px(4),px(2),px(4),px(2))
            addView(label(watch.name,if(dense)17f else 19f,true))
            addView(label(source,12.5f),ui.lp(a,3))
        }
        val status=when{
            !watch.enabled->"Paused"
            retired->"Source retired"
            !watch.lastError.isNullOrBlank() && !watch.lastError.startsWith("Name-only matches") &&
                !watch.lastError.startsWith("Profile verified;") &&
                !watch.lastError.startsWith("No matching originals")->"Check incomplete"
            watch.lastCheck>0->"Checked "+DateUtils.getRelativeTimeSpanString(
                watch.lastCheck,System.currentTimeMillis(),DateUtils.MINUTE_IN_MILLIS)
            else->"Not checked yet"
        }
        val lines=buildList{
            add(status)
            if(watch.enabled&&!retired){
                add(CreatorPresentation.newChecks(watch,power,permitted,site))
                if(profile&&(watch.history||watch.pages>0L)){
                    val history=when{
                        watch.exhausted->"End of history"
                        !watch.history||!power||!SiteControls.backfill(app,watch.source,default=true)->"History paused"
                        watch.historyError!=null->"History incomplete"
                        else->"Older checks selected"
                    }
                    add(history+" · "+watch.pages+" pages")
                }
            }
        }
        val meta=label(lines.joinToString("\n"),12f)
        val reference=CreatorPresentation.referenceOnly(watch)
        val openLabel=when{profile->"Videos";reference->"Reference";else->"Review"}
        val open=button(openLabel){
            name.performClick()
        }
        fun close(){
            detail.removeAllViews()
            open.text=openLabel
            open.contentDescription="Open results for "+watch.name
            name.contentDescription=watch.name+", "+source+", "+status+". Open results"
            if(expanded===detail){expanded=null;expandedId=null;closeExpanded=null}
        }
        fun expand(){
            closeExpanded?.invoke()
            expanded=detail
            expandedId=watch.id
            closeExpanded=::close
            open.text="Hide"
            open.contentDescription="Hide results for "+watch.name
            name.contentDescription=watch.name+", "+source+", "+status+". Hide results"
            if(reference){
                // A reference identifies a name. Never populate its first
                // view with cross-site cached titles or load their posters.
                detail.addView(label("This publisher confirms the name only.",12.5f),ui.lp(a,6))
                detail.addView(button("Open publisher reference"){visit(watch.source)},ui.lp(a,4))
                detail.addView(button("Review titles across sites"){results(watch,detail,false,0)},ui.lp(a,4))
            }else results(watch,detail,profile,0)
        }
        name.setOnClickListener{if(expanded===detail)close() else expand()}
        close()
        headline.addView(name,stretch())
        headline.addView(ImageButton(a).apply{
            contentDescription="Actions for "+watch.name
            background=ui.touch(a,ui.surface,24,ui.surface)
            setImageResource(R.drawable.ic_nexus_creator_options)
            setOnClickListener{anchor->
                val popup=PopupMenu(a,anchor,Gravity.END)
                fun item(title:String,onClick:()->Unit){
                    popup.menu.add(title).setOnMenuItemClickListener{onClick();true}
                }
                if(watch.enabled&&!retired)item(if(profile)"Check profile" else "Check title matches"){
                    checkSource(watch,actions)
                }
                if(watch.enabled&&!retired){
                    if(profile)item("Search titles once"){checkSource(watch,actions,true)}
                    if(watch.live||permitted)item(if(watch.live)"Stop new checks" else "Turn on new checks"){
                        if(watch.live)changeLanes(watch,actions,live=false)
                        else offerNewChecks()
                    }
                    if(profile){
                        if(watch.history)item("Pause older downloads"){
                            changeLanes(watch,actions,history=false)
                        }
                        if(!watch.history||watch.historyError!=null){
                            item(when{
                                watch.historyError!=null->"Retry saved page"
                                watch.exhausted->"Resume older downloads"
                                watch.pages>0->"Continue history"
                                else->"Get older videos"
                            }){
                                show(box,AlertDialog.Builder(a).setTitle("Get older videos?")
                                    .setMessage("Check each available page of this profile and queue only its attributed videos. Keep existing history and downloads.")
                                    .setNegativeButton("Cancel",null)
                                    .setPositiveButton("Continue"){_,_->changeLanes(watch,actions,history=true)})
                            }
                        }
                    }
                }
                if(variants)item("Manage saved spellings"){
                    read(actions,"Opening spellings…",{NameWatchDb(app).use{it.spellings(watch)}}){rows->
                        val labels=rows.map{it.name+when{
                            !it.enabled->" · Paused"
                            it.live->" · New checks selected"
                            else->" · New checks off"
                        }}.toTypedArray()
                        show(box,AlertDialog.Builder(a).setTitle("Saved spellings")
                            .setItems(labels){_,position->
                                val chosen=rows[position]
                                val editor=AlertDialog.Builder(a).setTitle(chosen.name)
                                    .setMessage("Only this saved spelling will change. Other entries stay as they are.")
                                    .setNegativeButton("Cancel",null)
                                    .setNeutralButton("Remove"){_,_->change(chosen,null,actions)}
                                if(!retired||chosen.enabled)
                                    editor.setPositiveButton(if(chosen.enabled)"Pause" else "Resume"){_,_->
                                        change(chosen,!chosen.enabled,actions)
                                    }
                                show(box,editor)
                            })
                    }
                }
                else if(!retired || watch.enabled)item(if(watch.enabled)"Pause" else "Resume"){
                    change(watch,!watch.enabled,actions)
                }
                if(profile || PublicCreatorEvidence.isPublisherPage(watch.source))
                    item(if(profile)"Open profile" else "Open publisher reference"){visit(watch.source)}
                item("Find a verified profile"){verify(watch.name,watch)}
                if(!variants)item("Remove…"){
                    show(box,AlertDialog.Builder(a).setTitle("Remove "+watch.name+"?")
                        .setMessage("This stops tracking without deleting saved videos.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Remove"){_,_->change(watch,null,actions)})
                }
                popup.show()
            }
        },LinearLayout.LayoutParams(px(48),px(48)))
        val footer=ui.row(a)
        footer.addView(meta,stretch())
        footer.addView(open)
        box.addView(headline,ui.lp(a))
        box.addView(footer,ui.lp(a,4))
        if(watch.enabled&&!watch.live&&permitted)
            box.addView(button("Turn on new checks"){offerNewChecks()},ui.lp(a,4))
        if(watch.enabled&&!retired){
            // Do not echo legacy provider exception text or locator data.
            if(watch.lastError!=null)box.addView(label(
                ProfileDiscovery.visibleProblem(watch.lastError),12.5f),ui.lp(a,4))
            if(watch.history&&watch.historyError!=null)
                box.addView(label(ProfileDiscovery.visibleProblem(watch.historyError),12.5f),ui.lp(a,4))
        }
        box.addView(actions)
        box.addView(detail)
        feed.addView(box,ui.lp(a,if(dense)8 else 12))
        if(focus)expand()
    }

    private fun changeLanes(watch:NameWatch,slot:LinearLayout,live:Boolean?=null,history:Boolean?=null){
        read(slot,"Updating this source…",{
            val changed=NameWatchDb(app).use{it.lanes(watch,live,history)}
            if(changed&&(live==true||history==true)&&AppPower.enabled(app)){
                SourceIndex.scheduleCatchup(app,force=true,delayMs=1000L)
                if(watch.pages>0L||watch.lastCheck>0L)VideoEngine.launch(app,false)
            }
            changed
        }){updated->
            if(!updated)toast("Source changed. Review it again.")
            directory(index,expandedId)
        }
    }

    private fun change(watch:NameWatch,value:Boolean?,slot:LinearLayout){
        read(slot,"Updating…",{
            if(value==true)check(PerformerFollowPolicy.permittedName(watch.name) &&
                !ProviderRetirement.isRetired(watch.source))
            val changed=NameWatchDb(app).use{it.change(watch,value)}
            if(changed&&value==true&&AppPower.enabled(app)){
                if(watch.live||watch.history)SourceIndex.scheduleCatchup(app,force=true,delayMs=1000L)
                if(PerformerIdentity.isProfileUrl(watch.name,watch.source))VideoEngine.launch(app,false)
            }
            changed
        }){changed->
            if(!changed)toast("Source changed. Review its current state.")
            directory(index)
        }
    }

    private fun visit(url:String){
        if(ProviderRetirement.isRetired(url)||!SearchRanking.validUrl(url))return
        runCatching{a.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
            .onFailure{toast("Could not open this source.")}
    }

    private fun pager(parent:LinearLayout,page:Int,more:Boolean,go:(Int)->Unit){
        if(page==0&&!more)return
        val strip=ui.row(a)
        if(page>0)strip.addView(button("Back"){go(page-1)}.apply{
            contentDescription="Previous page"
        })
        strip.addView(label("Page "+(page+1),13f,true).apply{gravity=Gravity.CENTER},stretch())
        if(more)strip.addView(button("Next"){go(page+1)}.apply{
            contentDescription="Next page"
        })
        parent.addView(strip,ui.lp(a,8))
    }

    private fun results(watch:NameWatch,detail:LinearLayout,attributed:Boolean,page:Int){
        detail.removeAllViews()
        val profile=PerformerIdentity.isProfileUrl(watch.name,watch.source) &&
            !ProviderRetirement.isRetired(watch.source)
        if(profile){
            val tabs=ui.weighted(a,
                ui.chip(a,"Profile videos",attributed){results(watch,detail,true,0)},
                ui.chip(a,"All-site titles",!attributed){results(watch,detail,false,0)})
            detail.addView(tabs,ui.lp(a,8))
        }
        if(!attributed)detail.addView(label(CreatorPresentation.reviewScope(watch),12.5f),ui.lp(a,8))
        val body=column()
        detail.addView(body)
        read(body,"Reading saved results…",{
            check(NameWatchDb(app).use{it.current(watch)})
            SearchResultsDb(app).use{it.creatorPage(watch,attributed,page,perPage)}
        }){window->
            if(window.hits.isEmpty()){
                note(body,when{
                    page>0->"Results changed. Return to the previous page."
                    attributed->"No videos attributed to this profile yet."
                    else->"No exact title matches yet."
                })
            }else{
                if(!previews)body.addView(label(CreatorPresentation.preview(null),12f),ui.lp(a,6))
                val grid=column()
                body.addView(grid,ui.lp(a,6))
                var layout:CreatorPresentation.Geometry?=null
                grid.addOnLayoutChangeListener{_,left,_,right,_,_,_,_,_->
                    if(right<=left)return@addOnLayoutChangeListener
                    val width=((right-left)/a.resources.displayMetrics.density).toInt()
                    val next=CreatorPresentation.measure(width,a.resources.configuration.fontScale,large)
                    if(next!=layout){
                        layout=next
                        grid.post{
                            if(alive(grid)&&layout==next)renderGrid(grid,next,watch,window.hits,attributed)
                        }
                    }
                }
                // Give the empty grid a first layout before measuring its content.
                grid.minimumHeight=1
            }
            pager(body,page,window.more){results(watch,detail,attributed,it)}
        }
    }

    private fun renderGrid(grid:LinearLayout,geometry:CreatorPresentation.Geometry,watch:NameWatch,
                           hits:List<SavedSearchHit>,attributed:Boolean){
        grid.removeAllViews()
        for(group in hits.chunked(geometry.columns)){
            val line=ui.row(a).apply{gravity=Gravity.TOP}
            for((position,hit) in group.withIndex()){
                val item=LinearLayout(a).apply{
                    orientation=if(geometry.stack)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity=Gravity.CENTER_VERTICAL
                    background=ui.touch(a,ui.raised,12,ui.raised)
                    minimumHeight=px(56)
                    setPadding(px(8),px(8),px(8),px(8))
                    isFocusable=true
                    setOnClickListener{select(it,watch,hit,attributed)}
                }
                val previewStatus=label("",12f).apply{visibility=View.GONE}
                if(previews){
                    val poster=ImageView(a).apply{
                        visibility=View.GONE
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    val width=px(geometry.posterDp)
                    item.addView(poster,LinearLayout.LayoutParams(width,width*9/16).apply{
                        if(geometry.stack)bottomMargin=px(7) else marginEnd=px(9)
                    })
                    VideoSearchPreviews.display(a,poster,hit.thumbnail,hit.url,width){state->
                        poster.visibility=if(state==RemotePreviewState.READY)View.VISIBLE else View.GONE
                        val status=CreatorPresentation.preview(state)
                        previewStatus.text=status
                        previewStatus.visibility=if(status.isEmpty())View.GONE else View.VISIBLE
                    }
                }
                val host=SiteControls.key(hit.url)
                val context=when{
                    hit.queued->"Previously queued"
                    attributed->"From profile"
                    else->"Title only"
                }
                val text=column()
                text.addView(label(hit.title,14f,true).apply{
                    maxLines=3;ellipsize=TextUtils.TruncateAt.END
                })
                text.addView(label(host+" · "+context,12f),ui.lp(a,4))
                text.addView(previewStatus,ui.lp(a,2))
                // Keep the changing preview state accessible with the title and source.
                item.isScreenReaderFocusable=true
                item.addView(text,if(geometry.stack)ui.lp(a) else stretch())
                line.addView(item,stretch().apply{if(position>0)marginStart=px(6)})
            }
            repeat(geometry.columns-group.size){line.addView(View(a),stretch())}
            grid.addView(line,ui.lp(a,6))
        }
    }

    private fun select(owner:View,watch:NameWatch,hit:SavedSearchHit,attributed:Boolean){
        val evidence=if(attributed)"Listed on "+watch.name+"'s checked profile."
            else "Only the title matches "+watch.name+". Identity is unverified."
        val message=hit.title+"\n\n"+SiteControls.key(hit.url)+"\n"+evidence
        show(owner,AlertDialog.Builder(a)
            .setTitle(if(attributed)"Profile video" else "Review match")
            .setMessage(message)
            .setNegativeButton("Cancel",null)
            .setNeutralButton("View source"){_,_->visit(hit.url)}
            .setPositiveButton("Queue selected"){_,_->
                read(selectedAction,"Checking selection…",{
                    check(NameWatchDb(app).use{it.current(watch)})
                    check(PerformerFollowPolicy.visibleEvidence(watch,hit,attributed))
                    VideoDb(app).use{videos->
                        when{
                            videos.addVideo(hit.url,hit.title,origin="user")->{
                                SearchResultsDb(app).use{it.markQueued(watch.name,hit.url)}
                                if(AppPower.enabled(app)){
                                    runCatching{VideoEngine.launch(app,false)}
                                        .fold({"Selected video queued."},{"Queued. Check Downloads to resume."})
                                }else "Queued. Downloads are paused."
                            }
                            videos.hasVideo(hit.url)->"Already in Downloads."
                            else->"Could not queue this video."
                        }
                    }
                }){message->toast(message)}
            })
    }
}
