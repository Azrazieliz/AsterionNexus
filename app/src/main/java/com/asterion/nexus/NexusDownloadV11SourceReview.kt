package com.asterion.nexus

import android.content.Context
import org.json.JSONObject
import kotlin.math.sqrt

/** Removal is a recommendation, never an acquisition or deletion policy.
 * Evaluate actual distinct rated originals with independently certified
 * source bindings. Supported suggestions can inform this advisory, never feedback. */
internal object NexusDownloadV11SourceReview {
    data class Recommendation(val key:String,val label:String,val module:String,val kind:String,
                              val poorlyRated:Int,val rated:Int,val evidenceIds:List<String>,
                              val followSource:String?=null,val followProfile:String?=null,val followId:String?=null,
                              val suggestedCohorts:Int=0,val sourceId:String?=null,val relationshipAccount:String?=null)
    private data class Target(val key:String,val label:String,val module:String,val kind:String,val followSource:String?=null,val followProfile:String?=null,val followId:String?=null,
                              val sourceId:String?=null,val relationshipAccount:String?=null)
    private data class Rating(val sha:String,val score:Int,val personal:Boolean,val evidence:List<String>)
    private data class Ratings(val seen:MutableSet<String> = hashSetOf(),
                               val cohorts:MutableMap<String,MutableList<Rating>> = linkedMapOf())
    private data class Cached(val account:String,val revision:Long,val time:Long,val value:List<Recommendation>)
    @Volatile private var cached:Cached?=null
    private fun meta(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    /** Conservative predominance gate. For forecast-assisted advisories
     * this is only a vote-ratio requirement, not a statistical confidence
     * interval: related forecasts may share evidence. */
    internal fun clearlyPredominant(bad:Int,count:Int):Boolean{
        if(count==0)return false
        val z=1.959963984540054
        val p=bad.toDouble()/count
        val d=z*z/count
        return (p+d/2-z*sqrt((p*(1-p)+d/4)/count))/(1+d)>0.5
    }
    @Synchronized fun suggestions(c:Context):List<Recommendation>{
        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser.orEmpty()
        if(account.isBlank())return emptyList()
        val revision=NexusPersonalUnderstanding.revision(c)
        val now=System.currentTimeMillis()
        cached?.let{previous->if(previous.account==account&&previous.revision==revision&&now-previous.time<10*60_000L)return previous.value}
        val groups=linkedMapOf<String,Pair<Target,Ratings>>()
        fun remember(target:Target,cohort:String,rating:Rating){
            val rows=groups.getOrPut(target.key){target to Ratings()}.second
            if(rows.seen.add(rating.sha))rows.cohorts.getOrPut(cohort){mutableListOf()}.add(rating)
        }
        NexusDownloadV11Store(c).use{store->
            val monitored=store.objectives().filter{it.enabled&&it.action==NexusDownloadV11SubjectPolicy.MONITOR}.groupBy{it.module}
            fun observe(rating:Rating){
                    val proven=store.ratedProvenance(rating.sha,account)
                    for(row in proven){
                        val source=row.source
                        if(!source.enabled)continue
                        if(NexusDownloadV11SourceFrontier.registered(source))
                            remember(Target(NexusDownloadSourceReviewIdentity.websiteKey(source.module,source.id),
                                source.title,source.module,"Website",sourceId=source.id),row.workIdentity,rating)
                        val facts=meta(row.metadata)
                        val artistId=facts.optString("artistId")
                        val platform=facts.optString("site")
                        val artist=facts.optString("artist")
                        if(source.module=="Artworks"&&artistId.matches(Regex("[1-9][0-9]*"))&&artist.isNotBlank()&&platform in setOf("Pixiv","X")){
                            val owner=facts.optString("account").removePrefix("x:")
                            val eligible=owner.isNotBlank()&&NexusDownloadV11SourceFrontier.registered(source)
                            if(eligible)NexusDownloadV11ArtCatalogue(c).use{roster->
                                val accountCurrent=roster.latestAccount(source.id)==owner&&
                                    (platform!="Pixiv"||com.azrael.pixivdumpsync.SessionStore.verifiedAccount(c)==owner)
                                if(accountCurrent){
                                    val following=roster.hasArtist(source.id,owner,artistId)
                                    val name=if(platform=="Pixiv"&&artist==artistId) "Pixiv artist "+artistId else artist
                                    val handle=if(following&&platform=="X")roster.head(source.id,owner)?.let{
                                        roster.artistById(source.id,owner,it,artistId)?.handle
                                    }else artist
                                    val exact=if(platform=="Pixiv")artistId else handle?.takeIf{it.matches(Regex("[A-Za-z0-9_]{1,15}"))}
                                    if(exact!=null){
                                        // A recommendation follows the actual authenticated account and
                                        // exact registration, never whichever source happens to be first.
                                        val key=if(following)"artist:$platform:$artistId" else "follow:$platform:$artistId"
                                        remember(Target(key,name,source.module,"Artist",if(following)null else source.id,
                                            exact,artistId,source.id,owner),row.workIdentity,rating)
                                    }
                                }
                            }
                        }
                        for(o in monitored[source.module].orEmpty()){
                            if(NexusDownloadV11SubjectPolicy.relevance(o,row.title,row.metadata))
                                remember(Target("subject:"+o.id,o.subject,o.module,"Monitored subject"),row.workIdentity,rating)
                        }
                    }

            }
            var after=""
            val personal=hashSetOf<String>()
            while(true){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Source review stopped")
                val page=NexusPersonalUnderstanding.exactCurrentRatings(c,after,128)
                if(page.isEmpty())break
                for(rating in page){
                    personal.add(rating.sha)
                    observe(Rating(rating.sha,rating.score,true,listOf(rating.eventId)))
                }
                after=page.last().sha
            }
            // Only verified, presently valid Download originals, never an
            // exhaustive Gallery scan or previously predicted source scores.
            // The ordinary model read does not remember a displayed estimate
            // or add evidence. No autonomous rating/suggested removal feedback.
            after=""
            while(true){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Source review stopped")
                if(NexusPersonalUnderstanding.revision(c)!=revision)return emptyList()
                val page=store.readableDatabase.rawQuery("""SELECT DISTINCT o.sha FROM objects o
                    WHERE o.account=? AND o.valid=1 AND o.verified_at>0 AND o.sha>?
                    AND EXISTS(SELECT 1 FROM bindings b WHERE b.object_id=o.id AND b.verified_at>0)
                    ORDER BY o.sha LIMIT 128""",arrayOf(account,after)).use{r->
                    buildList{while(r.moveToNext())add(r.getString(0))}
                }
                if(page.isEmpty())break
                for(sha in page){
                    if(sha in personal||!sha.matches(Regex("[0-9a-f]{64}")))continue
                    val rating=try{
                        val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,true)?:continue
                        if(NexusPersonalUnderstanding.ownerRating(c,work)!=null)continue
                        val dep=NexusPersonalUnderstanding.dependencyRevision(c,work)
                        val estimate=NexusPersonalUnderstanding.predict(c,work)?:continue
                        val support=NexusPreferenceEvidence.qualified(c,work,estimate)?:continue
                        if(support.estimate.revision!=revision||estimate.evidenceReferences.isEmpty()||
                            NexusPersonalUnderstanding.dependencyRevision(c,work)!=dep)continue
                        Rating(sha,estimate.rating,false,estimate.evidenceReferences)
                    }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
                    catch(cancel:java.io.InterruptedIOException){throw cancel}
                    catch(_:Exception){continue}
                    observe(rating)
                }
                after=page.last()
            }
        }
        if(NexusPersonalUnderstanding.revision(c)!=revision)return emptyList()
        val result=groups.values.mapNotNull{(target,ratings)->
            // A multipage work is one cohort; duplicate byte identities
            // contributed only once even if observed on multiple mirrors.
            val positive=target.followSource!=null
            val effective=ratings.cohorts.values.map{cohort->cohort.filter{it.personal}.ifEmpty{cohort}}
            val suggested=effective.count{cohort->cohort.none{it.personal}}
            val consistent=effective.count{cohort->
                val average=cohort.map{it.score}.average()
                if(positive)average>50.0 else average < -50.0
            }
            if(!clearlyPredominant(consistent,ratings.cohorts.size))null
            else Recommendation(target.key,target.label,target.module,target.kind,consistent,ratings.cohorts.size,
                effective.flatten().flatMap{it.evidence}.distinct(),target.followSource,target.followProfile,target.followId,suggested,target.sourceId,target.relationshipAccount)
        }.sortedWith(compareByDescending<Recommendation>{it.poorlyRated.toDouble()/it.rated}.thenByDescending{it.rated}.thenBy{it.key})
        cached=Cached(account,revision,now,result)
        return result
    }
}

