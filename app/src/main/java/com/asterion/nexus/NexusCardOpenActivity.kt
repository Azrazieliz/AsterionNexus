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
            // The exact decoded directory can already explain missing
            // resources. A full original read is necessary only to acquire
            // an exact rendering grant when a compatible runtime exists.
            try{NexusCloudIdentity.verifiedSelectedItem(c,read.uri)}
            catch(interrupted:java.io.InterruptedIOException){throw interrupted}
            catch(_:Exception){null}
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
        if(missing.isEmpty())
            recovery.setNeutralButton("Resolve resources"){_,_->discover(resolved)}
        dialog=recovery.show()
    }

    private data class Discovery(val choices:List<Pair<NexusPartnerBridge.Partner,NexusPartnerBridge.Action>>,
                                 val requiresApproval:List<String>,val noContract:List<String>,
                                 val incompatible:List<String>,val unavailable:List<String>,val kkDiagnosticBridge:Boolean)

    private fun discover(resolved:NexusCardOpen.Resolution){
        lifecycleScope.launch{
            val observed=try{withContext(Dispatchers.IO){
                val c=applicationContext
                val choices=mutableListOf<Pair<NexusPartnerBridge.Partner,NexusPartnerBridge.Action>>()
                val approval=mutableListOf<String>()
                val noContract=mutableListOf<String>()
                val incompatible=mutableListOf<String>()
                val unavailable=mutableListOf<String>()
                // The known separately installed KK diagnostic bridge has
                // no launcher and cannot be inferred absent from launcher
                // discovery. Package metadata is not an asset grant. Do not
                // call its Control-only provider or claim it exposes Unity
                // game state or installed base/mod asset inventories.
                val diagnostic=c.packageManager.resolveContentProvider("com.asterion.bridge.kk.asterion.bridge",0)
                    ?.let{it.packageName=="com.asterion.bridge.kk"&&it.exported}==true
                for(partner in NexusPartnerBridge.discover(c)){
                    if(!partner.approved){approval.add(partner.label);continue}
                    val actions=try{NexusPartnerBridge.capabilities(c,partner)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception){unavailable.add(partner.label);continue}
                    val render=actions.filter{it.intent=="character.render"&&it.assetContract}
                    if(render.isEmpty()){noContract.add(partner.label);continue}
                    val compatible=render.filter{action->
                        val mime=resolved.registered?.mime?:"image/png"
                        resolved.reading.bytes>0&&resolved.reading.bytes<=action.maxBytes&&action.media.any{
                            it==mime||it.endsWith("/*")&&mime.startsWith(it.substringBefore('/')+"/")
                        }
                    }
                    if(compatible.isEmpty())incompatible.add(partner.label)
                    else compatible.forEach{choices.add(partner to it)}
                }
                Discovery(choices,approval,noContract,incompatible,unavailable,diagnostic)
            }}catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){null}
            if(isDestroyed||isFinishing)return@launch
            if(observed==null||observed.choices.isEmpty()){
                val message=buildString{
                    append("No verified character-render provider is available for this card.")
                    if(observed!=null){
                        if(observed.kkDiagnosticBridge)
                            append("\n\nThe installed Asterion KK diagnostic bridge was found. Its presence does not provide a character renderer or an inventory of installed Unity base assets/mods to Nexus.")
                        if(observed.noContract.isNotEmpty())
                            append("\n\nNo character-render contract: ").append(observed.noContract.joinToString())
                        if(observed.incompatible.isNotEmpty())
                            append("\n\nThis card format or extent is not accepted by: ").append(observed.incompatible.joinToString())
                        if(observed.unavailable.isNotEmpty())
                            append("\n\nBridge unavailable or denied access: ").append(observed.unavailable.joinToString())
                        if(observed.requiresApproval.isNotEmpty())
                            append("\n\nInstalled bridges not yet approved: ").append(observed.requiresApproval.joinToString())
                    }
                    append("\n\nA compatible renderer must expose the typed character-render contract and resolve the card's declared game resources. Installed resource packs cannot be inferred from the card or diagnostic bridge.")
                    append("\n\nNo original was transferred to a partner or replaced.")
                }
                failure(message)
                return@launch
            }
            if(resolved.registered==null&&resolved.reading.uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
                failure("A compatible renderer is available, but this selected local original has no verified Library location for a temporary asset grant. Open the independently registered card, then retry. The local original remains unchanged.")
                return@launch
            }
            dialog=AlertDialog.Builder(this@NexusCardOpenActivity).setTitle("Resolve character")
                .setItems(observed.choices.map{it.first.label}.toTypedArray()){_,index->
                    val (partner,action)=observed.choices[index]
                    confirm(resolved,partner,action)
                }.setNegativeButton("Close"){_,_->finish()}.setOnCancelListener{finish()}.show()
        }
    }

    private fun confirm(resolved:NexusCardOpen.Resolution,partner:NexusPartnerBridge.Partner,action:NexusPartnerBridge.Action){
        dialog=AlertDialog.Builder(this).setTitle("Render character")
            .setMessage("Verify this exact selected card and give "+partner.label+" temporary read-only access to resolve its assets and return a self-contained model?")
            .setNegativeButton("Cancel"){_,_->finish()}
            .setPositiveButton("Render"){_,_->render(resolved,partner,action)}.setOnCancelListener{finish()}.show()
    }

    private fun render(resolved:NexusCardOpen.Resolution,partner:NexusPartnerBridge.Partner,action:NexusPartnerBridge.Action){
        lifecycleScope.launch{
            val progress=AlertDialog.Builder(this@NexusCardOpenActivity).setTitle(titleText)
                .setMessage("Resolving the original character and compatible resources…")
                .setNegativeButton("Close"){_,_->finish()}.create()
            dialog=progress;progress.show()
            val result=try{withContext(Dispatchers.IO){
                val item=resolved.registered?:runInterruptible{
                    NexusCloudIdentity.verify(applicationContext,resolved.reading.uri,titleText,"image/png",
                        {Thread.currentThread().isInterrupted}){_,_->}
                }
                check(NexusPartnerBridge.supports(action,item)){"The exact selected card exceeds the renderer's accepted format or extent"}
                var op=NexusPartnerBridge.send(applicationContext,partner,action,item)
                while(op.status in setOf("RUNNING","ACCEPTED","SUBMITTED","UNKNOWN","REPORTED")&&
                    System.currentTimeMillis()<op.expires){
                    kotlinx.coroutines.delay(7500)
                    op=NexusPartnerBridge.poll(applicationContext,op.id)
                }
                Triple(op,NexusPartnerBridge.renderedCard(applicationContext,item),item)
            }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
            if(isDestroyed||isFinishing)return@launch
            progress.dismiss()
            if(result?.second!=null){
                NexusCardOpen.launchModel(this@NexusCardOpenActivity,requireNotNull(result.second),titleText,NexusLibraryProvider.uriForItem(this@NexusCardOpenActivity,result.third))
                finish()
            }else failure("A usable character model was not returned. "+(result?.first?.message?:"Check the runtime and missing assets.")+
                "\n\nThe original remains intact. Retry after resolving the missing resources.")
        }
    }
    override fun onDestroy(){dialog?.dismiss();super.onDestroy()}
}
