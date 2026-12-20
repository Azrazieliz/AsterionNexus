#!/usr/bin/env python3
"""Core must submit its independently verified original to real E08, not substitute a signed embedded copy."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
read = lambda name: (src / name).read_text()
producer=read("NexusIdentificationEvidence.kt")
signed=read("NexusSignedIdentification.kt")
begin=producer.index("fun observeExact(")
end=producer.index("fun observe(c:Context", begin)
core=producer[begin:end]
assert "NexusSignedIdentification.exactTask" in core
assert "NexusSignedIdentification.verifyOriginal" in core
assert "NexusIdentificationOriginal.copy(input,object:OutputStream()" in core
assert "consume(originalFile,JSONObject()" in core and "Uri.fromFile" not in core
assert 'snapshot.size==original.bytes&&p.hex(snapshot.digest)==original.sha' in core
assert 'shape.outMimeType==original.mime' in core
assert 'put("identity","deferred-review")' in core
assert 'put("outputSha256",output.sha)' in core
assert 'put("expectedSha256",row.getString("sha256"))' in producer
assert 'put("method","nativeIdentificationEvidence").put("mode","observe")' in producer
assert "NexusIntegratedResults.savedIdentification(c,pin,delivery,original,signal)" in producer
assert "if(options.unavailable!=0)return null" in signed
assert "singleOrNull{it.sha==sourceSha&&it.size==bytes}" in signed
assert 'p.hex(digest.digest())==current.sha' in signed
assert "readOriginal(c,project,selected,s,current){}" in signed
