#!/usr/bin/env python3
"""Check that exact learned-edition changes cannot retarget staged architecture work."""
from pathlib import Path

src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
read=lambda name:(src/(name+".kt")).read_text()
store, trainer, plan, ui, diagnosis=(read(name) for name in (
    "NexusIntegratedExecutables","NexusCreatorTraining","NexusArchitectureEvolution",
    "NexusArchitectureGrowthUi","NexusLearningDiagnosis"))

restore=store.split('fun restore(c:',1)[1].split('fun reconnect(c:',1)[0]
assert restore.index('restoreActivation(') < restore.index('s.remove("architectureExpansion")') < restore.index('list.put(target)')
restore_install=store.split('if(identity.has("activation"))require(index!=null)',1)[1].split('fun expireCreatorReservation',1)[0]
assert 'if(revisions.getString(revisions.length()-1)!=sha)' in restore_install
assert restore_install.index('identity.remove("architectureExpansion")') < restore_install.index('commitIdentity()')

snapshot=trainer.split('fun architectureSelectionSource(',1)[1].split('fun architectureSource(c:',1)[0]
assert snapshot.index('NexusIntegratedExecutables.architectureOrigin(c,profile)') < snapshot.index('sha(it.raw)==expected')
assert 'return ArchitectureSource(origin.baselineSha256,expected,request)' in snapshot
assert 'NexusCreatorTraining.architectureSelectionSource(c,profile)' in ui
assert 'NexusArchitectureEvolution.edges(source.request)' in ui

choose=plan.split('fun select(c:',1)[1].split('fun adapt(',1)[0]
diagnosed=diagnosis.split('private fun expansion(',1)[1].split('fun followControlled',1)[0]
for path in (choose,diagnosed):
    assert 'val parent=origin.request' in path
    assert 'put("parentRequest",origin.requestSha256)' in path
    assert 'put("baselineSha256",origin.baselineSha256)' in path
    assert 'architectureSourceDigest(c,profile)' not in path
selection=store.split('fun selectExpansion(c:',1)[1].split('fun selectFocus',1)[0]
assert 'locked(c,profile)' in selection
assert selection.index('val origin=checkNotNull(architectureOrigin(dir,s))') < selection.index('expansionMatches(selection,')
assert selection.index('expansionMatches(selection,') < selection.index('s.put("architectureExpansion",')
assert 'expansionMatches(built,baseline,journal.getString("requestSha256"))' in store
print("Architecture selection and rollback use one exact retained learned predecessor")
