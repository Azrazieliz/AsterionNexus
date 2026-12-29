package com.ailm.android.runtime

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real, local preference supervision from the user's explicit signed -100..100 scores.
 *
 * Two complementary learners:
 * - Retractable per-Fusion-feature residuals (subject/theme preferences).
 * - Retractable ridge regression on measurable *image pixel features*
 *   (lightness, palette, detail and spatial composition).
 *
 * Neither changes canonical IDs, RT classifications, originals or the native
 * model's weights. Prediction includes evidence and sample-size confidence.
 */
internal class ArtworkPreferenceLearning(private val prefs: SharedPreferences) {
    private val canonical = Regex("^[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*$")
    private val modelKey = "visual_ridge_model_v1"

    data class Evidence(
        val points: Double,
        val matchingTags: Int,
        val establishedTags: Int,
        val maximumTagVotes: Int,
    )
    data class VisualEvidence(
        val points: Double,
        val confidence: Double,
        val examples: Int,
    )

    fun evidence(features: Collection<String>,maximumAdjustment:Double=15.0): Evidence {
        require(maximumAdjustment in 0.0..100.0)
        val votes = features.asSequence().filter(canonical::matches)
            .distinct().mapNotNull { id ->
                val count = prefs.getInt("count_" + id, 0)
                if (count <= 0) null else count to
                    (prefs.getFloat("sum_" + id, 0f).toDouble() / (count + 4.0))
            }.toList()
        if (votes.isEmpty()) return Evidence(0.0, 0, 0, 0)
        return Evidence(
            points = votes.map { it.second }.average().coerceIn(-maximumAdjustment, maximumAdjustment),
            matchingTags = votes.size,
            establishedTags = votes.count { it.first >= 3 },
            maximumTagVotes = votes.maxOf { it.first },
        )
    }

    fun adjustment(features: Collection<String>): Double = evidence(features).points
    fun examples(): Int = prefs.getInt("examples", 0).coerceAtLeast(0)

    data class FeaturePreference(val id:String,val votes:Int,val meanDifference:Double)
    fun revision():Long=prefs.getLong("feature_revision",0L)
    /** Persisted sufficient statistics from all explicit ratings, including
     * lower ratings and revised/cleared examples. No catalogue read. */
    fun establishedFeatures():List<FeaturePreference> = synchronized(prefs){
        prefs.getStringSet("feature_ids",emptySet()).orEmpty().filter(canonical::matches).mapNotNull{id->
            val count=prefs.getInt("count_"+id,0)
            if(count<3)null else FeaturePreference(id,count,prefs.getFloat("sum_"+id,0f)/count.toDouble())
        }.sortedWith(compareByDescending<FeaturePreference>{kotlin.math.abs(it.meanDifference)*it.votes/(it.votes+4.0)}
            .thenBy{it.id})
    }

    /** One immutable local model for a page. Parsing all coefficients for
     * every candidate made a sparse gallery scan needlessly expensive. */
    fun visualPredictor(): (List<Double>) -> VisualEvidence {
        val model = readVisualModel()
        return { features ->
            val prediction = ArtworkVisualPreferenceModel.predict(model, features)
            VisualEvidence(prediction.adjustment,prediction.confidence,prediction.trainingExamples)
        }
    }

    fun visualEvidence(features: List<Double>): VisualEvidence = visualPredictor()(features)

    /** Both channels describe the same retained owner-preference revision. */
    fun predictionEvidence(tags:Collection<String>, pixels:List<Double>,maximumTagAdjustment:Double=15.0):Pair<Evidence,VisualEvidence> =
        synchronized(prefs) { evidence(tags,maximumTagAdjustment) to visualEvidence(pixels) }

    private fun readJsonList(array: JSONArray?): List<Double> {
        if (array == null) return emptyList()
        val result = (0 until array.length()).map { index ->
            array.optDouble(index, Double.NaN)
        }
        return result.takeIf { it.all(Double::isFinite) }.orEmpty()
    }

    private fun readVisualModel(): ArtworkVisualPreferenceModel.TrainingState {
        val raw = prefs.getString(modelKey, null) ?: return ArtworkVisualPreferenceModel.TrainingState()
        val json = runCatching { JSONObject(raw) }.getOrNull()
            ?: return ArtworkVisualPreferenceModel.TrainingState()
        val a = readJsonList(json.optJSONArray("gram"))
        val b = readJsonList(json.optJSONArray("target"))
        val c = readJsonList(json.optJSONArray("coefficients"))
        val n = ArtworkVisualPreferenceModel.WEIGHTS
        if (a.size != n * n || b.size != n || c.size != n) {
            return ArtworkVisualPreferenceModel.TrainingState()
        }
        return ArtworkVisualPreferenceModel.TrainingState(
            examples = json.optInt("examples", 0).coerceAtLeast(0),
            gram = a.toDoubleArray(),
            target = b.toDoubleArray(),
            coefficients = c.toDoubleArray(),
        )
    }

    private fun visualModelJson(state: ArtworkVisualPreferenceModel.TrainingState): String =
        JSONObject()
            .put("examples", state.examples)
            .put("gram", JSONArray(state.gram.toList()))
            .put("target", JSONArray(state.target.toList()))
            .put("coefficients", JSONArray(state.coefficients.toList()))
            .toString()

