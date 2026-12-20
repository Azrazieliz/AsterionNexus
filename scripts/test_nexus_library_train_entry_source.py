#!/usr/bin/env python3
"""Library Train opens actual installed study review, without starting or approving it."""
from pathlib import Path
from xml.etree import ElementTree

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/java/com/asterion/nexus"
shell = (src / "NexusPremiumHomeActivity.kt").read_text()
home = shell.split('@Composable fun SectionMenu(', 1)[0].split('private fun NexusHome(', 1)[1]
library = home.split('else->when(destination){', 1)[1].split('"Downloading"->{', 1)[0]
assert '"Library"->{' in library and 'Text("Train")' in library
assert 'onClick={done{chooseLibraryStudy=true}}' in library
launcher = home.split('var chooseLibraryStudy by ', 1)[1].split('if(chooseLibraryStudy)', 1)[0]
assert 'key(section,cloudAccountScope)' in launcher and 'rememberSaveable' in launcher
assert 'NexusLibraryTrainChoice(activity){chooseLibraryStudy=false}' in home

presentation = (src / "NexusLibraryLearningUi.kt").read_text()
chooser = presentation.split('internal fun NexusLibraryTrainChoice(', 1)[1].split('internal fun NexusLibraryLearningEntry(', 1)[0]
assert 'NexusLibraryLearningPresentation.supports(option.code, null)' in chooser
launch_review = chooser.split('fun open(option:', 1)[1].split('LaunchedEffect(host)', 1)[0]
assert 'closed || host.isFinishing || host.isDestroyed' in launch_review
assert '!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)' in launch_review
assert launch_review.index('closed = true') < launch_review.index(
    'startActivity(NexusExecutableLearningActivity.libraryStudy(host, option.code))'
)
assert 'DisposableEffect(host, lifecycle) { onDispose { closed = true } }' in chooser
assert 'onDismissRequest = ::close' in chooser and 'enabled = !closed' in chooser
assert 'closed = false' in launch_review and 'startFailed = true' in launch_review
assert 'Cloud-only originals aren’t supported' in chooser
assert all(effect not in chooser for effect in ('advance(', 'approve(', 'review(', 'resolveOriginal('))

activity = (src / "NexusExecutableLearningActivity.kt").read_text()
launch = activity.split('fun libraryStudy(', 1)[1].split('fun intent(', 1)[0]
assert 'require(NexusLibraryLearningApproval.supports(profile))' in launch
assert 'putExtra(LIBRARY_STUDY, true)' in launch and '"project"' not in launch
direct = activity.split('if (libraryStudy) {', 1)[1].split('} else if(fixedProduction){', 1)[0]
assert 'if (libraryAvailable && !fixedProduction)' in direct and 'NexusLibraryLearningPage(' in direct
assert 'finish()' in direct and 'Back to Library' in direct
manifest = ElementTree.parse(root / "app/src/main/AndroidManifest.xml").getroot()
prefix = "{http://schemas.android.com/apk/res/android}"
entry = next(a for a in manifest.findall('.//activity') if a.get(prefix + 'name') == 'com.asterion.nexus.NexusExecutableLearningActivity')
assert entry.get(prefix + 'exported') == 'false'
print("Library Train opens installed local-original study review without approval or execution")
