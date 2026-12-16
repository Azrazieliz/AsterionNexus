package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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
        require(value.length in 1..96&&value!="."&&value!=".."&&value.none{it=='/'||it=='\\'||it.isISOControl()}){"Invalid canonical name"}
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
                               folder:String,i:Identity,expectedParent:Long,stop:()->Boolean):String{
        val same=remote.path.substringBeforeLast('/').ifEmpty{"/"}==folder
        val original=remote.path.substringAfterLast('/')
        val sidecars=if(same)NexusAutomaticOrganization.Companions(listOf(original))else null
        var sawSource=false
        val proposed=reduce(i,original,same){accept->
            NexusOrganizationListing.walk(c,cloud,remote.account,folder,stop,expectedParent){_,row->
                if(row.path==remote.path){
                    check(!row.folder&&row.id==remote.fsId){"Source changed during naming"}
                    sawSource=true
                }
                sidecars?.observe(row.name)
                accept(row.name)
            }
            check(!same||sawSource){"Original not found during naming"}
        }
        check(proposed==original||sidecars?.protects(original)!=true){
            "This file has a companion. Keep the set together instead of renaming one file."
        }
        return proposed
    }
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_confirmed_media_identity_v1",Context.MODE_PRIVATE)
    internal class Approval(val identity:Identity,private val sha:String,private val receipt:String){
        fun current(c:Context)=prefs(c).getString(sha,null)==receipt
    }
    @Synchronized private fun record(c:Context,sha:String,i:Identity,prior:String?):Approval{
        require(sha.matches(Regex("[a-f0-9]{64}")))
        check(prefs(c).getString(sha,null)==prior){"The saved identity changed. Review again."}
        val json=JSONObject().put("kind",i.kind).put("character_id",i.characterId).put("character",i.character).put("series",i.series)
            .put("cosplayer",i.cosplayer).put("transformation",i.transformation).put("object",i.objectName).put("source_album",i.album)
            .put("evidence","owner_confirmed").put("confirmed_at",System.currentTimeMillis())
        val receipt=json.toString()
        check(prefs(c).edit().putString(sha,receipt).commit()){"Identity metadata not saved"}
        return Approval(i,sha,receipt)
    }
    private fun identity(c:Context,kind:String,id:String,extra:String,album:String):Identity{
        if(kind=="object_model")return Identity(kind,objectName=segment(extra))
        StandaloneRuntime.initialize(c)
        return LocalDatabase(c).use{db->
            db.readableDatabase.rawQuery("SELECT c.character_id,c.canonical_name,s.canonical_title FROM fusion_characters c JOIN fusion_series s ON s.series_code=c.primary_series_code WHERE c.character_id=?",arrayOf(id.trim())).use{row->
                require(row.moveToFirst()){"Select an existing canonical character ID from Taxonomy"}
                val character=row.getString(1);val series=row.getString(2)
                if(kind=="cosplay"){
                    require(album.trim().length in 1..512&&!album.any{it.isISOControl()}){"Source album identity required"}
                    Identity(kind,row.getString(0),character,series,cosplayer=segment(extra),album=album.trim())
                }else Identity(kind,row.getString(0),character,series,transformation=extra.trim().also{if(it.isNotBlank())segment(it)})
            }
        }
    }
    fun available(mime:String,name:String):Boolean=mime.startsWith("image/")||mime.startsWith("model/")||NexusGltfActivity.supports(mime,name)||name.lowercase(Locale.ROOT).let{it.endsWith(".obj")||it.endsWith(".stl")}
    /** Only reuse explicit canonical identity already bound to these exact bytes. */
    fun approved(c:Context,sha:String):Approval?=runCatching{
        val raw=prefs(c).getString(sha,null)?:return null
        val j=JSONObject(raw)
        require(j.getString("evidence")=="owner_confirmed")
        val kind=j.getString("kind")
        val saved=identity(c,kind,j.optString("character_id"),when(kind){"cosplay"->j.getString("cosplayer");"character_model"->j.optString("transformation");"object_model"->j.getString("object");else->error("Unsupported identity")},j.optString("source_album"))
        Approval(saved,sha,raw)
    }.getOrNull()
    fun independentlyNamed(c:Context,uri:Uri,name:String,i:Identity,stop:()->Boolean){
        check(!stop()){"Naming stopped"}
        if(i.kind=="cosplay")return
        // Model dependencies stay together. Loose projects and OBJ/MTL sets
        // cannot be renamed as if they were independent content.
        val ext=extension(name).lowercase(Locale.ROOT)
        require(ext in setOf("glb","gltf","glb.zip","gltf.zip","stl")){"Dependency-sensitive model: retain its original path"}
        if(ext!="stl"){
            val bytes=c.contentResolver.openInputStream(uri)?.use{input->
                val out=java.io.ByteArrayOutputStream();val b=ByteArray(131072)
                var stalled=0
                while(true){
                    check(!stop()){"Naming stopped"}
                    val n=input.read(b)
                    if(n<0)break
                    if(n==0){check(++stalled<=8){"Model stream stalled"};continue}
                    stalled=0
                    require(n<=NexusMesh.MAX_BYTES-out.size()){"Model exceeds dependency verification budget"}
                    out.write(b,0,n)
                }
                out.toByteArray()
            }?:error("Model unavailable")
            check(!stop()){"Naming stopped"}
            NexusGltfAdmission.verify(NexusGltfBundle.normalize(bytes))
        }
    }
    private data class Plan(val account:String,val uri:Uri,val item:NexusCloudOperations.Remote,
        val version:FgCloudRevision.Selection,val sha:String,val prior:String?,val parent:String,
        val parentId:Long,val name:String,val identity:Identity,val history:Boolean) {
        val rename get()=!history&&item.path.substringAfterLast('/')!=name
    }
    private fun prepare(c:Context,uri:Uri,mime:String,i:Identity,stop:()->Boolean,
                        progress:(Long,Long)->Unit):Plan{
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val cloud=FgTeraboxClient.forScope(c,file.scope)
        val account=FgTeraboxClient.accounts(c).single{it.scope==file.scope}
        val folder=file.path.substringBeforeLast('/').ifEmpty{"/"}
        val parentId=cloud.directoryIdentity(file.scope,folder)
        check(!stop()){"Naming stopped"}
        val pin=NexusViewerOriginalPin().bind(file.scope,file.path,file.size,
            FgTeraboxDocumentsProvider.revisionForUri(uri),cloud.selectedFileDetails(file.path))
        check(pin.hasChecksum){"Verify this cloud original before naming"}
        val version=pin.deferredRevision()
        val remote=NexusCloudOperations.Remote(file.scope,version.objectId,file.path,version.size,pin.md5)
        val selected=FgTeraboxDocumentsProvider.uriForAccountSelection(file.scope,version)
        val name=file.path.substringAfterLast('/')
        independentlyNamed(c,selected,name,i,stop)
        val item=NexusCloudIdentity.verifySelected(c,selected,name,mime,remote,stop,progress)
        val prior=prefs(c).getString(item.sha256,null)
        val desired=cloudCandidate(c,cloud,remote,folder,i,parentId,stop)
        check(!stop()&&NexusCloudOperations.inspectSelected(c,selected)==remote){"Cloud original changed"}
        val history=name!=desired&&remote.fsId in NexusCloudOperations.priorMoves(c,file.scope,setOf(remote.fsId),stop)
        return Plan(account.label,selected,remote,version,item.sha256,prior,folder,parentId,desired,i,history)
    }
    private fun apply(c:Context,plan:Plan,stop:()->Boolean):String{
        val remote=plan.item
        val cloud=FgTeraboxClient.forScope(c,remote.account)
        val i=plan.identity
        val extra=when(i.kind){"cosplay"->i.cosplayer;"character_model"->i.transformation;else->i.objectName}
        check(identity(c,i.kind,i.characterId,extra,i.album)==i){"Canonical identity changed. Review again."}
        // The owner saw one exact destination, not permission to take the
        // next number if a sibling was added while the sheet was open.
        check(cloudCandidate(c,cloud,remote,plan.parent,i,plan.parentId,stop)==plan.name){
            "The proposed name changed. Review again."
        }
        check(!stop()&&NexusCloudOperations.inspectSelected(c,plan.uri)==remote&&
            NexusCloudIdentity.knownForSelected(c,plan.uri,remote,false)==plan.sha){
            "Cloud original changed. Reopen its details."
        }
        check(!stop()){"Naming stopped"}
        val approved=record(c,plan.sha,i,plan.prior)
        if(!plan.rename)return "Identity saved. The filename is unchanged."
        val receipt=try{
            NexusCloudOperations.move(c,remote,plan.parent,plan.name,true,selected=plan.version,
                destinationId=plan.parentId,expectedSourceId=plan.parentId,
                canProceed={!stop()&&approved.current(c)})
        }catch(_:Exception){return "Identity saved. Rename not confirmed. Check Move history before retrying."}
        return when(receipt.state){
            "MOVED"->NexusCloudTreeActions.literal(plan.name)+" · identity saved; reversible rename recorded."
            "CANCELLED"->"Identity saved. Rename stopped before dispatch."
            else->"Identity saved. Check Move history to reconcile the rename."
        }
    }

    private fun <T> work(a:Activity,power:Any,title:String,preview:Boolean=false,
        task:(()->Boolean,(Long,Long)->Unit)->T,done:(T)->Unit){
        val app=a.applicationContext
        val halted=AtomicBoolean(false)
        fun active()=!a.isFinishing&&!a.isDestroyed
        fun stop()=halted.get()||!active()||Thread.currentThread().isInterrupted||!AppPower.current(app,power)
        val dialog=AlertDialog.Builder(a).setTitle(title).setMessage("Checking the selected original")
            .setCancelable(false).setNegativeButton("Stop",null).show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{
            halted.set(true);it.isEnabled=false
            dialog.setMessage("Stopping. An already submitted move will still be checked.")
        }
        worker.execute{
            val result=runCatching{
                check(!stop()){"Resume Nexus before naming this file."}
                task(::stop){count,total->a.runOnUiThread{
                    if(active()&&dialog.isShowing&&!halted.get()){
                        val size=android.text.format.Formatter.formatFileSize(a,total)
                        val read=android.text.format.Formatter.formatFileSize(a,count)
                        dialog.setMessage(if(count==total)"Checking folder and name" else "$read / $size")
                    }
                }}
            }
            a.runOnUiThread{
                if(!active())return@runOnUiThread
                dialog.dismiss()
                if(preview&&halted.get())return@runOnUiThread
                result.onSuccess(done).onFailure{
                    val explanation=if(halted.get())"Stopped" else it.message?.take(220)?:"Could not verify the selected file"
                    AlertDialog.Builder(a).setTitle("Name not confirmed").setMessage(explanation)
                        .setPositiveButton("Close",null).show()
                }
            }
        }
    }
    private fun review(a:Activity,power:Any,plan:Plan){
        val i=plan.identity
        fun label(value:String)=NexusCloudTreeActions.literal(value)
        val summary=buildString{
            append(label(plan.account)).append("\n").append(label(plan.item.path))
            append("\nObject ").append(plan.item.fsId).append(" · ").append(plan.item.bytes).append(" bytes\n\n")
            if(i.kind!="object_model")append(label(i.series)).append(" · ").append(label(i.characterId)).append("\n")
            append(label(prefix(i)))
            if(i.album.isNotBlank())append("\nAlbum: ").append(label(i.album))
            if(plan.rename)append("\n\nRename in this folder to:\n").append(label(plan.name))
            else if(plan.history)append("\n\nKeep the name. A previous move requires review in Move history.")
            else append("\n\nKeep the current name.")
            if(plan.prior!=null)append("\nThis updates a saved identity for these bytes.")
            append("\nEnabled filing rules can reuse this identity. No other file is renamed now.")
        }
        AlertDialog.Builder(a).setTitle("Review identity and name").setMessage(summary)
            .setNegativeButton("Cancel",null)
            .setPositiveButton(if(plan.rename)"Save and rename" else "Save identity"){_,_->
                work(a,power,"Save verified identity",false,{stop,_->apply(a.applicationContext,plan,stop)}){message->
                    AlertDialog.Builder(a).setTitle("Organisation").setMessage(message)
                        .setPositiveButton("Close",null).show()
                }
            }.show()
    }
    fun show(a:Activity,uri:Uri,title:String,mime:String){
        val kinds=if(mime.startsWith("image/"))listOf("cosplay") else listOf("character_model","object_model")
        fun edit(kind:String){
            val layout=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;setPadding(24,12,24,12)}
            val id=EditText(a).apply{hint="Canonical character ID";setSingleLine()}
            val extra=EditText(a).apply{hint=when(kind){"cosplay"->"Cosplayer name";"character_model"->"Transformation (if known)";else->"Object name"};setSingleLine()}
            val album=EditText(a).apply{hint="Original source album identity";setSingleLine()}
            if(kind!="object_model"){
                val selected=TextView(a).apply{visibility=android.view.View.GONE}
                id.doAfterTextChanged{selected.visibility=android.view.View.GONE}
                layout.addView(Button(a).apply{
                    text="Find by name, alias or series"
                    setOnClickListener{NexusNamingCharacters.show(a){row->
                        id.setText(row.id)
                        selected.text=row.label()
                        selected.visibility=android.view.View.VISIBLE
                    }}
                })
                layout.addView(selected)
                layout.addView(id)
            }
            layout.addView(extra);if(kind=="cosplay")layout.addView(album)
            layout.addView(TextView(a).apply{text="Verify the selected original and review the exact name before saving. Nothing moves during verification."})
            val d=AlertDialog.Builder(a).setTitle("Identity · "+NexusCloudTreeActions.literal(title))
                .setView(ScrollView(a).apply{addView(layout)}).setNegativeButton("Cancel",null)
                .setPositiveButton("Review name",null).create()
            d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val cid=id.text.toString();val detail=extra.text.toString();val origin=album.text.toString()
                val power=AppPower.ticket()
                val app=a.applicationContext
                work(a,power,"Verify original",true,{stop,progress->
                    prepare(app,uri,mime,identity(app,kind,cid,detail,origin),stop,progress)
                }){plan->
                    if(d.isShowing&&AppPower.current(app,power)){
                        d.dismiss()
                        review(a,power,plan)
                    }
                }
            }}
            d.show()
        }
        if(kinds.size==1)edit(kinds.single()) else AlertDialog.Builder(a).setTitle("Model identity")
            .setItems(arrayOf("Character model","Object model")){_,i->edit(kinds[i])}.setNegativeButton("Cancel",null).show()
    }
}
