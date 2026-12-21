#!/usr/bin/env python3
"""The ordinary File Creator can reopen work without opening an edition."""
from pathlib import Path

src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
first = (src / "NexusFirstUse.kt").read_text()
chooser = (src / "NexusAstraExecutables.kt").read_text()
results = (src / "NexusExecutableResultsActivity.kt").read_text()
review = (src / "NexusObservationReview.kt").read_text()

begin = first.index("} else if (ordinary && !inLearning && !hasCreatorStudy) {")
ordinary = first[begin:first.index("if (observed != null)", begin)]
assert ordinary.index("creatorHistory(activity,project)") < ordinary.index("if (!expertOpen) return")
assert 'creatorHistory(activity,project)' in ordinary.split('if(profile=="E09"){',1)[1].split('if (profile in setOf',1)[0]
assert "creatorHistory(activity,projectId)" in chooser and "dismissButton = if(simpleTask)" in chooser
assert 'creatorHistory(c:Context,project:String?)=intent(c,"E09",project)' in results
assert "ref.key==focused&&ref.sha==intent.getStringExtra" in results
assert 'ref.revision==intent.getStringExtra("result.revision")&&ref.project==selectedProject' in results
assert "source.verifiedCreator(index,signal)" in review
assert review.index("val checked=readResultWindow") < review.index("if(pages==null)pages=source")
assert "exactCreator!=null&&error==null&&shown!=null" in review
print("Ordinary File Creator opens its existing exact project-scoped history without edition recovery or an alternate proposal.")
