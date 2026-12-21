#!/usr/bin/env python3
"""Verify the mounted Sound/Voice route uses the actual signed byte path."""
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (root / f"{name}.kt").read_text()
first = read("NexusFirstUse")
activity, screen, task = (read("NexusArrangementActivity"), read("NexusApprovedAudioScreen"),
                          read("NexusApprovedAudioTask"))
assert '"E05","E06"->NexusArrangementActivity::class.java' in first
assert "verify(directTarget, simpleTask = true)" in first
assert "ordinary&&claimsReview" in activity and "ordinary->NexusApprovedAudioScreen" in activity
assert "pin.profile==\"E06\"->NexusVoicePhraseEditor" in activity and "else->Arrange(pin)" in activity
assert "ActivityResultContracts.OpenDocument" in screen and 'Text("Choose Knowledge")' in screen
assert "OutlinedTextField" not in screen and "NexusControlAssetWork.EXTRA" not in screen
assert "NexusApprovedAudioTask.prepare(" in screen and "exact.run(app,signal)" in screen
pick = screen.split("fun choose(", 1)[1].split("val picker=", 1)[0]
assert pick.index("chosen=null") < pick.index("load(signal)")
assert pick.index("staged.getAndSet(null)?.close()") < pick.index("load(signal)")
assert "saved=null" not in pick
assert 'if(uri!=null)choose{signal->NexusApprovedAudioTask.prepare(' in screen
assert 'NexusApprovedCarrierPicker(active==null,project,setOf(NexusApprovedAudioTask.carrierProfile(pin.profile)))' in screen
assert 'choose{signal->NexusApprovedAudioTask.prepare(app,pin,project,choice,signal)}' in screen
assert 'val carrier=open(carrierProfile(pin.profile))' in task
assert 'NexusSignedCarrierStage.fromRetained(c,choice,pin,project,setOf(profile),signal)' in task
assert task.index("carrier.requireCurrent(c)") < task.index("val selected=NexusVisualKnowledge.read")
assert "NexusResultIndex.media(result)" in screen and 'Text("Run")' in screen
assert 'put("method","nexusSignedTask")' in task and "NexusSignedCarrierStage.stage(" in task
assert 'knowledgeRun' not in task and "NexusControlAssetWork.general" in task
assert "requireStudySelection" in task and 'applied.getJSONArray("evidence").length()>=2' in task
assert "NexusIntegratedResults.verify(file,actual,signal)" in task
sound, voice = read("NexusArrangement"), read("NexusVoicePhrases")
for source, native, marker in ((sound, "nativeSoundSequence", "record"), (voice, "nativeVoicePhrase", "identity")):
    assert source.count("approvedTask?.verifyNative(native,signal)") == 2
    assert f'{marker}.put("signedTask",it.witness())' in source
    assert f'put("method","{native}")' in source
    assert "NexusAudioPublication.seal" in source and "signal,project,::current)" in source
retainer = read("NexusIntegratedResults")
assert "beforePublish();signal?.throwIfCanceled()\n            publishStreamReceipt" in retainer
assert "beforePublish();signal.throwIfCanceled()\n            publishStreamReceipt" in retainer
assert 'android:authorities="com.asterion.nexus.terabox.documents"' in (root.parents[3] / "AndroidManifest.xml").read_text()
print("Mounted dual-control Sound/Voice uses the actual native calls and exact WAV retainer.")
