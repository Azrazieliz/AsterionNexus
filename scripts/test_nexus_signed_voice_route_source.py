#!/usr/bin/env python3
"""The ordinary Voice task must keep literal words, actual producer and retained WAV."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
activity = read("NexusArrangementActivity.kt")
panel = activity[activity.index("@Composable private fun SignedVoice"):activity.index("@Composable private fun Arrange")]
assert "OutlinedTextField" not in panel
assert "NexusSignedVoice.choices(applicationContext,pin,project,scan)" in panel
assert "NexusSignedVoice.run(applicationContext,pin,project,selected,signal)" in panel
assert "NexusResultIndex.media(result)" in panel
assert 'if(pin.profile=="E06")NexusVoicePhraseEditor(this@NexusArrangementActivity,pin)' in activity
signed = read("NexusSignedVoice.kt")
assert 'data.opt("tool")!=tool || !data.has("text")' in signed
assert 'data.getJSONArray("originals").length()==0' in signed
assert 'data.keys().asSequence().all{it in fields}' in signed
assert 'selected.producer.matches(producer)' in signed
assert 'NexusSignedTaskReader.read(c,selected.pin,"E06",project,s,roles,::task)==selected' in signed
assert 'NexusVoicePhrases.produce(c,producer,selected.text,selected.seed,0,null,false,s,' in signed
assert 'literalText=true,signedTask=selected.pin' in signed
assert "NexusIntegratedResults.verify(file,saved,s)" in signed
voice = read("NexusVoicePhrases.kt")
assert 'identity.put("signedTask",JSONObject().put("namespace",it.namespace)' in voice
assert 'lines.single().getString("text")==script' in voice
assert 'NexusIntegratedResults.retainPhrases(c,pin,wave,identity,signal,project)' in voice
assert 'q.put("method","nativeVoicePhrase").put("expected",pin.revision)' in voice
