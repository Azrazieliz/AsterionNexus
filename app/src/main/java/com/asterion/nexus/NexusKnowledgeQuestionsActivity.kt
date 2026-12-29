package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch

/** A short question-and-answer history for one immutable Knowledge edition.
 * No signing, research, training or generation operation is exposed here. */
class NexusKnowledgeQuestionsActivity:ComponentActivity(){
    companion object{
        private const val CURRENT_K07="nexus.current-k07-browser"
        internal fun intent(c:Context,pin:NexusPrivateReviewSource.Binding)=Intent(c,NexusKnowledgeQuestionsActivity::class.java)
            .setData(NexusPrivateReviewSource.uri(c,pin))
        internal fun catalogHome(c:Context)=Intent(c,NexusKnowledgeQuestionsActivity::class.java).putExtra(CURRENT_K07,true)
    }
    private var running:CancellationSignal?=null
    private data class Turn(val text:String,val answer:NexusKnowledgeQuestions.Answer?=null,val error:String="",
                            val pages:List<NexusKnowledgeQuestionSearch.Cursor?> = listOf(null))
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        if(intent.getBooleanExtra(CURRENT_K07,false)&&intent.data==null){
            setContent{NexusSkin{Catalogs()}};return
        }
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
            ?.takeIf{it.kind in setOf("knowledge","first")&&it.profile.matches(Regex("K0[1-7]"))}
            ?:run{finish();return}
        setContent{NexusSkin{Questions(pin)}}
    }
    override fun onDestroy(){running?.cancel();super.onDestroy()}
    @Composable private fun Catalogs(){
        var rows by remember{mutableStateOf<List<org.json.JSONObject>>(emptyList())}
        var selected by remember{mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
        var busy by remember{mutableStateOf(true)}
        var error by remember{mutableStateOf("")}
        var refresh by remember{mutableIntStateOf(0)}
        LaunchedEffect(refresh){
            val signal=CancellationSignal();running=signal;busy=true;error=""
            try{
                rows=runInterruptible(Dispatchers.IO){NexusK07Transfer.catalogs(applicationContext,signal)}
                selected=NexusKnowledgeQuestions.preferredCatalog(rows)?.let(NexusFirstFiles::binding)
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){error=e.message?:"The retained Identification index could not be opened."}
            finally{if(running===signal)running=null;busy=false}
        }
        selected?.let{Questions(it);return}
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={running?.cancel();finish()}){Text("Back")}
            Text("Identification index",style=MaterialTheme.typography.headlineSmall)
            Text("Browse the retained signed characters, series and tags. Reading never changes the index.")
            when{
                busy->LinearProgressIndicator(Modifier.fillMaxWidth())
                error.isNotBlank()->{Text(error,color=MaterialTheme.colorScheme.error);TextButton(onClick={refresh++}){Text("Retry")}}
                rows.isEmpty()->Text("No saved Identification index is available.")
                else->for(row in rows)TextButton(onClick={selected=NexusFirstFiles.binding(row)}){
                    Text((if(row.optBoolean("workingK07"))"Active index" else "Saved read-only reference")+
                        " · "+row.getString("revision").take(12))
                }
            }
            if(!busy)TextButton(onClick={startActivity(Intent(this@NexusKnowledgeQuestionsActivity,NexusNativeMigrationActivity::class.java))}){
                Text("Identification setup and tag maintenance")
            }
        }
    }
    @Composable private fun Questions(pin:NexusPrivateReviewSource.Binding){
        var input by rememberSaveable{mutableStateOf("")}
        val turns=remember{mutableStateListOf<Turn>()}
        var busy by remember{mutableStateOf(false)}
        var linkMessage by remember{mutableStateOf("")}
        var openingLink by remember{mutableStateOf(false)}
        val scope=rememberCoroutineScope()
        fun openCharacter(character:NexusKnowledgeQuestions.CatalogCharacter){
            val link=character.link
            if(link==null){
                val series=character.series?:return
                startActivity(NexusKnowledgeCreationActivity.catalogCharacter(this@NexusKnowledgeQuestionsActivity,
                    character.name,series,character.id))
                return
            }
            if(openingLink)return
            openingLink=true;linkMessage=""
            val signal=CancellationSignal()
            scope.launch{
                try{
                    val row=runInterruptible(Dispatchers.IO){NexusKnowledgeFiles.resolveAssociatedCharacter(applicationContext,link,signal)}
                    if(row==null)linkMessage="This exact linked Character revision is not retained."
                    else startActivity(NexusKnowledgeFiles.opening(this@NexusKnowledgeQuestionsActivity,row))
                }catch(cancel:CancellationException){signal.cancel();throw cancel}
                catch(_:Exception){linkMessage="The exact associated Character could not be opened."}
                finally{openingLink=false}
            }
        }
        val list=rememberLazyListState()
        fun fetch(index:Int,anchors:List<NexusKnowledgeQuestionSearch.Cursor?>){
            if(busy)return
            val previous=turns[index];val question=previous.text
            busy=true
            val signal=CancellationSignal();running=signal
            scope.launch{
                try{
                    val answer=runInterruptible(Dispatchers.IO){
                        NexusKnowledgeQuestions.ask(applicationContext,pin,question,signal,anchors.last())
                    }
                    signal.throwIfCanceled();turns[index]=Turn(question,answer,pages=anchors)
                }catch(cancel:CancellationException){signal.cancel();throw cancel}
                catch(_:LinkageError){turns[index]=previous.copy(error="The matching native runtime is not installed.")}
                catch(_:Exception){turns[index]=previous.copy(error=if(signal.isCanceled)"Search stopped." else "This exact Knowledge revision could not be queried. Reopen it and try again.")}
                finally{if(running===signal)running=null;busy=false}
            }
        }
        fun ask(){
            val question=input.trim()
            if(question.isEmpty()||busy)return
            input=""
            val index=turns.size;turns.add(Turn(question))
            fetch(index,listOf(null))
        }
        LaunchedEffect(turns.size){if(turns.isNotEmpty())list.animateScrollToItem(turns.size-1)}
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()){
            Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={running?.cancel();finish()}){Text("Back")}
                Column(Modifier.weight(1f)){
                    Text("Ask "+NexusInitialBaselines.profiles.getValue(pin.profile),style=MaterialTheme.typography.titleLarge)
                    Text("This file only · "+pin.revision.take(12),style=MaterialTheme.typography.bodySmall)
                }
            }
            if(turns.isEmpty()){
                Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp),verticalArrangement=Arrangement.Center){
                    Text("What do you want to know?",style=MaterialTheme.typography.headlineSmall)
                    Text("Ask about the contents of this Knowledge file. Answers come from its stored facts and relationships.",Modifier.padding(top=10.dp))
                    val examples=when(pin.profile){
                        "K01"->listOf("What is the character's species?","What abilities are recorded?")
                        "K02"->listOf("What are the procedure steps?","What parameters are used?")
                        "K03"->listOf("What are the spatial relationships?","How is the lighting described?")
                        "K04"->listOf("What are the contour rules?","What materials are recorded?")
                        "K05"->listOf("What vocal techniques are recorded?","What are the performance characteristics?")
                        "K06"->listOf("What is the motion duration?","What phases are recorded?")
                        else->listOf("How many characters?","Find a character or series by name")
                    }
                    for(example in examples)TextButton(onClick={input=example}){Text(example)}
                }
            }else LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=list,contentPadding=PaddingValues(16.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)){
                itemsIndexed(turns){i,turn->
                    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Surface(color=MaterialTheme.colorScheme.primaryContainer,shape=MaterialTheme.shapes.medium,
                            modifier=Modifier.align(Alignment.End)){
                            SelectionContainer{Text(turn.text,Modifier.padding(12.dp))}
                        }
                        val answer=turn.answer
                        if(answer!=null){
                            Text(answer.heading,style=MaterialTheme.typography.titleMedium)
                            if(answer.note.isNotBlank())Text(answer.note,style=MaterialTheme.typography.bodySmall)
                            for(fact in answer.facts){
                                var source by remember(fact.source,fact.path){mutableStateOf(false)}
                                Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                                    Text(fact.label,style=MaterialTheme.typography.labelLarge)
                                    SelectionContainer{Text(fact.value,style=MaterialTheme.typography.bodyLarge)}
                                    TextButton(onClick={source=!source},contentPadding=PaddingValues(0.dp)){Text(if(source)"Hide source" else "Source")}
                                    if(source)SelectionContainer{Text(fact.source+"\n"+fact.path,style=MaterialTheme.typography.bodySmall)}
                                }
                            }
                            for(character in answer.characters)TextButton(enabled=!openingLink,onClick={openCharacter(character)}){
                                Text(if(character.link!=null)"Open "+character.name+" · Character Knowledge"
                                    else "Create "+character.name+" · "+character.series.orEmpty())
                            }
                            if(linkMessage.isNotBlank())Text(linkMessage,color=MaterialTheme.colorScheme.error)
                            if(answer.next!=null||turn.pages.size>1)Row(verticalAlignment=Alignment.CenterVertically){
                                TextButton(enabled=!busy&&turn.pages.size>1,onClick={fetch(i,turn.pages.dropLast(1))}){Text("Previous answers")}
                                TextButton(enabled=!busy&&answer.next!=null,onClick={answer.next?.let{fetch(i,turn.pages+it)}}){Text("More answers")}
                            }
                            if(answer.matched>answer.facts.size||answer.shownBefore>0)Text("Showing a ranked page of "+answer.facts.size+" returned fields · "+answer.matched+" matched in this scan.",style=MaterialTheme.typography.bodySmall)
                            if(turn.error.isNotBlank())Text(turn.error,color=MaterialTheme.colorScheme.error)
                            if(!answer.complete)Text("The search was incomplete within the native read budget. A narrower question may help.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                        }else if(turn.error.isNotBlank())Text(turn.error,color=MaterialTheme.colorScheme.error)
                        else if(i==turns.lastIndex&&busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(input,{input=it},modifier=Modifier.weight(1f),placeholder={Text("Ask a question")},
                    maxLines=3,keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),keyboardActions=KeyboardActions(onSend={ask()}))
                if(busy)TextButton(onClick={running?.cancel()}){Text("Stop")}
                else Button(enabled=input.isNotBlank(),onClick={ask()}){Text("Ask")}
            }
        }
    }
}
