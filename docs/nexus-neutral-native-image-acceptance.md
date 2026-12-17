# One real E01/E02 image: isolated acceptance protocol

This is a manual app production step followed by a guarded **readback-only**
fixture. The fixture refuses to invent an edition, approve a lesson, seed a PNG,
publish anything to a provider, or produce an image itself. The format examples,
the Library pixel fixture and the standalone PNG encoder test are not learned
image intelligences.

## Preconditions

- Use a fresh, disposable, x86_64 AOSP guest with the exact source-pinned
  debuggable phonepilot package `com.asterion.nexus.testphone1111`. Keep
  airplane mode on and all Internet-capable networks absent. Do not copy
  personal Library files, real accounts, existing owner models or a signing vault
  into the guest.
- The guest must actually support the native learning/runtime and its device
  confirmation path. If native opening, Android device confirmation, or the
  licensed runtime prerequisite does not work, record that blocker; do not
  add a fixture override or substitute another PNG or an untrained model.
- Prepare only neutral, purpose-authored local writing and image originals for
  which the tester can approve this lesson. Keep independent comparison samples
  separate as required by the app. A picture used as an input is not the output.

## In the app, after execution is authorized separately

1. Create a new project named `Neutral image output acceptance`. Record its exact
   project UUID through the isolated lab's existing project inspection; do not
   select another project by a similar name.
2. In Astra, use the normal Writing lesson and **one** visual tool (E01 or E02).
   Choose the neutral originals in their actual lesson, explicitly review and
   approve each run, and wait for the real on-device completion. If the visual
   tool says Writing is still needed, complete it with the existing **Set up
   Writing for image requests** command and then return to the same project.
   **Prepare saved lesson and create** must reopen a signed general image
   edition. A trial or incomplete checkpoint is not a producer for this check.
3. In the simple canvas, use only this brief, with the existing default
   512 × 512 dimensions and seed 1. Do not select additional Knowledge, an input
   image, an edit rectangle, or a separately measured route.

   > A cobalt circle and a warm orange square on a plain light background.

4. Tap **Create image** once, wait for **Image saved privately on this phone**,
   and open **Open this image**. Record any abnormal absence, blank viewer, or
   saved-receipt failure as a failure. Keep this dedicated project with exactly
   one saved output. A visible picture is not evidence that the pictured shapes
   follow the brief or that the tool is qualified.

## Read back just that result

Use the existing test-only `DeviceTransferSimulation` isolated dispatcher with
exactly these Nexus arguments:

- `nexus_retained_canvas_readback=true`
- `nexus_expected_revision=<exact 40-character source revision>`
- `nexus_canvas_project=<exact UUID of the dedicated project>`
- `nexus_canvas_profile=E01` or `E02`

The readback independently requires the single exact private media receipt, the
real signed Canvas publication record, an intact general producer backed by an
authenticated terminal visual lesson and its exact Writing checkpoint, and a
full PNG/RGBA readback matching the signed digest and extent. It queries only
the existing native Canvas capability, without invoking output production.
A successful fixture reports
`VISUAL_RETAINED_OUTPUT_ONE_FULL_PNG_READ_BACK_NO_PRODUCTION_IN_FIXTURE` and
`NEXUS_OFFLINE_VISUAL_RETAINED_READBACK_PASS`.

Those markers establish retained-output integrity on the admitted route. Report
actual production only if the previous manual **Create image** step was itself
observed. Neither sequence certifies artwork quality, general capability,
physical-phone compatibility or any other Executable.
