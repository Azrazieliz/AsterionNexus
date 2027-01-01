package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.azrael.pixivdumpsync.NduSettings
import org.json.JSONObject
import java.util.Locale
import java.io.InterruptedIOException

/** Exact acquisition-backed part of the one ordinary Automation agenda.
 * The existing E08 artwork adapter owns visual identities/filing; this
 * consumes current published evidence only and uses the existing checked
 * cloud move/recovery contract. It does not discover or acquire media. */
internal object NexusAcquiredOrganization {
    data class Outcome(val state:String,val reason:String="",val destination:String="",val delegatedToVisual:Boolean=false)
    private fun rows(c:Context,account:String,pin:FgCloudRevision.Selection):List<NexusDownloadV11Store.AcquiredNamingBinding> =
        NexusDownloadV11Store(c).use{it.acquiredNamingBindings(account,pin.objectId,pin.path,pin.size,pin.md5.orEmpty().lowercase(Locale.ROOT))}.sortedWith(compareBy({it.work},{it.member},{it.sha}))
    /** Revision of naming authority, independent of path/preview
     * bookkeeping. A group can resume only while the exact published source
     * association still supports its frozen naming intent. */
    fun sourceNamingAuthority(c:Context,account:String,pin:FgCloudRevision.Selection):String? {
        val current=rows(c,account,pin)
        if(current.isEmpty())return null
        val category=current.map{it.module}.distinct().singleOrNull()?.let{if(it=="Cosplays")"kyora"else "videos"}
            ?:return null
        // Explicit future destination changes revoke an unfinished naming
        // intent; its already moved exact companions are restored before
        // another ordinary group is planned.
        val configured=NexusPublicationFolders.configured(c,account,category).orEmpty()
        return NexusCorpusProtocol.digest(current.joinToString("\u0000"){it.toString()}+"\u0000"+configured)
    }
    fun evidenceRevision(c:Context,account:String,pin:FgCloudRevision.Selection):String {
        val retained=NexusRegistry(c).remote(account,pin.objectId)?.takeIf{it.path==pin.path&&it.length==pin.size&&it.md5.equals(pin.md5,true)}
        val corrected=retained?.let{NexusCanonicalNaming.known(c,it.sha256)}
        val container=NexusNonvisualMediaObservation.retainedMetadata(c,account,pin)
        val parent=pin.path.substringBeforeLast('/').ifEmpty{"/"}
        val epoch=runCatching{FgTeraboxClient.forScope(c,account).directoryObservationEpoch(account,parent)}.getOrDefault(-1L)
        val destinations=listOf("books","comics","videos","audio","assets","koikatsu","kyora").joinToString("\u0000"){
            NexusPublicationFolders.configured(c,account,it).orEmpty()
        }
        return NexusCorpusProtocol.digest(rows(c,account,pin).joinToString("\u0000"){it.toString()}+
            "\u0000"+retained?.sha256+"\u0000"+corrected+"\u0000"+container?.optString("embeddedTitle")+
            "\u0000"+container?.optString("container")+"\u0000"+container?.optBoolean("providerRevisionVerified")+
            "\u0000"+epoch+"\u0000"+destinations)
    }
    private fun json(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun <T> agreeing(binding:NexusDownloadV11Store.AcquiredNamingBinding,select:(JSONObject)->T?):T?{
        val current=select(json(binding.metadata))?:return null
        val past=select(json(binding.retained))
        return current.takeIf{past==it}
    }
    fun acquiredArtworkCategory(c:Context,pin:com.ailm.android.runtime.StandaloneRuntime.NexusRatingSource):String?{
        val account=pin.account?:return null;val path=pin.path?:return null;val id=pin.remoteId?:return null
        val bytes=pin.bytes?:return null;val modified=pin.modified?:return null;val md5=pin.checksum?:return null
        val binding=rows(c,account,FgCloudRevision.Selection(path,id,bytes,modified,md5))
        if(binding.isEmpty()||binding.any{it.sha!=pin.sha256})return null
        return binding.map{when(it.module){"Artworks"->"artwork";"Cosplays"->"cosplay";else->null}}.distinct().singleOrNull()
    }
    fun cosplayer(c:Context,account:String,pin:FgCloudRevision.Selection):String?{
        val actual=rows(c,account,pin).filter{it.module=="Cosplays"}
        if(actual.isEmpty())return null
        val names=actual.map{agreeing(it,NexusAcquiredNaming::performer)}
        return names.firstOrNull()?.takeIf{names.all{other->other==it}}
    }
    /** Reuse the actual selected Download work and exact binding for
     * owner identity corrections. No new character or reference is created. */
    internal data class ReviewNaming(val kind:String,val album:String,val performer:String)
    fun reviewNaming(c:Context,uri:android.net.Uri):ReviewNaming?{
        val selection=FgTeraboxDocumentsProvider.revisionForUri(uri)?:return null
        val account=FgTeraboxDocumentsProvider.scopedFile(uri).scope
        val binding=rows(c,account,selection)
        val first=binding.firstOrNull()?:return null
        if(binding.any{it.module!=first.module||it.sha!=first.sha})return null
        return when(first.module){
            "Cosplays"->ReviewNaming("cosplay",binding.map{it.work}.distinct().singleOrNull()?:return null,
                cosplayer(c,account,selection).orEmpty())
            "3D Assets"->ReviewNaming("character_model","","")
            else->null
        }
    }

    private fun canonicalCharacter(c:Context,value:String):CoreOwnerArtworkAnalysis.CanonicalIdentity?{
        val native=NexusCoreRecognitionNative(c)
        val selection=native.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return null
        return native.reviewedIdentities(selection.ref,listOf(value))?.singleOrNull()
    }
    fun organize(c:Context,account:String,pin:FgCloudRevision.Selection,stop:()->Boolean,activity:com.ailm.android.runtime.NexusAutomationActivityJournal.Handle?=null):Outcome{
        fun retry(reason:String)=Outcome("RETRY",reason)
        fun deferred(reason:String)=Outcome("DEFERRED",reason)
        fun review(reason:String)=Outcome("REVIEW",reason)
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Organization paused")}
        active()
        if(com.openlocal.office.core.FgRounderSources.classify(pin.path.substringAfterLast('/'))=="video")
            NexusSubtitleGroupOrganization.resume(c,account,pin.objectId,stop)?.let{return it}
        val md5=pin.md5.orEmpty().lowercase(Locale.ROOT)
        if(!md5.matches(Regex("[a-f0-9]{32}")))return deferred("Exact original revision unavailable")
        val parent=pin.path.substringBeforeLast('/').ifEmpty{"/"}
        val name=pin.path.substringAfterLast('/')
        val lower=name.lowercase(Locale.ROOT)
        val binding=rows(c,account,pin)
        if(binding.isEmpty()){
            // Ordinary illustrations use the independent exact E08 filing
            // route, not a Download dependency. Other existing originals
            // may acquire new evidence later; never infer praise/dislike or
            // a participant from a filename.
            return legacy(c,account,pin,stop)
        }
        if(binding.map{it.module}.distinct().size!=1||binding.map{it.sha}.distinct().size!=1)return review("Several incompatible acquired identities refer to this original")
        val first=binding.first()
        val module=first.module
        val hash=first.sha
        val kind=com.openlocal.office.core.FgRounderSources.classify(name)
        if(module=="Artworks"||module=="Cosplays"&&kind=="image")return Outcome("COMPLETE",delegatedToVisual=true) // Core artwork route
        if(module !in setOf("Books","Cosplays","3D Assets","Hentai","Porn"))return Outcome("COMPLETE")
        val registry=NexusRegistry(c);val original=registry.remote(account,pin.objectId)
        if(original==null||original.path!=pin.path||original.length!=pin.size||original.sha256!=hash||
            !original.md5.equals(md5,true)||!registry.hasVerifiedCloudLocation(original))return retry("Exact retained original proof is not available")
        val cloud=FgTeraboxClient.forScope(c,account)
        val remote=NexusCloudOperations.Remote(account,pin.objectId,pin.path,pin.size,md5)
        var stem:String?=null
        var ordinal:Long?=null
        var identity:NexusCanonicalNaming.Identity?=null
        val ext=runCatching{NexusCanonicalNaming.extension(name).lowercase(Locale.ROOT)}.getOrNull()
            ?:return deferred("Original file extension unavailable")
        val category=when(module){
            "Books"->{
                if(binding.any{!it.completeBook})return deferred("Complete verified reading edition not yet available")
                stem=binding.mapNotNull{NexusAcquiredNaming.label(it.title)}.distinct().singleOrNull()
                if(stem==null||binding.any{NexusAcquiredNaming.label(it.title)!=stem})return review("The verified edition has conflicting titles")
                if(ext !in setOf("epub","zip"))return deferred("Canonical reading edition not yet retained")
                if(ext=="epub")"books"else "comics"
            }
            "Hentai"->{
                if(ext!="mp4")return deferred("Original video container must remain intact")
                val episodes=binding.map{entry->
                    val current=NexusAcquiredNaming.episode(json(entry.metadata),entry.title)
                    val retained=NexusAcquiredNaming.episode(json(entry.retained),entry.retainedTitle)
                    current?.takeIf{it==retained}
                }
                val episode=episodes.firstOrNull()?.takeIf{episodes.all{other->other==it}}
                    ?:return review("Actual series and episode number are unresolved")
                stem=episode.first;ordinal=episode.second;"videos"
            }
            "Porn"->{
                if(ext!="mp4")return deferred("Original video container must remain intact")
                val rosters=binding.map{entry->
                    val current=NexusAcquiredNaming.actressRoster(json(entry.metadata))
                    val retained=NexusAcquiredNaming.actressRoster(json(entry.retained))
                    if(current==null||retained==null)null
                    else current.takeIf{NexusAcquiredNaming.rosterCombination(it)==NexusAcquiredNaming.rosterCombination(retained)||
                        NexusAcquiredNaming.retainedContinuity(it,retained)}
                }
                val roster=rosters.firstOrNull()?:return deferred("Complete source-confirmed actress roster unavailable")
                val group=NexusAcquiredNaming.rosterCombination(roster)
                if(rosters.any{it==null||NexusAcquiredNaming.rosterCombination(it)!=group})
                    return review("Current acquisition sources disagree about the participant identities")
                val allocations=NexusDownloadV11Store(c).use{store->
                    binding.zip(rosters).map{(entry,actual)->store.acquisitionOrdinal(account,entry.work,entry.member,
                        checkNotNull(actual),entry.sha,pin.size)}
                }
                if(allocations.any{it.conflict})return review("A historical acquisition number cannot be reconciled to this exact performer identity without renumbering")
                if(allocations.any{it.number==null})return retry("Acquisition chronology is still being reconciled")
                ordinal=allocations.map{it.number}.distinct().singleOrNull()?:return review("Separate historical acquisition numbers conflict")
                stem=NexusAcquiredNaming.displayNames(roster).joinToString(" - ");"videos"
            }
            "Cosplays"->{
                val accepted=NexusCanonicalNaming.known(c,hash)?.takeIf{it.kind=="cosplay"&&binding.all{row->row.work==it.album}}
                if(accepted!=null)identity=accepted else {
                    val performer=cosplayer(c,account,pin)?:return review("Cosplayer identity is unresolved")
                    val characters=binding.map{agreeing(it,NexusAcquiredNaming::character)}
                    val character=characters.firstOrNull()?.takeIf{characters.all{other->other==it}}
                        ?:return review("Cosplay character is unresolved")
                    val canonical=canonicalCharacter(c,character)?:return retry("Current K07 Character identity unavailable")
                    identity=NexusCanonicalNaming.Identity("cosplay",canonical.id,canonical.name,canonical.seriesName,cosplayer=performer,album=first.work)
                }
                "kyora"
            }
            else->{
                val accepted=NexusCanonicalNaming.known(c,hash)
                val facts=agreeing(first,NexusAcquiredNaming::model)
                if(accepted!=null&&accepted.kind in setOf("character_model","object_model"))identity=accepted
                else if(facts!=null){
                    val character=facts.character
                    val objectName=facts.objectName
                    if(character!=null&&objectName==null){
                        val canonical=canonicalCharacter(c,character)?:return retry("Current K07 Character identity unavailable")
                        identity=NexusCanonicalNaming.Identity("character_model",canonical.id,canonical.name,canonical.seriesName,
                            transformation=facts.transformation.orEmpty())
                    }else if(objectName!=null&&character==null)identity=NexusCanonicalNaming.Identity("object_model",objectName=objectName)
                }
                if(identity==null||binding.map{it.work}.distinct().size!=1)return review("Model subject or transformation identity is unresolved")
                if(json(first.metadata).optBoolean("koikatsu"))"koikatsu"else "assets"
            }
        }
        active()
        val identified=identity?.let{listOf(it.character,it.series,it.cosplayer,it.objectName,it.transformation)
            .filter(String::isNotBlank).joinToString(" · ")}?:stem
        activity?.stage("Preparing verified filing",com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(identity=identified))
        val root=if(category=="kyora")NexusPublicationFolders.organizationRoot(c,cloud,account,category)
            else NduSettings.uploadAccount(c,account)?.let{NexusPublicationFolders.verifiedV11Root(c,it,category)}
        if(root==null)return retry("Established category destination is temporarily unavailable")
        val target=if(category=="kyora")root.first else if(parent==root.first||parent.startsWith(root.first+"/"))parent else root.first
        val targetId=if(target==root.first)root.second else cloud.directoryIdentity(account,target)
        val desired=if(identity!=null){
            // Preserve model packages/texture dependencies. Rename only
            // an independently movable original, never a loose project.
            val i=checkNotNull(identity)
            val prefix=NexusCanonicalNaming.prefix(i)
            val canonical=NexusArtworkOrganization.canonicalCounter(name,prefix,ext)
            if(parent==target&&canonical!=null)name else{
                val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
                if(i.kind!="cosplay")try{
                    if(category=="koikatsu"&&ext=="png"&&i.kind=="character_model"){
                        val card=NexusCardMarker.inspect(c,uri,null,false,remote)
                        require(card.evidence!=null&&card.card!=null){"Actual independently named character card unavailable"}
                    }else NexusCanonicalNaming.independentlyNamed(c,uri,name,i)
                }
                catch(e:InterruptedIOException){throw e}
                catch(_:Exception){return retry("Model dependencies or native container evidence are not yet verified")}
                NexusCanonicalNaming.cloudCandidate(c,cloud,remote,target,i,stop)
            }
        }else NexusAcquiredNaming.filename(checkNotNull(stem),ext,ordinal)?:return review("Canonical name cannot be represented without ambiguity")
        return checkedMove(c,cloud,account,pin,target,targetId,desired,stop){
            rows(c,account,pin)==binding
        }
    }

    /** Existing Library originals need not have Download history. Use the
     * actual embedded book title and complete native container roster, or a
     * previously confirmed exact model identity; never a guessed filename.
     * Videos without source identity, or loose archives, remain undecided. */
    private fun legacy(c:Context,account:String,pin:FgCloudRevision.Selection,stop:()->Boolean):Outcome{
        val name=pin.path.substringAfterLast('/')
        val kind=com.openlocal.office.core.FgRounderSources.classify(name)
        val ext=runCatching{NexusCanonicalNaming.extension(name).lowercase(Locale.ROOT)}.getOrNull()
            ?:return Outcome("DEFERRED","Original format not established")
        val registered=NexusRegistry(c).remote(account,pin.objectId)?.takeIf{
            it.path==pin.path&&it.length==pin.size&&it.md5.equals(pin.md5,true)
        }
        val model=registered?.let{NexusCanonicalNaming.known(c,it.sha256)}?.takeIf{it.kind in setOf("character_model","object_model")}
        if(kind=="image"&&model==null)return Outcome("COMPLETE",delegatedToVisual=true) // E08 owns the ordinary image
        if(ext!="epub"&&kind!="audio"&&model==null)return Outcome("DEFERRED","No verified source or canonical identity")
        val md5=pin.md5.orEmpty()
        if(!md5.matches(Regex("[a-f0-9]{32}")))return Outcome("RETRY","Exact original revision unavailable")
        val cloud=FgTeraboxClient.forScope(c,account)
        val remote=NexusCloudOperations.Remote(account,pin.objectId,pin.path,pin.size,md5)
        val parent=pin.path.substringBeforeLast('/').ifEmpty{"/"}
        val category=if(model!=null)if(ext=="png")"koikatsu"else "assets" else if(ext=="epub")"books"else "audio"
        val owner=NduSettings.uploadAccount(c,account)?:return Outcome("RETRY","Established destination is temporarily unavailable")
        val root=NexusPublicationFolders.verifiedV11Root(c,owner,category)
        val target=if(parent==root.first||parent.startsWith(root.first+"/"))parent else root.first
        val targetId=if(target==root.first)root.second else cloud.directoryIdentity(account,target)
        val basis:String
        val desired=if(model!=null){
            basis=model.toString()
            val prefix=NexusCanonicalNaming.prefix(model)
            if(parent==target&&NexusArtworkOrganization.canonicalCounter(name,prefix,ext)!=null)name
            else{
                val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
                try{
                    if(ext=="png"){
                        val card=NexusCardMarker.inspect(c,uri,null,false,remote)
                        require(card.evidence!=null&&card.card!=null&&model.kind=="character_model")
                    }else NexusCanonicalNaming.independentlyNamed(c,uri,name,model)
                }catch(e:InterruptedIOException){throw e}
                catch(_:Exception){return Outcome("RETRY","Model dependency or native container verification unavailable")}
                NexusCanonicalNaming.cloudCandidate(c,cloud,remote,target,model,stop)
            }
        }else{
            val observed=NexusNonvisualMediaObservation.retainedMetadata(c,account,pin)?.let{NexusNonvisualMediaObservation.Observation(it)}
                ?:NexusNonvisualMediaObservation.observe(c,cloud,account,pin,kind,ext,stop)
            if(!observed.agrees(kind,ext))return Outcome("DEFERRED","Native container does not establish this media type")
            basis=observed.body.optString("container")+":"+observed.body.optString("embeddedTitle")+":"+observed.body.optInt("audioTracks")
            if(ext=="epub"){
                val title=NexusAcquiredNaming.label(observed.body.optString("embeddedTitle"))
                    ?.takeUnless{it.lowercase(Locale.ROOT) in setOf("unknown","untitled","english reading edition")}
                    ?:return Outcome("DEFERRED","No independently declared book title")
                NexusAcquiredNaming.filename(title,"epub")?:return Outcome("REVIEW","Declared book title cannot be represented without ambiguity")
            }else name
        }
        return checkedMove(c,cloud,account,pin,target,targetId,desired,stop){
            if(rows(c,account,pin).isNotEmpty())false
            else if(model!=null)registered!=null&&NexusCanonicalNaming.known(c,registered.sha256)?.toString()==basis
            else NexusNonvisualMediaObservation.retainedMetadata(c,account,pin)?.let{
                it.optString("container")+":"+it.optString("embeddedTitle")+":"+it.optInt("audioTracks")==basis
            }==true
        }
    }
    private fun checkedMove(c:Context,cloud:FgTeraboxClient,account:String,pin:FgCloudRevision.Selection,target:String,
                            targetId:Long,desired:String,stop:()->Boolean,authority:()->Boolean):Outcome{
        val targetPath=NexusCloudOperations.target(target,desired)
        if(targetPath==pin.path)return Outcome("COMPLETE")
        if(NexusCloudOperations.pendingConflicts(c,account,listOf(pin.path,targetPath)))return Outcome("RETRY","Previous exact move is still being reconciled")
        val parent=pin.path.substringBeforeLast('/').ifEmpty{"/"}
        val name=pin.path.substringAfterLast('/')
        val remote=NexusCloudOperations.Remote(account,pin.objectId,pin.path,pin.size,checkNotNull(pin.md5))
        // Inspect complete source sibling listing only for an actual rename
        // or move. Related subtitle, texture, cue or package members retain
        // their exact paths until a coordinated verified move is available.
        val related=ArrayList<NexusOrganizationListing.Child>()
        NexusOrganizationListing.walk(c,cloud,account,parent,stop,refresh=true){_,entry->
            if(entry.id!=pin.objectId){
                val companion=NexusAutomaticOrganization.Companions(listOf(name))
                companion.observe(entry.name)
                if(companion.protects(name))related.add(entry)
            }
        }
        if(related.isNotEmpty()){
            if(com.openlocal.office.core.FgRounderSources.classify(name)=="video")
                return NexusSubtitleGroupOrganization.organize(c,cloud,account,pin,target,targetId,desired,related,stop)
            return Outcome("DEFERRED","Related dependency or companion files must remain together")
        }
        fun current():Boolean=runCatching{
            check(!stop()&&!Thread.currentThread().isInterrupted&&authority())
            pin.requireDetails(cloud.selectedFileMetadata(pin.path))
            check(cloud.directoryIdentity(account,target)==targetId)
            true
        }.getOrDefault(false)
        if(!current())return Outcome("RETRY","Exact source or destination changed")
        if(!cloud.confirmedPathAbsent(account,targetPath)){
            val occupant=runCatching{NexusCloudOperations.inspect(c,account,targetPath)}.getOrNull()
            if(occupant!=null&&occupant.fsId!=pin.objectId)return Outcome("REVIEW","Canonical name already belongs to another verified remote object")
            return Outcome("RETRY","Canonical destination availability has not been verified")
        }
        val result=NexusCloudOperations.move(c,remote,target,desired,automatic=true,recoverAutomatically=true,
            expectedDestinationId=targetId,allowVerifiedPriorMove=true,canProceed=::current)
        return if(result.state=="MOVED")Outcome("COMPLETE",destination=targetPath)
            else Outcome("RETRY","Verified move requires reconciliation")
    }
}
