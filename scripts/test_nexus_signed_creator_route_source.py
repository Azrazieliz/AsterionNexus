#!/usr/bin/env python3
"""Verify the ordinary E09 form can run only the exact dual-approved Knowledge task."""
from pathlib import Path
src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
read=lambda name:(src/(name+".kt")).read_text()
screen, activity, task, visual, output=(read(name) for name in (
    "NexusSignedCreatorScreen","NexusKnowledgeCreationActivity","NexusSignedCreatorTask",
    "NexusVisualKnowledge","NexusKnowledgeFiles"))
assert "NexusSignedCreatorScreen(this,incoming,project.orEmpty()" in activity
signed = activity.split("if(simpleTask){",1)[1].split("if(requested==null)",1)[0]
assert 'NexusSignedCreatorScreen(this,incoming,project.orEmpty())' in signed
assert 'if(requested=="K01")' in signed and 'NexusFirstFilesActivity.firstCharacter(this)' in signed
for forbidden in ("openStudies", "NexusKnowledgeChoices", "NexusVisualStudyScreen", "NexusCreatorActivity::class.java"):
    assert forbidden not in signed
launcher=read("NexusFirstUse")
early=launcher.split('if(profile=="E09"&&ordinary&&!inLearning&&activity !is NexusKnowledgeCreationActivity){',1)[1].split('val guide =',1)[0]
assert 'NexusKnowledgeCreationActivity.ordinary(activity,project)' in early and 'return' in early
assert "does not need a Motion test" not in activity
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
assert '(requested==null&&!studies)' in activity
assert 'internal fun studies(c:Context,project:String?=null)' in activity
assert 'NexusFirstFilesActivity' not in screen
assert 'NexusApprovedCreateEdition.open(app,"E09",pin,signal)' in screen
assert 'NexusCreatorTraining' not in screen
open_edition=read("NexusApprovedCreateEdition")
assert 'if(selected!=null)' in open_edition
assert open_edition.index('return selected') < open_edition.index('reopenSavedGeneralEdition(c,profile,signal)')
assert '!approved.candidate&&exact.kind=="integrated"&&exact.profile==profile' in open_edition
assert 'NexusIntegratedExecutables.ordinaryOpening(c,exact,signal)' in open_edition
for forbidden in ("reconcile(", ".install(", "NexusCreatorTraining", "NexusCreatorActivity::class.java"):
    assert forbidden not in open_edition
for manual in ("OutlinedTextField", "PickMultipleVisualMedia", "NexusVisualKnowledge.create(",
               "openStudies", "Advanced Creator", "Motion test", "NexusCreatorTraining", "NexusExecutablePackActivity"):
    assert manual not in screen
assert 'NexusSignedCreatorTask.prepare(app,exact,project,uri,signal)' in screen
assert 'NexusInlineVisualKnowledge(idle,project,NexusSignedCreatorTask.carriers)' in screen
assert 'NexusSignedCarrierStage.fromRetained(c,choice,pin,project,carriers,signal)' in task
assert 'Text("Generate")' not in screen and 'Text("Choose Knowledge and create")' in screen
assert 'if(active!=null||picking||!foreground())return' in screen
create=screen.split('fun createWith(',1)[1].split('val picker=',1)[0]
assert create.index('NexusApprovedCreateEdition.open(') < create.index('read(exact,signal).use') < create.index('task.run(app,signal)')
assert screen.count('createWith{exact,signal->NexusSignedCreatorTask.prepare(')==2
assert 'NexusSignedCreatorTask.outputs.filterNot{it=="K06"}' in screen
assert 'internal val outputs=setOf("K02","K03","K04","K05","K06")' in task
assert 'NexusExecutableResultsActivity.knowledgeHistory(activity,project)' in screen
assert 'knowledgeHistory(c:Context,project:String?)=creatorHistory(c,project).putExtra("result.knowledge",true)' in read("NexusExecutableResultsActivity")
assert 'NexusKnowledgeFiles.opening(activity,row).putExtra("project",ref.project)' in screen
assert 'ref.revision==key.getString("revision")' in screen and 'row.has("signedCreator")' in screen
assert 'row.getString("producerSha256")==key.getString("producer")' in screen
assert 'if(foreground()&&saved==token)' in screen
assert 'LaunchedEffect(pendingUri,resumed,active==null)' in screen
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
