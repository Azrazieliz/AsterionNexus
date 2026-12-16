package com.asterion.nexus

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

/** Unsubmitted owner observations only. Never feed these to the sealed
 * evaluator editor or infer any answer from a generated proposal. */
internal data class NexusCreatorCaseDraft(
    val brief:String="",
    val kind:String="",
    val checks:List<Check> = listOf(Check())
){
    data class Check(
        val field:List<String> = listOf(""),
        val operator:String="",
        val value:String="",
        val other:List<String> = listOf(""),
        val operand:List<String> = listOf("")
    ){
        fun answers():Map<String,String> {
            fun path(parts:List<String>):String {
                require(parts.isNotEmpty() && parts.all{it.isNotBlank() && '/' !in it && '=' !in it &&
                    it.none { ch->ch.isISOControl() }}){"Use one name per level. Add a level for nested fields."}
                return parts.joinToString("/") { it.trim() }
            }
            return buildMap {
                put("operator",operator)
                put("path",path(field))
                if(operator=="literal")put("value",value)
                else {
                    put("other",path(other))
                    if(operator in setOf("sum","product","ratio"))put("operand",path(operand))
                }
            }
        }
    }

    fun lower(purpose:String):NexusCreatorAdvance.Case {
        require(brief.isNotBlank() && brief.none{it.isISOControl()}){"Enter a single Creator request."}
        require(kind in NexusCreatorReview.kinds){"Choose a Knowledge type."}
        require(checks.isNotEmpty() && checks.all{it.operator.isNotBlank()}){"Choose the expected result for each check."}
        return NexusReviewQuestionnaire("E09",false).creatorDevelopment(purpose,brief,kind,checks.map{it.answers()})
    }
}

private val operations=mapOf("literal" to "Has this value","same" to "Matches another field",
    "different" to "Differs from another field","less" to "Is less than another field",
    "sum" to "Is the sum of two fields","product" to "Is the product of two fields",
    "ratio" to "Is one field divided by another")

@Composable
private fun CreatorChoice(title:String,value:String,options:List<String>,enabled:Boolean,
                          label:(String)->String,select:(String)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled=enabled,modifier=Modifier.fillMaxWidth(),onClick={expanded=true}){
            Text(if(value in options)label(value) else title)
        }
        DropdownMenu(expanded=expanded && enabled,onDismissRequest={expanded=false}){
            for(item in options)DropdownMenuItem(text={Text(label(item))},onClick={expanded=false;select(item)})
        }
    }
}

@Composable
internal fun NexusCreatorKind(value:String,enabled:Boolean,select:(String)->Unit) {
    val labels=NexusAstraExecutables.knowledge
    CreatorChoice("Choose Knowledge type",value,NexusCreatorReview.kinds,enabled,
        {if(it=="K06")"Digital motion" else labels.getValue(it)},select)
}

@Composable
private fun CreatorField(title:String,parts:List<String>,enabled:Boolean,edit:(List<String>)->Unit) {
    parts.forEachIndexed{i,name->
        OutlinedTextField(name,{next->edit(parts.toMutableList().apply{set(i,next)})},
            enabled=enabled,singleLine=true,modifier=Modifier.fillMaxWidth(),
            label={Text(if(i==0)title else "Inside "+parts[i-1].ifBlank{"previous field"})})
    }
    Row {
        TextButton(enabled=enabled && parts.last().isNotBlank(),onClick={edit(parts+"")}){Text("Add a level")}
        if(parts.size>1)TextButton(enabled=enabled,onClick={edit(parts.dropLast(1))}){Text("Remove level")}
    }
}

@Composable
internal fun NexusCreatorDevelopmentEditor(draft:NexusCreatorCaseDraft,enabled:Boolean,
                                          edit:(NexusCreatorCaseDraft)->Unit) {
    val form=remember{NexusReviewQuestionnaire("E09",false)}
    OutlinedTextField(draft.brief,{edit(draft.copy(brief=it))},enabled=enabled,
        singleLine=true,label={Text("Creator request")},modifier=Modifier.fillMaxWidth())
    NexusCreatorKind(draft.kind,enabled){edit(draft.copy(kind=it))}
    draft.checks.forEachIndexed{i,check->
        fun change(next:NexusCreatorCaseDraft.Check) {
            edit(draft.copy(checks=draft.checks.toMutableList().apply{set(i,next)}))
        }
        val fields=form.fields(form.variants.single(),mapOf("operator" to check.operator))
        if(draft.checks.size>1)Text("Check "+(i+1),style=MaterialTheme.typography.titleSmall)
        CreatorField("Field to check",check.field,enabled){change(check.copy(field=it))}
        CreatorChoice("Choose the expected result",check.operator,fields.single{it.key=="operator"}.options,
            enabled,{operations.getValue(it)}){op->change(check.copy(operator=op))}
        for(field in fields)when(field.key){
            "value"->OutlinedTextField(check.value,{change(check.copy(value=it))},enabled=enabled,
                singleLine=true,label={Text("Expected value")},modifier=Modifier.fillMaxWidth())
            "other"->CreatorField(if(fields.any{it.key=="operand"})"First field" else "Other field",
                check.other,enabled){change(check.copy(other=it))}
            "operand"->CreatorField("Second field",check.operand,enabled){change(check.copy(operand=it))}
        }
        if(draft.checks.size>1)TextButton(enabled=enabled,onClick={
            edit(draft.copy(checks=draft.checks.toMutableList().apply{removeAt(i)}))
        }){Text("Remove this check")}
    }
    TextButton(enabled=enabled,onClick={
        edit(draft.copy(checks=draft.checks+NexusCreatorCaseDraft.Check()))
    }){Text("Add another check")}
}

