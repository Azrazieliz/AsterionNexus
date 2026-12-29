package com.asterion.nexus

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/** SAF identities are opaque. Resolve display-name components only by
 * enumerating the actual granted parent; never construct a document ID
 * from a path or request an external URL. The selected model must be the
 * exact same document identity, not merely a same-named sibling. */
internal object NexusGltfLocalSources {
    private val columns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED)
    private data class Entry(val id:String,val name:String,val mime:String,val bytes:Long,val modified:Long){
        val directory get()=mime==Document.MIME_TYPE_DIR
    }
    private data class Parent(val tree:Uri,val id:String,val model:Entry)
    private fun row(c:Cursor)=Entry(c.getString(0),c.getString(1),c.getString(2),
        if(c.isNull(3))-1 else c.getLong(3),if(c.isNull(4))-1 else c.getLong(4)).also{
        require(it.id.isNotBlank()&&it.name.isNotBlank()&&it.mime.isNotBlank()){"Incomplete document metadata"}
    }
    private fun doc(tree:Uri,id:String)=DocumentsContract.buildDocumentUriUsingTree(tree,id)
    private class Directory(val c:Context,val signal:CancellationSignal?){
        fun active(){
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Model opening cancelled")
        }
        private fun scan(uri:Uri,visit:(Entry)->Unit){
            active()
            val cursor=c.contentResolver.query(uri,columns,null,null,null,signal)
                ?:throw IOException("Model metadata unavailable")
            cursor.use{rows->
                while(rows.moveToNext()){
                    active()
                    visit(row(rows))
                }
                val extras=rows.extras
                require(!extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)&&
                    extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()){"Incomplete directory response"}
            }
            active()
        }
        fun stat(tree:Uri,id:String):Entry{
            var found:Entry?=null
            scan(doc(tree,id)){
                require(found==null&&it.id==id){"Provider returned another document"}
                found=it
            }
            return found?:throw IOException("Model dependency disappeared")
        }
        fun child(tree:Uri,parent:String,match:(Entry)->Boolean):Entry?{
            var found:Entry?=null
            scan(DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent)){item->
                require(item.id!=parent){"Provider returned its own directory"}
                if(match(item)){
                    require(found==null){"Ambiguous model dependency"}
                    found=item
                }
            }
            return found
        }
        fun parent(uri:Uri,id:String,chosen:Uri?):Parent?{
            fun find(tree:Uri,parent:String):Parent?{
                val selected=child(tree,parent){it.id==id}?:return null
                require(!selected.directory)
                return Parent(tree,parent,selected)
            }
            if(chosen!=null){
                require(chosen.authority==uri.authority&&DocumentsContract.isTreeUri(chosen)){"Select the original model's directory"}
                return find(chosen,DocumentsContract.getTreeDocumentId(chosen))
                    ?:throw IOException("Selected folder does not contain this exact model")
            }
            // Only reuse a previously granted root. A failed optional root
            // must not grant a fallback path constructed from a file name.
            val roots=NexusSourceRegistry(c).roots().filter{it.authority==uri.authority&&DocumentsContract.isTreeUri(it)}
            for(tree in roots){
                active()
                val root=DocumentsContract.getTreeDocumentId(tree)
                try{
                    find(tree,root)?.let{return it}
                    val path=DocumentsContract.findDocumentPath(c.contentResolver,doc(tree,id))?.path
                    if(path!=null&&path.size>=3&&path.first()==root&&path.last()==id)
                        find(tree,path[path.lastIndex-1])?.let{return it}
                }catch(_:SecurityException){active()}
                catch(_:java.io.FileNotFoundException){active()}
                catch(_:UnsupportedOperationException){active()}
            }
            return null
        }
        /** Final reconciliation checks BOTH pin metadata and whether the
         * exact document is still the uniquely named member of its parent.
         * Opening a document by ID alone could miss a move/name collision. */
        fun recheck(parent:Parent,edges:Map<String,Map<String,Entry>>){
            val tree=parent.tree
            for((directory,chosen) in edges){
                val required=chosen.toMutableMap()
                var model=directory==parent.id
                scan(DocumentsContract.buildChildDocumentsUriUsingTree(tree,directory)){item->
                    require(item.id!=directory)
                    if(directory==parent.id&&item.id==parent.model.id){
                        require(model&&item==parent.model){"Model directory changed"}
                        model=false
                    }
                    if(item.name in chosen)require(required.remove(item.name)==item){"Model dependency changed"}
                }
                require(!model&&required.isEmpty()){"Model or resource moved"}
            }
        }
    }
    fun load(c:Context,uri:Uri,chosen:Uri?,motion:ByteArray?,signal:CancellationSignal?=null,
             read:(Context,Uri,Int,Long,String)->ByteArray):ByteArray{
        val limit=NexusGltfWorkspace.conversionLimit(c)-(motion?.size?:0)
        require(limit>0){"Model and motion exceed preview budget"}
        val directory=Directory(c,signal)
        val id=if(DocumentsContract.isDocumentUri(c,uri))DocumentsContract.getDocumentId(uri)else null
        if(id==null){
            require(chosen==null){"The selected file provider exposes no stable document identity"}
            return NexusGltfBundle.normalize(read(c,uri,limit,-1,""),motion,null)
        }
        // Keep a digest, not a second full asset, while switching from the
        // selected file to an authorized sibling tree. A changed original
        // may not silently inherit the initial selection.
        val digest=run{
            val bytes=read(c,uri,limit,-1,"")
            if(chosen==null){
                try{return NexusGltfBundle.normalize(bytes,motion,null)}
                catch(_:NexusGltfEmbedded.MissingResource){/* actual external reference */}
            }
            MessageDigest.getInstance("SHA-256").digest(bytes)
        }
        val parent=directory.parent(uri,id,chosen)?:throw NexusGltfEmbedded.MissingResource()
        val selected=parent.model
        require(selected.bytes>0&&selected.modified>0){"Model provider has no stable revision"}
        val original=read(c,doc(parent.tree,id),limit,selected.bytes,"")
        require(directory.stat(parent.tree,id)==selected&&
            MessageDigest.isEqual(digest,MessageDigest.getInstance("SHA-256").digest(original))){"Model revision changed"}
        var retained=original.size
        val pins=linkedMapOf(id to selected)
        val cache=hashMapOf<String,ByteArray>()
        // Retain only referenced path components, never a list of every
        // unrelated document in a large granted media folder.
        val edges=linkedMapOf(parent.id to mutableMapOf<String,Entry>())
        val glb=NexusGltfBundle.normalize(original,motion){reference->
            directory.active()
            val path=NexusGltfBundle.resolveResource(selected.name,reference)
            cache[path]?.let{return@normalize it}
            var dir=parent.id
            val seen=hashSetOf(dir)
            val parts=path.split('/')
            var entry:Entry?=null
            for((index,name) in parts.withIndex()){
                val children=edges.getOrPut(dir){mutableMapOf()}
                val item=children.getOrPut(name){
                    directory.child(parent.tree,dir){it.name==name}
                        ?:throw IOException("Missing model dependency")
                }
                require(item.directory==(index<parts.lastIndex)&&seen.add(item.id)){"Model dependency type changed"}
                entry=item
                if(item.directory)dir=item.id
            }
            val item=checkNotNull(entry)
            require(item.id!=id&&item.bytes>0&&item.modified>0&&item.bytes<=limit-retained&&
                512L*(pins.size+1L)<=NexusGltfWorkspace.heapRoom()/8){"Invalid or oversized model dependency"}
            val bytes=read(c,doc(parent.tree,item.id),limit-retained,item.bytes,"")
            require(directory.stat(parent.tree,item.id)==item){"Model dependency revision changed"}
            val prior=pins.put(item.id,item)
            require(prior==null||prior==item){"Model dependency identity changed"}
            retained=Math.addExact(retained,bytes.size)
            cache[path]=bytes
            bytes
        }
        directory.recheck(parent,edges)
        for((key,pin) in pins)require(directory.stat(parent.tree,key)==pin){"Model or dependency changed during opening"}
        return glb
    }
}
