package com.ailm.android.runtime

import android.os.CancellationSignal
import java.io.File

/**
 * Same-process Nexus bridge. A port only verifies a selected signed .asterion
 * edition; Core retains control of originals, generation, cursors and writes.
 */
interface CoreOwnerArtworkAnalysis {
    data class Ref(val edition: String, val authority: Long) {
        init { require(edition.matches(Regex("[a-f0-9]{64}")) && authority > 0) }
        internal fun encode() = "$edition:$authority"
    }
    sealed interface Selection {
        data object Unselected : Selection
        data object Held : Selection
        data class Selected(val ref: Ref) : Selection
    }
    data class Original(val file: File, val sha: String, val bytes: Long, val mime: String,
                        val reviewedConceptExamples: String? = null,
                        val reviewedConceptSnapshot: ConceptSnapshot? = null,
                        /** Current Core catalogue row; never supplied by a
                         * raw studio/request that cannot commit a page. */
                        val analysisImageId:Int? = null)
    /** Immutable exact reviewed rows are shared across ordinary observations.
     * Only the compact population moments change after an unlabelled original. */
    data class ConceptSnapshot(val reviewedRows:String,val reviewDigest:String,val population:String){
        fun wire()="""{"examples":$reviewedRows,"reviewDigest":"$reviewDigest","population":$population}"""
    }
    data class Tag(val id: String, val confidence: Double)
    data class KnowledgePin(val namespace:String,val revision:String,val sha:String)
    data class RecognizedSubject(val identity:String,val name:String,val seriesCode:String,val seriesName:String,
                                 val prominence:Double,val knowledge:KnowledgePin)
    data class NativeRoute(val taxonomy:KnowledgePin,val subjects:List<RecognizedSubject>,val originalCharacter:Boolean=false,val scenery:Boolean=false){
        init{require(!(originalCharacter&&scenery)&&(if(originalCharacter||scenery)subjects.isEmpty() else subjects.isNotEmpty()))}
    }

    data class Result(
        val edition: String, val sourceSha: String, val receiptSha: String,
        val tags: List<Tag>, val aesthetic: Double?, val abstained: Boolean,
        val nativeRecognition: String? = null,
        val nativeRoute: NativeRoute? = null,
    )

    /** Never equate an unreadable retained selection with no selection. */
    fun selected(): Selection

    /** Validate the exact Knowledge revisions used for native automatic filing.
     * Legacy analysis and mere observation do not grant this route. */
    fun routeCurrent(ref:Ref,route:NativeRoute):Boolean = false
    fun usesNativeRecognition(ref:Ref):Boolean = false
    /** An ordinary raw-only producer can declare actual platform-decoder
     * support independently of the signed original format contract.
     * Null means the ordinary route is not active; a non-null result with
     * null MIME means the active route actually could not decode a static
     * raster. This cannot grant any canonical recognition authority. */
    data class OrdinaryRasterAdmission(val mime:String?)
    fun ordinaryRasterAdmission(ref:Ref,file:File,signal:CancellationSignal,current:()->Unit):OrdinaryRasterAdmission?=null

    /** Digest of the actual current accepted K01/K07 roster for this exact
     * producer. A missing/unavailable roster is not an empty catalog. */
    fun recognitionRoster(ref:Ref):String? = null
    data class CanonicalIdentity(val id:String,val name:String,val seriesCode:String,val seriesName:String)
    /** Read explicit owner-selected identity names/IDs only from active
     * signed K07, rejecting ambiguous aliases/primary-series relationships. */
    fun reviewedIdentities(ref:Ref,values:List<String>):List<CanonicalIdentity>? = null
    fun reviewedRating(ref:Ref,term:String):String? = null
    data class ReviewedField(val term:String,val name:String,val scope:String,val signedTermPin:String?)
    /** Validate a proposed observed term directly against the current signed K07. */
    fun reviewedField(ref:Ref,term:String):ReviewedField? = null

    /** Read actual retained E08 pixels and exact subject mask; no new
     * inference and no approximate crop or reconstructed owner observation. */
    fun reviewSubjectFrame(ref:Ref,retained:RetainedLearning,index:Int,signal:CancellationSignal,current:()->Unit):IntArray? = null



    /** Checks the exact signed package, limits, and native role. Returns the
     * verified original-byte grant for this revision, without opening art. */
    fun verify(ref: Ref, signal: CancellationSignal, current: () -> Unit): Long

    /** Recover only actual retained visual features from a prior exact
     * source-bound native result. Null means the retained native observation
     * no longer exists; transient/resource failures must remain retryable. */
    data class RetainedLearning(val proof:String,val evidence:String)
    fun recoverNativeLearning(ref:Ref,retained:RetainedLearning,signal:CancellationSignal,current:()->Unit):String? = null

    /** Runs the exact real native analysis against the Core-owned staged original. */
    fun analyze(ref: Ref, original: Original, signal: CancellationSignal, current: () -> Unit): Result
}

/** The absent ordinary route is distinct from an active ordinary producer
 * declining a source. The signed decoder's current coverage remains exact. */
internal object CoreE08OriginalAdmission {
    fun mime(ordinary:CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission?,signedDecoder:()->String?):String? =
        if(ordinary!=null)ordinary.mime?.takeIf{it.startsWith("image/")&&it.length>6}
        else signedDecoder()?.takeIf{it in setOf("image/png","image/jpeg","image/webp")}
}
