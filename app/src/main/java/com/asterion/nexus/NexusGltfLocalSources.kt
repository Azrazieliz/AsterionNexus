package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.io.InterruptedIOException

/** SAF identities are opaque. Resolve display-name components only by
 * enumerating the actual granted parent; never construct a document ID
 * from a path or request an external URL. The selected model must be the
 * exact same document identity, not merely a same-named sibling. */
internal object NexusGltfLocalSources{
    private val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED)
    private data class Entry(val id:String,val name:String,val mime:String,val bytes:Long,val modified:Long){
        val directory get()=mime==Document.MIME_TYPE_DIR
    }
    private data class Parent(val tree:Uri,val id:String)
    private fun active(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model opening cancelled")}
    private fun row(c:android.database.Cursor)=Entry(c.getString(0),c.getString(1),c.getString(2),
        if(c.isNull(3))-1 else c.getLong(3),if(c.isNull(4))-1 else c.getLong(4)).also{
        require(it.id.isNotBlank()&&it.name.isNotBlank()&&it.mime.isNotBlank()){"Incomplete document metadata"}
    }
    private fun doc(tree:Uri,id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
    private fun stat(c:Context,tree:Uri,id:String):Entry{
        active()
        return c.contentResolver.query(doc(tree,id),columns,null,null,null)?.use{rows->
            if(!rows.moveToFirst())throw IOException("Model dependency disappeared")
            val result=row(rows)
            require(result.id==id&&!rows.moveToNext()){"Provider returned another document"}
            result
        }?:throw IOException("Model dependency metadata unavailable")
    }
    private fun children(c:Context,tree:Uri,id:String):List<Entry>{
        active()
        val uri=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
        return c.contentResolver.query(uri,columns,null,null,null)?.use{rows->
            buildList{
                while(rows.moveToNext()){
                    active()
                    val child=row(rows)
                    require(child.id!=id){"Provider returned its own directory"}
                    add(child)
                }
            }
        }?:throw IOException("Model resource directory unavailable")
    }
    private fun parent(c:Context,uri:Uri,id:String,chosen:Uri?):Parent?{
        if(chosen!=null){
            require(chosen.authority==uri.authority&&DocumentsContract.isTreeUri(chosen)){"Select the original model's directory"}
            val root=DocumentsContract.getTreeDocumentId(chosen)
            require(children(c,chosen,root).any{it.id==id&&!it.directory}){"Selected folder does not contain this exact model"}
            return Parent(chosen,root)
        }
        // An existing Nexus grant is reused. Path discovery is a provider
        // capability, not a fabricated mapping for opaque document IDs.
        val roots=NexusSourceRegistry(c).roots().filter{it.authority==uri.authority&&DocumentsContract.isTreeUri(it)}
        for(tree in roots){
            active()
            val root=DocumentsContract.getTreeDocumentId(tree)
            if(children(c,tree,root).any{it.id==id&&!it.directory})return Parent(tree,root)
            val path=try{DocumentsContract.findDocumentPath(c.contentResolver,doc(tree,id))?.path}
                catch(e:Exception){null}
            if(path!=null&&path.size>=2&&path.first()==root&&path.last()==id){
                val p=path[path.lastIndex-1]
                if(children(c,tree,p).any{it.id==id&&!it.directory})return Parent(tree,p)
            }
        }
        return null
    }
    fun load(c:Context,uri:Uri,chosen:Uri?,motion:ByteArray?,read:(Context,Uri,Int,Long,String)->ByteArray):ByteArray{
        val limit=NexusMesh.MAX_BYTES-(motion?.size?:0)
        require(limit>0){"Model and motion exceed preview budget"}
        val id=if(DocumentsContract.isDocumentUri(c,uri))DocumentsContract.getDocumentId(uri)else null
        // First try embedded/package data. A standalone document without
        // sibling authority never triggers a provider-wide search.
        if(id==null){
            require(chosen==null){"The selected file provider exposes no stable document identity"}
            return NexusGltfBundle.normalize(read(c,uri,limit,-1,""),motion,null)
        }
        var original=read(c,uri,limit,-1,"")
        if(chosen==null){
            try{return NexusGltfBundle.normalize(original,motion,null)}
            catch(e:NexusGltfEmbedded.MissingResource){/* actual external reference */}
        }
        val parent=parent(c,uri,id,chosen)?:throw NexusGltfEmbedded.MissingResource()
        val entries=hashMapOf<String,List<Entry>>()
        fun list(dir:String)=entries.getOrPut(dir){children(c,parent.tree,dir)}
        val selected=list(parent.id).singleOrNull{it.id==id&&!it.directory}
            ?:throw IOException("Model identity not uniquely present in selected directory")
        require(selected.bytes>0&&selected.modified>0){"Model provider has no stable revision"}
        // Re-read through the exact directory authority after admission;
        // the standalone URI may have represented an older revision.
        original=read(c,doc(parent.tree,id),limit,selected.bytes,"")
        require(stat(c,parent.tree,id)==selected){"Model revision changed"}
        var retained=original.size
        val pins=linkedMapOf(id to selected)
        val cache=hashMapOf<String,ByteArray>()
        val glb=NexusGltfBundle.normalize(original,motion){reference->
            active()
            val path=NexusGltfBundle.resolveResource(selected.name,reference)
            cache[path]?.let{return@normalize it}
            var directory=parent.id
            val parts=path.split('/')
            var entry:Entry?=null
            for((index,name) in parts.withIndex()){
                val next=list(directory).filter{it.name==name}
                require(next.size==1){"Missing or ambiguous model dependency: "+name}
                val item=next.single()
                require(item.directory==(index<parts.lastIndex)){"Model dependency type changed"}
                entry=item
                if(item.directory)directory=item.id
            }
            val item=checkNotNull(entry)
            require(item.id!=id&&item.bytes>0&&item.modified>0&&item.bytes<=limit-retained){"Invalid or oversized model dependency"}
            val bytes=read(c,doc(parent.tree,item.id),limit-retained,item.bytes,"")
            require(stat(c,parent.tree,item.id)==item){"Model dependency revision changed"}
            val prior=pins.put(item.id,item)
            require(prior==null||prior==item){"Model dependency identity changed"}
            retained=Math.addExact(retained,bytes.size)
            cache[path]=bytes
            bytes
        }
        for((key,pin) in pins){active();require(stat(c,parent.tree,key)==pin){"Model or dependency changed during opening"}}
        return glb
    }
}
