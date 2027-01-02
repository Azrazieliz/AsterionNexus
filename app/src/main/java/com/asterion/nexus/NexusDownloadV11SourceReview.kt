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
    private data class Ratings(val cohorts:MutableMap<String,NexusDownloadReviewRows.Cohort> = linkedMapOf())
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
        NexusDownloadV11Store(c).use{store->
            val monitored=store.objectives().filter{it.enabled&&it.action==NexusDownloadV11SubjectPolicy.MONITOR}.groupBy{it.module}
            fun observe(rating:Rating){
                    // The ordered frontier visits an exact SHA once, so only
                    // duplicate targets within this original need a set.
                    val seen=hashSetOf<String>()
                    fun remember(target:Target,cohort:String,rating:Rating){
                        if(seen.add(target.key))groups.getOrPut(target.key){target to Ratings()}
                            .second.cohorts.getOrPut(cohort){NexusDownloadReviewRows.Cohort()}.add(rating.score,rating.personal,rating.evidence)
                    }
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
            // One indexed exact provenance frontier, including certified
            // historical originals. Query personal ratings only for this
            // page, including genuinely rated removed copies; no second full
            // Gallery scan and no global personal-identity hash set.
            while(true){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Source review stopped")
                if(NexusPersonalUnderstanding.revision(c)!=revision)return emptyList()
                val page=store.reviewOriginals(account,after,128)
                if(page.isEmpty())break
                val actual=NexusPersonalUnderstanding.exactCurrentRatings(c,page.map{it.sha}.filter{it.matches(Regex("[0-9a-f]{64}"))})
                for(item in page){
                    val sha=item.sha
                    if(!sha.matches(Regex("[0-9a-f]{64}")))continue
                    val personal=actual[sha]
                    if(personal!=null){
                        observe(Rating(sha,personal.score,true,listOf(personal.eventId)))
                        continue
                    }
                    if(!item.current)continue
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
                check(page.last().sha>after)
                after=page.last().sha
            }
        }
        if(NexusPersonalUnderstanding.revision(c)!=revision)return emptyList()
        val result=groups.values.mapNotNull{(target,ratings)->
            // A multipage work is one cohort; duplicate byte identities
            // contributed only once even if observed on multiple mirrors.
            val positive=target.followSource!=null
            val effective=ratings.cohorts.values
            val suggested=effective.count{!it.personal}
            val consistent=effective.count{cohort->if(positive)cohort.mean>50.0 else cohort.mean < -50.0}
            if(!clearlyPredominant(consistent,ratings.cohorts.size))null
            else Recommendation(target.key,target.label,target.module,target.kind,consistent,ratings.cohorts.size,
                effective.flatMap{it.evidence}.distinct(),target.followSource,target.followProfile,target.followId,suggested,target.sourceId,target.relationshipAccount)
        }.sortedWith(compareByDescending<Recommendation>{it.poorlyRated.toDouble()/it.rated}.thenByDescending{it.rated}.thenBy{it.key})
        cached=Cached(account,revision,now,result)
        return result
    }
}

