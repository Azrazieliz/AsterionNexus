package com.asterion.nexus

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The production contract supplies actual acquired identifiers. This
 * searchable view has no aliases, inferred phones or outside vocabulary. */
internal object NexusVoiceInventory{
    data class Phone(val language:String,val id:Int,val symbol:String)
    data class Snapshot(val capacity:Int,val samples:Int,val rate:Int,val phones:List<Phone>,val textBytes:Int)
    data class Page(val rows:List<Phone>,val total:Int)
    const val PAGE=24
    fun read(info:JSONObject,revision:String):Snapshot{
        require(info.getString("revision")==revision)
        val rows=info.getJSONArray("inventory")
        val seen=HashSet<Int>()
        val phones=List(rows.length()){i->
            val row=rows.getJSONObject(i)
            Phone(row.getString("language"),Math.toIntExact(NexusNativeTaskOptions.positiveInteger(row,"id")),
                row.getString("symbol")).also{phone->
                require(seen.add(phone.id)){
                    "This signed Voice inventory has ambiguous phone rows"
                }
            }
        }
        fun value(key:String)=Math.toIntExact(NexusNativeTaskOptions.positiveInteger(info,key))
        require(phones.isNotEmpty())
        return Snapshot(value("phoneCapacity"),value("maximumSamples"),value("sampleRate"),phones,value("textBytes"))
    }
    fun page(phones:List<Phone>,query:String,page:Int,check:()->Unit={}):Page{
        require(page>=0)
        val first=page.toLong()*PAGE
        var total=0
        val visible=ArrayList<Phone>(PAGE)
        val words=query.trim().split(Regex("\\s+")).filter{it.isNotEmpty()}
        for((index,phone) in phones.withIndex()){
            if(index%256==0)check()
            if(words.any{word->!phone.language.contains(word,ignoreCase=true)&&
                    !phone.symbol.contains(word,ignoreCase=true)&&phone.id.toString()!=word})continue
            if(total.toLong() in first until first+PAGE)visible.add(phone)
            total=Math.addExact(total,1)
        }
        return Page(visible,total)
    }
}

@Composable internal fun NexusVoiceInventoryPanel(inventory:NexusVoiceInventory.Snapshot?){
    if(inventory==null)return
    var show by remember(inventory){mutableStateOf(false)}
    var query by remember(inventory){mutableStateOf("")}
    var number by remember(inventory){mutableIntStateOf(0)}
    var page by remember(inventory,query,number){mutableStateOf<NexusVoiceInventory.Page?>(null)}
    Text("Up to ${inventory.capacity} phones and ${inventory.samples} frames per phrase at ${inventory.rate} Hz.")
    TextButton(onClick={show=!show}){
        Text(if(show)"Hide acquired phone inventory" else "View acquired phone inventory · "+inventory.phones.size)
    }
    if(!show)return
    LaunchedEffect(inventory,query,number){
        page=withContext(Dispatchers.Default){
            val context=currentCoroutineContext()
            NexusVoiceInventory.page(inventory.phones,query,number,context::ensureActive)
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        OutlinedTextField(query,{query=it.take(128);number=0},singleLine=true,modifier=Modifier.fillMaxWidth(),
            label={Text("Language, phone symbol or exact ID")})
        page?.let{selected->
            if(selected.rows.isEmpty())Text("No acquired phones match.")
            else for(phone in selected.rows)Text("${phone.language.ifBlank{"Default"}} · ID ${phone.id} · ${phone.symbol}",
                style=MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton(enabled=number>0,onClick={number--}){Text("Previous")}
                TextButton(enabled=(number.toLong()+1)*NexusVoiceInventory.PAGE<selected.total,onClick={number++}){Text("Next")}
                Text("${selected.total} matching phones",style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
