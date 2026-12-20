#!/usr/bin/env python3
"""The ordinary signed task must keep the actual clock, PCM renderer and selected WAV."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
activity = read("NexusArrangementActivity.kt")
panel = activity[activity.index("@Composable private fun SignedSound"):activity.index("@Composable private fun Arrange")]
assert "OutlinedTextField" not in panel
assert "NexusSignedSound.run(applicationContext,pin,project,selected,signal)" in panel
assert "NexusResultIndex.media(result)" in panel
assert 'if(pin.profile=="E06")NexusVoicePhraseEditor(this@NexusArrangementActivity,pin)' in activity
signed = read("NexusSignedSound.kt")
assert 'NexusSignedTaskReader.read(c,selected.pin,"E05",project,s,roles,::task)==selected' in signed
assert 'data.getJSONArray("originals").length()==0' in signed
assert 'integer(data,"sections")==score.size' in signed
assert 'NexusSoundEstimate.sections(score,bpm,beats,bars).map{it.single()}==score' in signed
assert "NexusArrangement.run(c,producer,selected.direction,selected.score,selected.bpm,selected.beats,selected.bars" in signed
assert "NexusIntegratedResults.verify(file,saved,s)" in signed
assert "info.layout.checkText(selected.direction,sections)" in signed
assert 'put("sections",sections.size)' in read("NexusArrangement.kt")
assert 'task.score.size' in panel
sound = read("NexusArrangement.kt")
assert 'record.put("signedTask",JSONObject().put("namespace",it.namespace)' in sound
assert 'NexusIntegratedResults.retainSound(c,pin,wave,record,signal,project)' in sound
assert 'put("method","nativeSoundSequence").put("instruction",brief)' in sound
assert 'put("mode","continue").put("score",planned[section])' in sound
