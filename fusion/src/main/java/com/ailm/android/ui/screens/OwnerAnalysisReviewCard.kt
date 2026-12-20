package com.ailm.android.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read-only result. No generic approval, retry, filing, or unpinned preview. */
@Composable
internal fun OwnerAnalysisReviewCard(id:Long,updated:Long,busy:Boolean,onDismiss:()->Unit) {
    var checked by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<StandaloneRuntime.OwnerReviewObservation?>(null) }
    LaunchedEffect(id,updated,version) {
        checked=false
        result=null
        result=withContext(Dispatchers.IO) {
            try { StandaloneRuntime.ownerReviewObservation(id,updated) }
            catch(e:CancellationException){ throw e }
            catch(_:Exception){ null }
        }
        checked=true
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            val value=result
            when {
                !checked->Text("Opening the saved result…")
                value==null->Text("The original, approved Analysis edition, or notice has changed. No other result was opened.")
                else->{
                    if(value.abstained)Text("Asterion Analysis abstained on this original.")
                    else {
                        Text(value.score?.let { "Suggested rating: "+kotlin.math.round(it).toInt()+"/100" }
                            ?: "No numeric rating was returned.")
                        if(value.tags.isNotEmpty())Text("Suggested tags: "+value.tags.joinToString())
                    }
                }
            }
            Row {
                TextButton(enabled=!busy&&checked,onClick={version++}){Text("Refresh result")}
                TextButton(enabled=!busy&&id>0&&updated>0,onClick=onDismiss){Text("Dismiss notice only")}
            }
        }
    }
}
