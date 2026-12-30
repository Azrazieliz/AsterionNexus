package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Ordinary card opening, based on the original's binary envelope rather than
 * the portrait, folder name or file extension. Game resources and an actual
 * compatible renderer must exist; a marker or decoded card table alone isn't
 * a render. Only exact previously verified companion model output is reused.
 */
object NexusCardOpen {
    internal data class Resolution(val reading:NexusCardMarker.Reading,
                                   val registered:NexusRegistry.Item?,
                                   val rendered:NexusCardRenderCache.Model?)

    internal fun resolve(c:Context,uri:Uri,title:String):Resolution{
        val read=NexusCardMarker.inspect(c,uri,null,false)
        if(read.evidence==null||read.card==null)return Resolution(read,null,null)
        val card=if(read.uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
            NexusCloudIdentity.verifiedSelectedItem(c,read.uri)?:
                NexusCloudIdentity.verify(c,read.uri,title,"image/png",{Thread.currentThread().isInterrupted}){_,_->}
        }else if(read.uri.authority==c.packageName+".library"){
            NexusLibraryProvider.selectedOriginal(c,read.uri)
        }else null
        // An existing receipt is useful only for the exact registered bytes;
        // never infer a binding from filenames, portraits or similar shapes.
        val verifiedModel=card?.let{NexusPartnerBridge.renderedCard(c,it)}
        return Resolution(read,card,verifiedModel)
    }

    internal fun launchModel(activity:Activity,item:NexusCardRenderCache.Model,title:String,cardUri:Uri){
        NexusCardRenderCache.claim(item.uri)
        try{
            activity.startActivity(Intent(activity,NexusGltfActivity::class.java)
                .setDataAndType(item.uri,"model/gltf-binary").putExtra("title",title)
                .putExtra("nexus_card_source",cardUri.toString()).putExtra("nexus_card_model_sha",item.sha))
        }catch(failure:Exception){
            NexusCardRenderCache.release(activity,item.uri);throw failure
        }
    }

