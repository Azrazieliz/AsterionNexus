package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.widget.*
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.Locale

/** Owner-approved naming for verified identities that cannot be inferred
 * from a filename. Reuses the canonical Core character ID and the existing
 * reversible cloud mover. No new folder hierarchy or fabricated identity. */
internal object NexusCanonicalNaming{
    private val worker=Executors.newSingleThreadExecutor()
    data class Identity(val kind:String,val characterId:String="",val character:String="",val series:String="",
                        val cosplayer:String="",val transformation:String="",val objectName:String="",val album:String="")
    private fun segment(raw:String):String{
        val value=raw.trim()
        require(value.isNotEmpty()&&value.toByteArray(Charsets.UTF_8).size<=255&&value!="."&&value!=".."&&value.none{it=='/'||it=='\\'||it.isISOControl()}){"Invalid canonical name"}
        return value
    }
    fun prefix(i:Identity):String=when(i.kind){
        "cosplay"->{require(i.characterId.isNotBlank()&&i.series.isNotBlank()&&i.album.isNotBlank());segment(i.character)+" - "+segment(i.cosplayer)}
        "character_model"->{require(i.characterId.isNotBlank()&&i.series.isNotBlank());segment(i.character)+(if(i.transformation.isBlank())"" else " ("+segment(i.transformation)+")")}
        "object_model"->segment(i.objectName)
        else->error("Unrecognized naming category")
    }
    fun extension(name:String):String{
        val lower=name.lowercase(Locale.ROOT)
        return when{
            lower.endsWith(".gltf.zip")->"gltf.zip"
            lower.endsWith(".glb.zip")->"glb.zip"
            lower.endsWith(".obj.zip")->"obj.zip"
            lower.endsWith(".pmx.zip")->"pmx.zip"
            lower.endsWith(".pmd.zip")->"pmd.zip"
            else->name.substringAfterLast('.',"").also{require(it.matches(Regex("[A-Za-z0-9]{1,12}"))){"Original extension unavailable"}}
        }
    }
    /** Reduce the complete destination listing without retaining every name.
     * An already exhausted or oversized numeric suffix must never wrap to 1. */
    internal class Numbering(val stem:String,val ext:String,artwork:Boolean=false){
        private val pattern=Regex("^"+Regex.escape(stem)+
            (if(artwork)"\\s+(\\d+)" else " ([1-9][0-9]*)")+
            (if(ext.isEmpty())"" else "\\."+Regex.escape(ext))+"$",RegexOption.IGNORE_CASE)
        private var highest=0
        fun accept(name:String){
            val digits=pattern.matchEntire(name)?.groupValues?.get(1)?:return
            highest=maxOf(highest,digits.toIntOrNull()?:Int.MAX_VALUE)
        }
        fun matches(name:String)=pattern.matches(name)
        fun next():Int{
            check(highest<Int.MAX_VALUE){"Canonical sequence exhausted"}
            return highest+1
        }
    }
    private fun reduce(i:Identity,name:String,sameDirectory:Boolean,scan:((String)->Unit)->Unit):String{
        val sequence=Numbering(prefix(i),extension(name))
        var equal=0
        scan{candidate->
            sequence.accept(candidate)
            if(sameDirectory&&candidate.equals(name,true))equal++
        }
        if(sameDirectory&&equal==1&&sequence.matches(name))return name
        return (sequence.stem+" "+sequence.next()+"."+sequence.ext).also{
            require(it.toByteArray(Charsets.UTF_8).size<=255){"Filename too long"}
        }
    }
    fun candidate(i:Identity,name:String,siblings:List<String>,sameDirectory:Boolean=true):String=
        reduce(i,name,sameDirectory){accept->siblings.forEach(accept)}

