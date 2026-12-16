package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.util.UUID

/** A shortcut can name a location, never grant access to it. A renewed
 * permission, even to the same tree URI, is not the checked connection. */
internal data class NexusDeviceFolderLink(val grant:String,val id:String,val name:String){
    init{
        require(grant.length==64&&grant.all{it in '0'..'9'||it in 'a'..'f'})
        require(id.isNotBlank()&&name.isNotBlank())
    }

    // The nonce distinguishes two deliberate opens of the same location.
    // The private navigation cache needs neither the root URI nor its epoch.
    fun record()=listOf("device-folder:2",grant,id,name,UUID.randomUUID().toString())
    fun matches(identity:String,display:String?)=id==identity&&name==display

    companion object{
        fun source(tree:String,connection:String):String{
            require(tree.isNotBlank()&&connection.isNotBlank()&&NexusSourceRegistry.sameConnection(connection,connection))
            return NexusFederationPolicy.folderKey(tree,connection)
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
                val count=c.extras.getInt(android.content.ContentResolver.EXTRA_TOTAL_COUNT,-1)
                check((count==-1||count==1)&&!c.moveToNext()&&!c.extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)&&
                    c.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank())
                display?.takeIf{it.isNotBlank()}
            }
        }
    }
}
