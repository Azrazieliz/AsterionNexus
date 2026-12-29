package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.*
import android.view.View
import java.util.concurrent.Executors

/** Contextual operation sheet. All output is an independent registered item. */
object NexusMediaActions {
    private val worker=Executors.newSingleThreadExecutor()
    private fun item(activity:Activity,uri:Uri):NexusRegistry.Item{
        val registry=NexusRegistry(activity)
        require(NexusArchiveOperation.available(activity,uri)){"Verified original URI required"}
        val sha=uri.lastPathSegment
        val location=uri.getQueryParameter("location")
        return (if(location!=null)registry.findLocation(location.toLong(),sha) else registry.find(sha))
            ?:throw IllegalStateException("Verified original unavailable")
    }
    /** Resolve the exact user-selected cloud object, not another location
     * with the same hash. Reuse an existing verified identity if possible. */
    fun withSelectedCloud(activity:Activity,uri:Uri,title:String,mime:String,open:(Uri)->Unit){
        operation(activity,"Preparing original","Checking selected TeraBox file",work={
            val context=activity.applicationContext
            val remote=NexusCloudIdentity.selected(context,uri)
            val registry=NexusRegistry(context)
            val known=NexusCloudIdentity.knownForSelected(context,uri,remote)
            val existing=known?.let{
                registry.findSourceIdentity("cloud-verified",remote.account,"terabox:"+remote.account+":"+remote.fsId)
                    ?.takeIf{item->item.sha256==it&&registry.exactVerifiedCloudLocation(item)?.let{loc->
                        loc.path==remote.path&&loc.length==remote.bytes&&loc.md5==remote.md5
                    }==true}
            }
            val verified=existing?:NexusCloudIdentity.verifySelected(context,uri,title,mime,remote,
                {Thread.currentThread().isInterrupted}){_,_->}
            NexusLibraryProvider.uriForItem(context,verified)
        }){result->result.onSuccess(open).onFailure{
            message(activity,"Original unavailable",it.message.orEmpty().take(240))
        }}
    }
    private fun <T> operation(a:Activity,title:String,description:String,work:()->T,onResult:(Result<T>)->Unit){
        val stopped=java.util.concurrent.atomic.AtomicBoolean(false)
        val progress=AlertDialog.Builder(a).setTitle(title).setMessage(description).setCancelable(false)
            .setNegativeButton("Stop",null).show()
        val future=worker.submit{
            val result=runCatching{
                if(stopped.get()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Operation cancelled")
                work()
            }
            a.runOnUiThread{
                if(!active(a)||stopped.get())return@runOnUiThread
                progress.dismiss();onResult(result)
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stopped.set(true);future.cancel(true);progress.dismiss()
            android.widget.Toast.makeText(a,"Stop requested; any verified output already committed is retained",android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private fun active(a:Activity)=!a.isFinishing&&!a.isDestroyed
    private fun message(a:Activity,title:String,body:String){
        if(active(a))AlertDialog.Builder(a).setTitle(title).setMessage(body)
            .setPositiveButton("Close",null).show()
    }
    fun inspect(activity:Activity,uri:Uri){
        operation(activity,"Inspect media","Checking source and representative media data",
            work={NexusMediaOperations.inspect(activity.applicationContext,item(activity,uri))}){result->
                result.onSuccess{report->
                    val summary=StringBuilder("Source SHA-256 verified\n")
                    val image=report.optJSONObject("image")
                    if(image!=null){
                        summary.append(image.optInt("width")).append(" × ").append(image.optInt("height"))
                            .append("\n").append(if(image.optBoolean("animated"))"Animated" else "Still image")
                            .append("\n").append(image.optString("color_space","Color space unspecified"))
                            .append("\nRepresentative decode passed")
                    }
                    val tracks=report.optJSONArray("tracks")
                    if(tracks!=null)for(i in 0 until tracks.length()){
                        val track=tracks.getJSONObject(i)
                        summary.append("\n\nTrack ").append(i+1).append(" · ").append(track.optString("mime"))
                        for(key in listOf("width","height","frame_rate","sample-rate","channel-count","language","duration_us","profile","level","bitrate","color-standard","color-transfer","color-range")){
                            if(track.has(key))summary.append("\n").append(key.replace('_',' ').replace('-',' ')).append(": ").append(track.optString(key))
                        }
                        val probes=track.optJSONArray("packet_probes")
                        if(probes!=null)summary.append("\nReadable packet probes: ").append((0 until probes.length()).count{probes.getJSONObject(it).optBoolean("packet_read")}).append("/").append(probes.length())
                    }
                    val frames=report.optJSONArray("representative_video_frames")
                    if(frames!=null)summary.append("\n\nDecoded frame probes: ").append((0 until frames.length()).count{frames.getJSONObject(it).optBoolean("decoded")}).append("/").append(frames.length())
                    summary.append("\n\n").append(report.optString("coverage"))
                    AlertDialog.Builder(activity).setTitle("Media inspection").setMessage(summary.toString())
                        .setPositiveButton("Close",null).setNeutralButton("Technical report"){_,_->
                            message(activity,"Technical report",report.toString(2))
                        }.show()
                }.onFailure{message(activity,"Inspection incomplete",it.message.orEmpty().take(240))}
        }
    }
    fun audio(activity:Activity,uri:Uri){
        operation(activity,"Inspect audio tracks","Checking selected original",
            work={NexusAudioExtraction.tracks(activity.applicationContext,item(activity,uri))}){tracks->
            tracks.onSuccess{available->
                if(available.isEmpty()){message(activity,"Audio extraction","No supported lossless audio track. Original retained.");return@onSuccess}
                AlertDialog.Builder(activity).setTitle("Select audio track")
                    .setItems(available.map{it.description}.toTypedArray()){_,which->
                        val selected=available[which]
                        operation(activity,"Extract audio","Preserving and verifying every packet",work={
                            val output=NexusAudioExtraction.extract(activity.applicationContext,item(activity,uri),selected.index)
                            NexusCloudPublication.enqueueIfConnected(activity.applicationContext,output)
                            output
                        }){result->
                            result.onSuccess{output->
                                AlertDialog.Builder(activity).setTitle("Verified audio output")
                                    .setMessage(output.displayName+"\nOriginal retained.")
                                    .setPositiveButton("Open"){_,_->NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(activity,output),output.mime,output.displayName)}
                                    .setNegativeButton("Close",null).show()
                            }.onFailure{message(activity,"Extraction incomplete",it.message.orEmpty().take(240))}
                        }
                    }.setNegativeButton("Cancel",null).show()
            }.onFailure{message(activity,"Audio unavailable",it.message.orEmpty().take(240))}
        }
    }
    fun trimAudio(activity:Activity,uri:Uri){
        operation(activity,"Inspect original audio","Checking selected recording",work={NexusAudioExtraction.tracks(activity.applicationContext,item(activity,uri)).filter{it.intervalSupported}}){tracks->
            tracks.onSuccess{available->
                if(available.isEmpty()){message(activity,"Trim audio","No exact packet interval without unresolved priming or pre-roll. Whole-track extraction remains available where supported. Original retained.");return@onSuccess}
                AlertDialog.Builder(activity).setTitle("Select audio track").setItems(available.map{it.description}.toTypedArray()){_,which->
                    val box=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(24,12,24,0)}
                    val start=EditText(activity).apply{hint="Start (seconds)";inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL;setText("0")}
                    val end=EditText(activity).apply{hint="End (seconds)";inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL}
                    box.addView(TextView(activity).apply{text="Uses complete packets whose start times fall in the interval, without re-encoding. The audible boundaries follow the original packet clock. Saves a separate Library file."});box.addView(start);box.addView(end)
                    val dialog=AlertDialog.Builder(activity).setTitle("Trim audio").setView(box).setPositiveButton("Save trim",null).setNegativeButton("Cancel",null).create()
                    dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                        val interval=runCatching{audioInterval(start.text.toString(),end.text.toString())}.getOrElse{end.error=it.message;return@setOnClickListener}
                        dialog.dismiss();operation(activity,"Trim audio","Verifying the retained original packets",work={
                            val output=NexusAudioExtraction.extractRange(activity.applicationContext,item(activity,uri),available[which].index,interval.first,interval.second)
                            NexusCloudPublication.enqueueIfConnected(activity.applicationContext,output);output
                        }){result->result.onSuccess{output->
                            AlertDialog.Builder(activity).setTitle("Trim saved in Library").setMessage(output.displayName+"\nOriginal retained.")
                                .setPositiveButton("Open"){_,_->NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(activity,output),output.mime,output.displayName)}.setNegativeButton("Close",null).show()
                        }.onFailure{message(activity,"Trim incomplete",it.message.orEmpty().take(240))}}
                    }};dialog.show()
                }.setNegativeButton("Cancel",null).show()
            }.onFailure{message(activity,"Audio unavailable",it.message.orEmpty().take(240))}
        }
    }
    internal fun audioInterval(start:String,end:String):Pair<Long,Long>{
        fun micros(raw:String)=try{java.math.BigDecimal(raw.trim()).movePointRight(6).longValueExact()}catch(_:Exception){error("Enter seconds with up to six decimal places.")}
        val first=micros(start);val last=micros(end);require(first>=0&&last>first){"End must be after the nonnegative start."};return first to last
    }
    fun derivative(activity:Activity,uri:Uri,type:String){
        val poster=type.startsWith("video/")
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL
            val pad=(20*resources.displayMetrics.density).toInt()
            setPadding(pad,pad,pad,pad)
        }
        fun label(text:String)=TextView(activity).apply{this.text=text}
        fun choices(values:List<String>)=Spinner(activity).apply{
            adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,values)
        }
        val size=EditText(activity).apply{
            hint="Blank = original resolution";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("2048")
        }
        val formats=listOf("PNG","WebP (lossless)","JPEG")
        val format=choices(formats)
        val time=EditText(activity).apply{hint="Frame position (seconds)";inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("0")}
        val quality=SeekBar(activity).apply{max=99;progress=94}
        val qualityLabel=label("JPEG quality: 95")
        quality.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onStartTrackingTouch(bar:SeekBar){}
            override fun onStopTrackingTouch(bar:SeekBar){}
            override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean){qualityLabel.text="JPEG quality: "+(value+1)}
        })
        format.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                quality.visibility=if(position==2)View.VISIBLE else View.GONE
                qualityLabel.visibility=quality.visibility
            }
        }
        body.addView(label("Maximum dimension (no upscaling)"));body.addView(size)
        body.addView(label("Output format"));body.addView(format)
        body.addView(qualityLabel);body.addView(quality)
        if(poster)body.addView(time)
        body.addView(label(if(poster)"Extracts a nearby keyframe. The video is retained."
            else "Still images only. Converted to sRGB; source EXIF and original bytes remain in the original. JPEG is unavailable for transparent images."))
        val dialog=AlertDialog.Builder(activity).setTitle(if(poster)"Extract video frame" else "Resize or convert image")
            .setView(body).setNegativeButton("Cancel",null).setPositiveButton("Create",null).create()
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val seconds=if(poster)time.text.toString().toLongOrNull() else 0L
                if(seconds==null||seconds<0||seconds>Long.MAX_VALUE/1000000){
                    time.error="Enter a valid time";return@setOnClickListener
                }
                val extension=listOf("png","webp","jpg")[format.selectedItemPosition]
                val entered=size.text.toString().trim()
                val max=if(entered.isEmpty())Int.MAX_VALUE else entered.toIntOrNull()
                if(max==null||max<=0){size.error="Enter a positive dimension or leave blank for original resolution";return@setOnClickListener}
                val q=if(extension=="jpg")quality.progress+1 else 100
                dialog.dismiss()
                operation(activity,"Creating verified output","Original will remain unchanged",work={
                    val output=NexusMediaOperations.derive(activity.applicationContext,item(activity,uri),
                        if(poster)"poster" else "resize",max,extension,q,seconds*1000000)
                    NexusCloudPublication.enqueueIfConnected(activity.applicationContext,output)
                    output
                }){result->
                        result.onSuccess{output->
                            AlertDialog.Builder(activity).setTitle("Verified output")
                                .setMessage(output.displayName+"\n"+android.text.format.Formatter.formatFileSize(activity,output.length)+"\nOriginal retained.")
                                .setPositiveButton("Open"){_,_->NexusFileOpen.open(activity,NexusLibraryProvider.uriFor(activity,output.sha256),output.mime,output.displayName)}
                                .setNegativeButton("Close",null).show()
                        }.onFailure{message(activity,"Output not completed",it.message.orEmpty().take(240))}
                }
            }
        }
        dialog.show()
    }
}
