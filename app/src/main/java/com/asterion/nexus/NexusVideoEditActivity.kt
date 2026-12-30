package com.asterion.nexus

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Native timeline editor. Millisecond boundaries, reordered clips, export profile and cancellation. */
class NexusVideoEditActivity:ComponentActivity(){
    companion object{
        private const val OBSERVE="com.asterion.nexus.OBSERVE_EPISODE_ASSEMBLY"
        private const val RESUME="com.asterion.nexus.RESUME_SAVED_TIMELINE"
        // Main-thread tickets: persisting an order is not authority to launch a stale editor.
        private val pendingCloudOrders=java.util.WeakHashMap<android.app.Activity,Any>()
        internal fun resume(context:Context,entry:NexusTimelineHistory.Header){
            (context as? android.app.Activity)?.let{pendingCloudOrders.remove(it)}
            context.startActivity(Intent(context,NexusVideoEditActivity::class.java).setAction(RESUME)
                .putExtra("timeline",entry.key).putExtra("revision",entry.revision))
        }
        // PendingIntent identity includes the worker UUID. No source URI,
        // file name or credential is placed on the notification.
        internal fun observeAssembly(context:Context,id:java.util.UUID,pin:String)=
            Intent(context,NexusVideoEditActivity::class.java).setAction(OBSERVE)
                .setData(android.net.Uri.fromParts("nexus-episode",id.toString(),null))
                .putExtra("order",pin)

        fun open(context:Context,ids:List<String>,title:String,automatic:Boolean=false)=
            open(context,ids,title,automatic,false)
        fun open(context:Context,ids:List<String>,title:String,automatic:Boolean,autoExport:Boolean)=
            openSelection(context,ids,title,emptyList(),automatic,autoExport)
        internal fun openSelection(context:Context,ids:List<String>,title:String,locations:List<Long>,
                                   automatic:Boolean=false,autoExport:Boolean=false){
            require(locations.isEmpty() || locations.size==ids.size && locations.all{it>0})
            val activity=generateSequence(context){current->
                (current as? android.content.ContextWrapper)?.baseContext?.takeUnless{next->next===current}
            }.filterIsInstance<android.app.Activity>().firstOrNull()
            activity?.let{pendingCloudOrders.remove(it)}
            if(ids.size>1&&activity!=null&&(autoExport||NexusEpisodeOrder.validTitle(title.trim()))){
                val selection=ids.toList();val exact=locations.toList()
                retainOrder(activity,"registered_order",automatic,autoExport){
                    NexusAssemblyRequest(title.trim().ifBlank{if(automatic)"Assembled episodes" else "Edited video"},selection,locations=exact)
                }
                return
            }
            if(ids.size>100){
                Toast.makeText(context,"Open this order through Episode assembly and choose a valid output title.",Toast.LENGTH_LONG).show();return
            }
            context.startActivity(Intent(context,NexusVideoEditActivity::class.java)
                .putExtra("source_locations",locations.toLongArray())
                .putStringArrayListExtra("sources",ArrayList(ids)).putExtra("title",title).putExtra("automatic",automatic).putExtra("auto_export",autoExport))
        }
        private fun retainOrder(context:android.app.Activity,key:String,automatic:Boolean,autoExport:Boolean,
                                stillSelected:()->Boolean={true},request:()->NexusAssemblyRequest){
            val lifecycle=(context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
            if(lifecycle==null){
                Toast.makeText(context,"Reopen the selected episodes in Library.",Toast.LENGTH_LONG).show();return
            }
            fun canDispatch()=!context.isFinishing&&!context.isDestroyed&&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)&&stillSelected()
            if(!canDispatch())return
            val ticket=Any();pendingCloudOrders[context]=ticket
            val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
                if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE&&pendingCloudOrders[context]===ticket)
                    pendingCloudOrders.remove(context)
            }
            lifecycle.addObserver(observer)
            val app=context.applicationContext
            Thread{
                val result=runCatching{NexusAssemblyRequests.save(app,request())}
                context.runOnUiThread{
                    lifecycle.removeObserver(observer)
                    if(pendingCloudOrders[context]!==ticket)return@runOnUiThread
                    pendingCloudOrders.remove(context)
                    if(!canDispatch())return@runOnUiThread
                    result.onSuccess{pin->
                        context.startActivity(Intent(context,NexusVideoEditActivity::class.java)
                            .putExtra(key,pin).putExtra("automatic",automatic).putExtra("auto_export",autoExport))
                    }.onFailure{
                        Toast.makeText(context,it.message?:"This episode order could not be saved.",Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
        internal fun openCloud(context:android.app.Activity,files:List<NexusFileOpen.PlaybackItem>,title:String,
                               automatic:Boolean,autoExport:Boolean,stillSelected:()->Boolean={true}){
            pendingCloudOrders.remove(context)
            if(context.isFinishing||context.isDestroyed)return
            if(!stillSelected()){
                Toast.makeText(context,"Episode selection changed. Choose the exact originals again.",Toast.LENGTH_LONG).show()
                return
            }
            if(files.size>1){
                // Complete cloud selections are also app-private orders.
                val selected=files.toList()
                retainOrder(context,"cloud_order",automatic,autoExport,stillSelected){
                    NexusAssemblyRequest(title,emptyList(),selected.map{
                        NexusAssemblyRequest.Remote(it.uri().toString(),it.name(),it.mime(),it.identity())
                    })
                }
                return
            }
            context.startActivity(Intent(context,NexusVideoEditActivity::class.java)
                .putStringArrayListExtra("cloud_uris",ArrayList(files.map{it.uri().toString()}))
                .putStringArrayListExtra("cloud_names",ArrayList(files.map{it.name()}))
                .putStringArrayListExtra("cloud_types",ArrayList(files.map{it.mime()}))
                .putStringArrayListExtra("cloud_identities",ArrayList(files.map{it.identity()}))
                .putExtra("title",title).putExtra("automatic",automatic).putExtra("auto_export",autoExport))
        }
    }
    private val worker=Executors.newSingleThreadExecutor()
    private val cancel=AtomicBoolean(false)
    private lateinit var timeline:LinearLayout
    private lateinit var filmstrip:androidx.compose.ui.platform.ComposeView
    private val sequence=androidx.compose.runtime.mutableStateOf(NexusReviewSequence(emptyList(),0,false))
    private var focused=0
    private lateinit var status:TextView
    private lateinit var titleField:EditText
    private lateinit var exportButton:Button
    private lateinit var cancelButton:Button
    private lateinit var resolution:Spinner
    private lateinit var bitrate:Spinner
    private lateinit var codec:Spinner
    private lateinit var mute:CheckBox
    private lateinit var acceptTrackSelection:CheckBox
    private var draftProblem:String?=null
    private val rows=mutableListOf<Row>()
    private data class Row(val source:NexusVideoExport.Source,var start:String="0",var end:String=source.duration.toString(),var audioTrack:Int=source.audioTracks.firstOrNull()?.index?:-1)
    private var lease=false
    private var running=false
    private var initialTask:java.util.concurrent.Future<*>?=null
    private var ready=false
    private var draftSession:NexusTimelineHistory.Session?=null
    private var draftSelection:NexusTimelineHistory.Selection?=null
    private var stale=false
    private var automaticEditor=false
    private data class Initial(val originals:List<Row>,val rows:List<Row>,val proof:org.json.JSONArray)
    private data class Prepared(val items:Initial,val session:NexusTimelineHistory.Session,
        val selected:NexusTimelineHistory.Selection,val rebind:Boolean)
    private var initialRows=emptyList<Row>()
    private var unverifiedLegacy=false
    private var reviewLog=org.json.JSONArray()
    private var sceneTask:java.util.concurrent.Future<*>?=null
    private var reviewingScenes=false
    private var clipPreview:android.app.AlertDialog?=null
    private var pauseClip:(()->Unit)?=null
    private lateinit var repeatsButton:Button
    private fun preventOverwrite(){
        stale=true
        draftProblem="A newer timeline is saved. These changes did not replace it. Reopen Saved timelines."
        exportButton.isEnabled=false;highlightButton.isEnabled=false;repeatsButton.isEnabled=false
        status.text=draftProblem
    }
    private fun saveDraft(synchronous:Boolean=false):Boolean{
        if(!ready||draftProblem!=null||stale)return false
        val session=draftSession?:return false
        val selection=draftSelection?:return false
        sync()
        val clips=org.json.JSONArray()
        rows.forEach{clips.put(org.json.JSONObject().put("sha",it.source.item.sha256).put("start",it.start).put("end",it.end).put("audio_track",it.audioTrack))}
        val draft=org.json.JSONObject().put("clips",clips).put("title",titleField.text.toString())
            .put("resolution",resolution.selectedItemPosition).put("bitrate",bitrate.selectedItemPosition)
            .put("codec",codec.selectedItemPosition).put("mute",mute.isChecked).put("repeat_review",reviewLog)
            .put("track_selection_confirmed",acceptTrackSelection.isChecked).put("focused_clip",focused)
            .put("editor_receipt_version",2).put("unverified_legacy",unverifiedLegacy)
            .put("track_scope",trackScope(rows))
        val result=try{session.replace(selection,draft,synchronous)}
            catch(_:Exception){NexusTimelineHistory.Write.FAILED}
        if(result==NexusTimelineHistory.Write.SAVED)return true
        if(result==NexusTimelineHistory.Write.CONFLICT)preventOverwrite()
        else status.text="The timeline could not be saved. Check available space."
        return false
    }
    private fun restoreDraft(items:List<Row>):List<Row>{
        val session=draftSession?:return items
        val raw=session.expected?:return items
        return runCatching{
            val d=org.json.JSONObject(raw)
            val prior=NexusTimelineHistory.Selection.read(session.key,d)
            val a=d.getJSONArray("clips")
            require(a.length() in 1..300)
            val sources=items.associateBy{it.source.item.sha256}
            val restored=(0 until a.length()).map{i->
                val j=a.getJSONObject(i)
                val src=sources.getValue(j.getString("sha")).source
                val savedAudio=j.optInt("audio_track",src.audioTracks.firstOrNull()?.index?:-1)
                require(savedAudio==-1||src.audioTracks.any{it.index==savedAudio}){"Saved audio track unavailable"}
                val audio=savedAudio
                Row(src,j.getString("start"),j.getString("end"),audio)
            }
            titleField.setText(d.optString("title",titleField.text.toString()))
            resolution.setSelection(d.optInt("resolution").coerceIn(0,4))
            bitrate.setSelection(d.optInt("bitrate").coerceIn(0,3))
            codec.setSelection(d.optInt("codec").coerceIn(0,1))
            mute.isChecked=d.optBoolean("mute")
            acceptTrackSelection.isChecked=(prior==null || prior==draftSelection) &&
                d.optBoolean("track_selection_confirmed") &&
                d.optString("track_scope")==trackScope(restored)
            reviewLog=d.optJSONArray("repeat_review")?:org.json.JSONArray()
            unverifiedLegacy=d.optBoolean("unverified_legacy") ||
                (d.optInt("editor_receipt_version")<2 && automaticEditor &&
                    (restored.size!=items.size || restored.indices.any{i->
                        restored[i].source.item.sha256!=items[i].source.item.sha256 ||
                            restored[i].start.toLongOrNull()!=0L ||
                            restored[i].end.toLongOrNull()!=restored[i].source.duration
                    }))
            focused=NexusCutLayout.focus(d.optInt("focused_clip",0),0,restored.size)
            restored
        }.getOrElse{
            draftProblem="Retained timeline could not be restored. Reset explicitly to start another draft."
            items
        }
    }
    private lateinit var highlightButton:Button
    override fun onSaveInstanceState(outState:Bundle){
        super.onSaveInstanceState(outState)
        if(intent.action==RESUME)outState.putString("revision",
            draftSession?.lastRevision?:intent.getStringExtra("revision"))
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        NexusPhoneUploadActions.attach(this)
        if(intent.action==OBSERVE){
            val id=intent.data?.takeIf{it.scheme=="nexus-episode"}?.schemeSpecificPart
                ?.let{runCatching{java.util.UUID.fromString(it)}.getOrNull()}
            val pin=intent.getStringExtra("order")
            if(id==null||pin==null||!NexusAssemblyRequest.HEX.matches(pin)){finish();return}
            setContent{NexusSkin{NexusEpisodeReturn(id,pin){finish()}}}
            return
        }
        if(intent.action==RESUME){
            val key=intent.getStringExtra("timeline").orEmpty()
            val revision=state?.getString("revision")?:intent.getStringExtra("revision").orEmpty()
            intent.putExtra("revision",revision)
            setContentView(TextView(this).apply{text="Checking saved originals…";gravity=android.view.Gravity.CENTER})
            initialTask=worker.submit{
                val result=runCatching{NexusTimelineHistory.reopen(applicationContext,key,revision)}
                runOnUiThread{
                    if(isFinishing||isDestroyed||cancel.get())return@runOnUiThread
                    result.onSuccess{openEditor(state,null,it)}.onFailure{
                        Toast.makeText(this,"Timeline or original unavailable. Refresh Saved timelines or restore the selected copies.",Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
            return
        }
        val cloudOrder=intent.getStringExtra("cloud_order")
        val registeredOrder=intent.getStringExtra("registered_order")
        if(cloudOrder!=null&&registeredOrder!=null){finish();return}
        val pin=cloudOrder?:registeredOrder
        if(pin==null){openEditor(state,null);return}
        setContentView(TextView(this).apply{text="Checking episode order…";gravity=android.view.Gravity.CENTER})
        initialTask=worker.submit{
            val restored=runCatching{
                NexusAssemblyRequests.read(applicationContext,pin).also{require((cloudOrder!=null)==it.cloud.isNotEmpty())}
            }
            runOnUiThread{
                if(isFinishing || isDestroyed || cancel.get())return@runOnUiThread
                restored.onSuccess{order->openEditor(state,order)}.onFailure{
                    Toast.makeText(this,"Reopen the exact original episode selection.",Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }
    private fun openEditor(state:Bundle?,pinned:NexusAssemblyRequest?,retained:NexusTimelineHistory.Reopen?=null){
        val registeredIds=retained?.selection?.originals?.map{it.sha}?:pinned?.ids?:intent.getStringArrayListExtra("sources").orEmpty()
        val registeredLocations=retained?.selection?.originals?.map{it.location}?:pinned?.locations?:intent.getLongArrayExtra("source_locations")?.toList().orEmpty()
        if(registeredLocations.isNotEmpty() && (registeredLocations.size!=registeredIds.size ||
            registeredLocations.any{it<=0})){finish();return}
        val cloudUris=pinned?.cloud?.map{it.uri}?:intent.getStringArrayListExtra("cloud_uris").orEmpty()
        val cloudNames=pinned?.cloud?.map{it.name}?:intent.getStringArrayListExtra("cloud_names").orEmpty()
        val cloudTypes=pinned?.cloud?.map{it.mime}?:intent.getStringArrayListExtra("cloud_types").orEmpty()
        val cloudIdentities=pinned?.cloud?.map{it.identity}?:intent.getStringArrayListExtra("cloud_identities").orEmpty()
        val cloud=cloudUris.isNotEmpty()
        if(retained!=null && cloud){finish();return}
        if(cloud){
            if(cloudNames.size!=cloudUris.size||
                cloudTypes.size!=cloudUris.size||cloudIdentities.size!=cloudUris.size||
                cloudUris.any{android.net.Uri.parse(it).authority!=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY}||
                cloudTypes.any{!it.startsWith("video/")}){finish();return}
        }else if(registeredIds.isEmpty()){finish();return}
        if(retained==null&&intent.getBooleanExtra("automatic",false)&&intent.getBooleanExtra("auto_export",false)){
            // Only the observer belongs to this Activity. Leaving it must
            // not cancel staging, the verified assembly or its publication.
            val order=try {
                pinned?:NexusAssemblyRequest(intent.getStringExtra("title").orEmpty().trim().ifBlank{"Assembled episodes"},
                    if(cloud)emptyList() else registeredIds.toList(),cloudUris.indices.map{i->
                        NexusAssemblyRequest.Remote(cloudUris[i],cloudNames[i],cloudTypes[i],cloudIdentities[i])
                    },respectDraft=true,locations=registeredLocations)
            } catch(e:IllegalArgumentException){
                Toast.makeText(this,e.message?:"Cannot verify the episode order",Toast.LENGTH_LONG).show()
                finish();return
            }
            setContent{NexusSkin{NexusEpisodeRun(order,state!=null){finish()}}}
            return
        }
        if((if(cloud)cloudUris.size else registeredIds.size)>100){
            Toast.makeText(this,"Manual timeline review currently supports up to 100 originals. Complete automatic assembly is available for larger selections.",Toast.LENGTH_LONG).show()
            finish();return
        }
        NexusVideoInputs.begin(applicationContext);lease=true
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(16,16,16,16);setBackgroundColor(NexusViewRoles.CANVAS)}
        fun heading(s:String)=TextView(this).apply{text=s;setTextColor(-1);textSize=16f}
        fun choices(values:List<String>)=Spinner(this).apply{adapter=ArrayAdapter(this@NexusVideoEditActivity,android.R.layout.simple_spinner_dropdown_item,values)}
        val editorTitle=heading("Video timeline")
        layout.addView(editorTitle)
        titleField=EditText(this).apply{hint="Output title";setSingleLine(true);setText(pinned?.title?:intent.getStringExtra("title").orEmpty().ifBlank{"Edited video"});setTextColor(-1)}
        layout.addView(titleField)
        val reset=Button(this).apply{text="Reset timeline draft";setOnClickListener{if(ready&&!running&&!stale){
            android.app.AlertDialog.Builder(this@NexusVideoEditActivity).setMessage("Reset all edits and restore every full original?")
                .setPositiveButton("Reset"){_,_->
                    focused=0;rows.clear();rows.addAll(initialRows.map{it.copy()});reviewLog=org.json.JSONArray()
                    unverifiedLegacy=false;draftProblem=null;acceptTrackSelection.isChecked=false;renderRows()
                    if(saveDraft(true))status.text="Initial timeline restored"
                }.setNegativeButton("Cancel",null).show()
        }}}
        filmstrip=androidx.compose.ui.platform.ComposeView(this).apply{
            visibility=android.view.View.GONE
            setContent{
                NexusSkin{
                    val current=sequence.value
                    NexusClipReview(current){index->
                        if(!running && ready && sequence.value===current && index in rows.indices){
                            sync()
                            if(index==focused)preview(rows[index])
                            else{focused=index;renderRows();saveDraft()}
                        }
                    }
                }
            }
        }
        layout.addView(filmstrip,LinearLayout.LayoutParams(-1,-2))
        timeline=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        layout.addView(timeline)
        val controlsPanel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;visibility=android.view.View.GONE}
        val format=Button(this).apply{isAllCaps=false}
        layout.addView(format)
        layout.addView(controlsPanel)
        controlsPanel.addView(heading("Resolution · preserve aspect with padding"))
        resolution=choices(listOf("1280 × 720","1920 × 1080","1080 × 1920","3840 × 2160","854 × 480"));controlsPanel.addView(resolution)
        controlsPanel.addView(heading("Video bitrate"))
        bitrate=choices(listOf("4 Mbps","8 Mbps","16 Mbps","30 Mbps"));controlsPanel.addView(bitrate)
        codec=choices(listOf("H.264 / AAC MP4","HEVC / AAC MP4"));controlsPanel.addView(codec)
        mute=CheckBox(this).apply{text="Remove audio";setTextColor(-1)};controlsPanel.addView(mute)
        fun refreshFormat(){
            val prefix=if(controlsPanel.visibility==android.view.View.VISIBLE)"Hide settings" else "Output settings"
            format.text="$prefix · ${resolution.selectedItem} · ${bitrate.selectedItem} · ${codec.selectedItem}"+
                if(mute.isChecked)" · Muted" else ""
        }
        format.setOnClickListener{
            controlsPanel.visibility=if(controlsPanel.visibility==android.view.View.VISIBLE)
                android.view.View.GONE else android.view.View.VISIBLE
            refreshFormat()
        }
        val profileListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,view:android.view.View?,position:Int,id:Long){refreshFormat()}
        }
        for(control in listOf(resolution,bitrate,codec))control.onItemSelectedListener=profileListener
        mute.setOnCheckedChangeListener{_,_->
            refreshFormat()
            if(ready && !running){acceptTrackSelection.isChecked=false;refreshTrackScope();saveDraft()}
        }
        refreshFormat()
        acceptTrackSelection=CheckBox(this).apply{
            text="Export the chosen audio track only; alternate audio, subtitles and other tracks remain in the originals."
            setTextColor(-1)
        }
        acceptTrackSelection.visibility=android.view.View.GONE
        layout.addView(acceptTrackSelection)
        status=heading("Verifying sources…")
        exportButton=Button(this).apply{text="Export MP4";isEnabled=false;setOnClickListener{startExport()}}
        highlightButton=Button(this).apply{text="Suggest motion montage";isEnabled=false;setOnClickListener{suggestHighlights()}}
        layout.addView(highlightButton)
        repeatsButton=Button(this).apply{text="Review similar episode-edge scenes";isEnabled=false;setOnClickListener{reviewRepeats()}}
        layout.addView(repeatsButton)
        fun displayMode(automatic:Boolean){
            automaticEditor=automatic
            editorTitle.text=if(automatic)"Episode Assembly review" else "Video timeline"
            highlightButton.visibility=if(automatic)android.view.View.GONE else android.view.View.VISIBLE
            repeatsButton.visibility=if(automatic)android.view.View.VISIBLE else android.view.View.GONE
        }
        displayMode(retained?.selection?.automatic?:intent.getBooleanExtra("automatic",false))
        layout.addView(reset)
        cancelButton=Button(this).apply{text="Cancel processing";isEnabled=false;setOnClickListener{
            cancel.set(true);isEnabled=false
            if(reviewingScenes)status.text="Cancelling scene review; originals unchanged"
            else if(!ready){initialTask?.cancel(true);status.text="Preparation cancelled; originals unchanged"}
        }}
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(NexusViewRoles.CANVAS)}
        root.addView(ScrollView(this).apply{isFillViewport=true;addView(layout)},LinearLayout.LayoutParams(-1,0,1f))
        val footer=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(16,8,16,8)}
        footer.addView(status)
        val controls=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        controls.addView(exportButton,LinearLayout.LayoutParams(0,-2,1f))
        controls.addView(cancelButton,LinearLayout.LayoutParams(0,-2,1f))
        footer.addView(controls);root.addView(footer)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,bars.bottom);insets
        }
        setContentView(root)
        androidx.core.view.ViewCompat.requestApplyInsets(root)
        cancelButton.isEnabled=true
        if(retained!=null){
            prepareTimeline(registeredIds,registeredLocations,automaticEditor,::refreshFormat,retained)
            return
        }
        initialTask=worker.submit{
            fun report(message:String){
                runOnUiThread{if(!isDestroyed&&!isFinishing&&!cancel.get())status.text=message}
            }
            val locations=mutableListOf<Long>()
            val resolved=runCatching{
                if(cloud)cloudUris.indices.map{index->
                    val stopped={cancel.get()||Thread.currentThread().isInterrupted}
                    if(stopped())throw java.io.InterruptedIOException("Preparation cancelled")
                    report("Reading episode "+(index+1)+" of "+cloudUris.size+" · "+cloudNames[index])
                    NexusVideoInputs.prepareCloud(applicationContext,android.net.Uri.parse(cloudUris[index]),
                        cloudNames[index],cloudTypes[index],cloudIdentities[index],stopped){read,total->
                        report("Reading episode "+(index+1)+" of "+cloudUris.size+" · "+read/1048576+" / "+total/1048576+" MiB")
                    }.also{locations.add(it.locationId)}.sha256
                }else registeredIds.also{locations.addAll(registeredLocations)}
            }
            if(resolved.isFailure){
                val problem=resolved.exceptionOrNull()?.message?:"Original unavailable"
                runOnUiThread{if(!isDestroyed&&!isFinishing&&!cancel.get()){
                    cancelButton.isEnabled=false;status.text=problem
                }}
                return@submit
            }
            if(cancel.get()||Thread.currentThread().isInterrupted)return@submit
            val ids=resolved.getOrThrow()
            val saved=runCatching{
                require(ids.isNotEmpty() && ids.distinct().size==ids.size && ids.all{NexusAssemblyRequest.HEX.matches(it)})
                NexusTimelineDrafts.saved(applicationContext,ids)
            }.getOrElse{
                report("Choose distinct available originals. No saved timeline was changed.")
                return@submit
            }
            runOnUiThread{
                if(isDestroyed || isFinishing || cancel.get())return@runOnUiThread
                fun begin(automatic:Boolean){
                    if(isDestroyed || isFinishing || cancel.get())return
                    displayMode(automatic)
                    prepareTimeline(ids,locations.toList(),automatic,::refreshFormat)
                }
                val choices=NexusTimelineDrafts.choices(automaticEditor,saved)
                if(choices.size==1)begin(choices.single())
                else{
                    val labels=choices.map{automatic->
                        (if(automatic in saved)"Resume saved " else "Start new ")+
                            if(automatic)"episode review" else "manual edit"
                    }
                    android.app.AlertDialog.Builder(this).setTitle("Choose a timeline for these originals")
                        .setItems(labels.toTypedArray()){_,index->begin(choices[index])}
                        .setNegativeButton("Back"){_,_->finish()}.setOnCancelListener{finish()}.show()
                }
            }
        }
    }

    /** All origins resolve to one exact ordered key before choosing a draft.
     * Switching modes keeps the already staged cloud source lease. */
    private fun prepareTimeline(ids:List<String>,locations:List<Long>,automatic:Boolean,
                                refreshFormat:()->Unit,retained:NexusTimelineHistory.Reopen?=null){
        val draftKey=NexusTimelineDrafts.key(ids,automatic)
        initialTask=worker.submit{
            fun report(message:String){
                runOnUiThread{if(!isDestroyed&&!isFinishing&&!cancel.get())status.text=message}
            }
            val result=runCatching{
                val session=retained?.session?:NexusTimelineHistory.Session(NexusTimelineHistory.preferences(applicationContext),draftKey)
                check(session.key==draftKey && session.current()){"Reopen the updated timeline."}
                val sources=ids.mapIndexed{index,id->
                    report("Opening episode "+(index+1)+" of "+ids.size)
                    NexusVideoExport.sourceAt(applicationContext,id,locations.getOrNull(index)?:0L,NexusVideoInputs.InputProgress{stage,bytes->
                        report(assemblyStageLabel(stage,index+1,ids.size)+" · "+bytes/1048576L+" MiB")
                    },retained?.selection?.originals?.get(index))
                }
                val registry=NexusRegistry(applicationContext)
                val selected=NexusTimelineHistory.Selection(automatic,sources.map{
                    NexusTimelineHistory.Original.capture(registry,it.item)
                })
                require(selected.key==draftKey)
                if(retained!=null)check(selected==retained.selection){"Reopen the exact saved originals."}
                val prior=runCatching{session.expected?.let{
                    NexusTimelineHistory.Selection.read(draftKey,org.json.JSONObject(it))
                }}.getOrNull()
                val originals=sources.map{Row(it)}
                val uncut=Initial(originals,originals,org.json.JSONArray())
                // Never rescan or inject a different cut set into a saved draft.
                val items=if(automatic&&sources.size>=2&&session.expected==null){
                    val main=sources.map{it.audioTracks.firstOrNull()?.index?:-1}
                    val plan=NexusEpisodeAssembly.exactPlanForSources(sources,main){stage,index,total,_->
                        report(assemblyStageLabel(stage,index,total))
                    }
                    val durations=sources.associate{it.item.sha256 to it.duration}
                    val exact=try{NexusEpisodeProofReceipt.exact(plan.proofs,durations)}
                        catch(_:IllegalArgumentException){null}
                    if(exact==null||exact.bindings.isEmpty())uncut else {
                        val byId=sources.associateBy{it.item.sha256}
                        val suggested=exact.timeline.map{range->
                            Row(byId.getValue(range.sha),range.start.toString(),range.end.toString())
                        }
                        Initial(originals,suggested,NexusEpisodeProofReceipt.forEditor(plan.proofs))
                    }
                }else uncut
                if(retained!=null)for(original in selected.originals){
                    if(cancel.get() || Thread.currentThread().isInterrupted)throw InterruptedException()
                    original.live(registry)
                }
                Prepared(items,session,selected,prior!=null && prior!=selected)
            }
            runOnUiThread{
                if(isDestroyed||isFinishing)return@runOnUiThread
                cancelButton.isEnabled=false
                if(cancel.get())return@runOnUiThread
                result.onSuccess{prepared->
                    fun show(){
                        if(isDestroyed||isFinishing||cancel.get()||ready)return
                        if(!prepared.session.current()){
                            status.text="A newer timeline is saved. Reopen Saved timelines.";return
                        }
                        draftSession=prepared.session;draftSelection=prepared.selected
                        val items=prepared.items
                        initialRows=items.originals.map{it.copy()}
                        reviewLog=items.proof
                        rows.addAll(restoreDraft(items.rows));renderRows();refreshFormat()
                        status.text=draftProblem?:when{
                            unverifiedLegacy->"Earlier edits retained. Check all cuts before export."
                            reviewLog.length()>0->"Reviewed timeline · Check joins and selected tracks"
                            else->"Trim and reorder clips"
                        }
                        exportButton.isEnabled=true;ready=true;highlightButton.isEnabled=true
                        repeatsButton.isEnabled=items.originals.size in 2..100
                    }
                    if(prepared.rebind)android.app.AlertDialog.Builder(this).setTitle("Use these copies for the saved edits?")
                        .setMessage("The videos match, but at least one saved copy or location is different. Continuing replaces the draft’s source selection on save. Cuts are kept; check the tracks again.")
                        .setPositiveButton("Use selected copies"){_,_->show()}.setNegativeButton("Back"){_,_->finish()}
                        .setOnCancelListener{finish()}.show()
                    else show()
                }.onFailure{status.text="Cannot edit: "+it.message}
            }
        }
    }
    private data class Editor(val row:Row,val start:EditText,val end:EditText)
    private var editor:Editor?=null
    private fun sync(){
        val edit=editor?:return
        if(rows.getOrNull(focused)!==edit.row)return
        edit.row.start=edit.start.text.toString();edit.row.end=edit.end.text.toString()
    }
    private fun updateSequence(){
        sequence.value=NexusReviewSequence(rows.map{row->NexusReviewClip(row.source,
            NexusCutLayout.Span(row.start.toLongOrNull(),row.end.toLongOrNull(),row.source.duration))},focused,running)
    }
    private fun trackScope(items:List<Row>)=NexusEpisodeLanguage.scope(
        items.map{it.source},items.map{it.audioTrack},mute.isChecked)

    private fun chooseSharedAudio(){
        if(!ready||running||draftProblem!=null)return
        if(mute.isChecked){status.text="Turn off Remove audio in Output settings first.";return}
        sync()
        val choices=NexusEpisodeLanguage.sharedTracks(rows.map{it.source.audioTracks}).entries.toList()
        if(choices.isEmpty()){
            status.text="No language has one clear track in every clip. Use the individual track controls."
            return
        }
        val previous=trackScope(rows)
        val labels=choices.map{(language,selection)->
            val label=java.util.Locale.forLanguageTag(language).displayLanguage
            val code=language.uppercase(java.util.Locale.ROOT)
            val title=if(label.isBlank()||label.equals(code,true))code else "$label ($code)"
            if(rows.indices.all{rows[it].audioTrack==selection[it]})"$title · selected" else title
        }
        android.app.AlertDialog.Builder(this).setTitle("Apply one language to all ${rows.size} clips")
            .setItems(labels.toTypedArray()){_,which->
                if(running||isFinishing||isDestroyed||trackScope(rows)!=previous)return@setItems
                val (language,indices)=choices[which]
                sync()
                // Never carry over evidence that depended on a different
                // dub, or discard a joined scene to make a new choice fit.
                if(reviewLog.length()>0){
                    val valid=runCatching{
                        val proposed=rows.mapIndexed{i,row->
                            NexusVideoExport.Clip(row.source.item.sha256,row.start.toLong(),row.end.toLong(),indices[i])
                        }
                        NexusSceneCutReceipt.requireValid(proposed,reviewLog,false)
                        NexusEpisodeProofReceipt.requireValid(proposed,rows.associate{
                            it.source.item.sha256 to it.source.duration},reviewLog,false,true)
                    }
                    if(valid.isFailure){
                        status.text="These tracks don’t match the reviewed cuts. Nothing changed. Restore the reviewed settings or reset the draft before choosing another language."
                        return@setItems
                    }
                }
                for(i in rows.indices)rows[i].audioTrack=indices[i]
                acceptTrackSelection.isChecked=false
                renderRows()
                status.text=if(saveDraft(true))"Selected ${language.uppercase(java.util.Locale.ROOT)} for every clip. Check the preview before exporting."
                    else draftProblem?:"Tracks changed here but the draft could not be saved."
            }.setNegativeButton("Cancel",null).show()
    }

    private fun refreshTrackScope():Boolean {
        val mixed=!mute.isChecked && NexusEpisodeLanguage.mixed(
            NexusEpisodeLanguage.selected(rows.map{it.source},rows.map{it.audioTrack}))
        val ask=mixed || rows.any{it.source.otherTracks>0||it.source.audioTracks.size>1}
        acceptTrackSelection.visibility=if(ask)android.view.View.VISIBLE else android.view.View.GONE
        acceptTrackSelection.text=when{
            mute.isChecked->"Export without audio. Subtitles and other tracks remain in the originals."
            mixed->"Keep the language changes between selected audio tracks. Alternate tracks and subtitles stay in the originals."
            else->"Keep the selected audio only. Alternate tracks and subtitles stay in the originals."
        }
        return ask
    }
    private fun renderRows(){
        editor=null;timeline.removeAllViews()
        focused=NexusCutLayout.focus(focused,0,rows.size)
        updateSequence()
        filmstrip.visibility=if(rows.isEmpty())android.view.View.GONE else android.view.View.VISIBLE
        refreshTrackScope()
        // A single focused form edits the exact row, not the first equal
        // occurrence of a duplicated source. Every cut remains in the EDL.
        rows.getOrNull(focused)?.let{row->
            val i=focused
            val entry=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
            entry.addView(TextView(this).apply{text="${i+1}. ${row.source.item.displayName} · ${row.source.duration} ms";setTextColor(-1)})
            if(automaticEditor){
                val names=rows.distinctBy{it.source.item.sha256}.map{it.source.item.displayName}
                val plan=NexusEpisodeOrder.plan(names)
                if(plan.notes.isNotEmpty()||plan.changesOrder)entry.addView(TextView(this).apply{
                    text=(plan.notes+if(plan.changesOrder)listOf("Playback differs from filename numbering.") else emptyList())
                        .joinToString(" ");setTextColor(NexusViewRoles.TEXT)
                })
            }
            val times=LinearLayout(this)
            fun time(h:String,v:String):EditText{
                val holder=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
                holder.addView(TextView(this).apply{text=h;setTextColor(-1)})
                val field=EditText(this).apply{
                    setText(v);inputType=InputType.TYPE_CLASS_NUMBER;setTextColor(-1)
                    setSingleLine(true);isEnabled=!running;contentDescription=h
                }
                holder.addView(field)
                times.addView(holder,LinearLayout.LayoutParams(0,-2,1f))
                return field
            }
            val a=time("Start ms",row.start);val b=time("End ms",row.end)
            editor=Editor(row,a,b)
            val watcher=object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
                override fun afterTextChanged(s:android.text.Editable?){
                    if(editor?.start===a){sync();updateSequence()}
                }
            }
            a.addTextChangedListener(watcher);b.addTextChangedListener(watcher)
            entry.addView(times)
            val controls=LinearLayout(this)
            fun action(label:String,enabled:Boolean,move:Int,fn:()->Unit){
                controls.addView(Button(this).apply{
                    text=label;isEnabled=enabled&&!running;isAllCaps=false
                    contentDescription=when(label){"←"->"Move earlier";"→"->"Move later";else->label}
                    setOnClickListener{
                        if(!running&&rows.getOrNull(i)===row){
                            sync();fn();acceptTrackSelection.isChecked=false;focused=NexusCutLayout.focus(i,move,rows.size);renderRows();saveDraft()
                        }
                    }
                },LinearLayout.LayoutParams(0,-2,1f))
            }
            action("←",i>0,-1){rows.add(i-1,rows.removeAt(i))}
            action("→",i<rows.lastIndex,1){rows.add(i+1,rows.removeAt(i))}
            action("Duplicate",rows.size<300,1){rows.add(i+1,row.copy())}
            action("Remove",rows.size>1,0){rows.removeAt(i)}
            entry.addView(controls)
            if(row.source.audioTracks.isNotEmpty()){
                val choices=listOf(-1)+row.source.audioTracks.map{it.index}
                val names=listOf("No audio")+row.source.audioTracks.map{"Track "+it.index+" · "+it.language+" · "+it.mime}
                entry.addView(TextView(this).apply{text="Clip audio";setTextColor(-1)})
                entry.addView(Spinner(this).apply{
                    adapter=ArrayAdapter(this@NexusVideoEditActivity,android.R.layout.simple_spinner_dropdown_item,names)
                    setSelection(choices.indexOf(row.audioTrack).coerceAtLeast(0))
                    isEnabled=!running
                    onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
                        override fun onNothingSelected(parent:AdapterView<*>?){}
                        override fun onItemSelected(parent:AdapterView<*>?,view:android.view.View?,position:Int,id:Long){
                            val chosen=choices[position]
                            if(editor?.row===row&&!running&&row.audioTrack!=chosen){
                                row.audioTrack=chosen;acceptTrackSelection.isChecked=false;refreshTrackScope();saveDraft()
                            }
                        }
                    }
                })
            }
            if(rows.size>1&&rows.any{it.source.audioTracks.size>1})entry.addView(Button(this).apply{
                text="Match audio language across clips";isAllCaps=false;isEnabled=!running&&draftProblem==null
                setOnClickListener{chooseSharedAudio()}
            })
            entry.addView(Button(this).apply{text="Preview / mark clip";isEnabled=!running;setOnClickListener{sync();preview(row)}})
            timeline.addView(entry)
        }
    }
    private fun preview(row:Row,reviewOnly:Boolean=false){
        if(clipPreview!=null || isFinishing || isDestroyed)return
        val source=row.source
        val initial=NexusCutLayout.preview(NexusCutLayout.Span(
            row.start.toLongOrNull(),row.end.toLongOrNull(),source.duration))
        if(initial==null){
            Toast.makeText(this,if(source.duration>Int.MAX_VALUE)
                "This movie exceeds the player clock. Use numerical marks."
                else "Check the marks first: start before end, both inside this video.",Toast.LENGTH_LONG).show()
            return
        }
        val input=NexusClipPlayback(source.item.displayName,android.net.Uri.fromFile(source.file),
            source.duration,source.audioTracks,if(mute.isChecked)-1 else row.audioTrack)
        val applyMarks:((NexusCutLayout.Marks)->Unit)?=if(reviewOnly)null else {marks->
            if(rows.getOrNull(focused)===row && !running){
                row.start=marks.start.toString()
                row.end=marks.end.toString()
                renderRows()
                if(!saveDraft(true))status.text=draftProblem?:"Marks changed here, but the timeline could not be saved."
            }
        }
        val handle=showNexusClip(input,initial,applyMarks=applyMarks){dialog->
            if(clipPreview===dialog){clipPreview=null;pauseClip=null}
        }
        clipPreview=handle.dialog
        pauseClip=handle.pause
    }
    override fun onPause(){pauseClip?.invoke();saveDraft(true);super.onPause()}
    override fun onResume(){
        super.onResume()
        if(ready && (stale || draftSession?.current()==false))preventOverwrite()
    }
    private fun reviewRepeats(){
        if(running||!ready)return
        sync()
        val ordered=rows.map{it.source}.filterIndexed { i,source->
            i==0 || rows[i-1].source.item.sha256!=source.item.sha256
        }
        if(ordered.size !in 2..100 || ordered.map{it.item.sha256}.distinct().size!=ordered.size){
            status.text="Keep each episode’s clips together in the intended order before comparing scenes.";return
        }
        val sources=ordered.toList()
        val selected=rows.map{it.copy()}
        val muted=mute.isChecked
        if(!muted && selected.groupBy{it.source.item.sha256}.any{(_,clips)->clips.map{it.audioTrack}.distinct().size!=1}){
            status.text="Choose one audio track per episode before comparing scenes.";return
        }
        cancel.set(false);reviewingScenes=true
        running=true;renderRows();exportButton.isEnabled=false;highlightButton.isEnabled=false;repeatsButton.isEnabled=false;cancelButton.isEnabled=true
        status.text="Comparing decoded edge scenes across ${sources.size} episodes…"
        sceneTask=worker.submit{
            val result=runCatching{NexusSceneReview.scan(applicationContext,sources,{cancel.get()}){index,total->
                runOnUiThread{if(!isDestroyed&&!isFinishing&&!cancel.get())status.text="Inspecting episode $index of $total"}
            }}
            runOnUiThread{
                if(isDestroyed||isFinishing)return@runOnUiThread
                reviewingScenes=false;sceneTask=null;running=false;renderRows();exportButton.isEnabled=true
                highlightButton.isEnabled=true;repeatsButton.isEnabled=true;cancelButton.isEnabled=false
                if(cancel.getAndSet(false)){status.text="Scene review cancelled; timeline unchanged";return@runOnUiThread}
                result.onFailure{status.text="Scene review unavailable: "+it.message}.onSuccess{groups->
                    status.text=if(groups.isEmpty())"No reliable repeated visual scene candidates found; footage retained" else "Review suggested scenes before choosing cuts"
                    if(selected!=rows || muted!=mute.isChecked)status.text="Timeline or track selection changed. Compare again."
                    else if(groups.isNotEmpty())showRepeatReview(sources,groups)
                }
            }
        }
    }
    private fun showRepeatReview(sources:List<NexusVideoExport.Source>,groups:List<NexusSceneReview.Group>){
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(18,12,18,12)}
        val selected=linkedSetOf<Pair<NexusSceneReview.Group,NexusSceneReview.Span>>()
        val held=mutableSetOf<Pair<NexusSceneReview.Group,NexusSceneReview.Span>>()
        val guarded=mutableMapOf<Pair<NexusSceneReview.Group,NexusSceneReview.Span>,NexusCrossEncodeAssembly.Checked>()
        val protected=NexusSceneReview.protected(groups)
        val reviewedRows=rows.map{it.copy()}
        val muted=mute.isChecked
        val tracks=reviewedRows.associate{it.source.item.sha256 to if(muted)-1 else it.audioTrack}
        val before=runCatching{rows.map{
            val start=it.start.toLong();val end=it.end.toLong()
            require(end<=it.source.duration)
            NexusSceneCutPolicy.Range(it.source.item.sha256,start,end)
        }}.getOrElse{status.text="Correct clip boundaries before reviewing repeated scenes";return}
        val prior=runCatching{NexusSceneCutReceipt.decode(reviewLog)}.getOrElse{
            status.text=it.message?:"Retained review is invalid";return
        }
        if(!NexusSceneCutPolicy.valid(before,prior)){
            status.text="Restore the earlier reviewed timeline or reset before adding cuts";return
        }
        fun range(span:NexusSceneReview.Span)=NexusSceneCutPolicy.Range(sources[span.index].item.sha256,span.start,span.end)
        fun cut(group:NexusSceneReview.Group,span:NexusSceneReview.Span):NexusSceneCutPolicy.Cut?{
            guarded[group to span]?.let{return it.cut}
            val witness=group.spans.singleOrNull{it.index==group.retainedIndex}?:return null
            return if(witness.index==span.index)null else NexusSceneCutPolicy.Cut(range(span),range(witness))
        }
        // Decoding a long season need not construct every checkbox,
        // listener and preview action at once. Retain explicit decisions
        // across pages; a failed check cannot regain eligibility on scroll.
        val scroll=ScrollView(this).apply{addView(panel)}
        val entries=groups.flatMap{g->g.spans.map{span->g to span}}
        if(entries.isEmpty()){status.text="No matched intervals. All footage retained.";return}
        val count=TextView(this)
        fun updateCount(){
            count.text=selected.size.toString()+" cuts checked across all pages"
        }
        fun show(span:NexusSceneReview.Span,removed:NexusSceneCutPolicy.Range?=null){
            val source=sources[span.index]
            preview(Row(source,(removed?.start?:span.start).toString(),(removed?.end?:span.end).toString(),
                tracks.getValue(source.item.sha256)),true)
        }
        val perPage=12
        fun page(start:Int,onlySelected:Boolean){
            panel.removeAllViews()
            val visible=if(onlySelected)entries.filter{it in selected} else entries
            if(visible.isEmpty()){page(0,false);return}
            val first=start.coerceAtMost((visible.size-1)/perPage*perPage).coerceAtLeast(0)
            val after=minOf(first+perPage,visible.size)
            val subset=visible.subList(first,after)
            val nav=LinearLayout(this)
            fun direction(label:String,at:Int){
                nav.addView(Button(this).apply{
                    text=label;isAllCaps=false;isEnabled=at in visible.indices
                    setOnClickListener{page(at,onlySelected)}
                },LinearLayout.LayoutParams(0,-2,1f))
            }
            direction("Previous",first-perPage)
            nav.addView(TextView(this).apply{text=" "+(first+1)+"–"+after+" / "+visible.size+" "})
            direction("Next",after)
            panel.addView(nav)
            updateCount()
            panel.addView(count)
            val toggle=Button(this).apply{
                text=if(onlySelected)"All matches" else "Review checked cuts"
                isAllCaps=false
                setOnClickListener{
                    if(onlySelected || selected.isNotEmpty())page(0,!onlySelected)
                    else Toast.makeText(this@NexusVideoEditActivity,"No cuts checked.",Toast.LENGTH_SHORT).show()
                }
            }
            panel.addView(toggle)
            panel.addView(TextView(this).apply{
                text="A picture match alone does not confirm dialogue or story. Check both copies. Comparing selected audio narrows the cut and keeps four seconds on each side."
            })
            var header:NexusSceneReview.Group?=null
            for((group,span) in subset){
                if(header!==group){
                    header=group
                    panel.addView(TextView(this).apply{text=group.label+" · visual evidence; inspect before removing"+
                        if(group.shotEvidence.isNotEmpty())" · "+group.shotEvidence.size+" shot boundaries in retained copy" else ""})
                    group.spans.singleOrNull{it.index==group.retainedIndex}?.let{reference->
                        if((group to reference) !in subset)panel.addView(Button(this).apply{
                            text="Preview retained scene · episode "+(reference.index+1)
                            isAllCaps=false;setOnClickListener{show(reference)}
                        })
                    }
                }
                val key=group to span
                val checkedRange=guarded[key]?.cut?.removed
                val source=sources[span.index]
                val candidate=cut(group,span)
                val retained=protected.any{NexusSceneReview.overlaps(it,span)}||
                    candidate==null||!NexusSceneCutPolicy.canRemove(before,candidate,prior)
                val entry=LinearLayout(this)
                val check=CheckBox(this).apply{
                    text=source.item.displayName+" · "+when{
                        key in held -> "Comparison incomplete · kept"
                        checkedRange!=null -> "Audio and frames checked · "+checkedRange.start+"–"+checkedRange.end+" ms"
                        else -> span.start.toString()+"–"+span.end+" ms"+if(retained)" (protected or outside current review)" else ""
                    }
                    isEnabled=!retained && key !in held
                    isChecked=key in selected
                    setOnCheckedChangeListener{_,checked->
                        if(checked)selected.add(key)else selected.remove(key)
                        updateCount()
                    }
                }
                entry.addView(check,LinearLayout.LayoutParams(0,-2,1f))
                entry.addView(Button(this).apply{text="Preview";setOnClickListener{show(span,guarded[key]?.cut?.removed)}})
                panel.addView(entry)
                if(!retained && checkedRange==null && candidate!=null && !muted &&
                    span.end-span.start>=2*NexusDecodedSceneAgreement.GUARD_MS+12_000L &&
                    tracks.getValue(candidate.removed.sha)>=0 && tracks.getValue(candidate.witness.sha)>=0){
                    val witness=group.spans.single{it.index==group.retainedIndex}
                    val original=sources[witness.index]
                    val compare=Button(this).apply{text="Compare selected audio and frames";isAllCaps=false}
                    panel.addView(compare)
                    compare.setOnClickListener{
                        if(sceneTask!=null || isFinishing || isDestroyed)return@setOnClickListener
                        check.isChecked=false;check.isEnabled=false;held.add(key)
                        val dialog=android.app.AlertDialog.Builder(this)
                            .setTitle("Checking both copies")
                            .setMessage("Comparing selected tracks and frames. No footage is removed.")
                            .setNegativeButton("Stop",null).show()
                        val task=worker.submit{
                            val result=runCatching{NexusCrossEncodeAssembly.inspect(applicationContext,source,original,
                                span,witness,tracks.getValue(candidate.removed.sha),tracks.getValue(candidate.witness.sha))}
                            runOnUiThread{
                                if(isDestroyed || isFinishing || !dialog.isShowing)return@runOnUiThread
                                sceneTask=null
                                dialog.setOnDismissListener(null);dialog.dismiss()
                                val match=result.getOrNull()
                                if(match==null || reviewedRows!=rows || muted!=mute.isChecked){
                                    check.text=source.item.displayName+" · kept. "+
                                        if(result.isFailure)"Audio or frame check unavailable." else "No reliable matching pair."
                                    compare.text="Check both copies again"
                                }else{
                                    held.remove(key)
                                    guarded[key]=match
                                    val part=match.cut.removed
                                    check.text=source.item.displayName+" · remove "+part.start+"–"+part.end+
                                        " ms? Check the retained margins with Start and End ±4s."
                                    check.isEnabled=true
                                    compare.text=match.proof.getInt("matched_visual_frames").toString()+
                                        " sampled frames and selected audio matched · inspect story before cutting"
                                    compare.isEnabled=false
                                }
                            }
                        }
                        sceneTask=task
                        dialog.setOnDismissListener{
                            task.cancel(true)
                            if(sceneTask===task)sceneTask=null
                            check.text=source.item.displayName+" · comparison stopped, scene kept."
                            compare.text="Check both copies again"
                        }
                    }
                }
            }
            scroll.scrollTo(0,0)
        }
        page(0,false)
        android.app.AlertDialog.Builder(this).setTitle("Review repeated scenes")
            .setView(scroll)
            .setPositiveButton("Apply checked cuts"){_,_->
                if(selected.isEmpty())return@setPositiveButton
                if(reviewedRows!=rows || muted!=mute.isChecked){
                    status.text="Timeline or track selection changed. No cuts applied.";return@setPositiveButton
                }
                val newCuts=selected.mapNotNull{(group,span)->cut(group,span)}
                val removals=newCuts.groupBy{it.removed.sha}
                val next=runCatching{rows.flatMap{row->
                    val start=row.start.toLong();val end=row.end.toLong()
                    require(start>=0&&end>start&&end<=row.source.duration)
                    val cuts=removals[row.source.item.sha256].orEmpty().map{it.removed.start to it.removed.end}
                    NexusSceneReview.subtract(start,end,cuts).map{Row(row.source,it.first.toString(),it.second.toString(),row.audioTrack)}
                }}.getOrElse{status.text="Correct clip boundaries before applying cuts";return@setPositiveButton}
                if(next.isEmpty()||next.size>300){status.text="Review would produce an invalid timeline; no change";return@setPositiveButton}
                if(newCuts.size!=selected.size||newCuts.any{!NexusSceneCutPolicy.canRemove(before,it,prior)}||
                    !NexusSceneCutPolicy.valid(next.map{NexusSceneCutPolicy.Range(it.source.item.sha256,it.start.toLong(),it.end.toLong())},prior+newCuts)){
                    status.text="A matching retained scene would be lost or an earlier cut invalidated; no change";return@setPositiveButton
                }
                // Apply the timeline and all its evidence together; never
                // silently discard a cut receipt when the retained log is full.
                val updatedLog=org.json.JSONArray(reviewLog.toString())
                selected.forEachIndexed{index,(group,span)->
                    updatedLog.put(NexusSceneCutReceipt.bind(org.json.JSONObject()
                        .put("decision","OWNER_CUT").put("edge",if(group.early)"early" else "late")
                        .put("matched_samples",group.samples).put("sample_interval_ms",NexusSceneReview.STEP)
                        .put("shot_boundary_model",if(group.shotEvidence.isEmpty())org.json.JSONObject.NULL else NexusShotBoundaryModel.ID)
                        .put("witness_shot_boundaries",org.json.JSONArray().apply{group.shotEvidence.forEach{put(org.json.JSONObject().put("time_ms",it.timeMs).put("confidence",it.confidence))}})
                        .put("source_ordinal",span.index).put("retained_ordinal",group.retainedIndex)
                        .put("owner_muted",muted)
                        .apply{guarded[group to span]?.let{put("guarded_check",it.proof)}}
                        .put("source_audio_track",tracks.getValue(newCuts[index].removed.sha))
                        .put("retained_audio_track",tracks.getValue(newCuts[index].witness.sha))
                        .put("candidate",group.label),newCuts[index],NexusSceneCutReceipt.OWNER_METHOD))
                }
                if(runCatching {
                    val clips=next.map { row ->
                        NexusVideoExport.Clip(row.source.item.sha256,row.start.toLong(),row.end.toLong(),row.audioTrack)
                    }
                    NexusSceneCutReceipt.requireValid(clips,updatedLog,muted)
                    NexusEpisodeProofReceipt.requireValid(clips,sources.associate{it.item.sha256 to it.duration},updatedLog,muted,true)
                }.isFailure){status.text="A protected repeated scene or its selected audio would be lost. No change.";return@setPositiveButton}
                if(updatedLog.toString().length>NexusEpisodeProofReceipt.MAX_REVIEW_CHARS){status.text="Review evidence exceeds the retained limit; timeline unchanged";return@setPositiveButton}
                reviewLog=updatedLog
                acceptTrackSelection.isChecked=false
                rows.clear();rows.addAll(next);renderRows();saveDraft()
                status.text="Checked cuts applied; review joins before exporting"
            }.setNegativeButton("Keep footage",null).show()
    }
    private fun suggestHighlights(){
        if(running||!ready||rows.isEmpty())return
        sync()
        val snapshot=rows.map{it.copy()}
        val ranges=runCatching{snapshot.map{
            val start=it.start.toLong();val end=it.end.toLong()
            require(start>=0&&end>start&&end<=it.source.duration)
            NexusHighlightPlanner.Range(it.source,start,end)
        }}.getOrElse{status.text="Correct clip boundaries before suggesting a montage";return}
        val settings=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12)}
        val length=EditText(this).apply{hint="Total seconds (5–300)";inputType=InputType.TYPE_CLASS_NUMBER;setText("60")}
        val pace=Spinner(this).apply{adapter=ArrayAdapter(this@NexusVideoEditActivity,android.R.layout.simple_spinner_dropdown_item,listOf("Fast · 2 seconds","Balanced · 5 seconds","Slow · 10 seconds","Extended · 15 seconds"));setSelection(1)}
        settings.addView(length);settings.addView(pace)
        val dialog=android.app.AlertDialog.Builder(this).setTitle("Motion montage").setView(settings).setMessage("Analyze selected ranges and replace the timeline with suggested clips. Review before export.")
            .setPositiveButton("Analyze",null).setNegativeButton("Cancel",null).create()
        dialog.setOnShowListener{
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val seconds=length.text.toString().toLongOrNull()
                if(seconds==null||seconds !in 5L..300L){length.error="Enter 5–300 seconds";return@setOnClickListener}
                val clip=listOf(2000L,5000L,10000L,15000L)[pace.selectedItemPosition]
                dialog.dismiss();running=true;renderRows();exportButton.isEnabled=false;highlightButton.isEnabled=false
                status.text="Analyzing decoded frames across ${ranges.size} selected clips…"
                worker.execute{
                    val result=runCatching{NexusHighlightPlanner.suggestMontage(applicationContext,ranges,seconds*1000,clip)}
                    runOnUiThread{
                        if(isDestroyed||isFinishing)return@runOnUiThread
                        running=false
                        result.onSuccess{windows->
                            acceptTrackSelection.isChecked=false
                            rows.clear();rows.addAll(windows.map{Row(snapshot[it.sourceIndex].source,it.window.start.toString(),it.window.end.toString(),snapshot[it.sourceIndex].audioTrack)})
                            status.text="Motion-based montage suggested; review clip boundaries before export"
                        }.onFailure{status.text="Montage unavailable: "+it.message}
                        renderRows();saveDraft();exportButton.isEnabled=true;highlightButton.isEnabled=rows.isNotEmpty()
                    }
                }
            }
        }
        dialog.show()
    }
    private fun startExport(){
        if(!ready||running||rows.isEmpty())return
        if(rows.size>300||rows.map{it.source.item.sha256}.distinct().size>100){status.text="Timeline exceeds the supported episode or interval limit";return}
        if(draftProblem!=null){status.text=draftProblem;return}
        if(refreshTrackScope()&&!acceptTrackSelection.isChecked){
            status.text="Confirm which tracks this edited copy will retain before exporting";return
        }
        sync()
        val clips=runCatching{rows.map{
            val start=it.start.toLong();val end=it.end.toLong()
            require(start>=0&&end>start&&end<=it.source.duration)
            NexusVideoExport.Clip(it.source.item.sha256,start,end,it.audioTrack)
        }}.getOrElse{status.text="Correct clip boundaries before exporting";return}
        if(unverifiedLegacy){
            android.app.AlertDialog.Builder(this).setTitle("Earlier timeline")
                .setMessage("The saved edits predate exact surviving-scene evidence. Check your cuts before exporting this as a manual edit. Reset restores every original.")
                .setPositiveButton("I reviewed these edits"){_,_->unverifiedLegacy=false;startExport()}
                .setNegativeButton("Back to timeline",null).show()
            return
        }
        try{
            NexusSceneCutReceipt.requireValid(clips,reviewLog,mute.isChecked)
            NexusEpisodeProofReceipt.requireValid(clips,rows.associate{it.source.item.sha256 to it.source.duration},
                reviewLog,mute.isChecked,true)
        }
        catch(e:Exception){status.text=e.message?:"Retained scene review invalid";return}
        val dims=listOf(1280 to 720,1920 to 1080,1080 to 1920,3840 to 2160,854 to 480)[resolution.selectedItemPosition]
        val profile=NexusVideoExport.Profile(dims.first,dims.second,listOf(4000000,8000000,16000000,30000000)[bitrate.selectedItemPosition],codec.selectedItemPosition==1,mute.isChecked,acceptTrackSelection.isChecked)
        val duration=runCatching{NexusVideoExport.timelineDuration(clips,rows.map{it.source})}
            .getOrElse{status.text=it.message?:"Check clip times";return}
        val withAudio=if(profile.mute)0 else clips.count{it.audioTrack>=0}
        val summary=buildString{
            append(android.text.format.DateUtils.formatElapsedTime(duration/1000L)).append(" · ")
            when(withAudio){
                0->append("No audio")
                clips.size->append("Selected audio")
                else->append("Selected audio in ").append(withAudio).append(" of ").append(clips.size).append(" clips")
            }
            if(rows.any{it.source.otherTracks>0||it.source.audioTracks.size>1})
                append("\nAlternate audio, subtitles and other tracks stay in the originals.")
        }
        val name=titleField.text.toString().trim()
        if(!NexusEpisodeOrder.validTitle(name)){titleField.error="Enter 1–150 characters without slashes or control characters";return}
        if(!saveDraft(true)){status.text=draftProblem?:"Could not retain the exact export timeline";return}
        val reviewEvidence=reviewLog.toString()
        val selectedLocations=rows.associate{it.source.item.sha256 to it.source.item.locationId}
        val retirementIds=clips.map{it.sha}.distinct()
        val retireAssembly=automaticEditor&&retirementIds.size>1
        val retained=if(intent.action==RESUME)(draftSelection?:return) else null
        val reviewedTracks=trackScope(rows)
        running=true;cancel.set(false);renderRows();exportButton.isEnabled=false;highlightButton.isEnabled=false;repeatsButton.isEnabled=false;cancelButton.isEnabled=true
        for(control in listOf(titleField,resolution,bitrate,codec,mute,acceptTrackSelection))control.isEnabled=false
        status.text="Preparing export…\n"+summary
        worker.execute{
            val result=runCatching{
                var journal:String?=null
                val item=NexusVideoExport.exportTimeline(applicationContext,name,clips,profile,cancel,reviewEvidence,
                    ownerEdit=true,locations=selectedLocations,onJournal={journal=it},reviewedTracks=reviewedTracks,retained=retained){percent->
                    runOnUiThread{if(!isDestroyed)status.text="Exporting · $percent%"}
                }
                // A failed cloud reservation does not undo a finished,
                // readback-verified local export. Keep the two outcomes
                // distinct and never query provider state on the UI thread.
                var retirementAdmitted=false
                if(retireAssembly)runCatching{
                    val proof=NexusEpisodeOutput.journal(NexusRegistry(applicationContext),item,checkNotNull(journal))
                    val locations=retirementIds.map{selectedLocations.getValue(it)}
                    retirementAdmitted=NexusEpisodeRetirement.admit(applicationContext,item,retirementIds,locations,proof,true)
                    if(retirementAdmitted)NexusEpisodeRetirementScheduler.schedule(applicationContext,item)
                }.onFailure{android.util.Log.w("NexusEpisode","Reviewed source retirement not admitted: "+it.javaClass.simpleName)}
                val publication=runCatching{
                    val app=applicationContext
                    // A reviewed automatic assembly uses the same exact
                    // source-folder publication path as the background
                    // assembler. A generic video edit remains non-destructive.
                    val registry=NexusRegistry(app)
                    val originals=retirementIds.mapNotNull{sha->registry.findLocation(selectedLocations.getValue(sha),sha)}
                    val cloud=originals.mapNotNull(registry::exactVerifiedCloudLocation)
                    val parent=cloud.map{it.account to it.path.substringBeforeLast('/',"")}.distinct().singleOrNull()
                    if(retireAssembly&&cloud.size==retirementIds.size&&parent!=null&&parent.second.isNotBlank()){
                        NexusEpisodePublication.retain(app,item,parent.first,parent.second)
                        NexusEpisodePublication.prepare(app,item,false){cancel.get()}
                        NexusEpisodePublication.status(app,item)
                    }else{
                        NexusCloudPublication.enqueueIfConnected(app,item)
                        val status=NexusCloudPublication.status(app,item)
                        val retirement=NexusEpisodeRetirement.status(app,item)
                        if(retirement.isNullOrBlank())status else "$status · $retirement"
                    }
                }.getOrDefault("MP4 saved in Library. TeraBox status is unavailable.")
                val notice=if(retireAssembly&&!retirementAdmitted)"$publication · Originals retained: exact retirement evidence unavailable." else publication
                Triple(item,notice,NexusMediaEditionUpload.available(applicationContext,item))
            }
            runOnUiThread{
                if(isDestroyed||isFinishing)return@runOnUiThread
                running=false;renderRows();exportButton.isEnabled=true;highlightButton.isEnabled=rows.isNotEmpty();repeatsButton.isEnabled=initialRows.map{it.source.item.sha256}.distinct().size in 2..100;cancelButton.isEnabled=false
                for(control in listOf(titleField,resolution,bitrate,codec,mute,acceptTrackSelection))control.isEnabled=true
                result.onSuccess{(item,publication,canUpload)->
                    status.text=publication
                    showOutput(item,summary,publication,canUpload,retireAssembly)
                }.onFailure{status.text="Export incomplete: "+it.message}
            }
        }
    }
    private fun showOutput(item:NexusRegistry.Item,summary:String,publication:String,canUpload:Boolean,retireAssembly:Boolean){
        val uri=NexusLibraryProvider.uriForItem(this,item)
        val output=android.app.AlertDialog.Builder(this).setTitle("Video output")
            .setMessage(item.displayName+"\n"+summary+"\n"+
                (if(retireAssembly)"Certified assembly sources retire only after verified cloud saving." else "Originals retained.")+"\n"+publication)
            .setPositiveButton("Open"){_,_->NexusFileOpen.open(this,uri,item.mime,item.displayName)}
            .setNegativeButton("Close",null)
        if(canUpload)output.setNeutralButton("Upload to TeraBox"){_,_->
            if(retireAssembly)NexusEpisodePublication.offer(this,item)
            else NexusPhoneUploadActions.offerEdition(this,uri)
        }
        output.show()
    }
    override fun onDestroy(){clipPreview?.dismiss();cancel.set(true);initialTask?.cancel(true);sceneTask?.cancel(true);worker.shutdown();if(lease){val app=applicationContext;Thread{try{worker.awaitTermination(Long.MAX_VALUE,java.util.concurrent.TimeUnit.MILLISECONDS)}finally{NexusVideoInputs.end(app)}}.start()};super.onDestroy()}
}
