package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.util.UUID
import org.json.JSONObject

/** A shortcut can name a location, never grant access to it. A renewed
 * permission, even to the same tree URI, is not the checked connection. */
internal data class NexusDeviceFolderLink(val grant:String,val id:String,val name:String){
    init{
        require(grant.length==64&&grant.all{it in '0'..'9'||it in 'a'..'f'})
        require(id.isNotBlank()&&name.isNotBlank())
    }
    val key=NexusCorpusProtocol.digest(grant+id)

    // The nonce distinguishes two deliberate opens of the same location.
    // The private navigation cache needs neither the root URI nor its epoch.
    fun record()=listOf("device-folder:2",grant,id,name,UUID.randomUUID().toString())
    fun matches(identity:String,display:String?)=id==identity&&name==display

    companion object{
        fun source(tree:String,connection:String):String{
            require(tree.isNotBlank()&&connection.isNotBlank()&&NexusSourceRegistry.sameConnection(connection,connection))
            return NexusCorpusProtocol.digest("device-folder:"+tree.length+":"+tree+connection)
        }
        fun read(record:List<String>):NexusDeviceFolderLink?{
            if(record.size!=5||record[0]!="device-folder:2")return null
            return runCatching{
                require(UUID.fromString(record[4]).toString()==record[4])
                NexusDeviceFolderLink(record[1],record[2],record[3])
            }.getOrNull()
        }
        fun resolve(access:Map<Uri,String>,grant:String):Map.Entry<Uri,String>{
            return checkNotNull(access.entries.singleOrNull{(tree,epoch)->
                tree.authority!=FgTeraboxDocumentsProvider.AUTHORITY&&DocumentsContract.isTreeUri(tree)&&
                    source(tree.toString(),epoch)==grant
            })
        }
        fun display(context:Context,root:Uri,id:String,signal:CancellationSignal):String?{
            signal.throwIfCanceled()
            val uri=DocumentsContract.buildDocumentUriUsingTree(root,id)
            val fields=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE)
            val result=checkNotNull(context.contentResolver.query(uri,fields,null,null,null,signal))
            return result.use{c->
                val identity=c.getColumnIndexOrThrow(fields[0])
                val mime=c.getColumnIndexOrThrow(fields[2])
                val label=c.getColumnIndex(fields[1])
                check(c.moveToFirst()&&c.getString(identity)==id&&c.getString(mime)==DocumentsContract.Document.MIME_TYPE_DIR)
                val display=if(label>=0)c.getString(label)else null
                check(!c.moveToNext()&&!c.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)&&
                    c.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank())
                display?.takeIf{it.isNotBlank()}
            }
        }
    }
}

/** Owner-selected Home links only. Do not enumerate providers, make a
 * hidden device folder index, or request any new permission on Home. */
internal object NexusDeviceHomePins{
    data class Pin(val link:NexusDeviceFolderLink,val source:String,val at:Long)
    private fun prefs(c:Context)=c.getSharedPreferences("nexus_home_device_folders",Context.MODE_PRIVATE)
    fun key(trail:NexusDeviceTrail)=NexusCorpusProtocol.digest(
        NexusDeviceFolderLink.source(trail.tree,trail.connection)+trail.ids.last())
    fun pinned(c:Context,trail:NexusDeviceTrail)=prefs(c).contains(key(trail))
    fun remove(c:Context,key:String){check(prefs(c).edit().remove(key).commit())}
    fun pin(c:Context,trail:NexusDeviceTrail,signal:CancellationSignal){
        val registry=NexusSourceRegistry(c)
        val grant=NexusDeviceFolderLink.source(trail.tree,trail.connection)
        val (tree,connection)=NexusDeviceFolderLink.resolve(registry.connections(),grant)
        val id=trail.ids.last()
        val title=checkNotNull(NexusDeviceFolderLink.display(c,tree,id,signal))
        // The connected root tile may use a friendly volume label. All
        // descendants must still have the observed provider display name.
        check(trail.ids.size>1&&title==trail.names.last()||
            trail.ids.size==1&&id==DocumentsContract.getTreeDocumentId(tree))
        val link=NexusDeviceFolderLink(grant,id,title)
        val raw=JSONObject().put("source",grant).put("id",id).put("title",title)
            .put("at",System.currentTimeMillis()).toString()
        check(NexusSourceRegistry.sameConnection(connection,registry.connections()[tree]))
        signal.throwIfCanceled()
        check(prefs(c).edit().putString(link.key,raw).commit())
    }
    fun read(c:Context):List<Pin>{
        val records=prefs(c).all
        if(records.isEmpty())return emptyList()
        val roots=NexusSourceRegistry(c).connections().entries.filter{(tree,_)->
            tree.authority!=FgTeraboxDocumentsProvider.AUTHORITY&&DocumentsContract.isTreeUri(tree)
        }.associate{(tree,epoch)->NexusDeviceFolderLink.source(tree.toString(),epoch) to tree}
        return records.mapNotNull{(key,raw)->
            val value=JSONObject(raw as String)
            val grant=value.getString("source")
            val root=roots[grant]?:return@mapNotNull null
            val link=NexusDeviceFolderLink(grant,value.getString("id"),value.getString("title"))
            check(key==link.key)
            val label=NexusDeviceRootLabel.of(root)
            val source=if(link.id==DocumentsContract.getTreeDocumentId(root))label.detail else label.title
            Pin(link,source,value.getLong("at"))
        }.sortedWith(compareByDescending<Pin>{it.at}.thenBy{it.link.key})
    }
}
