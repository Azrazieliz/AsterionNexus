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
    data class Event(val label:String,val source:String,val start:Long,val end:Long)
    data class Phone(val language:String,val id:Int,val symbol:String,val event:Event?=null)
    data class Snapshot(val capacity:Int,val samples:Int,val rate:Int,val phones:List<Phone>,val textBytes:Int,val nativePlanner:Boolean=false,val automaticSinging:Boolean=false,val deliveryControl:Boolean=false)
    data class Page(val rows:List<Phone>,val total:Int)
    const val PAGE=24
    fun read(info:JSONObject,revision:String):Snapshot{
        require(info.getString("revision")==revision)
        val rows=info.getJSONArray("inventory")
        val seen=HashSet<Int>()
        val events=info.optJSONArray("vocalEvents")
        val mapped=(0 until (events?.length()?:0)).associate{i->
            val row=checkNotNull(events).getJSONObject(i)
            val id=Math.toIntExact(NexusNativeTaskOptions.positiveInteger(row,"phoneId"))
            require(NexusCorpusProtocol.sha.matches(row.getString("recordingSha256"))&&
                NexusCorpusProtocol.sha.matches(row.getString("performanceEvidence"))&&
                NexusCorpusProtocol.sha.matches(row.getString("waveformEvidence"))&&!row.getBoolean("qualityVerified"))
            val event=Event(row.getString("label"),row.getString("recordingSha256"),row.getLong("startSample"),row.getLong("endSample"))
            require(event.label.isNotBlank()&&event.start>=0&&event.end>event.start)
            id to (row to event)
        }
        require(mapped.size==(events?.length()?:0))
        val phones=List(rows.length()){i->
            val row=rows.getJSONObject(i)
            val id=Math.toIntExact(NexusNativeTaskOptions.positiveInteger(row,"id"))
            val language=row.getString("language");val symbol=row.getString("symbol")
            val event=mapped[id]?.let{(record,observed)->
                require(record.getString("language")==language&&record.getString("symbol")==symbol&&
                    observed.end<=info.getLong("maximumSamples"))
                observed
            }
            Phone(language,id,symbol,event).also{phone->
                require(seen.add(phone.id)){
                    "This signed Voice inventory has ambiguous phone rows"
                }
            }
        }
        fun value(key:String)=Math.toIntExact(NexusNativeTaskOptions.positiveInteger(info,key))
        require(phones.isNotEmpty()&&mapped.keys.all{it in seen})
        return Snapshot(value("phoneCapacity"),value("maximumSamples"),value("sampleRate"),phones,value("textBytes"),info.optBoolean("nativePlanner",false),info.optString("automaticSingingPolicy")==NexusOriginalSingingPlan.POLICY,info.optString("deliveryControlPolicy")==NexusVoiceDelivery.POLICY)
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
                    !phone.symbol.contains(word,ignoreCase=true)&&phone.event?.label?.contains(word,ignoreCase=true)!=true&&phone.id.toString()!=word})continue
            if(total.toLong() in first until first+PAGE)visible.add(phone)
            total=Math.addExact(total,1)
        }
        return Page(visible,total)
    }
}

