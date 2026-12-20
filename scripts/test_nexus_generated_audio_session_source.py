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
assert opening.index("require(current==file)") < opening.index("NexusGeneratedAudioPlayback.pin(applicationContext,current)")
assert 'selected to NexusDirectorResultOpen.resolve(applicationContext,file,source)' in opening
assert 'NexusFileOpen.PlaybackItem(uri,resolved,title,uri.toString())' in opening
assert 'NexusFileOpen.open(this@NexusExecutableResultsActivity,uri,mime,title)' in opening
assert 'fun pin(context:Context,saved:NexusIntegratedResults.Saved)=uri(context,saved,identity(saved,null))' in pin
assert 'val expected=pin(context,result.first)' in pin
print("Results submits exact retained audio identity before the session and no continuation enters Library history")
