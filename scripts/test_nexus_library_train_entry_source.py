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
assert 'key(section,cloudMedia,cloudAccountScope)' in launcher and 'rememberSaveable' in launcher
route = home.split('if(chooseLibraryStudy){', 1)[1].split('var requestedFolderState', 1)[0]
assert 'if(cloudMedia&&(section=="CoreGallery"||section=="Library"))' in route
assert 'NexusLibraryNativeTrainingChoice(activity,cloudAccountScope){chooseLibraryStudy=false}' in route
assert 'else NexusLibraryTrainChoice(activity){chooseLibraryStudy=false}' in route
cloud = (src / "NexusLibraryNativeTrainingUi.kt").read_text()
read_selection = cloud.split("LaunchedEffect(host,account,epoch){", 1)[1].split("fun resume(", 1)[0]
assert 'NexusLibraryNativeTraining.available(' in read_selection
assert 'resumeFromCloudLibrary' not in read_selection
assert 'resume(confirmation)' in cloud and 'picked!==review' in cloud and 'pending?.cancel()' in cloud
# An unscoped cloud entry must ask for one saved account, never open
# local study or borrow the primary upload account automatically.
account_route = cloud.split("internal fun NexusLibraryNativeTrainingChoice(", 1)[1].split(
    "private fun NexusLibraryNativeTrainingReview(", 1)[0]
assert 'account.isNotBlank()->NexusLibraryNativeTrainingReview(host,account,onClose,profile=profile)' in account_route
assert 'selected.isNotBlank()->NexusLibraryNativeTrainingReview(host,selected,onClose' in account_route
assert 'else->NexusTrainingAccountChoice(host,title,onClose){selected=it}' in account_route
assert 'FgTeraboxClient.independentlyReadableScopes(app)' in account_route
assert all(action not in account_route for action in ('resumeFromCloudLibrary(', 'dispatch(', 'resolveOriginal(', '.forScope('))
jobs = (src / "NexusNativeAcquisitionJobs.kt").read_text()
resume = jobs.split("fun resumeFromCloudLibrary", 1)[1].split("fun resume(", 1)[0]
assert resume.index("NexusLibraryNativeTraining.requireCurrent(") < resume.index("signal.throwIfCanceled()") < resume.index("resume(c,review.job.id)")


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
assert 'NexusLibraryNativeTrainingChoice(this@NexusExecutableLearningActivity, cloudAccount, profile)' in activity
assert 'OutlinedButton(onClick = onTrainFromTeraBox, enabled = idle && resumed)' in presentation
assert 'NexusLibraryNativeTrainingChoice(host, "", ::close)' in chooser
manifest = ElementTree.parse(root / "app/src/main/AndroidManifest.xml").getroot()
prefix = "{http://schemas.android.com/apk/res/android}"
entry = next(a for a in manifest.findall('.//activity') if a.get(prefix + 'name') == 'com.asterion.nexus.NexusExecutableLearningActivity')
assert entry.get(prefix + 'exported') == 'false'
# Next-page navigation must not become an approval, source grant, or
# a second worker. Confirming a later page still uses the normal prompt.
following = presentation.split('fun reviewFollowingGroup(', 1)[1].split('fun reviewSameGroup(', 1)[0]
assert 'review!=null || draft.olderPage!==cursor || cursor.profile!=profile || loadError' in following
assert 'NexusLibraryLearningApproval.older(app,cursor,check)' in following
assert 'draft.clearOlderPage(cursor)' in following
assert following.index('check.throwIfCanceled()') < following.index('draft.openedOlderPage(cursor,next)')
assert all(action not in following for action in ('approve(', 'begin(', 'advance(', 'requireActive(', 'resolveOriginal('))
assert '"The next group needs its own approval and has a separate checkpoint."' in presentation
confirmed = presentation.split('val exact = checked.withSelected(selectedIds)', 1)[1].split('Approve revised group', 1)[0]
assert confirmed.index('NexusLibraryLearningApproval.approve(host, exact, check)') < confirmed.index('draft.approvalSaved(checked)')
assert 'Cancel review' in presentation
cursor = (src / 'NexusLibraryReviewCursor.kt').read_text()
assert all(forbidden not in cursor.split('internal class NexusLibraryReviewCursor(', 1)[1]
           for forbidden in ('Approval', 'Pin', 'Uri', 'sha256', 'job', 'signature'))
