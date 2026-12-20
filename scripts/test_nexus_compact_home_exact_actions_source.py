#!/usr/bin/env python3
"""Compact Home must use the exact same continuation actions as full Home."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
start = (src / "NexusHomeStart.kt").read_text()
continuing = start.split('rows.forEach { (entry, video) ->',1)[1].split(
    '// Quiet, local fallback:',1
)[0]
assert 'key(video, entry.uri(), entry.identity())' in continuing
assert 'fileActions = { continuationDetails(entry) }) { resume(entry, video) }' in continuing
assert 'key(latest.registeredSelectionKey())' in start
assert 'IconButton(onClick = fileActions, enabled = enabled)' in start
home = (src / "NexusLibraryHome.kt").read_text()
compact = home.split('if(!detailed){',1)[1].split('var locationRevision',1)[0]
assert 'continuationDetails=::continuationDetails,openRecent=onLocalCopy' in compact
actions = home.split('fun continuationDetails(',1)[1].split('if(customization)',1)[0]
assert 'homeHandoff.prepare(tasks)' in actions
assert 'checkedContinuationFileUri(activity.applicationContext,entry)' in actions
assert 'if(canOpen(ticket))NexusFileDetails.show(activity,exact,entry.mime(),entry.name())' in actions
print('Compact Home Continue opens stable exact reading, playback and file-action rows')
