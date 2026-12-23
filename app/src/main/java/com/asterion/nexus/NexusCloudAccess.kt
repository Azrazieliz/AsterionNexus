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
 * The browser needs no upload preferences. Manage may retain a separately
 * checked browser directory, never a partial or old upload policy. */
internal class NexusCloudAccess(private val app:Context,private val controls:Boolean){
    enum class UploadChoice { CONNECT_FIRST, CHOOSE_FOLDER, REVIEW_SOURCES }
    data class Snapshot(val accounts:List<FgTeraboxClient.Account>,
                        val publicationScope:String="",val automatic:Boolean=false,
                        val available:Set<String> = emptySet(),val epoch:Long=0L,val previousUpload:Boolean=false,
                        val uploadScopes:Map<String,String> = emptyMap(),
                        val partialDirectory:Boolean=false){
        val uploadSettingsAvailable get()=epoch>0L
        fun firstConnection(requested:Boolean,retries:Int)=uploadSettingsAvailable&&requested&&retries==0&&accounts.isEmpty()&&
            !automatic&&!previousUpload&&publicationScope.isBlank()&&available.isEmpty()&&uploadScopes.isEmpty()
        /** Only an explicit upload action on a complete, empty settings
         * snapshot can offer setup. A browser-only read has no policy. */
        /** A complete directory with the owner's one existing browser
         * can prepare publication on explicit upload selection, not on Home. */
        fun reusableSingleBrowser()=uploadSettingsAvailable&&!partialDirectory&&
            accounts.size==1&&available.isEmpty()&&uploadScopes.isEmpty()
        fun uploadChoice()=when{
            epoch<=0L->UploadChoice.REVIEW_SOURCES
            firstConnection(true,0)->UploadChoice.CONNECT_FIRST
            accounts.any{it.scope in available}->UploadChoice.CHOOSE_FOLDER
            else->UploadChoice.REVIEW_SOURCES
        }
        fun activeFor(scope:String)=uploadSettingsAvailable&&scope.isNotBlank()&&scope==publicationScope&&automatic&&
            scope in available&&accounts.any{it.scope==scope}
        fun canBrowse(rowScope:String,selectedScope:String)=rowScope.isNotBlank()&&
            (selectedScope.isEmpty()||rowScope==selectedScope)&&accounts.count{it.scope==rowScope}==1
        fun sameDirectory(other:Snapshot)=partialDirectory==other.partialDirectory&&accounts.size==other.accounts.size&&accounts.indices.all{index->
            val old=accounts[index];val fresh=other.accounts[index]
            old.scope==fresh.scope&&old.primary==fresh.primary&&old.label==fresh.label
        }
        /** "Keep active" and "Use for downloads" refer to the exact settings
         * shown. A blank binding alone does not distinguish a fresh install
         * from a recent pause, unreadable slot or another settings change. */
        fun sameDownloadSettings(other:Snapshot)=epoch>0L&&epoch==other.epoch&&
            publicationScope==other.publicationScope&&automatic==other.automatic&&
            previousUpload==other.previousUpload&&available==other.available&&
            uploadScopes==other.uploadScopes&&sameDirectory(other)
        val attention get()=accounts.isNotEmpty()&&
            (!uploadSettingsAvailable||(if(automatic)!activeFor(publicationScope)else available.isEmpty()))
    }

    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var retries by mutableIntStateOf(0)
        private set
    private var request=Any()

    companion object {
        /** A failed complete read must never become "zero connected".
         * Return only independently authorized browse slots; no upload settings
         * are ever derived from this fallback. */
        @androidx.annotation.WorkerThread
        internal fun browseDirectory(app:Context):Snapshot=try{
            Snapshot(FgTeraboxClient.checkedAccounts(app))
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failed:Exception){
            if(Thread.currentThread().isInterrupted||failed is InterruptedException||
                failed is java.io.InterruptedIOException)throw failed
            val retained=FgTeraboxClient.independentlyReadableAccounts(app)
            if(retained.isEmpty())throw failed
            Snapshot(retained,partialDirectory=true)
        }

        /** A saving-settings refresh must not restart the exact folder page
         * when the independently checked account directory is unchanged. */
        internal fun keepDirectory(previous:Snapshot?,observed:Snapshot):Snapshot =
            if(previous!=null&&previous.sameDirectory(observed))observed.copy(accounts=previous.accounts) else observed

        private suspend fun <T> optionalUpload(read:suspend ()->T):T?=try{read()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){null}

        /** Only the management display may keep browser facts when settings
         * fail. A different independently proved directory loses policy too. */
        internal suspend fun managedSnapshot(epoch:suspend ()->Long,
            browser:suspend ()->List<FgTeraboxClient.Account>,
            upload:suspend (Snapshot,Long)->Snapshot):Snapshot {
            val before=optionalUpload(epoch)
            val directory=Snapshot(browser())
            if(before==null||before<=0L)return directory
            val checked=optionalUpload{upload(directory,before)}?:return directory
            return when {
                !directory.sameDirectory(checked)->Snapshot(checked.accounts)
                checked.epoch!=before->directory
                else->checked
            }
        }
    }

    @androidx.annotation.WorkerThread
    internal fun read():Snapshot{
        val before=if(controls)NduSettings.policyEpoch(app)else 0L
        val entries=FgTeraboxClient.checkedAccounts(app)
        return if(controls)readUploadSettings(entries,before) else Snapshot(entries)
    }

    @androidx.annotation.WorkerThread
    private fun readUploadSettings(entries:List<FgTeraboxClient.Account>,before:Long):Snapshot{
        val publication=NexusCloudPublication.publicationScope(app)
        val automatic=NduSettings.enabled(app)
        val saved=NduSettings.checkedUploadDirectory(app,entries.map{it.scope})
        val previous=saved.retained||NexusCloudPublication.retainedBinding(app)
        check(before>0L&&before==NduSettings.policyEpoch(app))
        return Snapshot(entries,publication,automatic,saved.byBrowser.keys,before,previous,saved.byBrowser)
    }

    // A blocked account directory must not keep a screen waiting or
    // occupy all IO workers. Only pure reads belong on the bounded pool.
    suspend fun checked():Snapshot=NexusMetadataRead.read{read()}

    suspend fun checkedForBrowsing():Snapshot=NexusMetadataRead.read{browseDirectory(app)}

    private suspend fun checkedForDisplay():Snapshot = if(!controls)checkedForBrowsing() else managedSnapshot(
        epoch={NexusMetadataRead.read{NduSettings.policyEpoch(app)}},
        browser={NexusMetadataRead.read{FgTeraboxClient.checkedAccounts(app)}},
        upload={directory,before->NexusMetadataRead.read{
            val settings=readUploadSettings(directory.accounts,before)
            val current=Snapshot(FgTeraboxClient.checkedAccounts(app))
            if(!directory.sameDirectory(current))current else {
                check(settings.epoch==NduSettings.policyEpoch(app))
                settings
            }
        }}
    )

    suspend fun refresh():Snapshot?{
        val ticket=Any()
        request=ticket
        val result=try{checkedForDisplay()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){
            if(request===ticket){failed=true;snapshot=null}
            return null
        }
        if(request!==ticket)return null
        // Rechecking settings must not turn an unchanged directory into a
        // fresh listing request or silently disturb the current folder.
        val next=keepDirectory(snapshot,result)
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