@Composable internal fun NexusVoiceInventoryPanel(inventory:NexusVoiceInventory.Snapshot?,editable:Boolean,
                                                   reviewed:Boolean,insert:(String)->Unit){
    if(inventory==null)return
    var show by remember(inventory){mutableStateOf(false)}
    var query by remember(inventory){mutableStateOf("")}
    var number by remember(inventory){mutableIntStateOf(0)}
    var composing by remember(inventory){mutableStateOf(false)}
    var words by remember(inventory){mutableStateOf("")}
    var singing by remember(inventory){mutableStateOf(false)}
    var pitch by remember(inventory){mutableStateOf("")}
    var length by remember(inventory){mutableStateOf("")}
    var chosen by remember(inventory){mutableStateOf(emptyList<NexusVoiceScore.Pick>())}
    var problem by remember(inventory){mutableStateOf("")}
    var page by remember(inventory,query,number){mutableStateOf<NexusVoiceInventory.Page?>(null)}
    Text("Up to ${inventory.capacity} phones and ${inventory.samples} frames per phrase at ${inventory.rate} Hz.")
    TextButton(onClick={show=!show}){
        Text(if(show)"Hide pronunciation editor" else "Build a spoken or sung phrase · ${inventory.phones.size} phones")
    }
    if(!show)return
    LaunchedEffect(inventory,query,number){
        page=withContext(Dispatchers.Default){
            val context=currentCoroutineContext()
            NexusVoiceInventory.page(inventory.phones,query,number,context::ensureActive)
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        TextButton(enabled=editable,onClick={composing=!composing}){
            Text(if(composing)"Browse only" else "Choose sounds for a new phrase")
        }
        if(composing){
            Text("Enter the words and tap each sound in order. This adds an editable line, not a recording.")
            OutlinedTextField(words,{words=it;problem=""},singleLine=true,enabled=editable,modifier=Modifier.fillMaxWidth(),
                label={Text("Words for this phrase")})
            Row{
                Checkbox(singing,{singing=it;problem=""},enabled=editable&&chosen.isEmpty())
                Text("Sing · set the next pitch and length before tapping a sound")
            }
            if(singing)Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                OutlinedTextField(pitch,{pitch=it;problem=""},Modifier.weight(1f),singleLine=true,enabled=editable,label={Text("Pitch in Hz")})
                OutlinedTextField(length,{length=it;problem=""},Modifier.weight(1f),singleLine=true,enabled=editable,label={Text("Length in ms")})
            }
            if(chosen.isNotEmpty()){
                Text(chosen.first().phone.language+" · "+chosen.joinToString("  "){
                    it.phone.symbol+if(it.hz==null)"" else " (${it.hz} Hz, ${it.milliseconds} ms)"
                })
                Row{
                    TextButton(enabled=editable,onClick={chosen=chosen.dropLast(1);problem=""}){Text("Undo sound")}
                    TextButton(enabled=editable,onClick={chosen=emptyList();problem=""}){Text("Start over")}
                }
                Button(enabled=editable,onClick={
                    try{
                        insert(NexusVoiceScore.line(inventory,words,chosen,reviewed))
                        chosen=emptyList();words="";pitch="";length="";problem="";show=false
                    }catch(e:IllegalArgumentException){problem=e.message?:"Check the selected sounds."}
                }){Text("Insert into draft")}
            }
            if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(query,{query=it.take(128);number=0},singleLine=true,modifier=Modifier.fillMaxWidth(),
            label={Text("Language, phone symbol or exact ID")})
        page?.let{selected->
            if(selected.rows.isEmpty())Text("No acquired phones match.")
            else for(phone in selected.rows){
                val label="${phone.language.ifBlank{"Default"}} · ${phone.symbol} · ID ${phone.id}"
                if(!composing)Text(label,style=MaterialTheme.typography.bodyMedium)
                else TextButton(enabled=editable&&chosen.size<inventory.capacity&&
                    (chosen.isEmpty()||chosen.first().phone.language==phone.language),onClick={
                    try{
                        val hz=if(singing)requireNotNull(pitch.trim().toDoubleOrNull()){"Enter the next pitch in Hz."}else null
                        val ms=if(singing)requireNotNull(length.trim().toIntOrNull()){"Enter a whole number of milliseconds."}else null
                        val updated=chosen+NexusVoiceScore.Pick(phone,hz,ms)
                        NexusVoiceScore.line(inventory,words,updated,false)
                        chosen=updated;problem=""
                    }catch(e:IllegalArgumentException){problem=e.message?:"Check the words and next sound."}
                }){Text("Add · $label")}
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton(enabled=number>0,onClick={number--}){Text("Previous")}
                TextButton(enabled=(number.toLong()+1)*NexusVoiceInventory.PAGE<selected.total,onClick={number++}){Text("Next")}
                Text("${selected.total} matching phones",style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
