package com.ailm.android.runtime

import java.security.MessageDigest

/** Constraints on the other artwork, never on the chosen original or its
 * authority. Scores remain same-encoder whole-image cosine comparisons. */
data class NexusVisualFilters(
    val required:String="",
    val alternatives:String="",
    val excluded:String="",
    val oneSubject:Boolean=false,
    val hideCopies:Boolean=false,
) {
    val active get()=hideCopies || oneSubject || required.isNotBlank() ||
        alternatives.isNotBlank() || excluded.isNotBlank()

    private fun terms(text:String)=text.split(',', '|').map { FusionCollectionOrder.fold(it).trim() }
        .filter { it.isNotEmpty() }.distinct()

    fun problem():String? {
        for(field in listOf(required,alternatives,excluded)){
            if(field.length>240 || !Charsets.UTF_8.newEncoder().canEncode(field) || field.any{it.isISOControl()})
                return "Use up to 240 plain-text characters in each group."
            if(field.isNotBlank() && terms(field).isEmpty())return "Enter a label or clear the group."
            if(terms(field).any{'|' in it})return "Separate individual labels with commas."
        }
        val labels=terms(required)
        val any=terms(alternatives)
        val veto=terms(excluded).toSet()
        if(oneSubject && labels.isEmpty() && any.isEmpty())return "Require a label to identify one subject."
        if(labels.any { it in veto } || (any.isNotEmpty() && any.all { it in veto }))
            return "A required label is also excluded."
        return null
    }

    internal fun criteria():FusionSubjectTraits.Filter? {
        val issue=problem()
        require(issue==null){issue.orEmpty()}
        return FusionSubjectTraits.filter(LibraryQueryOptions(
            tags=terms(required),anyTags=terms(alternatives),excludedTags=terms(excluded),
            sameSubject=oneSubject),LocalRepository.TagEvidence.current)
    }

    /** Keep historical unfiltered cursors, but never reuse a page boundary
     * after changing either the groups, their scope or copy suppression.
     * The cursor itself need not carry the owner's labels. */
    internal fun key(id:Int):String {
        val base="image:$id"
        if(!active)return base
        val input=buildString{
            append(if(oneSubject)'1' else '0').append(if(hideCopies)'1' else '0')
            for(group in listOf(required,alternatives,excluded))append(group.length).append(':').append(group)
        }
        return base+":"+MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    }
}