    internal fun cloudCandidate(c:Context,cloud:FgTeraboxClient,remote:NexusCloudOperations.Remote,
                               folder:String,i:Identity,stop:()->Boolean):String{
        val same=remote.path.substringBeforeLast('/').ifEmpty{"/"}==folder
        var sawSource=false
        return reduce(i,remote.path.substringAfterLast('/'),same){accept->
            NexusOrganizationListing.walk(c,cloud,remote.account,folder,stop,refresh=true){_,row->
                if(row.path==remote.path){
                    check(!row.folder&&row.id==remote.fsId){"Source changed during naming"}
                    sawSource=true
                }
                accept(row.name)
            }
            if(same&&!sawSource){
                val live=NexusCloudOperations.inspect(c,remote.account,remote.path)
                check(live==remote){"Selected source changed during naming"}
                // A missing listing row is not a missing file. Include its
                // actual name in the reduction; the mover still independently
                // checks the exact source and vacant destination.
                accept(remote.path.substringAfterLast('/'))
            }
        }
    }
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_confirmed_media_identity_v1",Context.MODE_PRIVATE)
    private fun record(c:Context,sha:String,i:Identity){
        require(sha.matches(Regex("[a-f0-9]{64}")))
        val json=JSONObject().put("kind",i.kind).put("character_id",i.characterId).put("character",i.character).put("series",i.series)
            .put("cosplayer",i.cosplayer).put("transformation",i.transformation).put("object",i.objectName).put("source_album",i.album)
            .put("evidence","owner_confirmed").put("confirmed_at",System.currentTimeMillis())
        check(prefs(c).edit().putString(sha,json.toString()).commit()){"Identity metadata not saved"}
    }
    /** Resolve canonical identities exclusively through the currently
     * selected signed K07 authority, not a historical donor taxonomy. */
    internal fun identity(c:Context,kind:String,id:String,extra:String,album:String):Identity{
        if(kind=="object_model")return Identity(kind,objectName=segment(extra))
        require(kind in setOf("character_model","cosplay"))
        val native=NexusCoreRecognitionNative(c)
        val selected=native.selection() as? com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Selection.Selected
            ?:error("Current signed K07 unavailable")
        val character=native.reviewedIdentities(selected.ref,listOf(id.trim()))?.singleOrNull()
            ?:error("Select one existing canonical character identity")
        if(kind=="cosplay"){
            require(album.isNotBlank()&&!album.any{it.isISOControl()}){"Verified source album identity required"}
            return Identity(kind,character.id,character.name,character.seriesName,cosplayer=segment(extra),album=album.trim())
        }
        return Identity(kind,character.id,character.name,character.seriesName,transformation=extra.trim().also{if(it.isNotBlank())segment(it)})
    }
    /** Owner explicitly corrects an exact current Review original; only
     * existing canonical identity metadata is recorded. Filing is a durable
     * ordinary Automation objective and remains accountable independently. */
    fun recordReviewed(c:Context,uri:Uri,title:String,mime:String,i:Identity,current:()->Boolean):Boolean{
        if(!current())return false
        val item=NexusCloudIdentity.verify(c,uri,title,mime,{!current()||Thread.currentThread().isInterrupted}){_,_->}
        val remote=NexusCloudIdentity.selected(c,uri)
        if(title.endsWith(".png",true)&&i.kind=="character_model"){
            val card=NexusCardMarker.inspect(c,uri,null,false,remote)
            if(card.evidence==null||card.card==null)return false
        }else independentlyNamed(c,uri,title,i)
        if(!current()||NexusCloudIdentity.selected(c,uri)!=remote||item.length!=remote.bytes)return false
        record(c,item.sha256,i)
        NexusLibraryOrganizationAgenda.reconsider(c,remote.account,remote.path)
        return true
    }
    fun available(mime:String,name:String):Boolean=mime.startsWith("image/")||mime.startsWith("model/")||NexusGltfActivity.supports(mime,name)||name.lowercase(Locale.ROOT).let{it.endsWith(".obj")||it.endsWith(".stl")}
    /** Only reuse explicit canonical identity already bound to these exact bytes. */
    fun known(c:Context,sha:String):Identity?=runCatching{
        val raw=prefs(c).getString(sha,null)?:return null
        val j=JSONObject(raw)
        require(j.getString("evidence")=="owner_confirmed")
        val kind=j.getString("kind")
        identity(c,kind,j.optString("character_id"),when(kind){"cosplay"->j.getString("cosplayer");"character_model"->j.optString("transformation");"object_model"->j.getString("object");else->error("Unsupported identity")},j.optString("source_album"))
    }.getOrNull()
    fun independentlyNamed(c:Context,uri:Uri,name:String,i:Identity){
        if(i.kind=="cosplay")return
        // Model dependencies stay together. Loose projects and OBJ/MTL sets
        // cannot be renamed as if they were independent content.
        val ext=extension(name).lowercase(Locale.ROOT)
        require(ext in setOf("glb","gltf","obj","pmx","pmd","glb.zip","gltf.zip","obj.zip","pmx.zip","pmd.zip","stl")){"Dependency-sensitive model: retain its original path"}
        if(ext!="stl"){
            val signal=android.os.CancellationSignal()
            // Naming must prove the selected asset is independently movable,
            // but must not reject a valid large self-contained file just
            // because the old compatibility reader had a fixed 48 MiB cap.
            if(ext=="glb"){
                val direct=NexusModelInput.directGlb(c,uri,signal)
                    ?:error("Dependency-sensitive model: retain its original path")
                // This is structural dependency qualification, not a render
                // dispatch: don't require the unused GPU working allocation.
                NexusGltfAdmission.inspectForQualification(direct.buffer.duplicate(),direct.budget.sourceBytes,
                    direct.budget.metadataBytes)
                return
            }
            // A packaged model may contain its own internal dependencies.
            // Never provide a sibling resolver for independent naming of a
            // standalone glTF: linked originals must remain in their paths.
            val packaged=if(ext.endsWith(".zip"))NexusGltfPackageSources.load(c,uri,name,null,signal)else null
            val normalized=packaged?:run{
                val budget=NexusGltfWorkspace.conversionLimit(c)
                require(budget>0){"Current dependency verification workspace unavailable"}
                val remote=if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)NexusCloudOperations.inspectSelected(c,uri)else null
                if(remote!=null)require(remote.md5.matches(Regex("[0-9a-f]{32}"))){"Model revision lacks a checksum"}
                val bytes=NexusModelInput.bytes(c,uri,budget,remote?.bytes?:-1L,remote?.md5.orEmpty(),signal)
                if(remote!=null)require(NexusCloudOperations.inspectSelected(c,uri)==remote){"Model revision changed"}
                NexusGltfBundle.model(bytes,null,null)
            }
            NexusGltfAdmission.verify(normalized)
        }
    }
    private fun organize(c:Context,uri:Uri,title:String,mime:String,i:Identity):String{
        val f=FgTeraboxDocumentsProvider.scopedFile(uri)
        val item=NexusCloudIdentity.verify(c,uri,title,mime,{Thread.currentThread().isInterrupted}){_,_->}
        independentlyNamed(c,uri,title,i)
        record(c,item.sha256,i)
        runCatching{NexusLibraryOrganizationAgenda.reconsider(c,f.scope,f.path)}
        val remote=NexusCloudOperations.inspect(c,f.scope,f.path)
        check(remote.bytes==item.length&&NexusCloudIdentity.known(c,uri)==item.sha256){"Cloud identity changed"}
        val folder=remote.path.substringBeforeLast('/').ifEmpty{"/"}
        val cloud=FgTeraboxClient.forScope(c,f.scope)
        val desired=cloudCandidate(c,cloud,remote,folder,i){Thread.currentThread().isInterrupted}
        if(desired==remote.path.substringAfterLast('/'))return desired+" · identity saved"
        val receipt=NexusCloudOperations.move(c,remote,folder,desired,true)
        check(receipt.state=="MOVED"){"Name requires reconciliation: "+receipt.state}
        return desired+" · identity saved; reversible move recorded"
    }
    fun show(a:Activity,uri:Uri,title:String,mime:String){
        val kinds=if(mime.startsWith("image/"))listOf("cosplay") else listOf("character_model","object_model")
        fun edit(kind:String){
            val layout=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12)}
            val id=EditText(a).apply{hint="Canonical character ID";setSingleLine()}
            val extra=EditText(a).apply{hint=when(kind){"cosplay"->"Cosplayer name";"character_model"->"Transformation (if known)";else->"Object name"};setSingleLine()}
            val album=EditText(a).apply{hint="Original source album identity";setSingleLine()}
            if(kind!="object_model")layout.addView(id)
            layout.addView(extra);if(kind=="cosplay")layout.addView(album)
            layout.addView(TextView(a).apply{text="Use verified identity metadata only. The original source name is retained; dependencies stay intact. The rename is reversible."})
            val d=AlertDialog.Builder(a).setTitle("Confirm identity and organise").setView(layout).setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create()
            d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val cid=id.text.toString();val detail=extra.text.toString();val origin=album.text.toString()
                d.dismiss()
                val progress=AlertDialog.Builder(a).setTitle("Verify and organise").setMessage("Checking the original and canonical identity").setCancelable(false).show()
                worker.execute{
                    val result=runCatching{organize(a.applicationContext,uri,title,mime,identity(a.applicationContext,kind,cid,detail,origin))}
                    a.runOnUiThread{
                        if(!a.isFinishing&&!a.isDestroyed){progress.dismiss();AlertDialog.Builder(a).setTitle("Organisation").setMessage(result.getOrElse{it.message.orEmpty().take(200)}).setPositiveButton("Close",null).show()}
                    }
                }
            }}
            d.show()
        }
        if(kinds.size==1)edit(kinds.single()) else AlertDialog.Builder(a).setTitle("Model identity")
            .setItems(arrayOf("Character model","Object model")){_,i->edit(kinds[i])}.setNegativeButton("Cancel",null).show()
    }
}
