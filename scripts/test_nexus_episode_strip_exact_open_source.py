#!/usr/bin/env python3
"""The actual assembly status poster cannot open another copy or dispatch after Back."""
from pathlib import Path
import sqlite3

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
code = (src / "NexusEpisodeRun.kt").read_text()
strip = code.split("private data class EpisodePoster", 1)[1]
assert "NexusEpisodeJoinReview.original(app,registry,sha,null)" in strip
assert "else registry.findLocation(location,sha)" in strip
assert "registry.find(" not in strip
assert "if(location==null)NexusLibraryProvider.uriForLocalReceipt(app,entry)" in strip
assert "NexusVideoInputs.selectedCloudUri(Uri.parse(clip.uri),clip.identity)" in strip
assert "check(witness!=null&&live?.registeredSelectionKey()==witness)" in strip
assert "onDispose{lifecycle.removeObserver(observer);handoff.cancel()}" in strip
assert "if(event==Lifecycle.Event.ON_PAUSE)handoff.cancel()" in strip
assert "latestSelection==selection" in strip
assert "openPlaybackQueue(activity,listOf(target),0,0L,null,{current()},finished)" in strip

# Run the helper's actual selection SQL with a same-hash registered sibling.
review = (src / "NexusEpisodeJoinReview.kt").read_text()
legacy = review.split('rawQuery("', 1)[1].split('",', 1)[0]
assert 'it.sourceKind!="cloud-verified"' in review
db = sqlite3.connect(":memory:")
db.execute("CREATE TABLE locations(id INTEGER PRIMARY KEY, sha256 TEXT)")
db.execute("INSERT INTO locations VALUES (31, 'exact')")
assert db.execute(legacy, ("exact",)).fetchone() == (31,)
db.execute("INSERT INTO locations VALUES (42, 'exact')")
assert db.execute(legacy, ("exact",)).fetchone() is None
print("Assembly episode exact original and foreground dispatch: passed")
