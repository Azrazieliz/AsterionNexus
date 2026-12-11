package com.azrael.pixivdumpsync

import java.text.Normalizer
import java.util.Locale

/** Prevent a two-letter/generic query from masquerading as a unique model.
 * Multi-word, deliberately selected creator names can still be tracked even
 * when their profiles are outside the supported provider network.
 */
internal object PerformerFollowPolicy {
    private val generic=setOf(
        "model","models","girl","girls","woman","women","porn","video",
        "videos","unknown","test","sample","artist","performer"
    )
    /** Unverified name watches require a distinctive multi-word identity.
     * A random, single long token is not evidence of a real human performer.
     * Single-word stage names can still be VERIFIED from a real first-party
     * profile; they cannot create false name-only video associations. */
    fun canTrackUnverified(raw:String):Boolean {
        if(!permittedName(raw))return false
        val terms=Normalizer.normalize(raw.trim(),Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter{it.isNotBlank()}
        return terms.size in 2..6 && terms.distinct().size==terms.size &&
            terms.all{word->word.length>=2 &&
                word.any{it.isLetter()} && word !in generic}
    }

    /** Profile-attributed originals already carry first-party provenance.
     * Their video titles need not repeat the performer's full name.
     * Title-only search candidates still require the exact ordered name.
     */
    fun visibleVideoTitle(name:String,title:String,profileAttested:Boolean):Boolean =
        profileAttested || SearchExactness.matchesPhrase(name,title)

    /** Shared eligibility for live capture and the retained review pane.
     * A publisher article is identity context only, never a video source. */
    fun eligibleVideo(title:String,url:String):Boolean =
        !IndexedMediaQuality.navigationTitle(title) &&
            !ProviderRetirement.isRetired(url) &&
            com.asterion.videoflow.VideoSiteProfiles.isVideoPage(url) &&
            !com.asterion.videoflow.FullLengthVideoPolicy.isExplicitPreview(title,url)

    fun visibleEvidence(watch:NameWatch,hit:SavedSearchHit,attributed:Boolean):Boolean {
        if(!permittedName(watch.name) || searchQueryKey(hit.query)!=searchQueryKey(watch.name) ||
            !eligibleVideo(hit.title,hit.url))return false
        return if(attributed){
            hit.source=="Verified profile: "+watch.source &&
                PerformerIdentity.isProfileUrl(watch.name,watch.source) &&
                com.asterion.videoflow.VideoSiteProfiles.sameProvider(watch.source,hit.url)
        }else{
            !hit.source.startsWith("Verified profile: ") &&
                (canTrackUnverified(watch.name) ||
                    PerformerIdentity.isProfileUrl(watch.name,watch.source) ||
                    PublicCreatorEvidence.isPublisherPage(watch.source)) &&
                visibleVideoTitle(watch.name,hit.title,false)
        }
    }

    fun permittedName(raw:String):Boolean {
        val name=Normalizer.normalize(raw.trim(),Normalizer.Form.NFKC)
            .replace(Regex("\\s+")," ")
        if(name.length !in 3..100 || name.contains("://") ||
            name.contains('@') || name.contains('/') ||
            name.any{it.isISOControl()})return false
        val terms=name.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter{it.isNotBlank()}
        if(terms.isEmpty() || terms.all{it in generic})return false
        if(terms.size==1 && terms.first().length<3)return false
        // A two-character abbreviation like "JJ" is not sufficient proof of
        // identity. Multiple meaningful words, e.g. Tina Kitsune, are allowed.
        return terms.size>=2 || terms.first().length>=3
    }
}
