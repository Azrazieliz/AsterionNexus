#!/usr/bin/env python3
"""Detect known imposed content conditions in tracked production source.

This does not analyze arbitrary program behavior. Owner-selected search
criteria and descriptive classification labels are not imposed content gates.
Historical documents and compatibility fixtures are deliberately outside the
production scan so existing saved selections can still be tested.
"""
from pathlib import Path
import re
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
PATTERNS = (
    re.compile(r"non[-_ ]?sexual", re.IGNORECASE),
    re.compile(r"age[-_ ]?appropriate", re.IGNORECASE),
    re.compile(r"\bsfw[-_ ]?only\b", re.IGNORECASE),
    re.compile(r"\b(?:block|deny|forbid|restrict|filter)[-_ ]*(?:nsfw|adult|sexual)\b", re.IGNORECASE),
    re.compile(r"\b(?:nsfw|adult|sexual)[-_ ]*(?:blocked|denied|forbidden|restricted)\b", re.IGNORECASE),
    re.compile(r"\bcontent[-_ ]*(?:moderation|censorship)\b", re.IGNORECASE),
    re.compile(r"required_content_rating_missing_or_conflicting"),
    re.compile(r"\b(?:rtCount|ratingCount)\s*!=\s*1\b"),
    re.compile(r"neutralPoseIndependentOfCostume|fullBodyAndPerspectives|artisticQualityAndIndependence"),
    re.compile(r"neutral stance and expression|anatomical full-body", re.IGNORECASE),
)
CONTENT_CONDITION = re.compile("|".join(pattern.pattern for pattern in PATTERNS), re.IGNORECASE)
SUFFIXES = {".py", ".rs", ".kt", ".java", ".js", ".ts", ".json", ".html", ".xml", ".c", ".cpp", ".h"}


def production(path):
    parts = Path(path).parts
    if any(part in {"test", "tests", "androidTest", "samples", "fixtures", "docs", "spec",
                    "implementation", "qualification", "scripts", "build", "target"} for part in parts):
        return False
    return Path(path).suffix in SUFFIXES


def violations(root):
    tracked = subprocess.check_output(
        ["git", "ls-files", "--recurse-submodules", "-z"], cwd=root
    ).decode("utf-8").split("\0")
    untracked = subprocess.check_output(
        ["git", "ls-files", "--others", "--exclude-standard", "-z"], cwd=root
    ).decode("utf-8").split("\0")
    for name in sorted(set(tracked + untracked)):
        if not name or not production(name):
            continue
        path = root / name
        if not path.is_file():
            continue
        try:
            source = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        for line, text in enumerate(source.splitlines(), 1):
            if CONTENT_CONDITION.search(text):
                yield f"{name}:{line}: imposed content condition requires owner review"


def main():
    found = list(violations(ROOT))
    if found:
        print("\n".join(found), file=sys.stderr)
        return 1
    print("No known imposed content conditions found in tracked production source.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
