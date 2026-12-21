#!/usr/bin/env python3
"""Verify the ordinary E09 form can run only the exact dual-approved Knowledge task."""
from pathlib import Path
src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
read=lambda name:(src/(name+".kt")).read_text()
screen, activity, task, visual, output=(read(name) for name in (
    "NexusSignedCreatorScreen","NexusKnowledgeCreationActivity","NexusSignedCreatorTask",
    "NexusVisualKnowledge","NexusKnowledgeFiles"))
assert "NexusSignedCreatorScreen(this,incoming,project.orEmpty()" in activity
assert "if(simpleTask&&!studies)" in activity
shell,shelf=(read(name) for name in ("NexusAsterionWorkspaceActivity","NexusAsterionShelf"))
assert 'action("Create Knowledge")' in shell and 'NexusKnowledgeCreationActivity.ordinary(this)' in shell
assert 'private var section=Section.KNOWLEDGE' in shelf
assert 'NexusResultIndex.Filter(query=term,knowledgeOnly=true)' in shelf
assert 'Rows(items,page.incomplete,page.previous,page.next)' in shelf
assert 'NexusKnowledgeCreationActivity.ordinary(host)' in shelf
assert 'entry("Creator studies and approvals")' in shelf
assert 'NexusKnowledgeFiles.resolve(app,ref.id,ref.sha)' in shelf
assert 'require(NexusResultIndex.knowledge(row)==ref)' in shelf
assert 'NexusKnowledgeFiles.opening(host,row)' in shelf
assert 'val human=ref.profile!="K07"' in shelf
assert 'NexusExecutableResultsActivity.focus(host,ref)' in shelf
assert 'NexusOrdinaryCreatorOpening(this,project.orEmpty()' in activity
ordinary=activity.split('private fun NexusOrdinaryCreatorOpening(',1)[1]
assert ordinary.index('NexusIntegratedExecutables.creatorStudyPin(app,null)') < ordinary.index('onClick={')
assert ordinary.index('onClick={') < ordinary.index('NexusIntegratedExecutables.reopenSavedGeneralEdition(app,"E09",signal)')
assert 'NexusFirstFilesActivity.firstCharacter(activity)' in screen
assert 'NexusFirstFilesActivity.firstCharacter(activity)' in ordinary
for forbidden in ("reconcile(", "NexusCreatorTraining", "NexusCreatorCore", "NexusCreatorActivity::class.java"):
    assert forbidden not in ordinary
for manual in ("OutlinedTextField", "PickMultipleVisualMedia", "NexusVisualKnowledge.create("):
    assert manual not in screen
assert 'NexusSignedCreatorTask.prepare(app,pin,project,uri,signal)' in screen
assert 'NexusApprovedCarrierPicker(active==null,project,NexusSignedCreatorTask.carriers)' in screen
assert 'NexusSignedCarrierStage.fromRetained(c,choice,pin,project,carriers,signal)' in task
assert 'exact.run(app,signal)' in screen and 'Text("Run")' in screen
assert 'NexusKnowledgeFiles.opening(activity,row).putExtra("project",ref.project)' in screen
assert 'ref.revision==key.getString("revision")' in screen and 'row.has("signedCreator")' in screen
assert "NexusKnowledgeFiles.resolve(app,key.getString" in screen
assert 'val q=JSONObject().put("method","nexusSignedTask")' in task
assert 'body.getJSONArray("sources").length()==0' in task
assert 'MessageDigest.getInstance("SHA-256")' in task
assert 'entry.objectId!=id' in task and 'digests.add(entry.sha)' in task
assert 'put("method","nativeResourceRead")' in task and 'p.hex(digest.digest())==entry.sha' in task
assert task.index("authority.verify(c,signal)") < task.index("NexusVisualKnowledge.createSignedCreator")
assert 'task.receiver,task.project,signedCreator=authority' in visual
assert 'expectedOriginalSha=signedDigests?.get(i)' in visual
assert 'actual.getInt("sourceOrdinal")==i' in visual
assert 'hash==it.task.originals[i].sha' in visual
assert 'signedCreator.commit(c,producer,delivery.project,signal,::retainExact)' in output
assert 'row.put("signedCreator",it.task.receipt())' in output
commit=task.split("fun commit(",1)[1].split("private fun extract",1)[0]
assert commit.index('verify(c,s)') < commit.index('NexusIntegratedExecutables.commitOrdinary(') < commit.index('save()')
print("Ordinary E09 uses verified embedded originals and the private native derivative writer, without a prompt or a new grant.")