print("Library Train separates local review from explicit exact-cloud continuation without granting new authority")

# A prepared setup is neither a queue record nor a remapped stopped job.
prepared = (src / "NexusLibraryPreparedTraining.kt").read_text()
save = prepared.split("    fun save(", 1)[1].split("    private fun choice(", 1)[0]
assert all(prohibited not in save for prohibited in ("enqueue(", "schedule(", "nativeAcquisition", ".readText(", '"signingKeyFile"'))
assert save.index("retainedBaseline") < save.index("reviewRoster") < save.index("retain(c,row,signal)")
assert "libraryFrontiers" in save and "requireBinding(c,binding)" in save
select = prepared.split("    fun choices(", 1)[1].split("    fun dispatch(", 1)[0]
assert "original.account!=binding.account" in select and "hasTrainingHistory" in select
assert all(effect not in select for effect in ("enqueue(", "retain(c,row", "dispatch("))
dispatch = prepared.split("    fun dispatch(", 1)[1]
assert dispatch.index("choice(c,row,source,catalogue,signal)==shown") < dispatch.index("enqueue(")
assert "startInBackground=true" in dispatch and "preparedLibrary=shown" in dispatch
assert "NexusLibraryPreparedTraining.dispatch(" not in read_selection
assert "onClick={startPrepared(start)}" in cloud and "Lifecycle.Event.ON_PAUSE" in cloud
write = jobs.split("@Synchronized fun enqueue(", 1)[1].split("fun enqueueResearch(", 1)[0]
assert write.index("requirePrepared()\n        write(c,j)") < write.index("schedule(c,j)")
worker = jobs.split("override fun doWork():Result", 1)[1]
assert worker.index("NexusLibraryPreparedTraining.requireBinding") < worker.index("beginStart(") < worker.index('invoke("start")')
advanced = (src / "NexusNativeAcquisitionActivity.kt").read_text()
assert 'onClick={askRoster("prepare-library")}' in advanced
assert 'NexusLibraryPreparedTraining.save(' in advanced and 'No training was started.' in advanced
print("Prepared Library training saves exact references only and starts solely after a fresh owner confirmation")

# Showing blocked work must not mask preparation of an independent current
# catalogue. This path may observe metadata, but never changes a native job.
listing = (src / "NexusLibraryNativeTraining.kt").read_text()
available = listing.split("    fun available(", 1)[1].split("    internal fun reviewListing(", 1)[0]
assert available.index("val listing=reviewListing(") < available.index('require(exactSource(requested') < available.index("return listing")
choices = listing.split("    internal fun reviewListing(", 1)[1].split("    fun requireCurrent(", 1)[0]
assert "saved.isNotEmpty()->Missing.RETAINED_REVIEW" in choices
assert "if(currentCatalogue==null)preparation(requested,source,target())else null" in choices
assert "missing==Missing.CATALOGUE" not in choices
assert "Listing(choices,missing,preparation,saved,prepared.ready,prepared.needsReview,started)" in choices
assert "||started.isNotEmpty()->null" in choices
assert "started=ready.started" in read_selection
assert "items(started,key=" in cloud and "onClick={openStarted(entry)}" in cloud
open_current=listing.split("fun requireStartedCurrent(",1)[1].split("fun available(",1)[0]
assert open_current.index("source()==shown.source") < open_current.index("NexusNativeAcquisitionJobs.read(c,shown.id)")
assert "requireStartedIdentity(shown,current,source())" in open_current
assert all(effect not in open_current for effect in ("enqueue(", "resume(", "opening(", "NativeAcquisition.operation("))
recorded=cloud.split("fun openRecorded(",1)[1].split("val confirmation=picked",1)[0]
assert recorded.index("verify(signal)") < recorded.index("openExactProgress(id)")
exact_progress = cloud.split("    fun openExactProgress(",1)[1].split("    fun close(",1)[0]
assert ".putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id)" in exact_progress
assert ".putExtra(NexusNativeAcquisitionActivity.EXTRA_LIBRARY_TRAINING_PROGRESS,true)" in exact_progress
assert cloud.count("host.startActivity(") == 1
assert "Review training setup in Native work" not in cloud and "owner signing key" not in cloud
assert "if(!showingTraining)FlowRow" in advanced and 'if(showingTraining)"Training progress"' in advanced
assert 'if(showingTraining)focus!=null&&job.optString("id")==focus' in advanced
assert 'if(!libraryProgress&&!researchOnly&&!jobsLoaded&&backgroundJobs.isEmpty()' in advanced
assert all(effect not in recorded for effect in ("enqueue(", "resumeFromCloudLibrary(", "dispatch(", "resolveOriginal("))
prepare = listing.split("    fun prepare(", 1)[1].split("    fun exactSource(", 1)[0]
assert "maintainCatalogue=false" in prepare and prepare.count("checkSource()") >= 3
assert all(effect not in prepare for effect in ("resume(", "dispatch(", "enqueue(", "resolveOriginal(", "grant("))
assert "preparation=ready.preparation" in read_selection and "saved=ready.saved" in read_selection
assert 'onClick={prepare(shown)}' in cloud and 'Text("Open saved progress")' in cloud
assert 'shown.target.state=="READY"' in prepare and 'recoverTrainingCatalogue(c,shown.target)' in prepare
inventory = (src / "NexusLibraryInventory.kt").read_text()
recovery = inventory.split("    internal fun recoverTrainingCatalogue(",1)[1].split(
    "    /** Explicit new source observation",1)[0]
