package com.asterion.nexus

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import kotlinx.coroutines.CancellationException
import com.ailm.android.runtime.NexusMetadataRead

/** Reading the account directory is not account enrollment. Never map a
 * failed lookup to zero accounts, a default account, or an off switch.
 * The browser needs no upload preferences. Sources reads a single policy
 * snapshot; the actual operation still verifies its own live authority. */
internal class NexusCloudAccess(private val app:Context,private val controls:Boolean){
    enum class UploadChoice { CONNECT_FIRST, CHOOSE_FOLDER, REVIEW_SOURCES }
    data class Snapshot(val accounts:List<FgTeraboxClient.Account>,
                        val publicationScope:String="",val automatic:Boolean=false,
                        val available:Set<String> = emptySet(),val epoch:Long=0L,val previousUpload:Boolean=false){
        fun firstConnection(requested:Boolean,retries:Int)=epoch>0L&&requested&&retries==0&&accounts.isEmpty()&&
            !automatic&&!previousUpload&&publicationScope.isBlank()&&available.isEmpty()
        /** Only an explicit upload action on a complete, empty settings
         * snapshot can offer setup. A browser-only read has no policy. */
        fun uploadChoice()=when{
            epoch<=0L->UploadChoice.REVIEW_SOURCES
            firstConnection(true,0)->UploadChoice.CONNECT_FIRST
            accounts.any{it.scope in available}->UploadChoice.CHOOSE_FOLDER
            else->UploadChoice.REVIEW_SOURCES
        }
        fun activeFor(scope:String)=scope.isNotBlank()&&scope==publicationScope&&automatic&&
            scope in available&&accounts.any{it.scope==scope}
        fun sameDirectory(other:Snapshot)=accounts.size==other.accounts.size&&accounts.indices.all{index->
            val old=accounts[index];val fresh=other.accounts[index]
            old.scope==fresh.scope&&old.primary==fresh.primary&&old.label==fresh.label
        }
        /** "Keep active" and "Use for downloads" refer to the exact settings
         * shown. A blank binding alone does not distinguish a fresh install
         * from a recent pause, unreadable slot or another settings change. */
        fun sameDownloadSettings(other:Snapshot)=epoch>0L&&epoch==other.epoch&&
            publicationScope==other.publicationScope&&automatic==other.automatic&&
            previousUpload==other.previousUpload&&available==other.available&&sameDirectory(other)
        val attention get()=accounts.isNotEmpty()&&
            (if(automatic)!activeFor(publicationScope)else available.isEmpty())
    }

    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var retries by mutableIntStateOf(0)
        private set
    private var request=Any()

    @androidx.annotation.WorkerThread
    internal fun read():Snapshot{
        val before=if(controls)NduSettings.policyEpoch(app)else 0L
        val entries=FgTeraboxClient.accounts(app)
        check(entries.mapTo(HashSet()){it.scope}.size==entries.size)
        // A primary with unreadable identity was omitted by the legacy
        // listing. Do not put first-account enrollment over an existing slot.
        val primary=FgTeraboxClient(app)
        val configured=primary.configured()
        val selected=entries.singleOrNull{it.primary}
        check(configured==(selected!=null))
        if(selected!=null)check(selected.scope==primary.metadataScope())
        if(!controls)return Snapshot(entries)
        val publication=NexusCloudPublication.publicationScope(app)
        val automatic=NduSettings.enabled(app)
        val previous=NduSettings.currentAccountScope(app).isNotBlank()||
            (!configured&&primary.metadataScope().isNotBlank())
        val available=entries.mapNotNullTo(HashSet<String>()){
            if(NexusCloudPublication.hasUploadAccount(app,it.scope))it.scope else null
        }
        check(before>0L&&before==NduSettings.policyEpoch(app))
        return Snapshot(entries,publication,automatic,available,before,previous)
    }

    // A blocked account directory must not keep a screen waiting or
    // occupy all IO workers. Only pure reads belong on the bounded pool.
    suspend fun checked():Snapshot=NexusMetadataRead.read{read()}

    suspend fun refresh():Snapshot?{
        val ticket=Any()
        request=ticket
        val result=try{checked()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){
            if(request===ticket){failed=true;snapshot=null}
            return null
        }
        if(request!==ticket)return null
        // Rechecking settings must not turn an unchanged directory into a
        // fresh listing request or silently disturb the current folder.
        val prior=snapshot
        val next=if(prior!=null&&prior.sameDirectory(result))result.copy(accounts=prior.accounts)else result
        failed=false;snapshot=next
        return next
    }

    fun retry(){
        request=Any()
        failed=false;snapshot=null;retries++
    }
}

@Composable
internal fun rememberNexusCloudAccess(controls:Boolean,active:Boolean=true,
                                     back:(()->Unit)?=null):NexusCloudAccess?{
    val app=LocalContext.current.applicationContext
    val access=remember(app,controls){NexusCloudAccess(app,controls)}
    LaunchedEffect(access,active,access.retries){
        if((active||access.snapshot==null)&&!access.failed)access.refresh()
    }
    if(access.snapshot!=null)return access
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp,Alignment.CenterVertically),
        horizontalAlignment=Alignment.CenterHorizontally){
        if(access.failed){
            Text("TeraBox accounts unavailable",style=MaterialTheme.typography.titleMedium,color=NexusVisual.text)
            Text("Nexus couldn’t read the saved account settings. Retry before reconnecting or changing them.",
                color=NexusVisual.muted)
            Button(onClick=access::retry){Text("Retry")}
            if(back!=null)TextButton(onClick=back){Text("Back")}
        }else{
            CircularProgressIndicator()
            Text("Reading saved accounts…",color=NexusVisual.muted)
        }
    }
    return null
}
