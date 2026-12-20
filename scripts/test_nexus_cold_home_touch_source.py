#!/usr/bin/env python3
"""Source contract for the launch artwork and the real Home touch route."""
from pathlib import Path
import re

MAIN = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"


def check(artwork, shell):
    assert "Canvas(" in artwork
    assert not re.search(r"\.(clickable|combinedClickable|pointerInput|pointerInteropFilter)\s*\(", artwork), (
        "Launch artwork must not intercept the first Home touch."
    )
    dispatch = shell.split("override fun dispatchTouchEvent(event:MotionEvent):Boolean{", 1)[1]
    body = dispatch.split("override fun onKeyDown", 1)[0].splitlines()
    statements = [line.strip() for line in body if line.strip() and not line.lstrip().startswith("//")]
    assert statements == [
        "if(coldLaunch&&event.actionMasked==MotionEvent.ACTION_DOWN)coldLaunch=false",
        "return super.dispatchTouchEvent(event)",
        "}",
    ], "A launch touch must still forward the same untouched gesture exactly once."
    assert "BackHandler { done() }" in artwork and "withTimeoutOrNull(1_600L)" in artwork
    assert 'if(coldLaunch&&activeSection=="Home"&&!directDialog)NexusColdOpen{coldLaunch=false}' in shell
    assert "onLocalHomeReady={coldLaunch=false}" in shell


if __name__ == "__main__":
    check((MAIN / "NexusColdOpen.kt").read_text(),
          (MAIN / "NexusPremiumHomeActivity.kt").read_text())
    print("Cold launch artwork leaves the first Home gesture to its actual control.")
