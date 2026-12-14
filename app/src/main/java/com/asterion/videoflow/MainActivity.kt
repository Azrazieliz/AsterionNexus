package com.asterion.videoflow

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.asterion.nexus.NexusSkin
import com.asterion.nexus.NexusVideoHistory
import android.app.AlertDialog
import android.content.*
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import java.text.DateFormat
import java.util.Date

/** URL-based archiver only: no keyword search, performer indexing, or Tor. */
class MainActivity:ComponentActivity() {
    companion object{
        private const val HISTORY="com.asterion.nexus.VIDEO_HISTORY"
        internal fun history(context:Context)=Intent(context,MainActivity::class.java).setAction(HISTORY)
    }
    private val bg=com.azrael.pixivdumpsync.NocturneDesign.background
    private val surface=com.azrael.pixivdumpsync.NocturneDesign.surface
    private val elevated=com.azrael.pixivdumpsync.NocturneDesign.raised
    private val outline=com.azrael.pixivdumpsync.NocturneDesign.border
    private val primary=com.azrael.pixivdumpsync.NocturneDesign.primary
    private val mint=Color.rgb(179,195,184)
    private val amber=Color.rgb(206,190,169)
    private val bad=com.azrael.pixivdumpsync.NocturneDesign.danger
    private val white=com.azrael.pixivdumpsync.NocturneDesign.white
    private val grey=com.azrael.pixivdumpsync.NocturneDesign.secondary
    private lateinit var db:VideoDb
    private lateinit var root:LinearLayout
    private lateinit var content:LinearLayout
    private lateinit var viewport:ScrollView
    private lateinit var navigation:LinearLayout
    private val handler=Handler(Looper.getMainLooper())
    private var live=false
    private var page="home"
    private var filter="All"
    private var inputUrl:String=""
    private fun dp(value:Int)=(value*resources.displayMetrics.density+0.5f).toInt()
    private fun rounded(fill:Int,radius:Int=18,border:Boolean=false)=GradientDrawable().apply{
        setColor(fill);cornerRadius=dp(radius).toFloat()
        if(border)setStroke(dp(1),outline)
    }
    private fun text(value:String,size:Float=14f,color:Int=white,heavy:Boolean=false):TextView=
        TextView(this).apply{
            this.text=value;textSize=size;setTextColor(color);includeFontPadding=true
            if(heavy)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        }
    private fun col():LinearLayout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row():LinearLayout=LinearLayout(this).apply{
        orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
    }
    private fun gap(n:Int)=Space(this).apply{layoutParams=LinearLayout.LayoutParams(1,dp(n))}
    private fun pad(v:View,x:Int=16,y:Int=14){v.setPadding(dp(x),dp(y),dp(x),dp(y))}
    private fun card():LinearLayout=col().apply{background=rounded(surface,20,true);pad(this,17,16)}
    private fun add(p:LinearLayout,v:View,top:Int=0) {
        p.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(top)})
    }
    private fun button(label:String,solid:Boolean=true,click:()->Unit)=text(label,13f,
        if(solid)bg else white,true).apply{
        gravity=Gravity.CENTER;minHeight=dp(48)
        background=rounded(if(solid)primary else elevated,13,!solid)
        pad(this,15,12);setOnClickListener{click()}
    }
    private fun pill(label:String,active:Boolean,click:()->Unit)=text(label,12f,
        if(active)bg else grey,true).apply{
        gravity=Gravity.CENTER;background=rounded(if(active)primary else elevated,24,!active)
        pad(this,10,10);setOnClickListener{click()}
    }
    private fun edit(hintText:String,value:String="")=EditText(this).apply{
        hint=hintText;setText(value);setSingleLine(true);textSize=14f
        setTextColor(white);setHintTextColor(grey)
        background=rounded(elevated,14,true);pad(this,14,13)
        setSelectAllOnFocus(true)
    }
    private fun title(value:String,description:String):LinearLayout=col().apply{
        addView(text(value,26f,white,true))
        addView(gap(5));addView(text(description,13f,grey))
    }
    private fun toast(value:String)=Toast.makeText(this,value,Toast.LENGTH_LONG).show()
    private fun statsValue(status:String)=db.count(status).toString()
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor=bg;window.navigationBarColor=bg
        if(intent?.action==HISTORY){
            setContent{NexusSkin{NexusVideoHistory(this@MainActivity)}}
            return
        }
        db=VideoDb(this)
        Scheduling.ensure(this)
        root=col().apply{setBackgroundColor(bg)}
        setContentView(root)
        val top=row().apply{pad(this,19,12)}
        top.addView(ImageView(this).apply{
            setImageResource(com.azrael.pixivdumpsync.R.drawable.ic_asterion_downloader)
            scaleType=ImageView.ScaleType.FIT_CENTER
            contentDescription="Asterion Downloader"
        },LinearLayout.LayoutParams(dp(43),dp(43)))
        val appTitle=col().apply{setPadding(dp(10),0,0,0)}
        appTitle.addView(text("ASTERION DOWNLOADER",16f,white,true).apply{letterSpacing=0.04f})
        appTitle.addView(text("VIDEOS / MEDIA",10f,grey,true).apply{letterSpacing=0.08f})
        top.addView(appTitle,LinearLayout.LayoutParams(0,-2,1f))
        top.addView(text("HUB",11f,primary,true).apply{
            gravity=Gravity.CENTER
            minWidth=dp(50);minHeight=dp(48)
            isClickable=true;isFocusable=true
            contentDescription="Return to Asterion Downloader home"
            setOnClickListener{
                startActivity(Intent(this@MainActivity,com.azrael.pixivdumpsync.DownloaderHubActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        })
        root.addView(top)
        viewport=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=false}
        content=col().apply{pad(this,18,18)}
        viewport.addView(content)
        root.addView(viewport,LinearLayout.LayoutParams(-1,0,1f))
        navigation=row().apply{setBackgroundColor(surface);pad(this,6,9)}
        root.addView(navigation)
        val shared=if(intent?.action==Intent.ACTION_SEND)
            intent.getStringExtra(Intent.EXTRA_TEXT) else null
        if(!shared.isNullOrBlank())inputUrl=shared.trim()
        navigate("home")
    }
    private fun navigate(to:String){
        page=to
        viewport.scrollTo(0,0)
        draw()
    }
    private fun draw(){
        content.removeAllViews()
        when(page){
            "home"->home()
            "downloads"->downloads()
            "sources"->sources()
            else->settings()
        }
        navigation.removeAllViews()
        listOf(Triple("home","⌂","Home"),Triple("downloads","↓","Downloads"),
            Triple("sources","◎","Sources"),Triple("settings","⚙","Settings")).forEach{
            (key,icon,label)->
            val active=page==key
            val tab=col().apply{gravity=Gravity.CENTER;setOnClickListener{navigate(key)}}
            tab.addView(text(icon,23f,if(active)primary else grey,true).apply{gravity=Gravity.CENTER})
            tab.addView(gap(3))
            tab.addView(text(label,11f,if(active)white else grey,active).apply{gravity=Gravity.CENTER})
            navigation.addView(tab,LinearLayout.LayoutParams(0,dp(54),1f))
        }
    }
    private fun tile(number:String,label:String,color:Int):View{
        val item=col().apply{background=rounded(surface,16,true);pad(this,11,14)}
        item.addView(text(number,23f,color,true))
        item.addView(gap(3));item.addView(text(label,11f,grey))
        return item
    }
    private fun home(){
        val hero=col().apply{
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(35,36,40),Color.rgb(18,19,22))).apply{
                cornerRadius=dp(24).toFloat()
            };pad(this,21,24)
        }
        hero.addView(text("DIRECT VIDEO DOWNLOADS",11f,primary,true).apply{letterSpacing=0.08f})
        hero.addView(gap(9))
        hero.addView(text("Paste a video link.\nSave it locally.",26f,white,true))
        hero.addView(gap(8))
        hero.addView(text("Video page URLs are downloaded here. Keyword discovery and optional proxy settings are in Asterion.",13f,grey))
        add(content,hero)
        val box=card()
        box.addView(text("VIDEO URL",12f,primary,true))
        val input=edit("https://website.com/video",inputUrl)
        add(box,input,10)
        val actions=row()
        actions.addView(button("ADD DOWNLOAD",true){
            inputUrl=input.text.toString().trim()
            queueUrl(inputUrl)
        },LinearLayout.LayoutParams(0,-2,2f))
        actions.addView(button("PASTE",false){
            val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val pasted=clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
            if(pasted.isNotEmpty()){input.setText(pasted);inputUrl=pasted}
            else toast("Clipboard is empty")
        },LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=dp(9)})
        add(box,actions,11)
        add(box,text("Supported sites vary. Some require valid cookies or reject automated extraction.",12f,grey),11)
        add(content,box,14)
        val status=row()
        listOf(tile(statsValue("done"),"SAVED",mint),
            tile((db.count("queued")+db.count("running")).toString(),"PENDING",primary),
            tile(statsValue("error"),"ERRORS",bad)).forEach{
            status.addView(it,LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(6)})
        }
        add(content,status,16)
        add(content,text("QUICK ACTIONS",11f,grey,true),26)
        add(content,button("VIEW DOWNLOADS  →",false){navigate("downloads")},11)
        add(content,button("MANAGE MONITORED PAGES  →",false){navigate("sources")},9)
        add(content,text("RECENT TRANSFERS",12f,grey,true),25)
        val items=db.listVideos(5)
        if(items.isEmpty())add(content,empty("No videos yet","Paste a URL above to queue your first download."),10)
        else items.take(3).forEach{add(content,videoCard(it,true),9)}
        add(content,gap(22))
    }
    private fun queueUrl(value:String){
        if(!WebDiscovery.isUrl(value)) {
            toast("Enter a valid public HTTP or HTTPS video link");return
        }
        if(db.addVideo(value,value)) {
            requestTransfer(false)
            inputUrl=""
            navigate("downloads")
        } else toast("This URL is already in your history")
    }
    private fun requestTransfer(scan:Boolean){
        if(Build.VERSION.SDK_INT>=33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),107)
        }
        if(!com.azrael.pixivdumpsync.AppPower.enabled(this)) {
            toast("Download processing is disabled; turn it on to start queued items")
        } else if(!VideoEngine.launch(this,scan)) {
            toast("Android could not start or schedule a transfer worker")
        }
    }
    private fun empty(heading:String,description:String)=card().apply{
        addView(text("◇",25f,primary,true).apply{gravity=Gravity.CENTER})
        addView(gap(7))
        addView(text(heading,16f,white,true).apply{gravity=Gravity.CENTER})
        addView(gap(7))
        addView(text(description,12f,grey).apply{gravity=Gravity.CENTER})
    }
    private fun downloads(){
        add(content,title("Downloads","Active transfers, saved videos and failures"))
        val tabs=row()
        listOf("All","Active","Saved","Held","Paused","Failed").forEach{label->
            tabs.addView(pill(label,label==filter){filter=label;draw()},
                LinearLayout.LayoutParams(0,-2,1f).apply{rightMargin=dp(5)})
        }
        add(content,tabs,17)
        // Apply status selection inside SQLite BEFORE limiting results.
        // Previously the first 300 queued rows hid hundreds of real errors.
        val list=db.listVideosForTab(filter,300)
        val controls=row()
        controls.addView(text(list.size.toString()+" ITEMS",12f,grey,true),
            LinearLayout.LayoutParams(0,-2,1f))
        controls.addView(button("START QUEUE",false){requestTransfer(false)})
        add(content,controls,16)
        if(list.isEmpty())add(content,empty("Nothing here","Downloads will appear as you add URLs."),15)
        list.forEach{add(content,videoCard(it,false),9)}
        add(content,gap(24))
    }
    private fun videoCard(v:Video,compact:Boolean):View{
        val box=card()
        val label=when(v.status){
            "done"->"SAVED";"error"->"FAILED";"running"->"DOWNLOADING"
            "paused"->"PAUSED";"retry_wait"->"RETRY SCHEDULED"
            "full_only_hold"->"AWAITING VERIFIED FULL VERSION"
            else->"QUEUED"
        }
        val color=when(v.status){
            "done"->mint;"error"->bad;"running"->primary
            "paused"->grey;else->amber
        }
        box.addView(text(label,11f,color,true))
        add(box,text(v.title,14f,white,true),7)
        add(box,text(v.url,11f,grey),6)
        if(v.status=="running"){
            val verified=VideoTransferJournal.current(this,v.id)
                ?.verifiedBytes?.coerceAtLeast(0L)?:0L
            if(verified>0L){
                val progress=ProgressBar(this,null,
                    android.R.attr.progressBarStyleHorizontal).apply{
                    max=100;this.progress=v.progress
                    progressTintList=android.content.res.ColorStateList
                        .valueOf(primary)
                }
                add(box,progress,11)
            }
            add(box,text(VideoTransferProgressPolicy.description(
                v.progress,verified),11f,grey),5)
        }
        if(v.status=="error"){
            add(box,text(SourceDiagnostics.summary(v.error),12f,bad),9)
            add(box,text(SourceDiagnostics.retryAdvice(v.error),11f,grey),5)
        }
        if(!compact && v.status!="done"){
            VideoTransferJournal.current(this,v.id)?.let{state->
                add(box,text("Transfer stage: "+state.stage+
                    if(state.detail.isBlank())"" else " · "+state.detail,
                    11f,grey),6)
            }
        }
        if(v.status=="full_only_hold")
            add(box,text(v.error.orEmpty().ifBlank{
                "No verified full-runtime comparison; automatic download skipped."
            },12f,amber),9)
        if(!compact){
            val actions=row()
            val labelAction=when(v.status){
                "done"->"OPEN";"error"->"RETRY"
                "retry_wait"->"RETRY NOW"
                "full_only_hold"->"RECHECK FULL VERSION"
                "running"->"PAUSE"
                "paused"->"RESUME"
                else->"START"
            }
            actions.addView(button(labelAction,false){
                when(v.status){
                    "done"->openSaved(v)
                    "error","full_only_hold","retry_wait"->{
                        VideoEngine.retrySelectedVideo(this,v);draw()
                    }
                    "running"->{VideoEngine.pauseVideo(this,v);draw()}
                    "paused"->{VideoEngine.resumeVideo(this,v);draw()}
                    else->requestTransfer(false)
                }
            },LinearLayout.LayoutParams(0,-2,1f))
            actions.addView(button("REMOVE",false){
                AlertDialog.Builder(this).setTitle("Remove from history?")
                    .setMessage("The history entry will be removed. Previously saved files remain on your device.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("REMOVE"){_,_->
                        // A running worker owns a lease and open staging file.
                        // Revoke its claim and interrupt its actual process
                        // before hiding the row; never leave an invisible
                        // download running after the user removes it.
                        if(v.status=="done")
                            db.changeDisplayed(v){delete(v.id);true}
                        else if(!VideoEngine.cancelVideo(this,v))
                            toast("Transfer changed or awaiting publication. Refresh to review.")
                        draw()
                    }
                    .show()
            },LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=dp(8)})
            add(box,actions,13)
            if(v.status=="error")add(box,button("COPY TECHNICAL ERROR",false){
                val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Download error",v.error.orEmpty()))
                toast("Error copied")
            },8)
        }
        return box
    }
    private fun openSaved(video:Video){
        val address=video.savedUri?:return
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).apply{
                setDataAndType(Uri.parse(address),"video/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }.onFailure{toast("No installed app can open this video")}
    }
    private fun sources(){
        add(content,title("Watched pages","Monitor exact channel, profile or video-list pages"))
        val intro=card()
        intro.addView(text("HOW MONITORING WORKS",12f,primary,true))
        add(intro,text("Add the exact page URL. VideoFlow indexes new video links for review. Select the originals to download. It does not search websites by keywords or performer names.",13f,grey),9)
        add(intro,button("+  ADD PAGE URL"){addSourceDialog()},16)
        add(content,intro,16)
        val options=card()
        val checked=Switch(this).apply{
            text="Periodic source checking";textSize=14f;setTextColor(white)
            isChecked=getSharedPreferences("video_options",MODE_PRIVATE).getBoolean("auto",true)
            setOnCheckedChangeListener{_,enabled->Scheduling.configure(this@MainActivity,enabled)}
        }
        options.addView(checked)
        add(options,text("Android schedules checks approximately every 15 minutes or later. Disabled sources are skipped.",12f,grey),8)
        add(options,button("SCAN ENABLED PAGES",false){requestTransfer(true);toast("Page scan requested")},14)
        add(content,options,12)
        add(content,text("SAVED PAGES",12f,grey,true),24)
        val watches=db.listWatches().filter{WebDiscovery.isUrl(it.address)}
        if(watches.isEmpty())add(content,empty("No monitored pages","You can use direct URL downloads without adding any sources."),10)
        watches.forEach{w->
            val c=card()
            val top=row()
            top.addView(text(w.label,15f,white,true),LinearLayout.LayoutParams(0,-2,1f))
            val active=VideoWatchCommands.active(this,w)
            top.addView(pill(if(active)"ON" else "OFF",active){
                editMonitoredPage(if(active)"Source paused" else "New video checks enabled"){store->
                    VideoWatchCommands.update(applicationContext,store,w,live=!active,
                        history=if(active)false else null)
                }
            })
            c.addView(top)
            add(c,text(w.address,12f,grey),8)
            if(w.lastCheck>0)add(c,text("Last scan: "+
                DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(w.lastCheck)),
                11f,grey),7)
            if(w.error!=null)add(c,text("Issue: "+w.error,12f,amber),7)
            add(c,button("INDEX OLDER PAGES NOW",false){
                editMonitoredPage("History scan requested. Select originals to download."){store->
                    VideoWatchCommands.backfill(applicationContext,store,w)
                }
            },11)
            add(c,button("REMOVE PAGE",false){
                AlertDialog.Builder(this).setTitle("Remove page?")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton("REMOVE"){_,_->
                        editMonitoredPage("Page removed. Saved files retained."){store->
                            VideoWatchCommands.update(applicationContext,store,w,remove=true)
                        }
                    }
                    .show()
            },11)
            add(content,c,9)
        }
        add(content,gap(20))
    }
    private fun editMonitoredPage(success:String,edit:(VideoDb)->Boolean){
        val app=applicationContext
        kotlin.concurrent.thread(name="nexus-monitor-edit"){
            val changed=runCatching{VideoDb(app).use(edit)}.getOrDefault(false)
            runOnUiThread{
                if(isFinishing||isDestroyed)return@runOnUiThread
                toast(if(changed)success else "Check the current source and retry.")
                draw()
            }
        }
    }
    private fun addSourceDialog(){
        val box=col().apply{pad(this,17,13)}
        box.addView(text("Enter a specific channel, profile or listing URL. This is not a keyword search.",13f,grey))
        val address=edit("https://website.com/videos/")
        add(box,address,13)
        AlertDialog.Builder(this).setTitle("Monitor a page")
            .setView(box).setNegativeButton("Cancel",null)
            .setPositiveButton("ADD PAGE"){_,_->
                val link=address.text.toString().trim()
                if(!WebDiscovery.isUrl(link))toast("Enter a valid public HTTP(S) URL")
                else if(com.azrael.pixivdumpsync.RegistrationMedia.legacyPhotoWatch(link))
                    toast("Already registered as Image. Open Porn or Manage sources.")
                else if(!VideoWatchCommands.listing(link))toast("Choose an HTTPS listing. For a video, use Add a link.")
                else editMonitoredPage("New video checks enabled"){store->
                    VideoWatchCommands.save(applicationContext,store,link,Uri.parse(link).host.orEmpty(),monitor=true)
                    true
                }
            }.show()
    }
    private fun settings(){
        add(content,title("Settings","Downloads, cookies and optional cloud backup"))
        val prefs=getSharedPreferences("video_options",MODE_PRIVATE)
        val quality=card()
        quality.addView(text("DOWNLOAD PREFERENCES",12f,primary,true))
        add(quality,text("Maximum new videos per source scan",13f,white),13)
        val maximum=edit("3",prefs.getInt("max_new",3).toString()).apply{
            inputType=InputType.TYPE_CLASS_NUMBER
        }
        add(quality,maximum,8)
        add(quality,text("Preferred video format",13f,white),14)
        val choices=listOf("Compatible MP4 preferred","Best single-file available")
        val spinner=Spinner(this).apply{
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,choices)
            setSelection(if(prefs.getString("quality","")=="best")1 else 0)
            background=rounded(elevated,12)
        }
        add(quality,spinner,8)
        add(quality,button("SAVE PREFERENCES"){
            prefs.edit().putInt("max_new",maximum.text.toString().toIntOrNull()?.coerceIn(1,20)?:3)
                .putString("quality",if(spinner.selectedItemPosition==1)"best" else "best[ext=mp4]/best").apply()
            toast("Preferences saved")
        },14)
        add(content,quality,17)
        val routing=card()
        routing.addView(text("NETWORK / EXIT IP",12f,primary,true))
        add(routing,text("Acquisitions require a usable authorized Android VPN or supported explicit proxy. Select the exit in your VPN app; source access is verified by the provider. Enable Android VPN lockdown for protection across reconnection.",12f,grey),9)
        val routeSite=edit("Site URL or domain","https://www.eporner.com/")
        add(routing,routeSite,10)
        add(routing,button("CONNECT ANDROID VPN",false){
            runCatching{startActivity(Intent("android.settings.VPN_SETTINGS"))}
                .onFailure{toast("Open Android Settings > Connections > VPN")}
        },9)
        add(routing,button("VERIFY VPN EXIT COUNTRY",false){
            val address=routeSite.text.toString()
            kotlin.concurrent.thread(name="asterion-vpn-check"){
                val result=runCatching{NetworkRoute.verifyVpnExit(this,address)}
                    .getOrElse{it.message?:"VPN exit unavailable"}
                runOnUiThread{toast(result)}
            }
        },9)
        val routeChoices=listOf("Android VPN for acquisitions (default)","Require Android VPN for all site requests","HTTP proxy","SOCKS5 proxy")
        val routeMode=Spinner(this).apply{
            adapter=ArrayAdapter(this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,routeChoices)
            background=rounded(elevated,12)
        }
        add(routing,routeMode,10)
        val routeHost=edit("Proxy DNS name or IPv4 address")
        add(routing,routeHost,8)
        val routePort=edit("Proxy port").apply{
            inputType=InputType.TYPE_CLASS_NUMBER
        }
        add(routing,routePort,8)
        add(routing,button("LOAD SITE ROUTE",false){
            runCatching{NetworkRoute.configured(this,routeSite.text.toString())}.onSuccess{saved->
                routeMode.setSelection(when(saved?.mode){"vpn"->1;"http"->2;"socks5"->3;else->0})
                routeHost.setText(saved?.host.orEmpty())
                routePort.setText(saved?.port?.takeIf{it>0}?.toString().orEmpty())
                toast("Site route loaded")
            }.onFailure{toast(it.message?:"Stored route unavailable")}
        },10)
        add(routing,button("SAVE SITE ROUTE"){
            runCatching{
                val mode=when(routeMode.selectedItemPosition){
                    1->"vpn";2->"http";3->"socks5";else->"direct"
                }
                NetworkRoute.save(this,routeSite.text.toString(),mode,
                    routeHost.text.toString().trim(),
                    routePort.text.toString().toIntOrNull()?:0)
            }.onSuccess{toast("Network route saved")}
                .onFailure{toast(it.message?:"Invalid network route")}
        },9)
        add(routing,button("TEST EXIT IP",false){
            val address=routeSite.text.toString().trim()
            kotlin.concurrent.thread(name="videoflow-route-check"){
                val result=runCatching{NetworkRoute.compareExitIp(this,address)}
                    .getOrElse{"Exit route not verified: "+(it.message?:"Connection failed")}
                runOnUiThread{toast(result)}
            }
        },9)
        add(content,routing,12)
        val auth=card()
        auth.addView(text("AUTHENTICATED DOWNLOADS",12f,primary,true))
        add(auth,text("Optional: import a Netscape-format cookies.txt file for websites you are authorized to access.",12f,grey),9)
        add(auth,button("IMPORT COOKIE FILE",false){
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                type="*/*";addCategory(Intent.CATEGORY_OPENABLE)
            },551)
        },12)
        add(content,auth,12)
        val cloud=card()
        cloud.addView(text("ROUND SYNC / TERABOX",12f,primary,true))
        add(cloud,text("Configure a COPY task in Round Sync with local source Downloads/VideoFlow. The upload runs separately.",12f,grey),9)
        val cloudSwitch=Switch(this).apply{
            text="Request cloud backup after downloads";textSize=13f;setTextColor(white)
            isChecked=prefs.getBoolean("cloud_after",false)
        }
        add(cloud,cloudSwitch,8)
        val taskId=edit("Round Sync task ID",prefs.getInt("cloud_task",-1)
            .takeIf{it>=0}?.toString().orEmpty()).apply{
            inputType=InputType.TYPE_CLASS_NUMBER
        }
        add(cloud,taskId,9)
        add(cloud,button("SAVE CLOUD SETTINGS",false){
            prefs.edit().putBoolean("cloud_after",cloudSwitch.isChecked)
                .putInt("cloud_task",taskId.text.toString().toIntOrNull()?:-1).apply()
            toast("Cloud settings saved")
        },12)
        add(content,cloud,12)
        val diagnostics=card()
        diagnostics.addView(text("CRASH & TRANSFER DIAGNOSTICS",12f,primary,true))
        add(diagnostics,text("Inspect real Android process exits, transfer stages, selected-provider errors, and byte counts. No cookies or signed media links are displayed.",12f,grey),10)
        add(diagnostics,button("SHOW DIAGNOSTIC REPORT",false){
            val report=runCatching{VideoDiagnosticsReport.create(this)}
                .getOrElse{problem->
                    "Diagnostic collection failed: "+
                    VideoDiagnosticsReport.sanitize(
                        problem.message?:problem.javaClass.simpleName)
                }
            val viewer=ScrollView(this).apply{
                addView(text(report,12f,white).apply{
                    setTextIsSelectable(true)
                    setPadding(dp(15),dp(15),dp(15),dp(15))
                })
            }
            AlertDialog.Builder(this)
                .setTitle("Asterion Download diagnostic report")
                .setView(viewer)
                .setPositiveButton("COPY REPORT"){_,_->
                    val clipboard=getSystemService(CLIPBOARD_SERVICE)
                        as android.content.ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("Asterion Download diagnostics",report))
                    toast("Diagnostic report copied")
                }
                .setNegativeButton("CLOSE",null)
                .show()
        },11)
        add(content,diagnostics,12)
        add(content,text("Saved videos: Downloads/VideoFlow. VideoFlow does not bypass DRM or website authentication.",12f,grey),17)
        add(content,gap(24))
    }
    @Deprecated("Legacy Android picker")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==551&&resultCode==RESULT_OK){
            val fileUri=data?.data?:return
            runCatching{
                val target=File(filesDir,"videoflow/cookies.txt")
                target.parentFile?.mkdirs()
                contentResolver.openInputStream(fileUri)!!.use{source->
                    target.outputStream().use{source.copyTo(it)}
                }
                require(target.length()>0){"Cookie file empty"}
            }.onSuccess{toast("Cookies imported")}.onFailure{toast("Cookie import failed")}
        }
    }
    @Deprecated("Android back navigation")
    override fun onBackPressed(){
        if(page!="home")navigate("home")
        else super.onBackPressed()
    }
    private val pulse=object:Runnable{
        override fun run(){
            if(live){
                if(page=="downloads"){
                    val old=viewport.scrollY
                    draw()
                    viewport.post{viewport.scrollTo(0,old)}
                }
                handler.postDelayed(this,5500)
            }
        }
    }
    override fun onResume(){
        super.onResume()
        if(intent?.action==HISTORY)return
        live=true
        handler.removeCallbacks(pulse);handler.postDelayed(pulse,5500)
    }
    override fun onPause(){
        live=false;handler.removeCallbacks(pulse);super.onPause()
    }
}
