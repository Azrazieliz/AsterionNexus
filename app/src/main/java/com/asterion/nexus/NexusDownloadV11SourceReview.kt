package com.asterion.nexus

import android.content.Context
import org.json.JSONObject
import kotlin.math.sqrt

/** Removal is a recommendation, never an acquisition or deletion policy.
 * Evaluate actual distinct rated originals with independently certified
 * source bindings; neither a predicted rating nor an outage is feedback. */
internal object NexusDownloadV11SourceReview {
    data class Recommendation(val key:String,val label:String,val module:String,val kind:String,
                              val poorlyRated:Int,val rated:Int,val evidenceIds:List<String>,
                              val followSource:String?=null,val followProfile:String?=null,val followId:String?=null)
    private data class Target(val key:String,val label:String,val module:String,val kind:String,val followSource:String?=null,val followProfile:String?=null,val followId:String?=null)
    private data class Ratings(val seen:MutableSet<String> = hashSetOf(),
                               val cohorts:MutableMap<String,MutableList<NexusPersonalUnderstanding.ExactCurrentRating>> = linkedMapOf())
    private data class Cached(val account:String,val revision:Long,val time:Long,val value:List<Recommendation>)
    @Volatile private var cached:Cached?=null
    private fun meta(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    /** Require positive evidence that low ratings predominate (95% Wilson
     * lower bound > half). A lone disappointing work is not a pattern. */
    internal fun clearlyPredominant(bad:Int,count:Int):Boolean{
        if(count==0)return false
        val z=1.959963984540054
        val p=bad.toDouble()/count
        val d=z*z/count
        return (p+d/2-z*sqrt((p*(1-p)+d/4)/count))/(1+d)>0.5
    }
    fun suggestions(c:Context):List<Recommendation>{
        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser.orEmpty()
        if(account.isBlank())return emptyList()
        val revision=NexusPersonalUnderstanding.genuineRatingRevision(c)
        val now=System.currentTimeMillis()
        cached?.let{previous->if(previous.account==account&&previous.revision==revision&&now-previous.time<60_000L)return previous.value}
        val groups=linkedMapOf<String,Pair<Target,Ratings>>()
        fun remember(target:Target,cohort:String,rating:NexusPersonalUnderstanding.ExactCurrentRating){
            val rows=groups.getOrPut(target.key){target to Ratings()}.second
            if(rows.seen.add(rating.sha))rows.cohorts.getOrPut(cohort){mutableListOf()}.add(rating)
        }
        NexusDownloadV11Store(c).use{store->
            val monitored=store.objectives().filter{it.enabled&&it.action==NexusDownloadV11SubjectPolicy.MONITOR}.groupBy{it.module}
            var after=""
            while(true){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Source review stopped")
                val page=NexusPersonalUnderstanding.exactCurrentRatings(c,after,128)
                if(page.isEmpty())break
                for(rating in page){
                    val proven=store.ratedProvenance(rating.sha,account)
                    for(row in proven){
                        val source=row.source
                        if(!source.enabled)continue
                        if(NexusDownloadV11SourceFrontier.registered(source))
                            remember(Target("site:"+source.module+":"+source.id,source.title,source.module,"Website"),row.workIdentity,rating)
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
                                    if(following)remember(Target("artist:$platform:$artistId",name,source.module,"Artist"),row.workIdentity,rating)
                                    else{
                                        val exact=if(platform=="Pixiv")artistId else artist.takeIf{it.matches(Regex("[A-Za-z0-9_]{1,15}"))}
                                        if(exact!=null)remember(Target("follow:$platform:$artistId",name,source.module,"Artist",source.id,exact,artistId),row.workIdentity,rating)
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
                after=page.last().sha
            }
        }
        if(NexusPersonalUnderstanding.genuineRatingRevision(c)!=revision)return emptyList()
        val result=groups.values.mapNotNull{(target,ratings)->
            // A multipage work is one cohort; duplicate byte identities
            // contributed only once even if observed on multiple mirrors.
            val positive=target.followSource!=null
            val consistent=ratings.cohorts.values.count{cohort->
                val average=cohort.map{it.score}.average()
                if(positive)average>50.0 else average < -50.0
            }
            if(!clearlyPredominant(consistent,ratings.cohorts.size))null
            else Recommendation(target.key,target.label,target.module,target.kind,consistent,ratings.cohorts.size,
                ratings.cohorts.values.flatten().map{it.eventId}.distinct(),target.followSource,target.followProfile,target.followId)
        }.sortedWith(compareByDescending<Recommendation>{it.poorlyRated.toDouble()/it.rated}.thenByDescending{it.rated}.thenBy{it.key})
        cached=Cached(account,revision,now,result)
        return result
    }
}
