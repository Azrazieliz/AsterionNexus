#!/usr/bin/env python3
"""Check the ordinary File Creator learning entry and its explicit two routes."""
from pathlib import Path

src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus/NexusCreatorIntakeUi.kt"
code = src.read_text()
intro = code.split("if (!imported) {", 1)[1].split('Text("‹  Learning choices")', 1)[0]
before, optional = intro.split("if(showMotionStudy){", 1)
assert 'var showMotionStudy by remember { mutableStateOf(false) }' in code
assert 'Text("Use signed Creator lessons")' in before
assert 'if(selectPurpose()==now){imported=true;message=""}' in before
assert 'onClick={showMotionStudy=!showMotionStudy}' in before
assert 'stereo WAV' not in before and 'authoring=true' not in before
assert 'stereo WAV' in optional and 'not required for other Knowledge types' in optional
assert 'if(selectPurpose()==now){authoring=true;message=""}' in optional
assert 'does not start learning or approve a production edition' in before
assert 'NexusCreatorTraining' not in intro and 'start(' not in intro
print("Signed Creator lessons are primary; the purpose-gated motion exercise is explicit and optional.")
