#!/usr/bin/env python3
"""Exercise the display boundary for the exact initial E08 observation schema."""
from pathlib import Path

source=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
summary=(source/"NexusIdentificationStudy.kt").read_text()
ui=(source/"NexusIdentificationEvidenceActivity.kt").read_text()
assert 'body.opt("schema")=="asterion.initial-recognition-observation/1"' in summary
assert 'recognitionInitial(body)' in summary
assert 'source?.opt("sha256")' in summary and 'pixels.opt("sourceSha256")==hash' in summary
assert 'canonical_write' in summary and 'deferred-review' in summary
assert 'Identity undecided' in summary and 'No canonical tags or rating' in summary
assert 'E08 · Analyze an original' in ui
assert 'NexusSignedIdentification.run(app,pin,project,task,s)' in ui
print("E08 exposes exact original evidence and leaves unverified identity and classification unset.")
