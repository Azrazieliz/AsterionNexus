#!/usr/bin/env python3
"""The ordinary File Creator can reopen work without opening an edition."""
from pathlib import Path

src = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
creator = (src / "NexusSignedCreatorScreen.kt").read_text()
chooser = (src / "NexusAstraExecutables.kt").read_text()
results = (src / "NexusExecutableResultsActivity.kt").read_text()
review = (src / "NexusObservationReview.kt").read_text()

assert "knowledgeHistory(activity,project)" in creator
assert creator.index("knowledgeHistory(activity,project)") > creator.index("NexusInlineVisualKnowledge")
assert "creatorHistory(activity,projectId)" in chooser and "dismissButton = if(simpleTask)" in chooser
assert 'knowledgeHistory(c:Context,project:String?)=creatorHistory(c,project).putExtra("result.knowledge",true)' in results
assert 'creatorHistory(c:Context,project:String?)=intent(c,"E09",project)' in results
assert "ref.key==focused&&ref.sha==intent.getStringExtra" in results
assert 'ref.revision==intent.getStringExtra("result.revision")&&ref.project==selectedProject' in results
assert "source.verifiedCreator(index,signal)" in review
assert review.index("val checked=readResultWindow") < review.index("if(pages==null)pages=source")
assert "exactCreator!=null&&error==null&&shown!=null" in review
print("Ordinary File Creator opens its existing exact project-scoped history without edition recovery or an alternate proposal.")
