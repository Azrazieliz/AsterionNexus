package com.asterion.nexus

import android.content.Context
import android.content.Intent
import com.azrael.galleryflow.GalleryDb
import com.azrael.pixivdumpsync.*

/** Provider-backed rows retain their exact command owners. Scanning
 * directory metadata never starts acquisition or fetches thumbnails. */
internal data class NexusFollowRow(val key:String,val title:String,val detail:String,val provider:String,val live:Boolean?,
        val toggle:((Boolean)->Unit)?=null,val backfill:(()->Unit)?=null,
        val artist:ArtistRecord?=null,val xSource:XSourceRecord?=null,val legacyArtist:ArtistRecord?=null,val xMember:XRetainedFollowingMember?=null)

internal class NexusFollowingSources(private val a:Context){
    fun syncXLive(){
        check(AppPower.enabled(a)){"Resume downloads first"}
        check(XPhotoEngine.start(a,selection=XPhotoRun.LIVE)){
            "Could not request an X live check. Check download settings."
        }
    }

    fun pixivSync(mode:SyncMode,id:String?=null,expectedOwner:String?=SessionStore.verifiedAccount(a)){
        check(AppPower.enabled(a)){"Resume downloads first"}
        check(expectedOwner!=null&&SessionStore.verifiedAccount(a)==expectedOwner){"Reconnect the original Pixiv account first"}
        val intent=Intent(a,SyncForegroundService::class.java).setAction(SyncForegroundService.ACTION_START)
            .putExtra(SyncForegroundService.EXTRA_PIXIV_ACCOUNT,expectedOwner)
            .putExtra(SyncForegroundService.EXTRA_MODE,mode.name)
            .putExtra(SyncForegroundService.EXTRA_SELECTED_ONLY,id==null)
        if(id!=null)intent.putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,id)
        PixivForegroundAdmission.launch(a,intent,expectedOwner)
    }
    fun read(provider:String,window:NexusFollowingWindow<NexusFollowRow>,owner:String?,focus:String?,current:()->Unit){
        when(provider){
            "ARTWORK"->AppDb(a).use{db->
                db.visitArtistDirectory{artist->
                    current()
                    val legacy=artist.pixivAccount.isBlank()
                    val id=if(legacy)"pixiv:legacy:"+artist.userId else "pixiv:"+artist.pixivAccount+":"+artist.userId
                    val title=artist.label?.takeIf{it.isNotBlank()}?:("Artist "+artist.userId)
                    window.offer(title,id,artist.userId){
                        if(legacy)NexusFollowRow(id,title,"Retained legacy subscription · account not established",
                            provider,null,legacyArtist=artist)
                        else NexusFollowRow(id,title,artist.lastError?:artist.archiveStatus,provider,
                            artist.selected&&artist.liveEnabled,
                            {enabled->AppDb(a,artist.pixivAccount).use{it.setArtistSync(artist.userId,enabled)};if(enabled)Scheduler.ensure(a)},
                            {pixivSync(SyncMode.BACKFILL,artist.userId,artist.pixivAccount)},artist=artist)
                    }
                }
            }
            "X"->XPhotoQueue(a).use{queue->
                if(owner==null)queue.visitSources(target=focus){source->
                    current()
                    val id="x:"+source.url
                    val title="@"+source.handle
                    window.offer(title,id,source.userId.orEmpty()){
                        NexusFollowRow(id,title,source.error?:"Local public X tracking",provider,
                            source.enabled&&source.liveEnabled,
                            {enabled->XPhotoQueue(a).use{it.setMode(source.url,"live_enabled",enabled)};XPhotoScheduler.ensure(a)},
                            {check(AppPower.enabled(a)){"Resume downloads first"};XPhotoEngine.startSourceBackfill(a,source.url)},
                            xSource=source)
                    }
                    true
                }else checkNotNull(queue.visitRetainedFollowing(owner){member->
                    current()
                    val id="x:account:"+owner+":"+member.userId
                    val title="@"+member.observedHandle
                    window.offer(title,id,member.userId){
                        val observed=member.localSource?:XSourceRecord("https://x.com/i/user/"+member.userId,
                            member.observedHandle,null,false,"observed",null,0L,false,false,false,member.userId)
                        NexusFollowRow(id,title,"Retained account observation · not a live session",
                            provider,null,xSource=observed,xMember=member)
                    }
                })
            }
            "COMICS"->ChapterQueue(a).use{queue->
                queue.visitSeries{job->
                    current()
                    val id="comic:"+job.id
                    window.offer(job.title,id){
                        NexusFollowRow(id,job.title,job.error?:job.state,provider,job.syncEnabled,
                            {enabled->ChapterQueue(a).use{it.setSync(job.id,enabled)};if(enabled)ChapterRecovery.ensure(a)},
                            {check(AppPower.enabled(a)){"Resume downloads first"}
                                ChapterArchives.resume(a,job.id)})
                    }
                }
            }
            "COSPLAY"->GalleryDb(a).use{db->
                var after:GalleryDb.DirectoryKey?=null
                while(true){
                    current()
                    val group=db.directoryPage("",after,96,false)
                    for(entity in group.rows){
                        // Site registrations and individual albums stay in the
                        // gallery specialist, not in the creator directory.
                        if(!entity.selected||CosplayGalleryVisibility.hasGalleryCards(entity.kind))continue
                        val id="gallery:"+entity.source.wireName+":"+entity.entityId
                        window.offer(entity.displayName,id){
                            NexusFollowRow(id,entity.displayName,entity.lastError?:"Gallery account",provider,entity.liveEnabled)
                        }
                    }
                    if(!group.next)break
                    val last=group.rows.last()
                    after=GalleryDb.DirectoryKey(last.displayName,last.source.wireName,last.entityId,false)
                }
            }
            "PERFORMERS"->NameWatchDb(a).use{db->
                db.visitDirectory{watch->
                    current()
                    val id="tracked:"+watch.id
                    window.offer(watch.name,id){
                        NexusFollowRow(id,watch.name,watch.lastError?:watch.historyError?:
                            if(watch.source.isBlank())"Name matches · unverified" else "Saved profile · verify attribution in its specialist",
                            provider,null)
                    }
                }
            }
            "KOIKATSU"->KoikatsuFollowDb(a).use{db->
                db.visitDirectory{follow->
                    current()
                    val id="asset:"+follow.name
                    window.offer(follow.name,id){
                        NexusFollowRow(id,follow.name,follow.error?:"Character asset account",provider,follow.enabled&&follow.live)
                    }
                }
            }
        }
    }
 }
