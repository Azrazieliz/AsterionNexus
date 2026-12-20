#!/usr/bin/env python3
"""Keep exact held-out revisions and authority live without exposing original bytes."""
from pathlib import Path
src = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/asterion/nexus'
partition = (src / 'NexusCorpusPartition.kt').read_text()
check = partition.split('internal fun checkEvaluationAdmissions(', 1)[1].split('private fun protectedKeys', 1)[0]
assert 'admission.requireCurrent(read(admission.inventory,admission.snapshot))' in check
assert 'setOf("development","sealed")' in check and 'selectedAssets' not in check
assert 'actual.getString("revision")==revision' in partition
assert '"nexus-independent-partitions/3"' in partition and '.put("revision",revision)' in partition
entry = (src / 'NexusNativeAcquisition.kt').read_text()
current = entry.split('private fun requireCurrentEvaluation(', 1)[1].split('fun importWorking', 1)[0]
assert 'frontiers(c,g.evaluationBindings.getJSONObject(role))' in current
assert 'store.requireObservedAdmission(client,inventory,snapshot)' in current
assert all(word not in current for word in ('selectedAssets(', 'client.original(', 'openFileDescriptor(', 'start('))
assert 'NexusNativePreparation.requireLiveConnection(c,record,true)' in entry
assert 'requireCurrent=::checkPartition' in entry
assert 'finish(c,target,g,id,validated,::checkPartition)' in entry
assert 'requireEvaluation={requireCurrentEvaluation(c,g,partition,client,store,signal)}' in entry
assert entry.count('openPreparedEmbedded(') == 2
assert 'openPreparedEmbedded(producer,options,client,store,prepared,' in entry
assert 'openPreparedEmbedded(target,options,client,store,prepared,' in entry
creator = (src / 'NexusNativeCreator.kt').read_text().split('    fun run(c:Context,runtime:NativePackage', 1)[1]
assert 'requireEvaluation()' in creator
assert creator.count('current()') >= 3
assert 'write(journal,saved,::current)' in creator
print('Held-out metadata stays exact and current across native slices without entering the constructor')
