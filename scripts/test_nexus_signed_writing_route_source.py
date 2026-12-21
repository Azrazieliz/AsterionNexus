#!/usr/bin/env python3
"""Mounted E07 uses approved task instructions and keeps the saved locator exact."""
from pathlib import Path
import unittest

SOURCE = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus'


def verify(activity, view, task, sequence, results):
    assert 'if(ordinary)NexusSignedWritingView(' in activity and '}else ComposeDocument(pin,project)' in activity
    assert 'if(ordinary&&(intent.hasExtra(NexusMeasuredProduction.EXTRA)' in activity
    assert 'OutlinedTextField(' not in view
    assert 'NexusSignedWritingTask.run(app,pin,project,exact,signal)' in view
    assert 'NexusSignedCarrierStage.stage(app,uri,pin,NexusSignedWritingContract.profiles,signal)' in view
    assert 'NexusSignedWritingTask.Source.Picked(original)' in view and 'pending.getAndSet(null)?.close()' in view
    assert '.put("method","nexusSignedTask")' in task and '.put("expected",pin.revision)' in task
    assert 'staged.requireCurrent(c)' in task and 'files.requireStudySelection(c,it)==pin' in task
    assert 'NexusFirstFiles.entries(c)' in task and 'NexusFirstFiles.binding(it)==pin' in task
    assert 'row.getString("manifestChunk")==manifest' in task and 'it.isEmpty()||it==project' in task
    assert 'NexusPrivateReviewSource.file(c,pin).path' in task
    assert 'NexusControlAssetWork.general(c,"E07")==pin' in task
    native = sequence.split('private fun runInternal(',1)[1]
    assert 'task.revision?.let{signedRevision(c,pin,project,it,task.opening,signal)}' in sequence
    assert '?:Plan(task.opening,task.continuations,null,"")' in sequence
    correction = sequence.split('private fun signedRevision(',1)[1].split('private fun openParent(',1)[0]
    assert 'retainedParent(c,pin,project,ref)' in correction and 'retained.index.getString("plan")' in correction
    assert '.approvedRevision(correction)' in correction and 'latest(' not in correction
    parent = sequence.split('private fun openParent(',1)[1].split('internal fun verifyProtected(',1)[0]
    assert 'retainedParent(c,pin,project,ref)' in parent and 'NexusIntegratedResults.verify(file,saved,signal)' in parent
    assert 'p.canonical(native.getJSONArray("knowledge"))==p.canonical(closure)' in parent
    assert 'plan.section==exact.section&&plan.correction==signed.accepted.opening' in native
    assert native.index('val signedParent=if(signed==null)null else plan.parent?.let{openParent(') < native.index(
        'val visible=NexusIntegratedResults.reopenWritingCapture')
    assert 'signed.accepted.requireSources(sources)' in native
    beginning = native.index('signed?.readback?.invoke(native)')
    execute = native.index('val observed=JSONObject(native.request(wire))')
    final = native.index('signed?.readback?.invoke(null)')
    publish = native.index('NexusIntegratedResults.retainWriting(c,pin,output,receipt,signal)')
    assert beginning < execute < final < publish
    assert native.count('if(provenance!=null)put("signedTask",provenance)') == 3
    assert 'NexusIntegratedResults.savedSignedWriting(c,pin,result,signal)' in native
    assert 'rememberSaveable(pin.sha,project)' in view and 'NexusResultReference.save(app,saved.saved)' in view
    assert 'NexusResultReference.reopen(app,"E07",token)' in view
    assert 'exact.producer==pin.sha' in view and 'exact.project.orEmpty()==project' in view
    assert view.index('NexusIntegratedResults.verify(file,exact,signal)') < view.index('NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(reopened))')
    saved = results.split('internal fun savedSignedWriting(',1)[1].split('fun reopenWritingCapture(',1)[0]
    assert 'val (item,file)=resolve(c,uri(c,stub))' in saved and 'verify(file,item,signal)' in saved


class SignedWritingRoute(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = [(SOURCE / name).read_text() for name in (
            'NexusWritingSequenceActivity.kt','NexusSignedWritingView.kt','NexusSignedWritingTask.kt',
            'NexusWritingSequence.kt','NexusIntegratedResults.kt')]

    def test_exact_native_and_retained_route(self):
        verify(*self.source)
        launcher = (SOURCE / "NexusFirstUse.kt").read_text()
        ordinary = launcher.split("} else if (ordinary && !inLearning && !hasCreatorStudy) {",1)[1]
        assert 'if(profile=="E07")TextButton(onClick={' in ordinary and 'Text("Saved documents")' in ordinary

    def test_manual_bypass_or_dropped_current_recheck_do_not_pass(self):
        for index,before,after in [(0,'if(ordinary)NexusSignedWritingView(','if(false)NexusSignedWritingView('),
                                   (3,'signed?.readback?.invoke(native)','Unit'),
                                   (3,'retained.index.getString("plan")','latest()'),
                                   (3,'val signedParent=if(signed==null)null else plan.parent?.let{openParent(',
                                       'val alternateParent=if(signed==null)null else plan.parent?.let{openParent(')]:
            copies=self.source[:]
            self.assertIn(before,copies[index])
            copies[index]=copies[index].replace(before,after,1)
            with self.assertRaises((ValueError, AssertionError)):
                verify(*copies)


if __name__ == '__main__':
    unittest.main()
