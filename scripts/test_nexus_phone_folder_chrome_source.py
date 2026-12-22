#!/usr/bin/env python3
"""The desktop and cloud file pickers retain their navigation; viewer chrome is separate."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
shell = (src / "NexusPremiumHomeActivity.kt").read_text()
assert 'val fixedLibraryChrome=cloudContent||section=="Library:DeviceFolders"' in shell
assert 'val immersiveChrome=!compactHome&&!fixedLibraryChrome' in shell
assert 'if(immersiveChrome&&chromeVisible&&!showMore&&!showTools&&!showSearch&&focused)' in shell
assert 'if(fixedLibraryChrome&&!showSearch){' in shell
assert 'if(!compact)DropdownMenuItem(text={Text("Train")}' in shell
assert 'else NexusLibraryTrainChoice(activity){chooseLibraryStudy=false}' in shell
assert 'if(compactHome)NexusHomeDock(' in shell
print("Phone folder navigation stays present for ordinary Train without changing viewer chrome.")
