package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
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
    private val foldedName=NexusDeviceSpan.fold(name)
    fun accepts(name:String,size:Long,folder:Boolean)=(foldedName.isEmpty()||NexusDeviceSpan.fold(name).contains(foldedName))&&
        (folder||((minimum==null||size>=minimum)&&(maximum==null||size>=0&&size<=maximum)))
}

@Composable internal fun NexusFolderMetadataFilterDialog(current:NexusFolderMetadataFilter,onClose:()->Unit,title:String="Filter folder",
                                                         onApply:(NexusFolderMetadataFilter)->Unit){
    var active by remember{mutableStateOf(true)}
    DisposableEffect(Unit){onDispose{active=false}}
    fun finish(value:NexusFolderMetadataFilter?=null){
        // Claim Apply, Clear or Cancel before changing the view. A queued
        // callback from a dismissed folder editor cannot affect a new one.
        if(!active)return
        active=false
        if(value!=null)onApply(value)
        onClose()
    }
    var name by rememberSaveable{mutableStateOf(current.name)}
    var minimum by rememberSaveable{mutableStateOf(current.minimum?.toString().orEmpty())}
    var maximum by rememberSaveable{mutableStateOf(current.maximum?.toString().orEmpty())}
    // Reject invalid pastes without truncating the requested filename,
    // splitting a surrogate pair or saving a document in a byte field.
    var invalidName by rememberSaveable{mutableStateOf(false)}
    var invalidMin by rememberSaveable{mutableStateOf(false)}
    var invalidMax by rememberSaveable{mutableStateOf(false)}
    val sizesValid=!invalidMin&&!invalidMax&&(minimum.isBlank()||minimum.toLongOrNull()?.let{it>=0}==true)&&
        (maximum.isBlank()||maximum.toLongOrNull()?.let{it>=0}==true)&&
        (minimum.isBlank()||maximum.isBlank()||minimum.toLongOrNull()?.let{lo->maximum.toLongOrNull()?.let{lo<=it}}==true)
    val valid=!invalidName&&sizesValid
    val numbers=KeyboardOptions(keyboardType=KeyboardType.Number)
    AlertDialog(onDismissRequest={finish()},title={Text(title)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(name,{
                invalidName=it.length>256||!NexusNavigationFrame.validQuery(it)
                if(!invalidName)name=it
            },singleLine=true,label={Text("Filename contains")},isError=invalidName)
            if(invalidName)Text("Use a shorter, plain-text filename fragment. Nothing was truncated.",
                color=MaterialTheme.colorScheme.error)
            OutlinedTextField(minimum,{
                invalidMin=it.length>19||!NexusNavigationFrame.validQuery(it)
                if(!invalidMin)minimum=it
            },singleLine=true,label={Text("Minimum bytes")},isError=!sizesValid,keyboardOptions=numbers)
            OutlinedTextField(maximum,{
                invalidMax=it.length>19||!NexusNavigationFrame.validQuery(it)
                if(!invalidMax)maximum=it
            },singleLine=true,label={Text("Maximum bytes")},isError=!sizesValid,keyboardOptions=numbers)
            if(!sizesValid)Text("Enter nonnegative whole sizes with minimum no larger than maximum.",color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={TextButton(enabled=active&&valid,onClick={
        finish(NexusFolderMetadataFilter(name,minimum.toLongOrNull(),maximum.toLongOrNull()))
    }){Text("Apply")}},dismissButton={
        Row{
            TextButton(enabled=active,onClick={finish(NexusFolderMetadataFilter())}){Text("Clear")}
            TextButton(enabled=active,onClick={finish()}){Text("Cancel")}
        }
    })
}
