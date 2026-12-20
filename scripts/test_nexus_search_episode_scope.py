#!/usr/bin/env python3
"""The mounted TeraBox search reaches the existing exact episode handoff."""
from pathlib import Path
import unittest

SOURCES = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


def verify(search, editor, details):
    chooser = search.split('fun assemble(){', 1)[1].split('if(choosingEpisodes){', 1)[0]
    ordered = chooser.index('val pinned=NexusSearchEpisodes.capture(selectedEpisodes,latestRows)')
    guard = chooser.index('NexusSearchEpisodes.stillSelected(pinned,selectedEpisodes,latestRows)')
    reader = chooser.index('as NexusSearchTarget.Original')
    opened = chooser.index('NexusVideoCloudEdit.openAssembly(owner,originals,entries.map{it.account.label+" · "+it.parent})')
    assert ordered < guard < reader < opened
    assert 'val entries=pinned.map{row->displayed[row]?.singleOrNull()?:return}' in chooser
    assert 'NexusFileOpen.PlaybackItem(exact.uri,match.mime,match.name,exact.uri.toString())' in chooser
    assert 'readers.all{it.recheckAccess()}' in chooser
    assert chooser.index('if(!current()){') > reader
    assert chooser.index('if(!current()){') < opened
    assert 'catch(cancelled:CancellationException){throw cancelled}' in chooser
    assert '"Select videos to assemble"' in search and 'if(choosingEpisodes)chooseEpisode(match) else open(match)' in search
    assert '"Keep only visible selections"' in search
    assert 'NexusVideoInputs.selectedCloudUri(item.uri(),item.identity())' in editor
    assert 'NexusVideoEditActivity.openCloud(a,indices.map{selection[it]},title,true,export,stillSelected)' in editor
    assert 'NexusCloudActions.withVerifiedOriginal(activity,uri,title?:"Book",type){item->' in details
    assert 'NexusTranslationPanel(activity,exact).show()' in details


class SearchEpisodeScope(unittest.TestCase):
    def test_exact_episode_and_existing_book_actions_share_original_routes(self):
        verify(*[(SOURCES / name).read_text() for name in (
            'NexusFolderSearch.kt', 'NexusVideoCloudEdit.kt', 'NexusFileDetails.kt')])

    def test_editor_dispatch_needs_same_resumed_selection_after_order_save(self):
        activity = (SOURCES / 'NexusVideoEditActivity.kt').read_text()
        folder = (SOURCES / 'NexusCloudMediaPane.kt').read_text()
        search = (SOURCES / 'NexusFolderSearch.kt').read_text()
        cloud = activity.split('internal fun openCloud(', 1)[1]
        stored = cloud.index('NexusAssemblyRequests.save(app,request)')
        ticket = cloud.index('if(pendingCloudOrders[context]!==ticket)return@runOnUiThread', stored)
        check = cloud.index('if(!canDispatchEpisodeOrder())return@runOnUiThread', ticket)
        dispatch = cloud.index('putExtra("cloud_order",pin)', check)
        self.assertLess(stored, ticket)
        self.assertLess(ticket, check)
        self.assertLess(check, dispatch)
        self.assertIn('Lifecycle.Event.ON_PAUSE&&pendingCloudOrders[context]===ticket', cloud[:stored])
        self.assertIn('Lifecycle.State.RESUMED)&&stillSelected()', cloud[:stored])
        self.assertIn('handoff.accepts(ticket)&&currentSelection(selectedFiles)', folder)
        self.assertIn('selectionTasks.isActive&&current()', search)

    def test_legacy_or_fresh_path_only_dispatch_does_not_pass(self):
        search = (SOURCES / 'NexusFolderSearch.kt').read_text()
        editor = (SOURCES / 'NexusVideoCloudEdit.kt').read_text()
        details = (SOURCES / 'NexusFileDetails.kt').read_text()
        with self.assertRaises((AssertionError, ValueError)):
            verify(search.replace('PlaybackItem(exact.uri,','PlaybackItem(match.uri,',1),editor,details)
        with self.assertRaises((AssertionError, ValueError)):
            verify(search.replace('if(!current()){','if(false){',1),editor,details)


if __name__ == '__main__':
    unittest.main()
