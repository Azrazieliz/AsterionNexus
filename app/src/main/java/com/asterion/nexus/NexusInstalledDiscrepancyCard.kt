package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** Render actual independently captured typed discrepancies. No source
 * value is selected as canonical and no missing cell is normalized. */
@Composable internal fun NexusInstalledDiscrepancyCard(row:JSONObject){
    val identity=row.getJSONArray("identity")
    val names=(0 until identity.length()).map{identity.getString(it)}.joinToString(" · ")
    val label=NexusNativeReviewPresentation::label
    Text(label(row.getString("domain"))+" · "+names,style=MaterialTheme.typography.titleSmall)
    Text(label(row.getString("status")),color=MaterialTheme.colorScheme.onSurfaceVariant)
    val left=row.getJSONArray("fusion");val right=row.getJSONArray("importedKnowledge")
    val differing=row.optJSONArray("differingFields")?:JSONArray()
    val unresolved=row.optJSONArray("unresolvedFields")?:JSONArray()
    fun cell(record:JSONObject?,role:String):String{
        val field=record?.optJSONObject("fields")?.optJSONObject(role)?.optJSONObject("cell")?:return "Not established"
        val type=field.optString("type")
        return when{
            field.optBoolean("chunked")->"Retained chunked "+type+" value"
            !field.has("value")->"Not established"
            type=="null"->"Explicit null"
            else->type+" · "+NexusNativeReviewPresentation.display(field.opt("value")).take(256)
        }
    }
    if(left.length()==1&&right.length()==1){
        val roles=linkedSetOf<String>()
        for(i in 0 until differing.length())roles+=differing.getString(i)
        for(i in 0 until unresolved.length())roles+=unresolved.getString(i)
        for(role in roles){
            Text(label(role),style=MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                Column(Modifier.weight(1f)){Text("Fusion",style=MaterialTheme.typography.labelSmall);Text(cell(left.optJSONObject(0),role))}
                Column(Modifier.weight(1f)){Text("Imported Knowledge",style=MaterialTheme.typography.labelSmall);Text(cell(right.optJSONObject(0),role))}
            }
        }
    }else{
        Text(left.length().toString()+" Fusion rows · "+right.length()+" Imported Knowledge rows")
    }
    NexusNativeReceiptDetails(row,"Inspect exact source records and locators")
    HorizontalDivider(Modifier.padding(vertical=4.dp))
}