    /** Gallery may first classify the selected PNG while preserving its
     * existing image browsing sequence. Uncertain classification never
     * fabricates ordinary-image or 3D-render success. */
    @JvmStatic @JvmOverloads fun openIfCard(activity:Activity,uri:Uri,title:String,ordinary:Runnable,current:()->Boolean={true}){
        if(!current())return
        if(activity !is ComponentActivity){
            activity.startActivity(Intent(activity,NexusCardOpenActivity::class.java)
                .setDataAndType(uri,"image/png").putExtra("title",title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            return
        }
        activity.lifecycleScope.launch{
            val checked=try{
                runInterruptible(Dispatchers.IO){
                    // The explicit selected tap may reuse exact remembered
                    // marker evidence or inspect ranges. Full card decoding
                    // happens once in the actual character viewer.
                    val c=activity.applicationContext
                    try{NexusCardMarker.inspect(c,uri,null,true)}
                    catch(interrupted:java.io.InterruptedIOException){throw interrupted}
                    catch(_:Exception){NexusCardMarker.inspect(c,uri,null,false)}
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){null}
            if(activity.isDestroyed||activity.isFinishing||!current())return@launch
            if(checked!=null&&checked.evidence==null){ordinary.run();return@launch}
            activity.startActivity(Intent(activity,NexusCardOpenActivity::class.java)
                .setDataAndType(checked?.uri?:uri,"image/png").putExtra("title",title)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}

class NexusCardOpenActivity:ComponentActivity(){
    private var dialog:AlertDialog?=null
    private val source get()=requireNotNull(intent.data)
    private val titleText get()=intent.getStringExtra("title")?:"Character"
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(intent.data==null){finish();return}
        resolve()
    }
    private fun resolve(){
        dialog?.dismiss()
        val progress=AlertDialog.Builder(this).setTitle(titleText)
            .setMessage("Checking the original character or image…")
            .setNegativeButton("Cancel"){_,_->finish()}.create()
        progress.setOnCancelListener{finish()};dialog=progress;progress.show()
        lifecycleScope.launch{
            val result=try{Result.success(runInterruptible(Dispatchers.IO){NexusCardOpen.resolve(applicationContext,source,titleText)})}
                catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){Result.failure(failure)}
            if(isDestroyed||isFinishing)return@launch
            progress.dismiss()
            val resolved=result.getOrNull()
            if(resolved==null){
                failure("Original could not be checked. "+(result.exceptionOrNull()?.message?:"Reopen its folder."))
                return@launch
            }
            if(resolved.reading.evidence==null){
                val original=Intent(intent).setClass(this@NexusCardOpenActivity,NexusImageViewerActivity::class.java)
                    .setDataAndType(resolved.reading.uri,"image/png")
                startActivity(original);finish();return@launch
            }
            if(resolved.rendered!=null){
                NexusCardOpen.launchModel(this@NexusCardOpenActivity,resolved.rendered,titleText,resolved.reading.uri)
                finish();return@launch
            }
            recovery(resolved)
        }
    }

    private fun failure(message:String){
        dialog=AlertDialog.Builder(this).setTitle(titleText).setMessage(message)
            .setNegativeButton("Close"){_,_->finish()}.setPositiveButton("Retry"){_,_->resolve()}
            .setOnCancelListener{finish()}.show()
    }

    private fun recovery(resolved:NexusCardOpen.Resolution){
        val info=resolved.reading.card
        if(info==null){
            failure("Character data was detected but could not be decoded. "+
                (resolved.reading.decodeError?:"Unsupported character format or incomplete original.")+
                "\n\nThe card is preserved. No character has been rendered.")
            return
        }
        val missing=info.missingCoreBlocks()
        val summary=buildString{
            append(info.variant()).append(" · ").append(info.version())
            append("\nCharacter data: ").append(info.blocks().size).append(" verified block boundaries")
            append("\nDecoded sections: ").append(info.decodedSections().joinToString().ifBlank{"none"})
            if(info.unresolvedSections().isNotEmpty())
                append("\nRequires runtime-specific decoding: ").append(info.unresolvedSections().joinToString())
            val declaredMods=info.dependencies().map{it.modId()}.filter{it.isNotBlank()}.distinct()
            if(declaredMods.isNotEmpty()){
                append("\n\nDeclared mod manifests (install if absent):\n").append(declaredMods.joinToString("\n"))
            }
            val hardMods=info.dependencies().filter{it.modId().isBlank()}
            if(hardMods.isNotEmpty()){
                append("\n\nUnmapped runtime resources: ")
                append(hardMods.joinToString{it.property()+" / slot "+it.slot()+" / category "+it.category()})
            }
            if(missing.isNotEmpty()){
                append("\nMissing required card blocks: ").append(missing.joinToString())
            }else{
                append("\n\nA compatible character renderer and the original base meshes, rig, materials, textures and any required mod resources are needed.")
                if(info.blocks().any{it.name()=="KKEx"}||info.extendedBytes()>0)
                    append("\nThis card includes extension data that must be resolved by the compatible runtime.")
            }
            append("\n\nThe original card is intact. No substitute portrait or placeholder mesh has been shown.")
        }
        val recovery=AlertDialog.Builder(this).setTitle(titleText).setMessage(summary)
            .setNegativeButton("Close"){_,_->finish()}
            .setPositiveButton("Retry"){_,_->resolve()}.setOnCancelListener{finish()}
        // Discovery itself is read-only and uses only already owner-approved
        // signed partners. Sending an original is still explicitly confirmed.
        if(missing.isEmpty()&&resolved.registered!=null)
            recovery.setNeutralButton("Resolve resources"){_,_->discover(resolved.registered)}
        dialog=recovery.show()
    }

    private fun discover(item:NexusRegistry.Item){
        lifecycleScope.launch{
            val choices=try{withContext(Dispatchers.IO){
                NexusPartnerBridge.discover(applicationContext).filter{it.approved}.flatMap{p->
                    runCatching{NexusPartnerBridge.capabilities(applicationContext,p)}.getOrDefault(emptyList())
                        .filter{it.intent=="character.render"&&NexusPartnerBridge.supports(it,item)}.map{p to it}
                }
            }}catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){emptyList()}
            if(isDestroyed||isFinishing)return@launch
            if(choices.isEmpty()){
                failure("No approved installed runtime advertises the character-render contract. Install or restore a compatible game renderer, base assets and required mods, then retry. The card has not been altered.")
                return@launch
            }
            dialog=AlertDialog.Builder(this@NexusCardOpenActivity).setTitle("Resolve character")
                .setItems(choices.map{it.first.label}.toTypedArray()){_,index->
                    val (partner,action)=choices[index]
                    confirm(item,partner,action)
                }.setNegativeButton("Close"){_,_->finish()}.setOnCancelListener{finish()}.show()
        }
    }

    private fun confirm(item:NexusRegistry.Item,partner:NexusPartnerBridge.Partner,action:NexusPartnerBridge.Action){
        dialog=AlertDialog.Builder(this).setTitle("Render character")
            .setMessage("Give "+partner.label+" temporary read-only access to this selected card to resolve its assets and return a self-contained model?")
            .setNegativeButton("Cancel"){_,_->finish()}
            .setPositiveButton("Render"){_,_->render(item,partner,action)}.setOnCancelListener{finish()}.show()
    }

    private fun render(item:NexusRegistry.Item,partner:NexusPartnerBridge.Partner,action:NexusPartnerBridge.Action){
        lifecycleScope.launch{
            val progress=AlertDialog.Builder(this@NexusCardOpenActivity).setTitle(titleText)
                .setMessage("Resolving the original character and compatible resources…")
                .setNegativeButton("Close"){_,_->finish()}.create()
            dialog=progress;progress.show()
            val result=try{withContext(Dispatchers.IO){
                var op=NexusPartnerBridge.send(applicationContext,partner,action,item)
                while(op.status in setOf("RUNNING","ACCEPTED","SUBMITTED","UNKNOWN","REPORTED")&&
                    System.currentTimeMillis()<op.expires){
                    kotlinx.coroutines.delay(7500)
                    op=NexusPartnerBridge.poll(applicationContext,op.id)
                }
                op to NexusPartnerBridge.renderedCard(applicationContext,item)
            }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
            if(isDestroyed||isFinishing)return@launch
            progress.dismiss()
            if(result?.second!=null){
                NexusCardOpen.launchModel(this@NexusCardOpenActivity,requireNotNull(result.second),titleText,NexusLibraryProvider.uriForItem(this@NexusCardOpenActivity,item))
                finish()
            }else failure("A usable character model was not returned. "+(result?.first?.message?:"Check the runtime and missing assets.")+
                "\n\nThe original remains intact. Retry after resolving the missing resources.")
        }
    }
    override fun onDestroy(){dialog?.dismiss();super.onDestroy()}
}
