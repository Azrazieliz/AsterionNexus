package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** These are view constraints on observed metadata, never file effects. */
internal data class NexusFolderMetadataFilter(val name:String="",val minimum:Long?=null,val maximum:Long?=null){
    init{
        require(name.length<=256&&'\u0000' !in name)
        require(minimum==null||minimum>=0)
        require(maximum==null||maximum>=0)
        require(minimum==null||maximum==null||minimum<=maximum)
    }
    val active get()=name.isNotEmpty()||minimum!=null||maximum!=null
    fun accepts(name:String,size:Long,folder:Boolean)=name.contains(this.name,ignoreCase=true)&&
        (folder||((minimum==null||size>=minimum)&&(maximum==null||size>=0&&size<=maximum)))
}

@Composable internal fun NexusFolderMetadataFilterDialog(current:NexusFolderMetadataFilter,onClose:()->Unit,title:String="Filter folder",
                                                         onApply:(NexusFolderMetadataFilter)->Unit){
    var name by rememberSaveable{mutableStateOf(current.name)}
    var minimum by rememberSaveable{mutableStateOf(current.minimum?.toString().orEmpty())}
    var maximum by rememberSaveable{mutableStateOf(current.maximum?.toString().orEmpty())}
    val valid=(minimum.isBlank()||minimum.toLongOrNull()?.let{it>=0}==true)&&
        (maximum.isBlank()||maximum.toLongOrNull()?.let{it>=0}==true)&&
        (minimum.isBlank()||maximum.isBlank()||minimum.toLongOrNull()?.let{lo->maximum.toLongOrNull()?.let{lo<=it}}==true)
    AlertDialog(onDismissRequest=onClose,title={Text(title)},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(name,{name=it.take(256)},singleLine=true,label={Text("Filename contains")})
            OutlinedTextField(minimum,{minimum=it},singleLine=true,label={Text("Minimum bytes")},isError=!valid)
            OutlinedTextField(maximum,{maximum=it},singleLine=true,label={Text("Maximum bytes")},isError=!valid)
            if(!valid)Text("Enter nonnegative whole sizes with minimum no larger than maximum.",color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={TextButton(enabled=valid,onClick={
        onApply(NexusFolderMetadataFilter(name,minimum.toLongOrNull(),maximum.toLongOrNull()));onClose()
    }){Text("Apply")}},dismissButton={
        Row{
            TextButton(onClick={onApply(NexusFolderMetadataFilter());onClose()}){Text("Clear")}
            TextButton(onClick=onClose){Text("Cancel")}
        }
    })
}
