package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ailm.android.runtime.NexusRatingExceptionAuthority
import com.ailm.android.runtime.PersonalRating
import com.ailm.android.runtime.PersonalRatingReviewThreshold
import com.ailm.android.startup.AppBootstrap
import com.openlocal.office.core.FgTeraboxClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class RatingScope(val label:String){
    CORE("Images"),FILES("Other files"),KEPT("Kept images"),KEPT_FILES("Kept files");
    val kept:Boolean get()=this==KEPT||this==KEPT_FILES
}
private sealed interface RatingReviewRow {
    val key:String
    val score:Int
    val name:String
    val manual:Boolean
    data class Core(val value:Map<String,Any>):RatingReviewRow {
        override val key="core:"+value.getValue("image_id")
        override val score=(value.getValue("effective_score") as Number).toInt()
        override val name=value["filename"]?.toString().orEmpty()
        override val manual=value["rating_source"]=="manual"
    }
    data class File(val value:NexusFilePreferenceReview.Row):RatingReviewRow{
        override val key="file:"+(value.kept?.key?:value.key)
        override val score=value.score
        override val name=value.source.name
        override val manual=value.manual
    }
}
private data class RatingReviewPage(val rows:List<RatingReviewRow>,val next:String?)
private fun ratingScopes(c:Context)=FgTeraboxClient.accounts(c).map{it.scope}
    .filter{FgTeraboxClient.retainedScopeActive(c,it)}.toSet()
private fun ratingPage(c:Context,mode:RatingScope,threshold:Int,cursor:String?,signal:CancellationSignal):RatingReviewPage {
    return if(mode==RatingScope.FILES||mode==RatingScope.KEPT_FILES){
        val page=if(mode.kept)NexusFilePreferenceReview.keptPage(c,ratingScopes(c),cursor,signal)
            else NexusFilePreferenceReview.page(c,ratingScopes(c),threshold,cursor,signal)
        RatingReviewPage(page.rows.map{RatingReviewRow.File(it)},page.next)
    }else{
        val page=NexusRatingExceptionAuthority.page(threshold,cursor?.toIntOrNull()?:0,mode==RatingScope.KEPT,signal)
        RatingReviewPage(page.rows.map{RatingReviewRow.Core(it)},page.next?.toString())
    }
}
private fun ratingMedia(c:Context,row:RatingReviewRow,threshold:Int,signal:CancellationSignal):ReviewMedia=
    when(row){
        is RatingReviewRow.Core->{
            val raw=NexusRatingExceptionAuthority.open(row.value)
            val uri=NexusMediaPreviews.source(raw)?:error("The exact illustration is unavailable")
            ReviewMedia(uri,row.name,FgTeraboxClient.mime(row.name))
        }
        is RatingReviewRow.File->{
            val source=NexusFilePreferenceReview.checked(c,row.value,threshold,ratingScopes(c),signal,false)
            ReviewMedia(source.uri,source.name,source.mime)
        }
    }