/** Edits invalidate only the edited slot. Stopping destroys the review
 * and these drafts; a temporary permissions refresh does not change them. */
internal class NexusCreatorFollowUpDraft {
    private val purposes=listOf("novel","novel","difficult","difficult")
    var drafts by mutableStateOf(List(purposes.size){NexusCreatorCaseDraft()})
        private set
    var index by mutableIntStateOf(0)
        private set
    private var checked by mutableStateOf(List<NexusCreatorAdvance.Case?>(purposes.size){null})
    var problem by mutableStateOf("")
        private set
    fun label(i:Int)=(if(purposes[i]=="novel")"Unfamiliar" else "Difficult")+" "+(i%2+1)
    fun select(i:Int){ require(i in drafts.indices); index=i;problem="" }
    fun revise(conflict:NexusCreatorAdvance.CaseConflict) {
        select(conflict.slot)
        edit(drafts[index])
        problem=checkNotNull(conflict.message)
    }
    fun edit(draft:NexusCreatorCaseDraft){
        if(index !in drafts.indices)return
        checked=checked.toMutableList().apply{set(index,null)}
        drafts=drafts.toMutableList().apply{set(index,draft)}
        problem=""
    }
    fun next(){
        if(index !in drafts.indices)return
        val entry=try { drafts[index].lower(purposes[index]) }catch(e:IllegalArgumentException){
            problem=e.message?:"Check every field before continuing."
            return
        }
        val prior=checked.indices.firstOrNull{i->i!=index &&
            checked[i]?.let{NexusCreatorAdvance.repeated(it.brief,entry.brief)}==true}
        if(prior!=null){problem="Choose a different request from "+label(prior)+".";return}
        checked=checked.toMutableList().apply{set(index,entry)}
        problem=""
        index=checked.indices.firstOrNull{it>index && checked[it]==null}
            ?:checked.indices.firstOrNull{checked[it]==null}?:checked.size
    }
    fun cases():List<NexusCreatorAdvance.Case>? =
        if(index==checked.size)checked.map{checkNotNull(it)} else null
}

@Composable
internal fun NexusCreatorFollowUpEditor(state:NexusCreatorFollowUpDraft,
                                       approve:(List<NexusCreatorAdvance.Case>)->Unit) {
    val i=state.index
    if(i in state.drafts.indices){
        Text(state.label(i)+" · "+(i+1)+" of "+state.drafts.size,style=MaterialTheme.typography.titleSmall)
        NexusCreatorDevelopmentEditor(state.drafts[i],true,state::edit)
        if(state.problem.isNotBlank())Text(state.problem,color=MaterialTheme.colorScheme.error)
        Row {
            if(i>0)TextButton(onClick={state.select(i-1)}){Text("Previous")}
            Button(onClick=state::next){Text("Check and continue")}
        }
    }else{
        for((slot,entry) in state.drafts.withIndex()){
            Text(state.label(slot)+" · "+NexusAstraExecutables.knowledge.getValue(entry.kind))
            Text(entry.brief)
            for(check in entry.checks){
                val target=check.field.joinToString(" › ")
                val observed=when(check.operator){
                    "literal"->check.value.trim()
                    "sum","product","ratio"->check.other.joinToString(" › ")+" then "+check.operand.joinToString(" › ")
                    else->check.other.joinToString(" › ")
                }
                Text(target+" · "+operations.getValue(check.operator)+" · "+observed,
                    style=MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick={state.select(slot)}){Text("Edit "+state.label(slot))}
        }
        Text("One private 16-step job, four steps per charging window, under this sheet and campaign limit. No experimental settings carry over. Activation still requires verified gains and independent qualification. End the campaign to withdraw.")
        Button(onClick={state.cases()?.let(approve)}){Text("Approve one conditional follow-up")}
    }
}
