package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** These are local actions, not a second destination dock. They're part
 * of the file list's measured layout and never cover a file or folder.
 * A private copy and a retained read-only folder are distinct choices. */
@Composable
internal fun NexusPhoneFileActions(
    addFile:()->Unit, connect:()->Unit, hasFiles:Boolean, select:()->Unit,
    editing:Boolean, filter:String, clear:(()->Unit)?, options:@Composable (()->Unit)->Unit
){
    var menu by remember{mutableStateOf(false)}
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=6.dp)){
        val stack=!editing&&maxWidth<48.dp+(if(hasFiles)254.dp else 188.dp)*LocalDensity.current.fontScale
        @Composable fun RowScope.Intake(label:String,action:()->Unit){
            TextButton(onClick=action,modifier=Modifier.weight(1f).heightIn(min=48.dp),
                contentPadding=PaddingValues(horizontal=3.dp,vertical=6.dp)){
                Text(label,textAlign=TextAlign.Center)
            }
        }
        @Composable fun RowScope.Controls(){
            if(editing||stack)Text(if(editing)"Search" else "On this phone",
                Modifier.weight(1f).padding(start=6.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
                color=NexusVisual.silver,style=MaterialTheme.typography.labelMedium)
            if(hasFiles)TextButton(onClick=select,modifier=Modifier.heightIn(min=48.dp)){Text("Select")}
            Box{
                NexusFloatingAction("Filter","Filter and sort registered files"){menu=true}
                NexusAnchoredMenu(expanded=menu,onDismissRequest={menu=false},title="Filter and sort registered files"){options{menu=false}}
            }
        }
        Column{
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                if(!editing){
                    Intake("Add local file",addFile)
                    Intake("Connect folder",connect)
                }
                if(!stack)Controls()
            }
            if(stack)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Controls()}
            if(!editing&&filter.isNotEmpty())Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(filter,Modifier.weight(1f).padding(horizontal=6.dp,vertical=3.dp),
                    style=MaterialTheme.typography.labelMedium,color=NexusVisual.silver,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(clear!=null)TextButton(onClick=clear,modifier=Modifier.heightIn(min=48.dp)){Text("Show all")}
            }
        }
    }
}
