# Native motion test correction — 2026-12-04

## Observed failure and cause

The Linux job [145170864106](https://github.com/Azrazieliz/.asterion/actions/runs/47370243187/job/145170864106) at source `e78547c3fae109b0f55f43095d6f28b1b6d9e6b3` passed the native unit/integration suite and real material renderer checks. Its actual desktop motion step exited 1. This was not an apt, X-server startup, frozen runtime or lost-button failure.

The retained native-window evidence artifact `15858358025` (archive SHA-256 `b1fa61a5c6ef77d96c0b2af1dab9bac4170eae78f4309fd62136e655ae82781d`) shows manually stepped frame 1 followed by frame 2, then playback at frame 28, then paused frame 34. `samples/source/waves.ast` defines its pulse with `x % 32`; the composed plot therefore repeats every 32 ticks. The old fixed 1.65-second playback wait happened to stop exactly one period after frame 2. A correct frame 34 legitimately had identical plot pixels, triggering the second comparison:

| Capture | Actual frame | Plot SHA-256 |
| --- | ---: | --- |
| frame-1 | 1 | `4fb472f5de45964500d7f55bcf7e7b88729feec2b167006c887d1687313513cc` |
| frame-2 | 2 | `2a79f8e01fa0b46b355c4298df5826ccca673d0ee52f2fa0d9c075590339995a` |
| paused | 34 | `2a79f8e01fa0b46b355c4298df5826ccca673d0ee52f2fa0d9c075590339995a` |

## Correction and acceptance

The test now observes the actual displayed plot after Play until a different image is visible, under a bounded loop, then promptly pauses. Both original comparisons remain mandatory: the two manual Step frames must differ, and the final paused plot must differ from the second manual Step frame. The test additionally requires an observed plot change during Play, equal plot pixels after a subsequent paused observation, and unchanged source package bytes. Moving labels cannot satisfy any comparison because all comparisons use the existing plot-only crop.

The Activate click was moved inside the existing visible button. Failures now name their phase and retain a screenshot, log tail and available plot hashes. No production runtime, waveform fixture or clock behavior was changed for this correction.

The corrected script passed on the actual local native desktop host under authenticated Xvfb. Exact executable, source and pixel hashes are in `NATIVE-MOTION-LOCAL.json`. This is a local executable-bound result; clean release qualification remains the subsequent CI run at the published commit.
