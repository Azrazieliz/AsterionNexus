"""Authored source check for D18's independent physical-transition reducer."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d18_cutover_join import observe_projection_transitions


def test_reducer_requires_actual_nonzero_affected_and_unaffected_records_in_both_directions():
    # Reducer fixture only: these are not runtime acceptance receipts.
    owner = "owner"
    b = {"namespace":owner,"baseline":"1"*64,"candidate":"2"*64,"revision":"3"*64}
    pair = {}
    deltas = {}
    for label, src, dst, old, new, marker in (
        ("promotion",b["baseline"],b["candidate"],"a","b","4"),
        ("rollback",b["candidate"],b["revision"],"b","a","5"),
    ):
        d = {"protocol":"asterion.native-live-projection-target-delta/1","namespace":owner,
             "targets":[{"operation":"affine","oldKey":old*64,"newKey":new*64}]}
        r = {"protocol":"asterion.native-live-projection-transition/1","transition":marker*64,
             "scope":{"ownerFileKey":"6"*64,"namespace":owner,"fromRevision":src,"toRevision":dst,"phase":label},
             "targets":[old*64],"successorTargets":[new*64],"evictionObserved":True,"selectiveRetentionObserved":True,
             "affected":[{"key":"7"*64,"target":old*64,"originalRecord":"8"*64,"removed":True,
                          "historicalObservationRetained":True}],
             "unaffected":{"kind":"live-affine","key":"9"*64,"ownerFileKey":"6"*64,"target":"c"*64,"record":"d"*64,"retained":True}}
        pair[label] = r
        deltas[label] = d
    actual = {"projectionCacheTransitions":pair,"projectionCacheTargetDeltas":deltas}
    def budget():
        return Budget(max_bytes=1<<20,max_work=1<<20,max_outputs=1<<20)
    assert observe_projection_transitions(actual,b,budget())=={"promotion":1,"rollback":1}
    wrong = deepcopy(actual)
    wrong["projectionCacheTransitions"]["rollback"]["affected"] = []
    with pytest.raises(OwnedFault,match="empty index"):
        observe_projection_transitions(wrong,b,budget())
    wrong = deepcopy(actual)
    wrong["projectionCacheTransitions"]["promotion"]["unaffected"]["target"] = "a"*64
    with pytest.raises(OwnedFault,match="retained unrelated"):
        observe_projection_transitions(wrong,b,budget())
    wrong = deepcopy(actual)
    wrong["projectionCacheTransitions"]["promotion"]["unaffected"]["target"] = "b"*64
    with pytest.raises(OwnedFault,match="retained unrelated"):
        observe_projection_transitions(wrong,b,budget())
    with pytest.raises(OwnedFault,match="cache-transition readback"):
        observe_projection_transitions({"projectionCacheTargetDeltas":deltas},b,budget())
