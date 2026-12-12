# File Creator · E08 subject-mask input

Under **Identification**, select a private component study. Use ordinary opaque images for spatial matching or one to sixteen subject ZIPs for mask learning. Don't mix these input types. Only select material authorized for learning. Independent review, evaluation, and calibration records are not construction inputs.

Each ZIP contains precisely three top-level files. Both the ZIP and its combined expanded entries must fit in 4 MiB.

- `image.png`: the original opaque image. Static 8-bit RGB, RGBA or grayscale PNG; each dimension 16–1024 pixels. Bake orientation into the raster; omit EXIF.
- `subject-mask.png`: an independently drawn silhouette in exactly the same coordinate system and dimensions. Use opaque white for one subject and opaque black for the rest. No gray, antialiasing or transparency. Do not copy the image or use predictions as targets. Both the subject and background must survive the 8 × 8 sampled mask grid.
- `construction.txt`: four UTF-8 lines, as below. Replace each angle-bracketed field with the 64 lowercase hexadecimal SHA-256 digits for the indicated file's **actual PNG bytes**. Separate each digest and filename with two ordinary spaces. No other fields or files.

```text
nexus.subject-mask/1
construction;learningAllowed=true;sealedTruth=false
<image sha256>  image.png
<subject mask sha256>  subject-mask.png
```

Approval still comes from the explicit Nexus learning action. The manifest binds the pair and distinguishes its purpose; it cannot grant access or prove independent authorship. Nexus stores the ZIP digest and both PNG digests with the sampled coordinate phases. The image alone supplies pixels and context; the subject mask supplies only the loss target.

The study fits the owned two-scale perception mask path with one query. It does not create identity labels, classify characters, change the taxonomy, calibrate recognition probabilities, publish an executable or establish quality.
