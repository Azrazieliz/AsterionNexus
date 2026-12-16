package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.util.concurrent.atomic.AtomicBoolean

/** Display only. The path shown to an owner must never replace a document ID
 * or become the lookup key for a move, a copy, a grant or a disconnect. */
internal data class NexusDeviceRootLabel(val title:String,val detail:String,val key:String){
    val full get()="$title\n$detail · $key"
    companion object{
        fun literal(value:String)=buildString{
            for(c in value)when{
                c=='\\'->append("\\\\")
                c.isISOControl()||c in '\u2028'..'\u202e'||c in '\u2066'..'\u2069'||
                    c=='\u061c'||c=='\u200e'||c=='\u200f'->append("\\u"+c.code.toString(16).padStart(4,'0'))
                else->append(c)
            }
        }
        fun describe(authority:String,id:String,identity:String):NexusDeviceRootLabel{
            val key=NexusCorpusProtocol.digest(identity).take(8)
            if(authority=="com.android.externalstorage.documents"&&':' in id){
                val volume=id.substringBefore(':').let{if(it=="primary")"Internal storage" else literal(it)}
                val path=id.substringAfter(':').trim('/')
                if(path.isEmpty())return NexusDeviceRootLabel(volume,"Device storage",key)
                val parent=path.substringBeforeLast('/',"")
                return NexusDeviceRootLabel(literal(path.substringAfterLast('/')),
                    if(parent.isBlank())volume else "$volume / "+literal(parent),key)
            }
            // Third-party IDs can contain opaque locators, not folder names.
            // Show a stable device-local distinction, not a whole URI or query.
            val name=id.substringAfterLast('/').substringAfterLast(':')
                .takeIf{it.isNotBlank()&&it.length<=120&&"://" !in id&&'?' !in id&&'#' !in id}
            return NexusDeviceRootLabel(name?.let(::literal)?:"Connected folder",literal(authority),key)
        }
        fun of(tree:Uri)=describe(tree.authority.orEmpty(),DocumentsContract.getTreeDocumentId(tree),tree.toString())
    }
}

/** A writable grant snapshot and the literal route chosen in its browser.
 * The cloud and device copy menus use the same choice and final recheck. */
internal data class NexusDeviceDestination(
    val tree:Uri,val epoch:String,val path:List<Step> = emptyList(),val observedRoot:String?=null
){
    data class Step(val id:String,val name:String,val label:String)
    private val root=DocumentsContract.getTreeDocumentId(tree)
    val id get()=path.lastOrNull()?.id?:root
    val label:String get(){
        val source=NexusDeviceRootLabel.of(tree)
        val actual=observedRoot?.let{NexusDeviceRootLabel.literal(it)}?.takeIf{it.isNotBlank()&&it!=source.title}
        return source.full+(actual?.let{"\n$it"}?:"")+
            if(path.isEmpty())"" else path.joinToString(" / ",prefix="\n/ "){it.label}
    }
    private fun access(c:Context){
        check(NexusSourceRegistry(c).connections()[tree]==epoch&&NexusDeviceOrganization.hasWrite(c,tree)){
            "The destination connection changed. Choose the folder again."
        }
    }
    private fun checkedRoot(c:Context):String{
        val value=NexusDeviceOrganization.document(c,tree,root)
        check(value.folder&&value.pick.id==root&&(observedRoot==null||observedRoot==value.pick.name)){
            "The connected destination changed. Choose it again."
        }
        return value.pick.name
    }
    fun folders(c:Context,stop:AtomicBoolean):Pair<NexusDeviceDestination,List<Step>>{
        access(c)
        val current=copy(observedRoot=checkedRoot(c))
        NexusDeviceOrganization.checkpoint(stop)
        val ancestors=path.mapTo(HashSet()){it.id}.apply{add(root)}
        val folders=NexusDeviceOrganization.children(c,tree,id)
            .filter{it.folder&&it.pick.id !in ancestors}.map{it.pick}
        val counts=folders.groupingBy{it.name}.eachCount()
        val choices=folders.map{
            NexusDeviceOrganization.checkpoint(stop)
            val name=NexusDeviceRootLabel.literal(it.name)
            val label=if(name.isBlank()||counts[it.name]!=1)name+" · "+NexusCorpusProtocol.digest(it.id).take(8) else name
            Step(it.id,it.name,label)
        }
        access(c)
        return current to choices
    }
    /** A provider may rename or move a picked folder while the confirmation
     * dialog is visible. Verify every parent-child edge, including its name. */
    fun verify(c:Context,stop:AtomicBoolean,first:Boolean){
        NexusDeviceOrganization.checkpoint(stop)
        access(c)
        if(first){
            check(observedRoot!=null)
            checkedRoot(c)
            var parent=root
            for(step in path){
                NexusDeviceOrganization.checkpoint(stop)
                check(NexusDeviceOrganization.children(c,tree,parent).any{
                    it.folder&&it.pick.id==step.id&&it.pick.name==step.name
                }){"The chosen destination moved or changed. Choose it again."}
                parent=step.id
            }
        }
        val current=NexusDeviceOrganization.document(c,tree,id)
        check(current.folder&&current.pick.id==id&&(path.isEmpty()||current.pick.name==path.last().name)){
            "The chosen destination changed. Choose it again."
        }
        access(c)
        NexusDeviceOrganization.checkpoint(stop)
    }
    companion object{
        /** No queries to unrelated file providers here. One unmounted volume
         * or unavailable network folder must not hide a working local target. */
        fun writable(c:Context):List<NexusDeviceDestination>{
            val connections=NexusSourceRegistry(c).connections()
            val grants=c.contentResolver.persistedUriPermissions.filter{it.isReadPermission&&it.isWritePermission}
                .mapTo(HashSet()){it.uri}
            return connections.mapNotNull{(tree,epoch)->
                if(tree !in grants||tree.authority==FgTeraboxDocumentsProvider.AUTHORITY||
                    !DocumentsContract.isTreeUri(tree))null
                else try{NexusDeviceDestination(tree,epoch)}catch(_:IllegalArgumentException){null}
            }
        }
    }
}
