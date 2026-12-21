#!/usr/bin/env python3
"""The mounted ordinary E04 route is distinct from authored/reviewed Director."""
from pathlib import Path

source = Path(__file__).resolve().parents[1] / "app/src/main/java/com/asterion/nexus"
launcher = (source / "NexusFirstUse.kt").read_text()
activity = (source / "NexusAnimationSequenceActivity.kt").read_text()
surface = (source / "NexusNativeSurface.kt").read_text()
motion = (source / "NexusVisualKnowledge.kt").read_text()
brief = (source / "NexusControlCreativeBrief.kt").read_text()
playback = (source / "NexusAnimationPlayback.kt").read_text()

assert '"E04"->NexusAnimationSequenceActivity::class.java' in launcher
assert "verify(directTarget, simpleTask = true)" in launcher
assert "putExtra(NexusFirstUse.SIMPLE_TASK, simpleTask)" in launcher
assert "NexusAnimationEntry.from(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)" in activity
assert "NexusAnimationEntry.SIGNED_TASK->SignedTask(pin,project)" in activity
assert "NexusAnimationEntry.ADVANCED,NexusAnimationEntry.REVIEWED->Director(pin,project)" in activity
ordinary, director = activity.split("private fun SignedTask", 1)[1].split("private fun Director", 1)
assert "NexusSignedAnimationTask(pin,project" in ordinary
signed = (source / "NexusSignedAnimationTask.kt").read_text()
control = (source / "NexusControlAnimation.kt").read_text()
assert "NexusExecutableResultsActivity.intent" in ordinary and 'Text("Saved animations")' in ordinary
assert 'NexusControlGrants.OWNER,wire,false,signal' in control
assert 'review.accepted&&review.edition==pin' in control
assert 'store.read(base,key)' in control or 'p.digest(take.json())==choice.plan' in control
assert 'val exact=NexusControlAnimation.openApprovedTask' in signed
assert signed.index("val exact=NexusControlAnimation.openApprovedTask") < signed.index("NexusAnimationSequence.run(")
assert 'NexusDirectorReview.gate(pin,exact.take),controlTask=exact' in signed
runner = (source / "NexusAnimationSequence.kt").read_text()
assert 'controlTask.current(c,pin,take,signal)' in runner
assert 'profiles.ordinaryOpening(c,pin,signal)' in control
assert 'NexusAnimationMovie.verified' in playback
assert 'NexusControlAnimation.accept(' not in signed
assert 'review.request.timed==choice.timed&&take.cues.isNotEmpty()==choice.timed' in control
closure = control.split('fun validateClosure(',1)[1].split('private fun deliveryBody',1)[0]
assert 'load(scopeFile(c,q))' in closure and 'load(claim(c,q))' in closure
assert 'NexusAnimationEntry.approved(' in closure
consent = (source / "NexusControlLibraryConsentActivity.kt").read_text()
assert 'scopeReady()' in consent and 'exchange.accept(applicationContext, review, project)' in consent
assert 'Open Animation without running it.' in consent
for forbidden in ('OutlinedTextField','E04Take(','NexusMeasuredProduction.EXTRA','intent.getStringExtra(','body.put('):
    assert forbidden not in signed
assert 'AnimationPlayback(pin,' in signed
assert '"Open Advanced Director"' in ordinary
assert "NexusIntegratedExecutables.retained(applicationContext,pin)" in ordinary
assert "NexusMeasuredProduction.current(applicationContext,pin,null)" in ordinary
assert "NexusPrivateReviewSource.uri(this@NexusAnimationSequenceActivity,pin)" in ordinary
assert '.putExtra("project",project)' in ordinary
for forbidden in ("OutlinedTextField", "NexusAnimationSequence.run(", "motion.condition",
                  "NexusControlCreativeBrief", "putExtra(NexusFirstUse.SIMPLE_TASK",
                  "putExtra(NexusMeasuredProduction.EXTRA", "putExtras(", 'putExtra("plan"'):
    assert forbidden not in ordinary
assert 'putExtra(NexusMeasuredProduction.EXTRA,route.certificate)' in surface
assert 'text="Direct or revise a sequence"' in surface
assert 'OutlinedTextField(shot.instruction' in director
assert 'NexusAnimationSequence.run(account,pin,edit,signal,decision,permit,preview' in director
assert 'AnimationPlayback(pin,takeDigest,selected,idle,soundExpected=take.cues.isNotEmpty())' in director
assert 'NexusAnimationMovie.verified(NexusAnimationTakes.base(app,pin),result,signal)' in playback
assert '"K06"->"motion.condition"' in motion
assert 'body.get("authorization")=="prepare-private-plan-only"' in brief
print("Ordinary E04 runs an unchanged already-approved signed plan, never reference Knowledge or an unapproved brief")
