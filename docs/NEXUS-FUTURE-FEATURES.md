# Deferred Nexus features

## Subtitle acquisition and generation (owner decision, 2026-12-23)

Some video sources provide timed subtitles as a separate player overlay rather than embedding them in their media file. Preserve legitimate source-provided subtitle tracks and sidecar caption files during acquisition where an authorized source exposes them. For sources without usable captions, evaluate on-device speech recognition, timed caption generation and optional translation against the original audio, language and timing. Keep original video bytes intact; store captions independently and let assembly adjust timestamps across episode boundaries. This feature is deferred; do not implement or train a subtitle engine during current application recovery.
