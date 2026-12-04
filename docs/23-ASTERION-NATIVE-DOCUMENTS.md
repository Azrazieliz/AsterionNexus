# Universal native Asterion documents in Nexus

Nexus routes .asterion, .astk, .asta and .astmodel through its existing common file router (local, registered originals, and cloud/SAF). The universal MIME is application/vnd.asterion.package; the actual native runtime validates container content. The shared workspace is also directly reachable through Library tools and Knowledge. It opens only granted content URIs and preserves external originals. The SDK provides local editable copies, native authoring, reading, and explicit Save As. No WebView or separate package/application is involved. Both hosts embed the same versioned SDK.

The gitlink pins the exact native source, built into an AAR for arm64-v8a and x86_64. Build-time Rust, JDK and NDK are needed; the installed APK works offline. CI must test the actual Nexus APK and actual reader, not merely this source or the independent runtime AAR. Existing Nexus provider/owner-signing gates remain binding. The dedicated workflow and isolated emulator exercise do not authorize a physical installation or replace the existing stable owner signer.

Physical acceptance must be performed on the authorized retained owner installation, using a properly signed exact-source candidate and a real paired device. No donor app/data removal or signature rotation is allowed.
