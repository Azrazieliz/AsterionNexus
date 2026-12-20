#!/usr/bin/env python3
"""Saved-search original viewer handoff uses the mounted foreground gate."""
from pathlib import Path
import unittest

SOURCE = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus/NexusRetainedLibrarySearch.kt"


def verify(source):
    start = source.index("val selectionTasks=rememberCoroutineScope()")
    ui = source[start:source.index("LaunchedEffect(paused,recheck", start)]
    assert "NexusRetainedOpenGate({pin},{rows})" in ui
    assert "!paused&&!recheck&&lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)" in ui
    cancel = ui.split("fun cancelOpen()", 1)[1].split("BackHandler(", 1)[0]
    assert "selections.revoke()" in cancel and "selectionTasks.coroutineContext.cancelChildren()" in cancel
    assert "ON_PAUSE){paused=true;recheck=true;cancelOpen()}" in ui
    assert "onDispose{lifecycle.removeObserver(observer);cancelOpen()}" in ui
    assert "BackHandler(enabled=opening,onBack=::cancelOpen)" in ui
    action = source.split("items(rows,key=", 1)[1].split('Text("More retained matches")', 1)[0]
    selection = action.index("if(!busy)selections.select(row)")
    start = action.index("selectionTasks.launch(start=CoroutineStart.UNDISPATCHED)")
    exact = action.index("NexusRetainedLibraryQuery.openOriginal(c,selectedPin,selectedRow)")
    viewer = action.index("currentOpen(uri,selection.row.entry.mime,title,-1)")
    failure = action.index("if(selections.accepts(selection))error=")
    assert selection < start < exact < viewer < failure
    assert "selections.open(selection,{selectedPin,selectedRow->" in action
    assert "catch(cancelled:CancellationException){throw cancelled}" in action
    assert "finally{opening=false;busy=false}" in action


class SavedSearchOpenScope(unittest.TestCase):
    def test_viewer_uses_the_same_visible_query_and_exact_pinned_row(self):
        verify(SOURCE.read_text())

    def test_removed_pause_fence_or_re_resolved_original_fails(self):
        source = SOURCE.read_text()
        for before, after in (
            ("paused=true;recheck=true;cancelOpen()", "paused=true;recheck=true"),
            ("openOriginal(c,selectedPin,selectedRow)", "openOriginal(c,pin,row)"),
        ):
            with self.subTest(before=before):
                self.assertIn(before, source)
                with self.assertRaises((AssertionError, ValueError)):
                    verify(source.replace(before, after, 1))


if __name__ == "__main__":
    unittest.main()
