package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.KoikatsuCards
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Exposes the actual card envelope and block index without inventing a
 * reconstructed character or altering game/mod bytes. */
internal object NexusKoikatsuActions{
    private val worker=Executors.newSingleThreadExecutor()
    fun show(activity:Activity,uri:Uri,title:String,mime:String){
        val context=activity.applicationContext
        val stopped=AtomicBoolean(false)
        val progress=AlertDialog.Builder(activity).setTitle("Inspect selected card")
            .setMessage("Reading original PNG structure and serialized block index")
            .setNegativeButton("Stop",null).setCancelable(false).show()
        val future=worker.submit{
            val result=runCatching{
                val remote=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                    NexusCloudIdentity.selected(context,uri,requireChecksum=false) else null
                val card=KoikatsuCards.inspect(context,uri,true)
                if(remote!=null)check(NexusCloudIdentity.selected(context,uri,requireChecksum=false)==remote){
                    "Selected card changed during inspection"
                }
                card
            }
            activity.runOnUiThread{
                if(stopped.get()||activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                progress.dismiss()
                result.onFailure{AlertDialog.Builder(activity).setTitle("Card inspection unavailable")
                    .setMessage(it.message?:"Original card could not be inspected").setPositiveButton("Close",null).show()}
                result.onSuccess{card->
                    if(card==null){
                        AlertDialog.Builder(activity).setTitle("PNG original")
                            .setMessage("No supported serialized Koikatsu character card was found after the PNG image.")
                            .setPositiveButton("Close",null).show()
                        return@onSuccess
                    }
                    val body=LinearLayout(activity).apply{
                        orientation=LinearLayout.VERTICAL
                        val pad=(18*resources.displayMetrics.density).toInt()
                        setPadding(pad,pad,pad,pad)
                    }
                    fun line(value:String){body.addView(TextView(activity).apply{text=value;setPadding(0,6,0,6)})}
                    line(title)
                    line(card.edition()+" · "+card.version()+" · product "+card.product())
                    line("Preview: "+card.previewBytes()+" bytes · embedded face: "+card.faceBytes()+" bytes")
                    line("Character data: "+card.dataBytes()+" bytes · preserved trailing data: "+card.trailingBytes()+" bytes")
                    line("Serialized blocks")
                    for(block in card.blocks())line(block.name()+" · "+block.version()+" · "+block.length()+" bytes")
                    line("The block index and byte boundaries are validated. The selected original is retained unchanged; game load, mods and 3D rendering require KK's actual runtime.")
                    val dialog=AlertDialog.Builder(activity).setTitle("Koikatsu character card")
                        .setView(ScrollView(activity).apply{addView(body)}).setPositiveButton("Close",null)
                    if(NexusArchiveOperation.available(activity,uri)||uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                        dialog.setNeutralButton("Send original to specialist"){_,_->NexusPartnerActions.show(activity,uri,title,mime)}
                    dialog.show()
                }
            }
        }
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            stopped.set(true);future.cancel(true);progress.dismiss()
        }
    }
}
