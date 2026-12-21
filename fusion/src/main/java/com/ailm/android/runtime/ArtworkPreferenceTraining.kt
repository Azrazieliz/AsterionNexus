package com.ailm.android.runtime

import org.json.JSONObject

/** Personal learning needs a label and a previously reviewed technical
 * observation from the same authorized original. A preview is for display. */
internal object ArtworkPreferenceTraining {
    const val REVIEWED_LABEL_SQL="""SELECT p.rating,p.metadata_json
        FROM images i JOIN fusion_image_profiles p ON p.image_id=i.image_id AND p.source_uri=i.uri
        JOIN fusion_automation_state s ON s.image_id=i.image_id
        JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
        WHERE i.image_id=? AND i.active=1 AND typeof(p.rating)='integer'
            AND p.rating BETWEEN 0 AND 100
            AND f.source_modified_ms IS NOT NULL
            AND ${FusionArtworkOrder.reviewedOriginal}=1
            AND ${NexusArtworkCatalogStore.VISUAL_BINDING}
            AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
        LIMIT 1"""

    data class Label(val score:Int,val baseline:Int)
    fun label(metadata:JSONObject,saved:Int,reviewedOriginal:Boolean):Label?{
        val score=ArtworkAutomaticEvidence.currentOwnerScore(metadata,saved)?:return null
        val base=ArtworkPrecisionRatingPolicy.retainedBasis(metadata,reviewedOriginal)
            ?.takeIf{it.learnedInput}?.base?:return null
        return Label(score,base)
    }

    /** Replace a sample with current inputs. A missing pixel vector is
     * reusable only under the same already witnessed source and baseline. */
    fun teach(learning:ArtworkPreferenceLearning,imageId:Int,label:Label,sourceRevision:String,
              tags:List<String>,pixels:List<Double>){
        learning.revise(imageId,label.score,label.baseline,tags,pixels,
            reusePriorVisual=true,sourceRevision=sourceRevision)
    }
}
