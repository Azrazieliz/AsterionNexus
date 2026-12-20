#!/usr/bin/env python3
"""The published Creator result must enter the real selected Knowledge shelf."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
screen=read("NexusNativeAcquisitionActivity.kt")
assert 'NexusNativeCreator.adoptSuccessor(applicationContext,g,review,dependencies,actual,signal)' in screen
assert 'Use this reviewed Knowledge in later runs' in screen
creator=read("NexusNativeCreator.kt")
assert 'checked(prior.getJSONObject("receipt"),g,grant)' in creator
assert 'NexusCreatorAdoption.requireBase(grant.raw.getJSONObject("downstream").getJSONObject("mechanisms")' in creator
assert "NexusKnowledgeFiles.adoptReviewedTask(c,file,g.trust,g.namespace,g.revision" in creator
approval=read("NexusCreatorAdoption.kt")
assert 'comparison.getInt("regressions")==0' in approval
assert 'it.opt("control")=="predecessor" && it.opt("completedOutputChanged")==true' in approval
assert 'comparison.get("meetsFloor")==true' in approval
shelf=read("NexusKnowledgeFiles.kt")
assert 'oldRevision,oldSha,oldBytes)' in shelf
assert 'put("preservedBaselineSha256",sha)' in shelf
assert 'java.nio.file.Files.createLink(target.toPath(),stage.toPath())' in shelf
assert 'if(!current)save(head,adopted)' in shelf
assert 'NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(adopted))}' in shelf
for name in ("NexusSignedTaskReader.kt","NexusSignedIdentification.kt"):
    assert "!files.hasOperationalSelection(c,pin.namespace)" in read(name)
