package com.asterion.nexus

import org.json.JSONObject

/** Necessary input checks only. The signed study, exact originals,
 * independent controls, native computation and budget still decide admission.
 * A fresh K01 study already has the signed canonical view, and an extension
 * reuses the actual retained views rather than requiring them all again. */
internal object NexusKnowledgeIntake {
    fun problem(type: String, purpose: String, previous: JSONObject?, originals: Int, documents: Int,
                shapes: Int, replacements: Int, artist: String, fps: Int): String? {
        val continuation = previous?.optBoolean("visual") == true
        val minimum = when (type) {
            "K01" -> 2
            "K02", "K05" -> 6
            "K03", "K04" -> 3
            "K06" -> 4
            else -> return "Choose an available study type."
        }
        if (previous != null && previous.optString("profile") != type) return "Choose the matching Knowledge type."
        if (documents > 0 && type !in setOf("K01", "K02", "K03")) return "This study does not accept written examples."
        if (shapes > 0 && type != "K02") return "Only Methodology accepts paired OBJ files."
        if (replacements > 0 && type !in setOf("K02", "K04")) return "This study does not accept replacement dependencies."
        if (type == "K01" && previous == null) return "Select a signed Character, or create one in the full workspace."
        if (purpose.isBlank()) return "Describe what this study should learn."
        if ('\u0000' in purpose) return "The intended result contains an invalid text character."
        if (type == "K05" && (artist.isBlank() || artist.length > 256)) return "Enter the artist credited on the recordings."
        if (type == "K06" && fps !in 1..240) return "Enter the original frame rate, from 1 to 240 fps."
        if (originals == 0 && continuation && documents == 0 && shapes == 0 && replacements == 0)
            return "Add evidence or choose a replacement dependency for this revision."
        if (!continuation && originals < minimum) return when (type) {
            "K01" -> if (originals == 0) "Add two alternate views of this Character." else "Add one more alternate view of this Character."
            "K02" -> "Add three before and after pairs · $originals of 6 images."
            "K05" -> "Add three recording pairs · $originals of 6 WAV files."
            "K06" -> "Add at least four consecutive frames · $originals of 4."
            else -> "Add at least three distinct images · $originals of 3."
        }
        if (type == "K02" && originals % 2 != 0) return "Complete the last image pair."
        if (type == "K05" && (originals == 0 || originals % 2 != 0)) return "Complete a control and performance pair."
        if (type == "K02" && shapes > 0) {
            if (shapes % 2 != 0) return "Complete the last OBJ pair."
            if (!continuation && shapes < 6) return "The first proportions study needs at least three OBJ pairs."
        }
        return null
    }
}
