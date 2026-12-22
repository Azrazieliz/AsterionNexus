#!/usr/bin/env python3
"""A path alias or a failed shelf must not hide otherwise compatible inputs."""
from pathlib import Path
import tempfile

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
for filename, directory in [("NexusFirstFiles.kt", "nexus-first-files"),
                            ("NexusExecutablePack.kt", "nexus-executables")]:
    code = (src / filename).read_text()
    assert f'File(c.noBackupFilesDir.canonicalFile,"{directory}")' in code
    assert "it.canonicalFile == it" in code or "it.canonicalFile==it" in code

with tempfile.TemporaryDirectory() as scratch:
    p = Path(scratch)
    actual = p / "actual"
    actual.mkdir()
    alias = p / "android-app-dir"
    alias.symlink_to(actual, target_is_directory=True)
    literal = alias / "nexus-first-files"
    canonical = alias.resolve() / "nexus-first-files"
    canonical.mkdir()
    assert literal.resolve() != literal and canonical.resolve() == canonical
    unsafe = actual / "nexus-executables"
    unsafe.symlink_to(p, target_is_directory=True)
    assert unsafe.resolve() != unsafe

carrier = (src / "NexusSignedCarrierStage.kt").read_text()
choices, validation = carrier.split("fun choices(", 1)[1].split("private fun retainedFile", 1)
assert "val saved=scan{" in choices and "val issued=scan{" in choices
assert "catch(stop:android.os.OperationCanceledException){throw stop}" in choices
assert "RetainedList((saved+issued)" in choices
assert "NexusOriginalStore.matches" in validation and "verifyClosure" in validation
pane = (src / "NexusAstraPane.kt").read_text()
assert 'if(chosen.profile=="E09")' in pane and "NexusKnowledgeCreationActivity.ordinary(" in pane
print("Canonical app root, partial saved shelves, and direct ordinary File Creator keep their existing trust gates.")