@Composable
internal fun NexusRatingExceptionPane(onBack:()->Unit){
    val host=LocalContext.current as Activity
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    var modeName by rememberSaveable{mutableStateOf(RatingScope.CORE.name)}
    val mode=RatingScope.entries.firstOrNull{it.name==modeName}?:RatingScope.CORE
    var selector by remember{mutableStateOf(false)}
    // This preference is exclusively the search threshold, never deletion policy.
    var threshold by rememberSaveable{mutableIntStateOf(PersonalRatingReviewThreshold.read(app))}
    var query by rememberSaveable{mutableStateOf(threshold.toString())}
    var selectedKey by rememberSaveable{mutableStateOf("")}
    var cursor by rememberSaveable{mutableStateOf<String?>(null)}
    var index by rememberSaveable{mutableIntStateOf(0)}
    var generation by remember{mutableIntStateOf(0)}
    var page by remember{mutableStateOf<RatingReviewPage?>(null)}
    var loading by remember{mutableStateOf(true)}
    var committing by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var bootAttempt by remember{mutableIntStateOf(0)}
    var runtimeReady by remember{mutableStateOf(AppBootstrap.isRuntimeInitialized())}
    var bootstrapError by remember{mutableStateOf(false)}
    LaunchedEffect(app,bootAttempt){
        bootstrapError=false
        try{
            if(bootAttempt>0)AppBootstrap.retryInitialization(app)
            else AppBootstrap.initializeApplication(app)
            AppBootstrap.awaitInitialization()
            runtimeReady=AppBootstrap.isRuntimeInitialized()
            bootstrapError=!runtimeReady
        }catch(e:CancellationException){throw e}
        catch(_:Exception){runtimeReady=false;bootstrapError=true}
    }
    val setChrome=LocalNexusContextualChrome.current
    DisposableEffect(setChrome){setChrome(true);onDispose{setChrome(false)}}
    BackHandler(enabled=committing){}
    fun restart(){page=null;cursor=null;index=0;selectedKey="";generation++;message=""}
    LaunchedEffect(mode,threshold,cursor,generation,runtimeReady){
        if(!runtimeReady)return@LaunchedEffect
        loading=true;message="";page=null
        val signal=CancellationSignal()
        try{
            val loaded=withContext(Dispatchers.IO){ratingPage(app,mode,threshold,cursor,signal)}
            val found=loaded.rows.indexOfFirst{it.key==selectedKey}
            if((loaded.rows.isEmpty()||found<0&&selectedKey.isEmpty()&&index>=loaded.rows.size)&&
                loaded.next!=null&&loaded.next!=cursor){
                // Empty windows can contain exclusively stale or ineligible
                // predictions. Advance the exact retained cursor, not a cap.
                cursor=loaded.next;index=0;selectedKey=""
            }else{
                index=if(found>=0)found else index.coerceIn(0,(loaded.rows.size-1).coerceAtLeast(0))
                page=loaded;selectedKey=loaded.rows.getOrNull(index)?.key.orEmpty()
            }
        }catch(e:CancellationException){signal.cancel();throw e}
        catch(_:Exception){message="The current rating search could not be verified. Retry."}
        finally{loading=false}
    }
    val row=page?.rows?.getOrNull(index)
    var media by remember(row?.key,generation){mutableStateOf<ReviewMedia?>(null)}
    var mediaError by remember(row?.key,generation){mutableStateOf(false)}
    LaunchedEffect(row){
        media=null;mediaError=false
        if(row==null)return@LaunchedEffect
        val signal=CancellationSignal()
        try{media=withContext(Dispatchers.IO){ratingMedia(app,row,if(mode.kept)PersonalRating.MAX else threshold,signal)}}
        catch(e:CancellationException){signal.cancel();throw e}
        catch(_:Exception){mediaError=true}
    }
    fun later(){
        val p=page?:return
        if(index+1<p.rows.size){index++;selectedKey=p.rows[index].key}
        else if(p.next!=null&&p.next!=cursor){cursor=p.next;index=0;selectedKey=""}
        else{index=0;selectedKey="";page=RatingReviewPage(emptyList(),null)}
    }
    fun decide(){
        val original=row?:return
        if(committing||media==null)return
        committing=true;message=""
        scope.launch{
            try{
                withContext(Dispatchers.IO){
                    when(original){
                        is RatingReviewRow.Core->NexusRatingExceptionAuthority.decide(original.value)
                        is RatingReviewRow.File->if(mode.kept)NexusFilePreferenceReview.undoDismissal(app,original.value,ratingScopes(app),CancellationSignal())
                            else NexusFilePreferenceReview.dismiss(app,original.value,threshold,ratingScopes(app),CancellationSignal())
                    }
                }
                // A successfully removed suggestion is replaced at the same
                // position, and is never counted as a personal appreciation.
                selectedKey="";generation++
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="The exact rating changed or Keep could not be saved. No decision counted."}
            finally{committing=false}
        }
    }
    Column(Modifier.fillMaxSize().background(NexusVisual.canvas).padding(horizontal=16.dp)){
        Row(Modifier.fillMaxWidth().heightIn(min=50.dp),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to Review"){if(!committing)onBack()}
            Text("Low ratings",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.SemiBold,color=NexusVisual.text)
            Box{
                Row(Modifier.clickable(enabled=!committing){selector=true},verticalAlignment=Alignment.CenterVertically){
                    Text(mode.label,color=NexusVisual.muted,fontSize=13.sp)
                    Spacer(Modifier.width(6.dp));NexusActionMark("Chevron",NexusVisual.accent,14)
                }
                DropdownMenu(expanded=selector,onDismissRequest={selector=false},containerColor=NexusVisual.canvas){
                    RatingScope.entries.forEach{choice->DropdownMenuItem(text={Text(choice.label)},onClick={
                        selector=false;if(mode!=choice){modeName=choice.name;restart()}
                    })}
                }
            }
        }
        if(!mode.kept){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Show below",color=NexusVisual.muted,fontSize=13.sp)
                BasicTextField(value=query,onValueChange={query=it},singleLine=true,
                    modifier=Modifier.weight(1f).padding(horizontal=16.dp,vertical=10.dp),
                    textStyle=TextStyle(color=NexusVisual.text,fontSize=17.sp),cursorBrush=SolidColor(NexusVisual.accent))
                TextButton(enabled=!committing&&query.toIntOrNull()?.let(PersonalRating::isScore)==true,onClick={
                    threshold=checkNotNull(query.toIntOrNull())
                    PersonalRatingReviewThreshold.write(app,threshold);restart()
                }){Text("Find",color=NexusVisual.accent)}
            }
            Text("Search only. Automatic deletion remains strictly below "+NexusTierPresentation.signed(PersonalRating.AUTOMATIC_DELETE_BELOW)+".",color=NexusVisual.muted,fontSize=12.sp)
        }
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
            when{
                bootstrapError->Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("Rating processing is not available yet.",color=NexusVisual.muted)
                    TextButton(onClick={bootAttempt++}){Text("Retry",color=NexusVisual.accent)}
                }
                !runtimeReady||loading->Text("Reading exact ratings…",color=NexusVisual.muted)
                row==null->Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text(if(message.isNotEmpty())message else "No further matching ratings",color=NexusVisual.muted)
                    TextButton(onClick={restart()}){Text("Search again",color=NexusVisual.accent)}
                }
                mediaError->Column(horizontalAlignment=Alignment.CenterHorizontally){
                    Text("The exact original or rating changed.",color=NexusVisual.muted)
                    TextButton(onClick={generation++}){Text("Refresh",color=NexusVisual.accent)}
                }
                media==null->Text("Checking the original…",color=NexusVisual.muted)
                else->key(row.key){ReviewOriginal(media,row.name,Modifier.fillMaxSize()){message=it}}
            }
        }
        if(row!=null){
            Text(row.name,color=NexusVisual.text,fontWeight=FontWeight.Medium,maxLines=2)
            Text((if(row.manual)"Personal"else "Suggested")+" rating · "+NexusTierPresentation.signed(row.score),
                color=NexusVisual.muted,fontSize=13.sp)
            if(message.isNotEmpty())Text(message,color=NexusVisual.error,fontSize=12.sp)
            Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(enabled=!committing,onClick=::later){Text("Later",color=NexusVisual.muted)}
                TextButton(enabled=!committing&&media!=null,onClick=::decide){
                    Text(if(mode.kept)"Undo Keep" else "Keep",color=NexusVisual.accent)
                }
                if(!mode.kept&&row is RatingReviewRow.Core&&row.value["can_delete"]==true)
                    TextButton(enabled=!committing&&media!=null,onClick={
                        // Preserve the established explicit, verified deletion
                        // and its own confirmation; the search itself never deletes.
                        if(!NexusRatingExceptionAuthority.requestDelete(host,row.value){selectedKey="";generation++})
                            message="The exact original changed. Refresh Review."
                    }){Text("Delete…",color=NexusVisual.error)}
            }
        }
    }
}
