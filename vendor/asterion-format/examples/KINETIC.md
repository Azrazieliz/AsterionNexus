# Executable four-package fixture: kinetic aperture

This example tests the format rather than pretending to implement artistic intelligence. Its four *actual binary files* are committed under [kinetic/](kinetic/). A browser view and headless client invoke the same Asterion entrypoint. The geometry is not a prerecorded animation or an AI-generated image.

| Package | Authority |
|---|---|
| Aperture.asterion | Checked construction operators, representation descriptor, exact imports |
| Mechanism.astk | Outer and inner octagonal geometry parameters |
| Motion.astk | Independent deterministic phase operator |
| Palette.asta | Flat material/color properties |

At every integer tick 0–20, the executor calls Motion/phase, constructs eight annular sectors and an opening with integer coordinates, validates geometric bounds, and returns a renderer-independent frame and full receipt. The SVG viewer projects those polygons; its host clock merely chooses a tick. Identical tick, files and seed produce identical receipts. The exact shoelace area is tested for every tick, as is sector tiling and deterministic replay.

## Run
```sh
node examples/kinetic-test.mjs
node reference/cli.mjs run examples/kinetic/Aperture.asterion Aperture/frame '{"tick":10}' examples/kinetic/Mechanism.astk examples/kinetic/Motion.astk examples/kinetic/Palette.asta
python -m http.server 8000
```
Open http://localhost:8000/examples/kinetic.html and select Open bundled packages. Drag the slider or play/pause; inspect the exact dependency hashes and export a machine receipt. The local HTTP server is only for ES modules and binary files, not a cloud or AI dependency. The viewer is a narrow representation-profile implementation, not general Studio conformance. Its browser interaction still requires actual browser smoke testing; machine geometry and binary conformance are checked separately.

The core remains a bounded declarative language with integer arithmetic; a general-purpose graphics system, runtime component ABI, advanced semantic compiler and artistic theory are future work. This fixture establishes reusable composition and machine/visual consistency, not sophisticated art.
