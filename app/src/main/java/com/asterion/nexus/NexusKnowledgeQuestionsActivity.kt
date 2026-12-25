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
        internal fun intent(c:Context,pin:NexusPrivateReviewSource.Binding)=Intent(c,NexusKnowledgeQuestionsActivity::class.java)
            .setData(NexusPrivateReviewSource.uri(c,pin))

    }
    private var running:CancellationSignal?=null
    private data class Turn(val text:String,val answer:NexusKnowledgeQuestions.Answer?=null,val error:String="")
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
            ?.takeIf{it.kind in setOf("knowledge","first")&&it.profile.matches(Regex("K0[1-7]"))}
            ?:run{finish();return}
        setContent{NexusSkin{Questions(pin)}}
    }
    override fun onDestroy(){running?.cancel();super.onDestroy()}
    @Composable private fun Questions(pin:NexusPrivateReviewSource.Binding){
        var input by rememberSaveable{mutableStateOf("")}
        val turns=remember{mutableStateListOf<Turn>()}
        var busy by remember{mutableStateOf(false)}
        val scope=rememberCoroutineScope()
        val list=rememberLazyListState()
        fun ask(){
            val question=input.trim()
            if(question.isEmpty()||busy)return
            input="";busy=true
            val index=turns.size;turns.add(Turn(question))
            val signal=CancellationSignal();running=signal
            scope.launch{
                try{
                    val answer=runInterruptible(Dispatchers.IO){NexusKnowledgeQuestions.ask(applicationContext,pin,question,signal)}
                    signal.throwIfCanceled();turns[index]=Turn(question,answer)
                }catch(cancel:CancellationException){signal.cancel();throw cancel}
                catch(_:LinkageError){turns[index]=Turn(question,error="The matching native runtime is not installed.")}
                catch(_:Exception){turns[index]=Turn(question,error=if(signal.isCanceled)"Search stopped." else "This exact Knowledge revision could not be queried. Reopen it and try again.")}
                finally{if(running===signal)running=null;busy=false}
            }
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
                            if(answer.matched>answer.facts.size)Text("Showing "+answer.facts.size+" most relevant of "+answer.matched+" matching fields.",style=MaterialTheme.typography.bodySmall)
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
