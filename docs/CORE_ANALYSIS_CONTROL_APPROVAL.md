# Owner Asterion Analysis: local review exchange

The existing Core Activity has three separate actions: choose/change the independently approved owner Analysis, restore the same previously approved file, and optionally allow WD ViT. A successful new selection does **not** click Start/Resume or change a saved run's analysis producer. The native package, its signed grant, and the Control approval are three distinct checks.

A Control release supporting this exchange uses the already installed certificate-pinned local Android peer, not the Windows bridge, a network endpoint, or a Library grant:

1. After the owner opens Core Activity and taps **Request Analysis approval**, the Control application can call `ContentResolver.call(content://<Nexus package>.control-library, "asterion.control.core_analysis.v1.request", null, null)`. Nexus authenticates the Binder UID, package, and current signing certificate. A successful reply has `ok=true` and `result_json`, an exact challenge with the receiving package and actual Nexus APK signing certificate SHA-256, current run/generation, saved choice epoch, nonce, and an expiring boot-local clock.
2. Control's operator must independently verify the reviewer identity and the precise receiver grant for this exact Analysis edition. In a separate approval action it calls `asterion.control.core_analysis.v1.approve` on the same authority, passing a Bundle containing only `receipt_json`. The latter contains exactly:
   - `request`: the verbatim challenge object returned in step 1;
   - `grantSha256`: the SHA-256 of the entire independently approved UTF-8 signed grant document;
   - `reviewerSpkiSha256`: the SHA-256 of the independently verified reviewer's DER public key, not a fingerprint copied from the candidate grant.
3. Nexus accepts only the currently pending challenge and retains at most one exact response. The peer cannot pick files, run native Analysis, read originals, change or remove the current selection, or enable WD ViT. The owner picks the two separate documents and confirms **Verify and use Analysis** in Nexus. The recipient checks exact signed grant and reviewer key, native package digest/edition/pure export, current run and choice, and consumes approval only when saving the local choice. Changing the run or selection, cancelling, a reboot, or expiration invalidates the challenge.

Both calls are limited to the exact already authenticated Control app identity; client support and real independent approval must be present for product use. Missing approval does not mean the user's Analysis artifact is absent from TeraBox. There is no self-enrollment, automatic grant, developer fixture selection, generic model reclassification, or enrollment by matching filenames.

Nexus checks the identity of the installed Control app before saving a review
request. This check is not proof that the app supports the exchange. Nexus
shows that Control opened a specific request only after the authenticated peer
uses the request call while that challenge is still current. Opening it does
not count as independent approval. An unread request can also mean Control was
not opened; it is not a diagnosis of the installed version. An exact cache
restore of an existing approved edition uses neither call and does not change
the saved pass.
