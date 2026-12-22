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

assert "NexusIdentificationEntry.from(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false),permit!=null)" in form
assert "NexusIdentificationEntry.SIGNED_TASK->SignedTask(pin,project)" in form
assert "NexusIdentificationEntry.ADVANCED->Evidence(pin,project,null)" in form
assert "NexusIdentificationEntry.REVIEWED->Evidence(pin,project,permit)" in form
start = form.index("private fun SignedTask")
end = form.index("private fun Evidence",start)
ordinary_form = form[start:end]
assert "NexusExecutableResultsActivity.intent" in ordinary_form
assert 'Text("Choose saved Character")' in ordinary_form
assert 'NexusSignedIdentification.choose(applicationContext,pin,project,selected,signal)' in ordinary_form
assert 'verify(directTarget,simpleTask=true)' in ordinary
assert 'NexusSignedIdentification.choose(applicationContext,pin,project,uri,signal)' in ordinary_form
assert 'ActivityResultContracts.OpenDocument()){uri->pendingUri=uri}' in ordinary_form
resume = ordinary_form.index('LaunchedEffect(pendingUri,resumed,current==null)')
assert resume < ordinary_form.index('if(!resumed||!foreground()||current!=null)',resume) < ordinary_form.index(
    'NexusSignedIdentification.choose(applicationContext,pin,project,uri,signal)')
assert 'Lifecycle.Event.ON_PAUSE->{resumed=false;liveRun?.cancel()}' in ordinary_form
assert 'if(current===signal&&foreground())' in ordinary_form
assert ordinary_form.index("choice=null") < ordinary_form.index("NexusSignedIdentification.choose")
assert 'savedToken=null' not in ordinary_form
assert 'NexusSignedIdentification.run(applicationContext,pin,project,chosen,signal)' in ordinary_form
assert 'NexusResultReference.reopen(applicationContext,"E08",token)' in ordinary_form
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
assert 'if((listing?.unavailable?:0)>0)Text("Some saved entries could not be read.")' in ordinary_form
assert ordinary_form.count('Text("Generate")')==1
assert 'Button(enabled=choice!=null&&current==null' in ordinary_form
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
