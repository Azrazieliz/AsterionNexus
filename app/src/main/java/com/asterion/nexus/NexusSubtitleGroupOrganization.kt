package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgActiveOriginalUse
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.Locale

/** A durable transaction intent for one existing video and its exact,
 * unambiguous ordinary subtitle companions. Provider moves are individually
 * verified and journaled; no atomic multi-file operation is assumed. The
 * primary moves last. Recovery observes actual locations, not counters. */
internal object NexusSubtitleGroupOrganization {
    private const val SCHEMA="nexus.subtitle-organization/1"
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_subtitle_organization.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE plans(key TEXT PRIMARY KEY,account TEXT NOT NULL,primary_id INTEGER NOT NULL,
                body TEXT NOT NULL,state TEXT NOT NULL,retry_at INTEGER NOT NULL,updated INTEGER NOT NULL)""")
            db.execSQL("CREATE INDEX plans_due ON plans(account,state,retry_at,updated,key)")
            db.execSQL("CREATE UNIQUE INDEX plans_active_primary ON plans(account,primary_id) WHERE state='PENDING'")
            db.execSQL("""CREATE TABLE plan_paths(plan_key TEXT NOT NULL,account TEXT NOT NULL,path TEXT NOT NULL,object_id INTEGER NOT NULL,
                PRIMARY KEY(plan_key,path))""")
            // Only active claims occupy this index; completed history
            // remains in the immutable plan body, not the live reservation.
            db.execSQL("CREATE UNIQUE INDEX plan_paths_location ON plan_paths(account,path COLLATE NOCASE)")
            db.execSQL("CREATE INDEX plan_paths_object ON plan_paths(account,object_id)")
        }
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int)=error("Unknown subtitle organization journal")
        fun active(account:String,id:Long):JSONObject?=readableDatabase.rawQuery(
            "SELECT body FROM plans WHERE account=? AND primary_id=? AND state='PENDING'",arrayOf(account,id.toString())
        ).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
        fun due(account:String):JSONObject?=readableDatabase.rawQuery(
            "SELECT body FROM plans WHERE account=? AND state='PENDING' AND retry_at<=? ORDER BY updated,key LIMIT 1",
            arrayOf(account,System.currentTimeMillis().toString())).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
        fun insert(j:JSONObject){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                check(db.insertOrThrow("plans",null,ContentValues().apply{
                    put("key",j.getString("key"));put("account",j.getString("account"));put("primary_id",j.getLong("primary"))
                    put("body",j.toString());put("state","PENDING");put("retry_at",0L);put("updated",System.currentTimeMillis())
                })>0)
                val members=j.getJSONArray("members")
                for(i in 0 until members.length()){
                    val member=members.getJSONObject(i)
                    for(path in listOf(member.getString("source"),member.getString("target"))){
                        db.insertOrThrow("plan_paths",null,ContentValues().apply{
                            put("plan_key",j.getString("key"));put("account",j.getString("account"))
                            put("path",path);put("object_id",member.getLong("id"))
                        })
                    }
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun conflict(account:String,path:String,id:Long,except:String?,tree:Boolean):Boolean{
            val condition=if(tree)"(r.path=? OR substr(r.path,1,length(?)+1)=?||'/')"else "(r.path=? OR (? > 0 AND r.object_id=?))"
            val args=if(tree)arrayOf(account,except.orEmpty(),path,path,path)else arrayOf(account,except.orEmpty(),path,id.toString(),id.toString())
            // Bind object id as integer in SQLite, rather than compare
            // against a textual parameter with the wrong storage affinity.
            val safeCondition=if(tree)condition else "(r.path=? OR (CAST(? AS INTEGER)>0 AND r.object_id=CAST(? AS INTEGER)))"
            return readableDatabase.rawQuery("SELECT 1 FROM plan_paths r JOIN plans p ON p.key=r.plan_key WHERE r.account=? AND p.state='PENDING' AND p.key<>? AND "+safeCondition+" LIMIT 1",args)
                .use{it.moveToFirst()}
        }
        fun state(j:JSONObject,state:String){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                check(db.update("plans",ContentValues().apply{
                    put("state",state);put("updated",System.currentTimeMillis())
                    put("retry_at",if(state=="PENDING")System.currentTimeMillis()+60_000L else 0L)
                },"key=? AND state='PENDING'",arrayOf(j.getString("key")))==1)
                if(state!="PENDING")db.delete("plan_paths","plan_key=?",arrayOf(j.getString("key")))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Pending journal ownership persists across process death. Exact
     * unrelated files remain available; destructive or path mutations of a
     * participant wait until its group has settled. */
    fun conflicts(c:Context,account:String,path:String,id:Long=0L,exceptKey:String?=null,tree:Boolean=false):Boolean=
        Store(c).use{it.conflict(account,path,id,exceptKey,tree)}
    private data class Member(val pin:FgCloudRevision.Selection,val target:String)
    private data class Plan(val json:JSONObject,val account:String,val sourceFolder:String,val sourceId:Long,
                            val targetFolder:String,val targetId:Long,val authority:String,val members:List<Member>){
        val primary get()=members.last()
    }
    private enum class Location { SOURCE,TARGET,UNAVAILABLE }
    private data class Located(val where:Location,val pin:FgCloudRevision.Selection?=null)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Subtitle organization paused")}
    private fun parent(path:String)=path.substringBeforeLast('/').ifEmpty{"/"}
    private fun name(path:String)=path.substringAfterLast('/')
    private fun stem(path:String)=name(path).substringBeforeLast('.')
    private fun memberJson(pin:FgCloudRevision.Selection,target:String)=JSONObject().put("source",pin.path).put("id",pin.objectId)
        .put("bytes",pin.size).put("modified",pin.modified).put("md5",pin.md5).put("target",target)
    private fun parse(j:JSONObject):Plan{
        require(j.getString("schema")==SCHEMA)
        val rows=j.getJSONArray("members")
        val members=List(rows.length()){i->rows.getJSONObject(i).let{
            Member(FgCloudRevision.Selection(it.getString("source"),it.getLong("id"),it.getLong("bytes"),
                it.getLong("modified"),it.getString("md5")),it.getString("target"))
        }}
        val plan=Plan(j,j.getString("account"),j.getString("sourceFolder"),j.getLong("sourceId"),
            j.getString("targetFolder"),j.getLong("targetId"),j.getString("authority"),members)
        require(plan.authority.matches(Regex("[a-f0-9]{64}"))&&members.size>=2&&plan.primary.pin.objectId==j.getLong("primary")&&
            members.map{it.pin.objectId}.distinct().size==members.size&&members.map{it.target.lowercase(Locale.ROOT)}.distinct().size==members.size&&
            members.all{parent(it.pin.path)==plan.sourceFolder&&parent(it.target)==plan.targetFolder&&it.pin.path!=it.target&&
                it.pin.size>0&&it.pin.modified>0&&!it.pin.md5.isNullOrBlank()})
        return plan
    }
    private fun protects(video:String,candidate:String):Boolean=NexusAutomaticOrganization.Companions(listOf(name(video))).let{
        it.observe(candidate);it.protects(name(video))
    }
    private fun alternatePrimary(video:String,entry:NexusOrganizationListing.Child):Boolean=
        !entry.folder&&com.openlocal.office.core.FgRounderSources.classify(entry.name)=="video"&&
            stem(entry.path).equals(stem(video),true)
    private fun exactPin(cloud:FgTeraboxClient,path:String):FgCloudRevision.Selection{
        val row=cloud.selectedFileMetadata(path)
        val id=NexusOrganizationListing.objectId(row);val bytes=FgCloudRevision.number(row,"size",-1L)
        val modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row,"server_mtime",-1L))
        val md5=FgCloudRevision.checksum(row.optString("md5"))
        require(id>0&&bytes>0&&modified>0&&md5!=null)
        return FgCloudRevision.Selection(path,id,bytes,modified,md5).also{it.requireDetails(row)}
    }
    private fun inspect(cloud:FgTeraboxClient,path:String):FgCloudRevision.Selection?=runCatching{exactPin(cloud,path)}.getOrNull()
    private fun identity(a:FgCloudRevision.Selection,b:FgCloudRevision.Selection)=a.objectId==b.objectId&&a.size==b.size&&
        a.md5.equals(b.md5,true)
    private fun locate(cloud:FgTeraboxClient,account:String,m:Member):Located{
        val source=inspect(cloud,m.pin.path)
        if(source!=null&&identity(source,m.pin)&&source.modified==m.pin.modified&&cloud.confirmedPathAbsent(account,m.target))
            return Located(Location.SOURCE,source)
        val target=inspect(cloud,m.target)
        if(target!=null&&identity(target,m.pin)&&cloud.confirmedPathAbsent(account,m.pin.path))
            return Located(Location.TARGET,target)
        return Located(Location.UNAVAILABLE)
    }
    private fun folders(cloud:FgTeraboxClient,p:Plan)=cloud.directoryIdentity(p.account,p.sourceFolder)==p.sourceId&&
        cloud.directoryIdentity(p.account,p.targetFolder)==p.targetId
    private fun checkedGroupRoster(c:Context,cloud:FgTeraboxClient,p:Plan,stop:()->Boolean):Boolean{
        val sourcePaths=p.members.mapTo(HashSet()){it.pin.path}
        val targetPaths=p.members.mapTo(HashSet()){it.target}
        var valid=true
        NexusOrganizationListing.walk(c,cloud,p.account,p.sourceFolder,stop,expectedParentId=p.sourceId,refresh=true){_,entry->
            if(!entry.folder&&(protects(p.primary.pin.path,entry.name)||alternatePrimary(p.primary.pin.path,entry))&&
                entry.path !in sourcePaths&&entry.path !in targetPaths)valid=false
        }
        NexusOrganizationListing.walk(c,cloud,p.account,p.targetFolder,stop,expectedParentId=p.targetId,refresh=true){_,entry->
            if(!entry.folder&&(protects(p.primary.target,entry.name)||alternatePrimary(p.primary.target,entry))&&
                entry.path !in targetPaths&&entry.path !in sourcePaths)valid=false
        }
        return valid
    }
    private fun outcome(state:String,note:String="",destination:String="")=NexusAcquiredOrganization.Outcome(state,note,destination)

    /** No new source mutations occur until every exact companion, unique
     * destination, parent and source authority has been admitted. */
    fun organize(c:Context,cloud:FgTeraboxClient,account:String,pin:FgCloudRevision.Selection,target:String,targetId:Long,
                 desired:String,related:List<NexusOrganizationListing.Child>,stop:()->Boolean):NexusAcquiredOrganization.Outcome{
        if(com.openlocal.office.core.FgRounderSources.classify(name(pin.path))!="video")return outcome("DEFERRED","Related package files must remain together")
        val authority=NexusAcquiredOrganization.sourceNamingAuthority(c,account,pin)
            ?:return outcome("DEFERRED","Exact source-backed video identity is unavailable")
        val primaryTarget=NexusCloudOperations.target(target,desired)
        val sourceFolder=parent(pin.path)
        val key=NexusCorpusProtocol.digest(account+":"+pin.objectId+":"+pin.md5+":"+primaryTarget+":"+authority+":"+java.util.UUID.randomUUID())
        return NexusPublicationLock.withObjectLock(c.filesDir,"subtitle-organization",account+":"+pin.objectId,{stop()}){
            val existing=Store(c).use{it.active(account,pin.objectId)}
            if(existing!=null)return@withObjectLock run(c,cloud,parse(existing),stop)
            val members=JSONArray()
            val names=hashSetOf(primaryTarget.lowercase(Locale.ROOT))
            for(entry in related){
                active(stop)
                val newName=NexusSubtitleGroupNaming.targetSubtitle(pin.path,entry.name,primaryTarget)
                    ?:return@withObjectLock outcome("DEFERRED","An unverified or non-subtitle companion must remain with this original")
                if(entry.folder)return@withObjectLock outcome("DEFERRED","Companion directory cannot be independently renamed")
                val next=NexusCloudOperations.target(target,newName)
                if(!names.add(next.lowercase(Locale.ROOT)))return@withObjectLock outcome("REVIEW","Multiple subtitle companions share the proposed name")
                val exact=exactPin(cloud,entry.path)
                if(exact.objectId!=entry.id||next==exact.path)return@withObjectLock outcome("RETRY","Exact subtitle companion revision or target changed")
                if(!cloud.confirmedPathAbsent(account,next)){
                    val occupant=inspect(cloud,next)
                    if(occupant!=null&&occupant.objectId!=exact.objectId)
                        return@withObjectLock outcome("REVIEW","A distinct subtitle occupies the exact canonical destination")
                    return@withObjectLock outcome("RETRY","Subtitle destination availability not yet verified")
                }
                members.put(memberJson(exact,next))
            }
            if(members.length()==0)return@withObjectLock outcome("RETRY","No exact compatible subtitle companions")
            pin.requireDetails(cloud.selectedFileMetadata(pin.path))
            if(!cloud.confirmedPathAbsent(account,primaryTarget)){
                val occupant=inspect(cloud,primaryTarget)
                if(occupant!=null&&occupant.objectId!=pin.objectId)
                    return@withObjectLock outcome("REVIEW","A distinct video occupies the exact canonical destination")
                return@withObjectLock outcome("RETRY","Video destination availability not yet verified")
            }
            members.put(memberJson(pin,primaryTarget))
            val j=JSONObject().put("schema",SCHEMA).put("key",key).put("account",account).put("primary",pin.objectId)
                .put("sourceFolder",sourceFolder).put("sourceId",cloud.directoryIdentity(account,sourceFolder))
                .put("targetFolder",target).put("targetId",targetId).put("authority",authority).put("members",members)
            val plan=parse(j)
            if(!checkedGroupRoster(c,cloud,plan,stop)||!folders(cloud,plan))return@withObjectLock outcome("DEFERRED","Other same-basename content makes the subtitle group ambiguous")
            if(NexusAcquiredOrganization.sourceNamingAuthority(c,account,pin)!=authority)
                return@withObjectLock outcome("RETRY","Video identity changed before group authorization")
            // Fence concurrent cleanup and playback over the complete
            // exact roster while the durable group claim is installed.
            val leases=ArrayList<FgActiveOriginalUse.Lease>()
            try{
                for(member in plan.members.sortedBy{it.pin.objectId}){
                    active(stop)
                    if(NexusCloudOperations.pendingConflicts(c,account,listOf(member.pin.path,member.target))||
                        conflicts(c,account,member.pin.path,member.pin.objectId)||conflicts(c,account,member.target))
                        return@withObjectLock outcome("RETRY","A participant already has an unresolved operation")
                    leases.add(FgActiveOriginalUse.tryDelete(c,account,member.pin.path,member.pin.objectId)
                        ?:return@withObjectLock outcome("RETRY","A video or subtitle companion is actively in use"))
                }
                if(plan.members.any{locate(cloud,account,it).where!=Location.SOURCE||
                        NexusCloudOperations.pendingConflicts(c,account,listOf(it.pin.path,it.target))}||!folders(cloud,plan)||
                    NexusAcquiredOrganization.sourceNamingAuthority(c,account,pin)!=authority)
                    return@withObjectLock outcome("RETRY","Exact group changed before the durable claim")
                Store(c).use{it.insert(j)}
            }finally{leases.asReversed().forEach{it.close()}}
            run(c,cloud,plan,stop)
        }
    }
    /** Recover one journal through the existing ordinary Automation turn,
     * even if the primary already moved and its old catalogue row vanished. */
    fun recoverNext(c:Context,account:String,stop:()->Boolean):Int{
        val j=Store(c).use{it.due(account)}?:return 0
        val plan=parse(j)
        return NexusPublicationLock.withObjectLock(c.filesDir,"subtitle-organization",account+":"+plan.primary.pin.objectId,{stop()}){
            val latest=Store(c).use{it.active(account,plan.primary.pin.objectId)}?:return@withObjectLock 0
            val result=run(c,FgTeraboxClient.forScope(c,account),parse(latest),stop)
            if(result.state=="COMPLETE"&&result.destination.isNotBlank())1 else 0
        }
    }
    fun resume(c:Context,account:String,primaryId:Long,stop:()->Boolean):NexusAcquiredOrganization.Outcome?{
        if(Store(c).use{it.active(account,primaryId)}==null)return null
        return NexusPublicationLock.withObjectLock(c.filesDir,"subtitle-organization",account+":"+primaryId,{stop()}){
            val latest=Store(c).use{it.active(account,primaryId)}?:return@withObjectLock null
            run(c,FgTeraboxClient.forScope(c,account),parse(latest),stop)
        }
    }
    private fun run(c:Context,cloud:FgTeraboxClient,p:Plan,stop:()->Boolean):NexusAcquiredOrganization.Outcome{
        fun retry(reason:String):NexusAcquiredOrganization.Outcome{
            Store(c).use{it.state(p.json,"PENDING")};return outcome("RETRY",reason)
        }
        fun finish(state:String):NexusAcquiredOrganization.Outcome{
            Store(c).use{it.state(p.json,state)}
            return if(state=="COMPLETE")outcome("COMPLETE",destination=p.primary.target)else outcome("RETRY","Previous naming authority changed; companion originals restored")
        }
        fun move(member:Member,from:FgCloudRevision.Selection,to:String,directoryId:Long,authorized:()->Boolean):Boolean{
            if(NexusCloudOperations.pendingConflicts(c,p.account,listOf(member.pin.path,member.target)))return false
            // The primary object is already leased for this group turn.
            // Each subtitle also holds its own exact exclusive active-use
            // lease while its path changes.
            val lease=if(from.objectId==p.primary.pin.objectId)null else
                FgActiveOriginalUse.tryDelete(c,p.account,from.path,from.objectId)?:return false
            try{
                val selected=NexusCloudOperations.Remote(p.account,from.objectId,from.path,from.size,checkNotNull(from.md5))
                val receipt=NexusCloudOperations.move(c,selected,parent(to),name(to),automatic=true,recoverAutomatically=true,
                    expectedDestinationId=directoryId,allowVerifiedPriorMove=true,subtitleGroupKey=p.json.getString("key"),canProceed={
                        !stop()&&!Thread.currentThread().isInterrupted&&folders(cloud,p)&&authorized()&&
                            runCatching{from.requireDetails(cloud.selectedFileMetadata(from.path));true}.getOrDefault(false)
                    })
                return receipt.state=="MOVED"
            }finally{lease?.close()}
        }
        try{
            active(stop)
            if(!folders(cloud,p))return retry("Subtitle group destination or original folder identity changed")
            val primary=locate(cloud,p.account,p.primary)
            if(primary.where==Location.UNAVAILABLE)return retry("Exact primary video location is unresolved")
            val primaryPin=checkNotNull(primary.pin)
            val groupLease=FgActiveOriginalUse.tryDelete(c,p.account,primaryPin.path,primaryPin.objectId)
                ?:return retry("The video is currently in use")
            groupLease.use{
            if(primary.where==Location.TARGET){
                if(p.members.any{locate(cloud,p.account,it).where!=Location.TARGET||
                    NexusCloudOperations.pendingConflicts(c,p.account,listOf(it.pin.path,it.target))})
                    return retry("Awaiting exact verification of all relocated subtitle companions")
                if(!checkedGroupRoster(c,cloud,p,stop))return retry("New conflicting subtitle content appeared during relocation")
                return finish("COMPLETE")
            }
            fun authority()=NexusAcquiredOrganization.sourceNamingAuthority(c,p.account,p.primary.pin)==p.authority
            if(!authority()){
                // The video still has its original path. If its classification
                // changed, restore only already moved, exact known subtitles.
                for(member in p.members.dropLast(1).asReversed()){
                    active(stop)
                    val at=locate(cloud,p.account,member)
                    if(at.where==Location.UNAVAILABLE)return retry("Exact companion location is unresolved before restoration")
                    if(at.where==Location.TARGET&&!move(member,checkNotNull(at.pin),member.pin.path,p.sourceId){
                            locate(cloud,p.account,p.primary).where==Location.SOURCE
                        })return retry("Awaiting exact restoration of the previous subtitle group")
                }
                return finish("CANCELED")
            }
            for(member in p.members.dropLast(1)){
                active(stop)
                val at=locate(cloud,p.account,member)
                if(at.where==Location.UNAVAILABLE)return retry("Exact subtitle companion location is unresolved")
                if(at.where==Location.SOURCE&&!move(member,checkNotNull(at.pin),member.target,p.targetId,::authority))
                    return retry("Awaiting exact subtitle companion relocation")
            }
            if(!authority()||!checkedGroupRoster(c,cloud,p,stop))return retry("Subtitle group evidence changed before primary relocation")
            val epochSource=cloud.directoryObservationEpoch(p.account,p.sourceFolder)
            val epochTarget=cloud.directoryObservationEpoch(p.account,p.targetFolder)
            if(p.members.dropLast(1).any{locate(cloud,p.account,it).where!=Location.TARGET||
                    NexusCloudOperations.pendingConflicts(c,p.account,listOf(it.pin.path,it.target))})
                return retry("Exact companion destinations require reconciliation")
            if(!move(p.primary,checkNotNull(primary.pin),p.primary.target,p.targetId){
                    authority()&&cloud.directoryObservationEpoch(p.account,p.sourceFolder)==epochSource&&
                        cloud.directoryObservationEpoch(p.account,p.targetFolder)==epochTarget
                })return retry("Awaiting verified primary video relocation")
            if(p.members.any{locate(cloud,p.account,it).where!=Location.TARGET||
                    NexusCloudOperations.pendingConflicts(c,p.account,listOf(it.pin.path,it.target))})
                return retry("Subtitle group final paths are unresolved")
            return finish("COMPLETE")
            }
        }catch(e:InterruptedIOException){throw e}
        catch(e:InterruptedException){Thread.currentThread().interrupt();throw InterruptedIOException("Subtitle organization paused")}
        catch(_:Exception){return retry("Subtitle group needs technical reconciliation")}
    }
}