assert 'target.state=="READY"&&target.capture.isBlank()&&target.inventory.isNotBlank()' in recovery
assert 'requireConnection(source,target.connectionEpoch)' in recovery
assert 'only=source.id' in recovery and 'require(same==target)' in recovery
assert 'FgTeraboxClient.forScope(c,selected.account)' in recovery
assert 'NexusCorpusInventory.beginCatalogueObservation(c,owner,selected.id,key)' in recovery
assert all(effect not in recovery for effect in ('startPending(', 'NexusLibraryInventoryJob.schedule',
    'resolveOriginal(', 'grant(', 'enqueue(', 'cancel(', 'observeForSearch('))
assert 'it.id==chosen.id&&it.state=="READY"&&it.capture!=null' in inventory
print("A blocked retained run and exact account-only catalogue recovery are independent")

# A scoped entry launches only the real role form or the already selected
# account; neither opening alone nor a generator Knowledge grant starts learning.
direct_train = (src / "NexusExecutableTraining.kt").read_text()
assert '"E07"->true' in direct_train and '"E08"->NexusFullAcquisition.route(profile)!=null' in direct_train
assert '"E09"->' not in direct_train
assert 'NexusLibraryNativeTrainingChoice(host,account,profile,onClose)' in direct_train
assert 'NexusExecutableLearningActivity.training(host,profile,project.takeIf{it.isNotBlank()},account)' in direct_train
assert 'NexusGeometryTrainAction(host,account,onClose)' in direct_train
assert direct_train.index('NexusGeometryTrainAction(host,account,onClose)') < direct_train.index('NexusLibraryNativeTrainingChoice(host,account,profile,onClose)')
direct_form = activity.split('if(directTraining){',1)[1].split('else if (libraryStudy)',1)[0]
for form in ('NexusVisualIntakeUi','NexusSpatialIntakeUi','NexusSoundIntakeUi','NexusVoiceIntakeUi',
             'NexusFirstWritingPage','NexusRecognitionIntakeUi'):
    assert form in direct_form
assert not any(x in direct_form for x in ('Advanced options', 'NexusCreatorIntakeUi(', 'runFull(', 'dispatch('))
assert 'showAdvanced=false' in direct_form and 'showAdvancedLesson=false' in direct_form
assert 'Nothing was started.' in cloud and 'No approved TeraBox training scope for' in cloud
assert available.index('matches(profile,row.optString("targetDerivative"))') < available.index('startedRun(row')
assert available.index('matches(profile,row.optString("targetDerivative"))') < available.index('validate(c,row')
assert 'choices(c,source,it,signal,profile)' in available
assert select.index('matches(profile,row.optString("targetDerivative"))') < select.index('choice(c,row')
assert 'matches(profile,review.job.derivative)' in cloud and 'matches(profile,shown.derivative)' in cloud
print("Direct native forms and exact executable/account cloud scope share no implicit approval")
