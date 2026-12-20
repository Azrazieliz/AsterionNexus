#!/usr/bin/env python3
"""The ordinary E07 action consumes signed directives, not typed input or signed literal prose."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
activity = read("NexusWritingSequenceActivity.kt")
ordinary = activity[activity.index("@Composable private fun SignedDocument"):activity.index("@Composable private fun ComposeDocument")]
assert "OutlinedTextField" not in ordinary
assert "NexusSignedWriting.run(applicationContext,pin,project,selected,signal)" in ordinary
assert "NexusResultIndex.media(result)" in ordinary
task = read("NexusSignedWriting.kt")
assert 'if(!data.has("instruction"))return null' in task
assert 'data.keys().asSequence().all{it in fields}' in task
assert 'data.getJSONArray("originals").length()==0' in task
assert 'NexusSignedTaskReader.read(c,selected.pin,"E07",project,s,roles,::task)==selected' in task
assert 'NexusWritingSequence.Plan(selected.opening,selected.directions,null,"")' in task
assert 'NexusIntegratedResults.verify(file,saved,s)' in task
seq = read("NexusWritingSequence.kt")
assert 'if(task!=null)owner.put("signedTask",task)' in seq
assert 'if(task!=null)receipt.put("signedTask",task)' in seq
assert 'if(i==0)render("open",0,null,null,null,null)' in seq
assert 'NexusIntegratedResults.retainWriting(c,pin,output,receipt,signal)' in seq
