package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Objective discovery consumes applicable genuine evidence, not a closed
 * list of artistic vocabulary. A positive qualified inference is an
 * opportunity to explore, not proof of preference for an entire result,
 * a mandatory production target or authorization to obtain any original. */
internal object NexusInitiativeOpportunity {
    // Specialist domains describe the existing producer compatibility;
    // vocabulary inside each domain is open, including new observed facets.
    val domains=linkedMapOf("E01" to "Artworks","E02" to "Cosplays","E03" to "3D Assets",
        "E04" to "Artworks","E05" to "Audio","E06" to "Audio","E07" to "Books")

    private val sourceKinds=mapOf("owner-statement" to "statement","owner-feature" to "feature",
        "owner-comparison" to "comparison","matched-context-contrast" to "rating")

    fun contextPermits(scope:JSONObject):Boolean{
        // A judgement explicitly made to steer another assistant or for a
        // different purpose cannot become a Nexus creative instruction.
        // Unscoped Library appreciation can still be an optional creative
        // inspiration; actual scoped exceptions retain their conditions.
        if(scope.has("recipient")&&scope.optString("recipient")!="nexus")return false
        if(scope.has("purpose")&&scope.optString("purpose")!="creation")return false
        return true
    }
    fun references(conclusion:JSONObject):List<String>?{
        if(sourceKinds[conclusion.optString("kind")]==null||!contextPermits(conclusion.optJSONObject("context")?:JSONObject()))return null
        // Technical observations and unresolved identity/causal comparisons
        // are not owner appreciation. The upstream native Knowledge
        // conclusion classifies these independently.
        val strength=conclusion.optDouble("strength",Double.NaN)
        val confidence=conclusion.optDouble("confidence",Double.NaN)
        if(!strength.isFinite()||strength<=0.0||!confidence.isFinite()||confidence<=0.0||
            conclusion.optInt("support")<=conclusion.optInt("contradiction"))return null
        if(listOf("role","key","value").any{conclusion.optString(it).isBlank()})return null
        val ids=conclusion.optJSONArray("evidenceReferences")?:return null
        val references=(0 until ids.length()).map(ids::getString).distinct()
        // A genuine explicit statement or feature judgement can be useful
        // on its own. Weak positive evidence remains optional exploration.
        return references.takeIf{it.isNotEmpty()&&it.all{value->value.isNotBlank()}}
    }
    fun evidenceMatches(conclusion:JSONObject,evidence:JSONArray):Boolean {
        val references=references(conclusion)?:return false
        val kind=sourceKinds[conclusion.optString("kind")]?:return false
        val actual=(0 until evidence.length()).map(evidence::getJSONObject)
        return actual.size==references.size&&actual.map{it.optString("id")}.toSet()==references.toSet()&&
            actual.all{it.optBoolean("active")&&it.optString("kind")==kind}
    }
    fun scopeIdentity(profile:String,domain:String,conclusion:JSONObject):JSONObject {
        val relationships=conclusion.optJSONArray("relationships")?:JSONArray()
        val exact=(0 until relationships.length()).map{NexusCorpusProtocol.canonical(relationships.getJSONObject(it))}.distinct().sorted()
        return JSONObject().put("profile",profile).put("domain",domain)
            .put("role",conclusion.getString("role")).put("key",conclusion.getString("key"))
            .put("value",conclusion.getString("value")).put("context",conclusion.optJSONObject("context")?:JSONObject())
            .put("relationships",JSONArray(exact))
    }
    fun direction(conclusion:JSONObject):String{
        val direction=StringBuilder("Explore an independently originated interpretation informed by ")
            .append(conclusion.getString("role")).append(" / ").append(conclusion.getString("key"))
            .append(": ").append(conclusion.getString("value"))
        val relationships=conclusion.optJSONArray("relationships")?:JSONArray()
        if(relationships.length()>0)direction.append(" within the observed combination ").append(relationships)
        val scope=conclusion.optJSONObject("context")?:JSONObject()
        if(scope.length()>0)direction.append(" in context ").append(scope)
        return direction.append(". Treat this as optional learned context, not a fixed brief; preserve originality and evaluate the actual result.").toString()
    }
    /** Concrete projects can conflict; unrelated directions with no assigned
     * project are not one global singleton per executable. */
    fun sameActiveProject(a:JSONObject,b:JSONObject):Boolean{
        val profile=a.optString("profile")
        val project=a.optString("project")
        return profile.isNotBlank()&&profile==b.optString("profile")&&project.isNotBlank()&&project==b.optString("project")
    }
}
