#!/usr/bin/env bash
# Drive the actual native window through the X server, then capture its displayed pixels.
set -Eeuo pipefail
out=${1:?evidence output directory}
mkdir -p "$out"
phase=initialization
failed() {
    local status=$?
    trap - ERR
    printf 'Native motion qualification failed in %s (exit %s)\n' "$phase" "$status" >&2
    if [[ -n ${id:-} ]]; then import -window "$id" "$out/failure-$phase.png" 2>/dev/null || true; fi
    if [[ -f $out/studio.log ]]; then tail -n 30 "$out/studio.log" >&2; fi
    find "$out" -maxdepth 1 -name '*.rgb' -exec sha256sum {} + >&2
    exit "$status"
}
trap failed ERR
source_before=$(sha256sum samples/packages/Waves.asterion | cut -d ' ' -f1)
native/target/debug/asterion-studio samples/packages/Waves.asterion --inspect >"$out/studio.log" 2>&1 &
studio=$!
trap 'kill "$studio" 2>/dev/null || true' EXIT
id=$(timeout 30 xdotool search --sync --name 'interference.*Asterion Studio' | head -1)
shot() { import -window "$id" "$out/$1.png"; }
plot() { convert "$out/$1.png" -crop 620x220+240+200 +repage -depth 8 rgb:"$out/$1.rgb"; }
shot opened
click_at() { xdotool mousemove --window "$id" "$1" "$2" mousedown 1; sleep .22; xdotool mouseup 1; sleep .45; }
phase=activate-representation
click_at 345 155
# Hit-test the native Step control twice. Each release separates the next gesture.
phase=single-step
click_at 335 519
shot frame-1
click_at 335 519
shot frame-2
plot frame-1
plot frame-2
if cmp -s "$out/frame-1.rgb" "$out/frame-2.rgb"; then
    printf 'Two native Step releases produced the same displayed plot\n' >&2
    false
fi
phase=playback-advance
xdotool mousemove --window "$id" 272 519 mousedown 1
sleep .25
xdotool mouseup 1
# Waves has a 32-tick period. A fixed 1.65s delay can land exactly one full
# period later, falsely reporting frozen playback even when the frame label
# advanced from 2 to 34. Observe an actual plot change and pause promptly.
# This is bounded and compares only plot pixels, never the moving frame label.
advanced=false
for attempt in {1..80}; do
    sleep .05
    shot playing
    plot playing
    if ! cmp -s "$out/frame-2.rgb" "$out/playing.rgb"; then advanced=true; break; fi
done
if [[ $advanced != true ]]; then
    printf 'Play produced no observable plot change during the bounded observation\n' >&2
    false
fi
phase=pause
xdotool mousedown 1
sleep .25
xdotool mouseup 1
sleep .5
shot paused
# Compare the plot region alone. A changing label cannot satisfy the motion check.
plot paused
if cmp -s "$out/frame-2.rgb" "$out/paused.rgb"; then
    printf 'Pause returned the same plot as the last manually stepped frame\n' >&2
    false
fi
phase=pause-stability
sleep .4
shot paused-stable
plot paused-stable
if ! cmp -s "$out/paused.rgb" "$out/paused-stable.rgb"; then
    printf 'The displayed plot continued changing after Pause\n' >&2
    false
fi
test "$(sha256sum samples/packages/Waves.asterion | cut -d ' ' -f1)" = "$source_before"
sha256sum "$out"/*.rgb
phase=window-close
xdotool windowfocus "$id" keydown Escape
sleep .25
xdotool keyup Escape
wait "$studio"
python - "$out" <<'PY'
import hashlib,json,pathlib,sys
root=pathlib.Path(sys.argv[1])
digest=lambda path:hashlib.sha256(path.read_bytes()).hexdigest()
evidence={"status":"passed","checks":["step-changes-plot","play-changes-plot","pause-after-observed-motion","pause-holds-plot","source-preservation"],
          "runtime_sha256":digest(pathlib.Path("native/target/debug/asterion-studio")),
          "source_sha256":digest(pathlib.Path("samples/packages/Waves.asterion")),
          "plot_sha256":{p.name:digest(p) for p in sorted(root.glob("*.rgb"))}}
(root/"motion-receipt.json").write_text(json.dumps(evidence,indent=2)+"\n")
print("Native Step, Play, Pause and source preservation passed")
PY
