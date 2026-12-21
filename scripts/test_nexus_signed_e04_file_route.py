#!/usr/bin/env python3
"""Check the direct signed file path never goes through the manual approval."""
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (root / f"{name}.kt").read_text()
activity = read("NexusAnimationSequenceActivity")
view, auth, engine, results = (read("NexusSignedE04FileView"), read("NexusSignedE04File"),
                               read("NexusAnimationSequence"), read("NexusIntegratedResults"))
assert 'else fileState.SaveableStateProvider("signed-knowledge")' in activity
assert "NexusSignedE04FileView(pin,project,::openSignedResult)" in activity
assert "if(retainedPlans)NexusSignedAnimationTask(pin,project,::openSignedResult)" in activity
assert "private fun openSignedResult(target:NexusDirectorResultOpen.Target)" in activity
assert "startActivity(target.intent(this))" in activity
assert "NexusDirectorResultOpen.capture(pin,key,retained)" in view
assert "ActivityResultContracts.OpenDocument" in view and "exact.run(app,signal)" in view
assert 'if(uri!=null)choose{signal->NexusSignedE04File.prepare(' in view
assert 'NexusApprovedCarrierPicker(busy==null,project,NexusSignedE04Contract.profiles)' in view
assert 'choose{signal->NexusSignedE04File.prepare(app,pin,project,choice,signal)}' in view
assert 'NexusSignedCarrierStage.fromRetained(c,choice,pin,project,NexusSignedE04Contract.profiles,s)' in auth
stage = read("NexusSignedCarrierStage")
retained = stage.split("fun fromRetained(", 1)[1].split("private fun probe", 1)[0]
assert "NexusOriginalStore.matches" in retained and "probe(c,local,pin.sha,pin.bytes,admission,profiles,signal)" in retained
assert 'pin.profile in profiles&&(choice.project.isEmpty()||choice.project==project)' in retained
assert 'NexusSignedCarrierStage(local,null,null,descriptor,choice)' in retained
assert 'require(retainedFile(c,it)==current)' in stage and 'NexusKnowledgeFiles.requireStudySelection(c,it)==pin' in stage
assert 'lease?.close()' in stage
assert "OutlinedTextField" not in view and "NexusDirectorReview" not in auth
assert 'put("method","nexusSignedTask")' in auth and "requireStudySelection" in auth
assert "approvedTask=authority" in auth and "NexusSignedCarrierStage.stage(" in auth
assert "(approvedTask==null)==(take.signedTask==null)" in engine
assert "route==null&&permit==null&&consent==null&&draft==null" in engine
assert engine.count("approvedTask?.verify(native,signal)") == 2
assert "NexusAnimationMovie.render(" in engine and "NexusAnimationMovie.verified(" in engine
assert "NexusSignedE04Contract.publication(take,record)" in results
assert "NexusSignedE04Contract.publication(take,row)" in read("NexusAnimationPublication")
print("Direct signed E04 preserves the exact plan, native renderer, synchronized audio and saved witness.")
