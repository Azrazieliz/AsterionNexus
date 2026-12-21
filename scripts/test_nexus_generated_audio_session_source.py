#!/usr/bin/env python3
"""Actual retained WAV playback keeps only a receipt-scoped Activity session."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
history = (src / "NexusPlaybackHistory.java").read_text()
assert 'NexusGeneratedAudioPlayback.resolve(context,uri,restoredRevision)' in history
assert 'new Binding("generated-audio",exact.getIdentity()),0L,exact.getUri(),null' in history
assert 'if(binding==null||binding.sessionOnly())return;' in history
player = (src / "NexusRounderPlaybackActivity.java").read_text()
assert 'openedBinding==null||openedBinding.sessionOnly()||progressIO.isShutdown()' in player
assert 'state.putString("playback_revision",openedBinding.identity())' in player
assert 'state.putLong("playback_position",player.completedPlayback()?0L:player.requestedPositionMs())' in player
assert 'open(position,!pendingAdvance&&(!restored||state.getBoolean("playback_requested",true)),savedRevision)' in player

pin = (src / "NexusGeneratedAudioPlayback.kt").read_text()
assert 'require(saved.mime.startsWith("audio/") && saved.file.endsWith(".wav"))' in pin
assert 'saved.revision,saved.sha,saved.bytes).admit(restored)' in pin
assert 'requested==expected' in pin and 'val admitted=identity(saved,restored)' in pin
provider = (src / "NexusGeneratedContentProvider.kt").read_text()
assert 'NexusGeneratedAudioPlayback.selected(checkNotNull(context),uri)' in provider
assert 'require(selected(uri)==(saved to file))' in provider
assert 'bytes==saved.bytes&&NexusCorpusProtocol.hex(digest.digest())==saved.sha' in provider
results = (src / "NexusExecutableResultsActivity.kt").read_text()
opening = results.split("fun openRetained(", 1)[1].split("LaunchedEffect(filter", 1)[0]
assert opening.index("require(current==file)") < opening.index("NexusGeneratedAudioPlayback.openUri(applicationContext,current)")
assert 'NexusFileOpen.PlaybackItem(uri,resolved,title,uri.toString())' in opening
assert 'NexusFileOpen.open(this@NexusExecutableResultsActivity,uri,mime,title)' in opening
compare = (src / "NexusResultPreview.kt").read_text().split("fun NexusResultComparison(", 1)[1]
assert compare.index("require(NexusResultReference.reopen(host,profile,token)==file)") < compare.index("NexusGeneratedAudioPlayback.openUri(host,file)")
assert 'if(saved.mime=="audio/wav"&&saved.profile in setOf("E05","E06"))pin(context,saved)' in pin
assert 'NexusIntegratedResults.uri(context,saved).buildUpon().appendQueryParameter(REVISION,identity).build()' in pin
assert 'val expected=pin(context,result.first)' in pin
print("Results and A/B audition carry the selected WAV identity; no continuation enters Library history")
