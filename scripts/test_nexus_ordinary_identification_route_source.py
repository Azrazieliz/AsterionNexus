#!/usr/bin/env python3
"""Check that the actual E08 launcher and private form cannot fall into a prompt."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
launcher = (source / "NexusFirstUse.kt").read_text()
form = (source / "NexusIdentificationEvidenceActivity.kt").read_text()
surface = (source / "NexusNativeSurface.kt").read_text()

begin = launcher.index("} else if (ordinary && !inLearning && !hasCreatorStudy) {")
end = launcher.index("if (observed != null)", begin)
ordinary = launcher[begin:end]
assert "val ordinaryIdentification=NexusIdentificationEntry.requiresSignedInput(profile)" in ordinary
assert "if(!ordinaryIdentification)Button(" in ordinary
assert 'Text("Saved evidence")' in ordinary
assert "NexusExecutableResultsActivity.intent(activity,profile,project)" in ordinary
assert "if (!expertOpen) return" in ordinary

assert 'internal fun ordinary(c:Context,project:String?=null)' in form
assert '.putExtra(NexusFirstUse.SIMPLE_TASK,true).putExtra("project",project)' in form
assert 'if(measured&&(simpleTask||permit==null)){finish();return}' in form
assert 'if(pin==null&&(!simpleTask||data!=null)){finish();return}' in form
assert "NexusIdentificationEntry.from(simpleTask,measured)" in form
assert "NexusIdentificationEntry.SIGNED_TASK->SignedTask(pin,project)" in form
assert "NexusIdentificationEntry.ADVANCED->Evidence(checkNotNull(pin),project,null)" in form
assert "NexusIdentificationEntry.REVIEWED->Evidence(checkNotNull(pin),project,permit)" in form
start = form.index("private fun SignedTask")
end = form.index("private fun Evidence",start)
ordinary_form = form[start:end]
assert "NexusExecutableResultsActivity.intent" in ordinary_form
assert 'NexusInlineVisualKnowledge(idle,project,setOf("K01"))' in ordinary_form
assert 'NexusApprovedCreateEdition.open(applicationContext,"E08",pin,signal)' in ordinary_form
assert 'NexusSignedIdentification.choose(applicationContext,exact,project,selected,signal)' in ordinary_form
assert 'verify(directTarget,simpleTask=true)' in ordinary
assert 'val expected=picking' in ordinary_form and 'if(expected)pendingUri=uri' in ordinary_form
resume = ordinary_form.index('LaunchedEffect(pendingUri,resumed,current==null)')
assert resume < ordinary_form.index('if(!resumed||!foreground()||current!=null)',resume) < ordinary_form.index(
    'NexusSignedIdentification.choose(applicationContext,exact,project,uri,signal)')
assert 'Lifecycle.Event.ON_PAUSE->{resumed=false;liveRun?.cancel()}' in ordinary_form
assert 'if(current!=null||picking||!foreground())return' in ordinary_form
assert 'savedToken=null' not in ordinary_form
assert 'NexusSignedIdentification.run(applicationContext,receiver,project,task,signal)' in ordinary_form
assert 'NexusResultReference.reopen(applicationContext,"E08",token)' in ordinary_form
assert 'require(it.project.orEmpty()==project)' in ordinary_form
assert 'if(foreground()&&savedToken==token)' in ordinary_form
assert 'arrayOf(NexusAsterionPackage.MIME,"application/octet-stream")' in ordinary_form
for manual in ("OutlinedTextField", "NexusIdentificationEvidence.observe"):
    assert manual not in ordinary_form and manual in form[end:]
assert "putExtra(NexusMeasuredProduction.EXTRA,route.certificate)" in surface
signed = (source / "NexusSignedIdentification.kt").read_text()
assert '.put("method","nexusSignedTask")' in signed
assert 'NexusSignedCarrierStage.choices(c,project,setOf("K01"),signal)' in signed
assert 'NexusSignedCarrierStage.fromRetained(c,selected,pin,project,setOf("K01"),s)' in signed
assert 'NexusPrivateReviewSource.uri(c,selected.pin)' not in signed
share = signed[signed.index("private fun choose("):signed.index("    fun run(c:Context")]
assert share.index("ordinaryOpening(c,pin,s)") < share.index("val held=open()") < share.index("val chosen=read(")
assert "held.requireCurrent(c)" in share and "held.requireCurrent(c);task.checkTime()" in signed
stage = (source / "NexusSignedCarrierStage.kt").read_text()
assert "NexusKnowledgeFiles.requireStudySelection(c,it)==pin" in stage
assert "require(NexusFirstFiles.binding(it)==pin)" in stage
assert 'row.optString("manifestChunk")' in stage and 'if(!p.sha.matches(manifest)){unavailable++;return null}' in stage
assert "NexusKnowledgeFiles.entries(c,signal){unavailable++}.mapNotNull{choice(it,false)}" in stage
assert "NexusFirstFiles.entries(c).mapNotNull{choice(it,true)}" in stage
retained = stage.split("fun fromRetained(",1)[1].split("private fun probe(",1)[0]
assert retained.index("retainedFile(c,choice)") < retained.index("NexusOriginalStore.matches(") < retained.index("probe(") < retained.index("choice.checkCarrier(descriptor)")
assert all(copy not in retained for copy in ("NexusPortableStage.open(", "createNewFile(", "outputStream("))
assert "NexusSignedIdentification.retained(c,project,signal)" in launcher
assert ".also { skipped = it.unavailable }.rows.size" in launcher
inline = (source / "NexusOrdinaryVisualGenerator.kt").read_text().split("fun NexusInlineVisualKnowledge(",1)[1]
assert "NexusSignedCarrierStage.choices(app,project,profiles,signal)" in inline
assert "Some saved files could not be checked." in inline
assert 'Text("Generate")' not in ordinary_form
assert 'Text("Choose Knowledge and create")' in ordinary_form
create = ordinary_form.split('fun createWith(',1)[1].split('val pick=',1)[0]
assert create.index('NexusApprovedCreateEdition.open(') < create.index('open(receiver,signal).use') < create.index('NexusSignedIdentification.run(')
assert ordinary_form.count('createWith{exact,signal->NexusSignedIdentification.choose(')==2
assert 'Create with this file' in inline
assert 'NexusExecutablePackActivity' not in ordinary_form and 'NexusNativeReferenceActivity' not in ordinary_form
assert 'require(current==selected.task)' in signed
assert 'p.hex(digest.digest())==original.sha' in signed
assert 'put("method","nativeResourceRead")' in signed
assert 'knowledgeRun' not in signed and 'mode","signed-task' not in signed
production = (source / "NexusIdentificationEvidence.kt").read_text()
assert 'if(signed==null)store.productionKnowledge(c,pin)else null' in production
assert production.index('row.get("sha256")==signed.original.sha') < production.index('.put("method","nativeImport")')
retention = (source / "NexusIntegratedResults.kt").read_text()
assert 'receipt.put("signedIdentification",task.receipt())' in retention
assert 'getJSONObject("signedIdentification"),task.receipt()' in retention
print("Ordinary E08 cannot enter the advanced prompt or invent a signed task")
