package com.asterion.nexus

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NexusRounderMigrationDialog(onClose:()->Unit){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val migration=remember{NexusRounderMigration(ctx)}
    var staged by remember{mutableStateOf<NexusRounderMigration.Staged?>(null)}
    var rows by remember{mutableStateOf<List<NexusRounderMigration.Bookmark>>(emptyList())}
    var receipts by remember{mutableStateOf<List<NexusRounderMigration.Receipt>>(emptyList())}
    var receipt by remember{mutableStateOf<NexusRounderMigration.Receipt?>(null)}
    var recent by remember{mutableStateOf<List<String>>(emptyList())}
    var revoke by remember{mutableStateOf(false)}
    var selected by remember{mutableStateOf<NexusRounderMigration.Bookmark?>(null)}
    var picking by remember{mutableStateOf(false)}
    var bind by remember{mutableStateOf<NexusBookChoice?>(null)}
    var linked by remember{mutableStateOf<NexusRegistry.Item?>(null)}
    var busy by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("Select a Rounder reader export. Filename-based records are retained but must be linked to the correct original.")}

    suspend fun refresh(){val snapshot=withContext(Dispatchers.IO){migration.list() to migration.receipts()};rows=snapshot.first;receipts=snapshot.second}
    LaunchedEffect(Unit){runCatching{refresh()}.onFailure{status="Existing migration records unavailable"}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri:Uri?->
        if(uri!=null){
            busy=true;staged=null
            scope.launch{
                try{
                    staged=withContext(Dispatchers.IO){migration.stage(uri)}
                    val p=staged!!
                    status="Export checked: "+p.records+" records, "+p.bookmarks+" bookmarks, "+p.recent+" recent items. Nothing applied."
                }catch(e:Exception){status="Export rejected: "+(e.message?:e.javaClass.simpleName).take(160)}
                finally{busy=false}
            }
        }
    }
    if(picking){
        val row=selected?:return
        NexusBookPicker("EPUB",row.name.substringAfterLast('/').substringBeforeLast('.'),
            onClose={picking=false;selected=null}, choose={bind=it;picking=false})
        return
    }
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("Rounder reader migration")},text={
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(status)
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            linked?.let{item->
                val activity=generateSequence(ctx){(it as? android.content.ContextWrapper)?.baseContext}
                    .take(16).filterIsInstance<android.app.Activity>().firstOrNull()
                if(activity!=null)TextButton(enabled=!busy,onClick={
                    NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(ctx,item),item.mime,item.displayName)
                }){Text("Read linked book")}
            }
            Row{
                    TextButton(enabled=!busy,onClick={picker.launch(arrayOf("application/json","text/plain","application/octet-stream"))}){Text("Select export")}
                    TextButton(enabled=!busy&&staged!=null,onClick={
                        val p=staged?:return@TextButton
                        busy=true;scope.launch{
                            try{withContext(Dispatchers.IO){migration.apply(p)};refresh();status="Export retained. Bind bookmarks to verified books.";staged=null}
                            catch(e:Exception){status="Import incomplete: "+(e.message?:e.javaClass.simpleName).take(120)}
                            finally{busy=false}
                        }
                    }){Text("Apply")}
                }
                LazyColumn(Modifier.weight(1f,fill=false)){
                    items(rows,key={it.exportSha+":"+it.key}){row->
                        TextButton(enabled=!busy&&row.boundSha==null,onClick={
                            selected=row;picking=true;linked=null
                        }){Text(row.name+" · chapter "+(row.chapter+1)+if(row.boundSha==null)" · unbound" else " · bound")}
                    }
                }
                if(receipts.isNotEmpty())Text("Imported snapshots",style=MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.heightIn(max=140.dp)){
                    items(receipts,key={it.sha}){r->TextButton(enabled=!busy,onClick={scope.launch{try{recent=withContext(Dispatchers.IO){migration.recentNames(r.sha)};receipt=r}catch(e:Exception){status="Snapshot unavailable"}}}){Text(r.sha.take(12)+" · "+r.records+" records")}}
                }
                Text("Appearance settings are retained in the private export; account permissions are not transferred.")
        }
    },confirmButton={TextButton(enabled=!busy,onClick=onClose){Text("Close")}})
    receipt?.let{r->
        AlertDialog(onDismissRequest={if(!busy){receipt=null;revoke=false}},title={Text(if(revoke)"Revoke unbound import?" else "Migration snapshot")},
            text={Column{Text(r.sha.take(16)+" · "+r.bookmarks+" bookmarks · "+r.recent+" recent items")
                if(revoke)Text("This removes the applied receipt, not the original export or any book.")
                else LazyColumn(Modifier.heightIn(max=220.dp)){items(recent){name->Text(name,Modifier.padding(vertical=3.dp))}}
            }},
            confirmButton={TextButton(enabled=!busy&&!r.bound,onClick={
                if(!revoke)revoke=true else{busy=true;scope.launch{
                    try{withContext(Dispatchers.IO){migration.rollback(r.sha)};refresh();receipt=null;revoke=false;status="Unbound snapshot revoked."}
                    catch(e:Exception){status="Revocation refused: "+(e.message?:e.javaClass.simpleName).take(100)}
                    finally{busy=false}
                }}
            }){Text(if(revoke)"Revoke" else "Revoke import")}},
            dismissButton={TextButton(enabled=!busy,onClick={receipt=null;revoke=false}){Text("Close")}})
    }
    val book=bind
    if(book!=null&&selected!=null){
        val row=selected!!
        AlertDialog(onDismissRequest={bind=null;picking=true},title={Text("Link this bookmark?")},
            text={LazyColumn(Modifier.heightIn(max=320.dp)){
                item{Text(row.name+" · chapter "+(row.chapter+1)+" → "+book.title)}
                item{Text((book.remote?.let{"TeraBox · "+it.path}?:"On device")+"\nSHA-256 "+book.sha)}
                item{Text("Existing Nexus bookmarks stay unchanged. No account access is imported.")}
            }},
            confirmButton={TextButton(onClick={
                bind=null;busy=true
                scope.launch{
                    try{
                        linked=withContext(Dispatchers.IO){migration.bind(row,book)}
                        status="Bookmark linked to the verified original."
                        runCatching{refresh()}.onFailure{status="Bookmark linked. Reopen this list to refresh it."}
                    }catch(e:Exception){status="Binding refused: "+(e.message?:e.javaClass.simpleName).take(150)}
                    finally{busy=false;selected=null}
                }
            }){Text("Bind")}},dismissButton={TextButton(onClick={bind=null;picking=true}){Text("Back")}})
    }
}