    /** A saved manual edit can retract its own now-invalid contribution
     * even if another model is selected or current observations are absent.
     * An unchanged historical sample is not deleted merely for being old. */
    fun retractSupersededEdit(imageId:Int,newScore:Int,sourceReplaced:Boolean,currentRevision:String?)=synchronized(prefs){
        require(imageId>0&&PersonalRating.isInput(newScore))
        val old=prefs.getString("image_$imageId",null)?.let{runCatching{JSONObject(it)}.getOrNull()}
            ?:return@synchronized
        val revision=old.optString("sourceRevision").takeIf{it.isNotBlank()}
        if(newScore==PersonalRating.UNRATED||sourceReplaced||old.optInt("stars",PersonalRating.UNRATED)!=newScore||
            (revision!=null&&currentRevision!=null&&revision!=currentRevision)){
            revise(imageId,PersonalRating.UNRATED,null,emptyList(),reusePriorVisual=false)
        }
    }

    /**
     * Every image has exactly one retractable contribution: updating a rating,
     * clearing it or correcting its tags cannot double-count manual evidence.
     * Persist after recomputing the small visual regressor, not per gallery scan.
     */
    fun revise(
        imageId: Int,
        stars: Int,
        baseline: Int?,
        features: Collection<String>,
        visualFeatures: List<Double> = emptyList(),
        reusePriorVisual:Boolean = true,
        sourceRevision:String?=null,
    ) = synchronized(prefs) {
        require(imageId > 0 && PersonalRating.isInput(stars) &&
            (sourceRevision==null||sourceRevision.matches(Regex("[a-f0-9]{64}"))))
        val key = "image_$imageId"
        val old = prefs.getString(key, null)?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val corrections = linkedMapOf<String, Pair<Int, Double>>()
        fun change(ids: List<String>, amount: Int, residual: Double) {
            for (id in ids.filter(canonical::matches).distinct()) {
                val before = corrections[id] ?: (0 to 0.0)
                corrections[id] = (before.first + amount) to
                    (before.second + amount * residual)
            }
        }

        val oldManual = old?.optInt("stars", PersonalRating.UNRATED) ?: PersonalRating.UNRATED
        val oldBase = old?.optInt("baseline", PersonalRating.UNRATED) ?: PersonalRating.UNRATED
        val oldDifference = (oldManual - oldBase).toDouble()
        val oldTags = old?.optJSONArray("features")?.let { list ->
            (0 until list.length()).map(list::optString)
        }.orEmpty()
        val oldVisual = readJsonList(old?.optJSONArray("visual"))
        val oldLabelValid = PersonalRating.isScore(oldManual) && PersonalRating.isScore(oldBase)
        if (oldLabelValid && oldTags.isNotEmpty()) change(oldTags, -1, oldDifference)

        val validLabel = PersonalRating.isScore(stars) && baseline != null && PersonalRating.isScore(baseline)
        val currentTags = features.filter(canonical::matches).distinct().sorted()
        val currentVisual = when {
            ArtworkVisualPreferenceModel.valid(visualFeatures) -> visualFeatures
            reusePriorVisual&&sourceRevision!=null&&old?.optString("sourceRevision")==sourceRevision&&
                baseline==oldBase&&ArtworkVisualPreferenceModel.valid(oldVisual)->oldVisual
            else -> emptyList()
        }
        val tagValid = validLabel && currentTags.isNotEmpty()
        val visualValid = validLabel && ArtworkVisualPreferenceModel.valid(currentVisual)
        if (old != null && validLabel && stars == oldManual && baseline == oldBase &&
            oldTags == currentTags && oldVisual == currentVisual&&
            (sourceRevision==null||old.optString("sourceRevision")==sourceRevision)) return@synchronized
        if (old == null && !tagValid && !visualValid) return@synchronized
        if (tagValid) change(currentTags, 1, (stars - baseline!!).toDouble())

        var model = readVisualModel()
        if (oldLabelValid && ArtworkVisualPreferenceModel.valid(oldVisual)) {
            model = ArtworkVisualPreferenceModel.update(
                model, oldVisual, oldDifference, -1)
        }
        if (visualValid) {
            model = ArtworkVisualPreferenceModel.update(
                model, currentVisual, (stars - baseline!!).toDouble(), 1)
        }
        val edit = prefs.edit()
        val activeFeatures=prefs.getStringSet("feature_ids",emptySet()).orEmpty().toMutableSet()
        for ((id, delta) in corrections) {
            val count = (prefs.getInt("count_$id", 0) + delta.first).coerceAtLeast(0)
            val sum = prefs.getFloat("sum_$id", 0f).toDouble() + delta.second
            edit.putInt("count_$id", count)
                .putFloat("sum_$id", if (count == 0) 0f else sum.toFloat())
            if(count>0)activeFeatures.add(id)else activeFeatures.remove(id)
        }
        edit.putStringSet("feature_ids",activeFeatures)
        edit.putLong("feature_revision",Math.addExact(revision(),1L))
        val currentValid = tagValid || visualValid
        if (currentValid) {
            edit.putString(key, JSONObject()
                .put("stars", stars)
                .put("baseline", baseline)
                .put("features", JSONArray(if (tagValid) currentTags else emptyList<String>()))
                .put("visual", JSONArray(if (visualValid) currentVisual else emptyList<Double>()))
                .apply{if(sourceRevision!=null)put("sourceRevision",sourceRevision)}
                .toString())
        } else edit.remove(key)
        edit.putString(modelKey, visualModelJson(model))
        check(edit.putInt("examples", (examples() +
            (if (currentValid) 1 else 0) -
            (if (old == null) 0 else 1)).coerceAtLeast(0))
            .commit()){"Personal preference update could not be retained"}
    }
}
