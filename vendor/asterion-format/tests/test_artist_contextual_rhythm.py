"""Deferred source fixtures for fitted K05 rhythm probabilities."""
import unittest

from asterion.knowledge_music_rhythm import fit_rhythmic_responses
from asterion.owned.contracts import Budget, OwnedFault


def example(work,partition,durations):
    tick=0
    events=[]
    for i,duration in enumerate(durations):
        events.append({"id":str(i),"startTick":tick,"durationTicks":duration,"role":"lead"})
        tick+=duration
    return {"sourceWork":work,"session":"session-"+work,"audio":"audio-"+work,
        "ticksPerBeat":4,"partition":partition,"posteriorWeight":1,"events":events,
        "motifs":[{"id":"motif","family":"test","events":[event["id"] for event in events]}]}


class ContextualRhythm(unittest.TestCase):
    def test_initial_long_value_improves_disjoint_phrase_clock_predictions(self):
        seen=[example("fit-"+str(i),"fit",[2,1,1]) for i in range(3)]
        held=[example("selection-"+str(i),"selection",[2,1,1]) for i in range(2)]
        model=fit_rhythmic_responses({"test":{"role":"lead"}},seen,held,resolution=4,
            budget=Budget(1<<20,100_000,1<<20))
        initial=next(row for row in model["test"]["rows"] if row["phase"]==row["previousTicks"]==0)
        fitted=next(row["weight"] for row in initial["weights"] if row["ticks"]==2)
        self.assertGreater(fitted/initial["total"],1/3)
        self.assertGreater(initial["selectionLogLossGain"],0)
        held[0]["audio"]=seen[0]["audio"]
        with self.assertRaises(OwnedFault):
            fit_rhythmic_responses({"test":{"role":"lead"}},seen,held,resolution=4,
                budget=Budget(1<<20,100_000,1<<20))
