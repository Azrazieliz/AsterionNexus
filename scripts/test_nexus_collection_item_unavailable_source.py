#!/usr/bin/env python3
"""A real missing Collection member cannot replace the swipe window or its selection."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
code = (src / "NexusCollectionsPane.kt").read_text()
pane = code.split("internal fun NexusCollectionsPane(", 1)[1]
pager = pane.split("HorizontalPager(state=pager", 1)[1].split(
    "val current=entries.getOrNull(pager.settledPage)", 1
)[0]
assert "remember(media,coreStamp,localStamp,previewEpoch)" in pager
assert "key(media,coreStamp,localStamp,previewEpoch,previewAttempt)" in pager
assert "value=Result.failure(unavailable)" in pager
assert "expireSelection()" not in pager, "A passive neighbor failure must not clear the current selection"
assert 'onClick={previewAttempt++}){Text("Retry preview")}' in pager
assert "onOpen(uri,media.mime,media.title,-1)" in pager

opened = pane.split("fun withCurrent(", 1)[1].split("DisposableEffect(lifecycle)", 1)[0]
first = opened.index("requireCollectionView(ctx,expectedCore,expectedLocal,continued)")
local = opened.index("catch(unavailable:Exception){Result.failure(unavailable)}")
last = opened.rindex("requireCollectionView(ctx,expectedCore,expectedLocal,continued)")
assert first < local < last < opened.index("if(current()){")
assert "catch(database:SQLiteException){throw database}" in opened
assert "if(uri==null)android.widget.Toast.makeText" in opened and "else action(uri)" in opened
assert "catch(e:Exception){if(current())expireSelection()}" in opened
print("Collection preview/open keeps the exact current window through member-only failure")
