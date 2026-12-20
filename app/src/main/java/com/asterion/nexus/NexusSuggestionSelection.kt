package com.asterion.nexus

import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.azrael.pixivdumpsync.IndexedItem

/** Ranking decorates a catalogue observation; it must not manufacture a
 * simpler acquisition route, discard an edition proof, or borrow a new row. */
internal object NexusSuggestionSelection {
    private fun entry(item:IndexedItem,reason:String)=item.nexusEntry()
        .copy(detail=reason,suggestionOriginal=item)

    fun display(item:IndexedItem?,reason:String):NexusUnifiedEntry =
        entry(checkNotNull(item){"Suggestion changed"},reason)

    fun reopen(displayed:NexusUnifiedEntry,current:IndexedItem?):NexusUnifiedEntry {
        check(current!=null&&displayed.suggestionOriginal==current){"Suggestion changed"}
        return entry(current,displayed.detail).also{check(it==displayed){"Suggestion changed"}}
    }
}

internal fun AsterionContentSuggestions.Pick.suggestionEntry()=NexusSuggestionSelection.display(observation,reason)
