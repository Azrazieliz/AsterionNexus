package com.asterion.bridge;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApkChecksum;
import android.content.pm.Checksum;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Process;

import com.azrael.pixivdumpsync.NexusSignedDownloads;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateEncodingException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Asterion Control v1 signed partner endpoint.
 *
 * This provider does not share files, models, request bodies, secrets, private
 * app logs, or permissions. Each Binder call verifies the ORIGINAL owner Control
 * signer and package. Adding a favorite in Control cannot bypass verification.
 * Package diagnostics and the owning Nexus Downloader queue are exposed.
 *
 * VideoFlow database summaries expose stored counts and sanitized categories;
 * they do not attest running transfer workers or completed media.
 */
public final class AsterionControlBridgeProvider extends ContentProvider {
    private static final String CONTROL_PACKAGE = "com.asterion.control";
    private static final String OWNER_SHA256 =
        "9bc439712a0a460cc4703ebf254aaaf9bf3cc6e67b0ced6fc12162ed3ca3b9ad";
    private static final String PREFS = "asterion_control_bridge_receipts_v1";
    private static final int MAX_EXITS = 8;
    private static final int MAX_FAILURE_EVIDENCE_CHARS = 3600;
    private final AtomicBoolean baseChecksumRequested = new AtomicBoolean();
    private volatile String baseApkSha256;
    private volatile boolean baseChecksumFinished;

    @Override public boolean onCreate() { return getContext() != null; }

    private Context context() {
        Context ctx = getContext();
        if (ctx == null) throw new IllegalStateException("Provider not attached");
        return ctx;
    }

    private void requireOriginalControlCaller() {
        final Context ctx = context();
        final PackageManager pm = ctx.getPackageManager();
        final int uid = Binder.getCallingUid();
        String[] packages = pm.getPackagesForUid(uid);
        boolean controlUid = packages != null && packages.length == 1 && CONTROL_PACKAGE.equals(packages[0]);
        if (!controlUid || uid == Process.myUid()) {
            throw new SecurityException("Only the separately installed owner Control may call this bridge");
        }
        try {
            PackageInfo info;
            Signature[] certificates;
            if (Build.VERSION.SDK_INT >= 28) {
                info = pm.getPackageInfo(CONTROL_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
                SigningInfo signing = info.signingInfo;
                if (signing == null) throw new SecurityException("Caller signer unavailable");
                certificates = signing.getApkContentsSigners();
            } else {
                info = pm.getPackageInfo(CONTROL_PACKAGE, PackageManager.GET_SIGNATURES);
                certificates = info.signatures;
            }
            if (info.applicationInfo == null || info.applicationInfo.uid != uid || certificates == null || certificates.length != 1)
                throw new SecurityException("Unexpected owner UID or certificate count");
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(certificates[0].toByteArray());
            if (!MessageDigest.isEqual(
                    OWNER_SHA256.getBytes(StandardCharsets.UTF_8),
                    hex(hash).getBytes(StandardCharsets.UTF_8)))
                throw new SecurityException("Asterion Control signing certificate mismatch");
        } catch (PackageManager.NameNotFoundException exception) {
            throw new SecurityException("Owner Control is not installed", exception);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new SecurityException("Cannot verify owner certificate", exception);
        }
    }

    private static String hex(byte[] hash) {
        StringBuilder text = new StringBuilder(hash.length * 2);
        for (byte b : hash) text.append(String.format(Locale.US, "%02x", b & 255));
        return text.toString();
    }

    private void requestBaseChecksum(PackageManager pm, String ownPackage) {
        if (Build.VERSION.SDK_INT < 31 || !baseChecksumRequested.compareAndSet(false, true)) return;
        try {
            // Ask Android for the whole installed base APK digest. An installer's
            // assertion or a manifest/version digest is insufficient for delivery.
            pm.requestChecksums(ownPackage, false, Checksum.TYPE_WHOLE_SHA256,
                PackageManager.TRUST_NONE, results -> {
                    for (ApkChecksum checksum : results) {
                        if (checksum.getSplitName() == null &&
                            checksum.getType() == Checksum.TYPE_WHOLE_SHA256 &&
                            checksum.getValue().length == 32) {
                            baseApkSha256 = hex(checksum.getValue());
                            break;
                        }
                    }
                    baseChecksumFinished = true;
                });
        } catch (PackageManager.NameNotFoundException | CertificateEncodingException |
                 RuntimeException unavailable) {
            baseChecksumFinished = true;
        }
    }

    private static void recordExitTrace(ApplicationExitInfo exit, JSONObject entry, boolean summarize)
        throws org.json.JSONException {
        boolean available = false;
        try (InputStream trace = exit.getTraceInputStream()) {
            available = trace != null;
            if (available && summarize && Build.VERSION.SDK_INT >= 31) {
                List<String> frames = NexusExitTraceSignature.read(trace);
                if (!frames.isEmpty()) entry.put("native_code_offsets", new JSONArray(frames));
            }
        } catch (IOException | RuntimeException unavailable) {
            // Inaccessible or truncated tombstones add no evidence.
        }
        entry.put("trace_available", available);
    }

    private static boolean requestIdValid(String id) {
        return id != null && id.matches("[A-Za-z0-9_.:-]{8,100}");
    }

    /** Preserve stage-specific diagnostics without exporting media URLs or credentials. */
    private static String diagnosticMessage(String raw) {
        if (raw == null) return "";
        String text = raw.replaceAll("(?i)https?://[^\\s'\\\"<>]+", "[url]")
            .replaceAll("(?i)(cookie|authorization|bearer|token|password|signature|api[_-]?key)\\s*[:=]\\s*[^\\s;,]+", "[credential]")
            .replaceAll("[\\r\\n\\t]+", " ").trim();
        return text.substring(0, Math.min(240, text.length()));
    }
    private static String shortIdentifier(String raw, int limit) {
        String safe = raw == null ? "" : raw.replaceAll("[^a-zA-Z0-9._-]", "");
        return safe.substring(0, Math.min(limit, safe.length()));
    }

    private static String diagnosticCategory(String raw) {
        String s = raw == null ? "" : raw.toLowerCase(Locale.US);
        if (s.contains("stopped transfer worker") || s.contains("transfer process repeatedly terminated") ||
            s.contains("source worker stopped")) return "worker_interrupted";
        if (s.contains("429") || s.contains("rate limit")) return "http_429";
        if (s.contains("403") || s.contains("401") || s.contains("forbidden")) return "http_auth_denied";
        if (s.contains("vpn") || s.contains("remote exit") ||
            s.contains("region")) return "network_route_required";
        if (s.contains("identity unverified") || s.contains("attributable"))
            return "selected_media_identity_unverified";
        if (s.contains("file hosts exposed") || s.contains("file-host"))
            return "file_hoster_unresolved";
        if (s.contains("selected player") || s.contains("iframe") ||
            s.contains("stream player") || s.contains("embed"))
            return "selected_player_unresolved";
        if (s.contains("extractor") || s.contains("unsupported url"))
            return "extractor_failure";
        if (s.contains("timeout") || s.contains("timed out")) return "timeout";
        if (s.contains("network") || s.contains("dns")) return "network_error";
        if (s.contains("permission")) return "permission_error";
        return "unclassified";
    }

    private static String resolverComponent(String host) {
        if ("archivebate.com".equals(host)) return "ArchivebateSelectedMedia";
        if ("rule34video.com".equals(host)) return "Rule34VideoOriginalSource/VideoSearchPreviews";
        if ("pornhub.com".equals(host)) return "NetworkRoute/PublisherOriginalExtractors";
        if ("3dhentaix.com".equals(host)) return "ThreeDHentaiSignedOriginal";
        if ("jav.guru".equals(host)) return "JavGuruOriginalSource";
        if ("javideo.net".equals(host)) return "SiteSpecificOriginalSources.javideoOriginals";
        if ("mp4hentai.com".equals(host)) return "Mp4HentaiPublishedHost";
        if ("roshy.tv".equals(host)) return "SiteSpecificOriginalSources.roshy";
        if ("hentaihaven.xxx".equals(host)) return "SiteSpecificOriginalSources.selectedStatic";
        if ("uncensoredhentai.xxx".equals(host)) return "SiteSpecificOriginalSources.fromPlayer";
        if ("fullporner.com".equals(host)) return "SiteSpecificOriginalSources.fromPlayer";
        return "PublisherOriginalExtractors/TransferService";
    }

    private static JSONObject transferStage(Context ctx, long id) throws Exception {
        java.io.File file = new java.io.File(new java.io.File(
            ctx.getFilesDir(), "videoflow-transfer-stages-v2"), id + ".stage");
        JSONObject state = new JSONObject().put("stage", "not_recorded")
            .put("verified_bytes", 0L);
        if (!file.isFile() || file.length() > 1024L) return state;
        String[] parts = new String(java.nio.file.Files.readAllBytes(file.toPath()),
            StandardCharsets.UTF_8).trim().split("\\|", 4);
        if (parts.length != 4) return state;
        long bytes;
        try { bytes = Long.parseLong(parts[3]); }
        catch (NumberFormatException bad) { bytes = 0; }
        return state.put("stage", shortIdentifier(parts[0], 24))
            .put("stage_message", diagnosticMessage(parts[2]))
            .put("verified_bytes", Math.max(0L, bytes));
    }

    /** Actual persisted VideoFlow queue counts; never an invented worker heartbeat. */
    private JSONObject videoFlowEvidence(Context ctx) throws Exception {
        java.io.File file = ctx.getDatabasePath("videoflow.sqlite");
        JSONObject evidence = new JSONObject()
            .put("source", "videoflow.sqlite / videos")
            .put("database_present", file.isFile())
            .put("stored_queue_counts_verified", false)
            .put("live_workers_verified", false);
        if (!file.isFile()) return evidence;
        android.database.sqlite.SQLiteDatabase database = null;
        android.database.Cursor cursor = null;
        try {
            database = android.database.sqlite.SQLiteDatabase.openDatabase(
                file.getAbsolutePath(), null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            JSONObject counts = new JSONObject();
            cursor = database.rawQuery(
                "SELECT state,COUNT(*),MAX(updated) FROM videos GROUP BY state",
                null);
            int total = 0;
            long latestUpdate = 0L;
            while (cursor.moveToNext()) {
                String state = cursor.getString(0);
                if (!("queued".equals(state) || "running".equals(state) ||
                      "error".equals(state) || "done".equals(state))) continue;
                int count = cursor.getInt(1);
                total += count;
                latestUpdate = Math.max(latestUpdate, cursor.getLong(2));
                counts.put(state, count);
            }
            cursor.close();
            cursor = null;
            JSONArray failures = new JSONArray();
            cursor = database.rawQuery(
                "SELECT id,updated,error,url,attempts,retry_after,request_origin " +
                "FROM videos WHERE state='error' ORDER BY updated DESC LIMIT 16", null);
            int failureChars = 0;
            while (cursor.moveToNext()) {
                long id = cursor.getLong(0);
                String raw = cursor.getString(2);
                String host = "";
                try {
                    String rawHost = Uri.parse(cursor.getString(3)).getHost();
                    if (rawHost != null) {
                        host = rawHost.toLowerCase(Locale.US).replaceFirst("^www\\.", "");
                    }
                } catch (RuntimeException ignored) { /* unavailable URL */ }
                JSONObject stage = transferStage(ctx, id);
                JSONObject entry = new JSONObject()
                    .put("item_id", id)
                    .put("last_updated_ms", cursor.getLong(1))
                    .put("error_category", diagnosticCategory(raw))
                    .put("provider_host", shortIdentifier(host, 90))
                    .put("failure_message", diagnosticMessage(raw))
                    .put("resolver_component", resolverComponent(host))
                    .put("stage", stage.optString("stage"))
                    .put("stage_message", stage.optString("stage_message"))
                    .put("verified_bytes", stage.optLong("verified_bytes"))
                    .put("attempts", cursor.getInt(4))
                    .put("retry_after_ms", cursor.getLong(5))
                    .put("request_origin", shortIdentifier(cursor.getString(6), 48));
                failureChars += entry.toString().length() + 1;
                if (failureChars > MAX_FAILURE_EVIDENCE_CHARS) break;
                failures.put(entry);
            }
            return evidence.put("stored_queue_counts_verified", true)
                .put("counts", counts).put("items_counted", total)
                .put("last_persisted_update_ms", latestUpdate)
                .put("recent_failed_items", failures)
                .put("live_workers_verified", false);
        } catch (android.database.sqlite.SQLiteException error) {
            return evidence.put("read_error_class", error.getClass().getSimpleName())
                .put("stored_queue_counts_verified", false);
        } finally {
            if (cursor != null) cursor.close();
            if (database != null) database.close();
        }
    }

    private JSONObject processEvidence() throws Exception {
        Context ctx = context();
        PackageManager pm = ctx.getPackageManager();
        String ownPackage = ctx.getPackageName();
        PackageInfo pkg = pm.getPackageInfo(ownPackage, PackageManager.GET_SIGNING_CERTIFICATES);
        requestBaseChecksum(pm, ownPackage);
        JSONArray signerDigests = new JSONArray();
        if (pkg.signingInfo != null) {
            for (Signature signer : pkg.signingInfo.getApkContentsSigners()) {
                signerDigests.put(hex(MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())));
            }
        }
        Runtime runtime = Runtime.getRuntime();
        Debug.MemoryInfo memory = new Debug.MemoryInfo();
        Debug.getMemoryInfo(memory);
        JSONObject evidence = new JSONObject()
            .put("package", ownPackage)
            .put("version_name", pkg.versionName == null ? "unknown" : pkg.versionName)
            .put("version_code", Build.VERSION.SDK_INT >= 28 ?
                pkg.getLongVersionCode() : pkg.versionCode)
            .put("source_revision", ctx.getString(com.azrael.pixivdumpsync.R.string.nexus_source_revision))
            .put("package_last_update_ms", pkg.lastUpdateTime)
            .put("apk_signer_sha256", signerDigests)
            .put("base_apk_sha256", baseApkSha256)
            .put("base_apk_sha256_status", baseApkSha256 != null ? "verified" :
                Build.VERSION.SDK_INT < 31 || baseChecksumFinished ? "unavailable" : "pending")
            .put("android_sdk", Build.VERSION.SDK_INT)
            .put("process_response_verified", true)
            .put("process_heap_used_bytes", Math.max(0L,
                 runtime.totalMemory() - runtime.freeMemory()))
            .put("process_pss_kb", Math.max(0, memory.getTotalPss()))
            .put("snapshot_scope", "partner_process_only")
            .put("engine_telemetry_available", false)
            .put("engine_queue_state_verified", false)
            .put("models_available_verified", false)
            .put("private_files_read", false)
            .put("supported_actions",
                new JSONArray().put("status").put("diagnostics.summary").put("capabilities")
                    .put(NexusSignedDownloads.ACTION));
        JSONArray exits = new JSONArray();
        if (Build.VERSION.SDK_INT >= 30) {
            ActivityManager manager =
                (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager != null) {
                List<ApplicationExitInfo> historic =
                    manager.getHistoricalProcessExitReasons(ownPackage, 0, MAX_EXITS);
                boolean nativeTraceChecked = false;
                for (ApplicationExitInfo exit : historic) {
                    JSONObject entry = new JSONObject()
                        .put("reason_code", exit.getReason())
                        .put("timestamp_ms", exit.getTimestamp())
                        .put("pss_kb", Math.max(0L, exit.getPss()))
                        .put("rss_kb", Math.max(0L, exit.getRss()));
                    boolean inspect = !nativeTraceChecked && exit.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE;
                    recordExitTrace(exit, entry, inspect);
                    nativeTraceChecked |= inspect;
                    if (exit.getReason() == ApplicationExitInfo.REASON_SIGNALED ||
                        exit.getReason() == ApplicationExitInfo.REASON_EXIT_SELF) {
                        entry.put("status_code", exit.getStatus());
                    }
                    String name = exit.getProcessName();
                    if (name != null && (name.equals(ownPackage) || name.startsWith(ownPackage + ":"))) {
                        entry.put("process_name", name);
                    }
                    exits.put(entry);
                }
            }
        }
        if (ctx.getPackageName().startsWith("com.azrael.pixivdumpsync") ||
            ctx.getPackageName().startsWith("com.asterion.nexus")) {
            evidence.put("java_crash_signatures", com.azrael.pixivdumpsync.CrashDiagnostics.signatures(ctx));
            evidence.put("private_crash_messages_exported", false);
            evidence.put("preview_cache",com.openlocal.office.core.FgDerivedPreviewCache.statistics());
            JSONObject video = videoFlowEvidence(ctx);
            evidence.put("videoflow", video)
                .put("engine_telemetry_available",false);
            video.put("scope","historical_legacy_engine");
            try {
                JSONObject nativeDownloads=NexusSignedDownloads.nativeEvidence(ctx);
                evidence.put("native_download",nativeDownloads)
                    .put("engine_telemetry_available",nativeDownloads.optBoolean("stored_queue_counts_verified",false));
            } catch(Exception unavailable){
                evidence.put("native_download",new JSONObject().put("status","unavailable").put("live_workers_verified",false));
            }
            try {
                JSONObject automation=com.ailm.android.runtime.StandaloneRuntime.bridgeAutomationEvidence(ctx);
                evidence.put("automation",automation)
                    .put("engine_queue_state_verified",automation.optBoolean("worker_state_verified",false))
                    .put("engine_telemetry_available",true);
            } catch (Exception unavailable) {
                evidence.put("automation",new JSONObject().put("status","unavailable")
                    .put("worker_state_verified",false));
            }
        }
        evidence.put("android_historical_exits", exits)
            .put("android_historical_exits_count", exits.length());
        // Keep the authenticated Binder response usable even when several
        // independent crash and provider records are present at once.
        if (evidence.toString().length() > 7300) {
            JSONObject video = evidence.optJSONObject("videoflow");
            if (video != null) {
                JSONArray failures = video.optJSONArray("recent_failed_items");
                while (failures != null && failures.length() > 1 && evidence.toString().length() > 7300)
                    failures.remove(failures.length() - 1);
                video.put("failure_details_bounded", true);
            }
        }
        if (evidence.toString().length() > 7300) {
            for (int i = 0; i < exits.length(); i++) exits.getJSONObject(i).remove("native_code_offsets");
        }
        return evidence;
    }

    private static Bundle reply(JSONObject result) {
        Bundle output = new Bundle();
        String json = result.toString();
        boolean preference=com.asterion.nexus.NexusPreferenceBridge.handles(result.optString("action", ""));
        if (preference ? json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 96 * 1024 : json.length() > 8192)
            throw new IllegalStateException("Response limit exceeded");
        output.putString("result_json", json);
        return output;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        requireOriginalControlCaller();
        if (extras == null || extras.getInt("protocol_version", 0) != 1)
            throw new IllegalArgumentException("Unsupported bridge protocol");
        if ("asterion.v1.capabilities".equals(method)) {
            JSONArray actions = new JSONArray();
            actions.put(new JSONObjectBuilder().put("name","status").put("intent","status.read")
                .put("module","diagnostics").build());
            actions.put(new JSONObjectBuilder().put("name","diagnostics.summary").put("intent","diagnostics.read")
                .put("module","diagnostics").build());
            actions.put(new JSONObjectBuilder().put("name","capabilities").put("intent","capabilities.read")
                .put("module","diagnostics").build());
            actions.put(new JSONObjectBuilder().put("name",com.asterion.nexus.NexusControlRouteObservation.ACTION)
                .put("intent","download.route.observe").put("module","downloader")
                .put("payload_fields",new JSONArray().put("version").put("state").put("network_handle")
                    .put("owner_uid").put("boot_count").put("elapsed_realtime_ms").put("kind")
                    .put("activation_id").put("transport").put("system_lockdown"))
                .put("maximum_observation_age_ms",30000).put("recommended_renewal_ms",10000)
                .put("loss_notification_required",true).build());
            actions.put(new JSONObjectBuilder().put("name",NexusSignedDownloads.ACTION).put("intent","download")
                .put("module","downloader").put("payload_fields",new JSONArray().put("url").put("module"))
                .put("receiving_module_required_when_ambiguous",true)
                .put("receiving_modules",NexusSignedDownloads.receivingModules(context())).build());
            com.asterion.nexus.NexusPreferenceBridge.addReviewedActions(actions);
            JSONArray knowledge = new JSONArray()
                .put(new JSONObjectBuilder().put("category","data_format").put("id","downloader.https")
                    .put("description","Submit the exact public HTTPS work URL and receiving Nexus module with the signed download action. Native agents own the durable one-off receipt; ambiguous URL-only requests require owner selection.").build())
                .put(new JSONObjectBuilder().put("category","limit").put("id","downloader.peer")
                    .put("description","Local owner peer approval and the same verified permanent account are required. Status reflects native verified members; cancellation withdraws only this request, not the original or another acquisition.").build());
            return reply(new JSONObjectBuilder().put("pack_version",2).put("actions",actions)
                .put("knowledge",knowledge).build());
        }
        String requestId = extras.getString("request_id", "");
        if (!requestIdValid(requestId))
            throw new IllegalArgumentException("Invalid durable request ID");
        int callerUid = Binder.getCallingUid();
        if ("asterion.v1.invoke".equals(method) &&
                com.asterion.nexus.NexusControlRouteObservation.ACTION.equals(extras.getString("action", ""))) {
            final long identity=Binder.clearCallingIdentity();
            try {
                return reply(com.asterion.nexus.NexusControlRouteObservation.record(context(),callerUid,
                    extras.getString("payload_json", "")));
            } catch (Exception error) {
                return reply(new JSONObjectBuilder().put("ok",false).put("status","rejected")
                    .put("reason","Control route observation is absent, stale, unauthorized or does not match the current full tunnel").build());
            } finally { Binder.restoreCallingIdentity(identity); }
        }
        if ("asterion.v1.invoke".equals(method) &&
                NexusSignedDownloads.ACTION.equals(extras.getString("action", ""))) {
            final long identity=Binder.clearCallingIdentity();
            try{return reply(NexusSignedDownloads.submit(context(), callerUid, requestId,
                extras.getString("payload_json", "")));}
            finally{Binder.restoreCallingIdentity(identity);}
        }
        if ("asterion.v1.invoke".equals(method) &&
                com.asterion.nexus.NexusPreferenceBridge.handles(extras.getString("action", ""))) {
            try {
                return reply(com.asterion.nexus.NexusPreferenceBridge.submit(context(),callerUid,
                    extras.getString("action",""),requestId,extras.getString("payload_json","")));
            } catch (Exception failure) {
                return reply(new JSONObjectBuilder().put("ok",false).put("status","rejected")
                    .put("request_id",requestId).put("action",extras.getString("action",""))
                    .put("reason","Invalid or unavailable exact preference request").build());
            }
        }
        if ("asterion.v1.status".equals(method) &&
                com.asterion.nexus.NexusPreferenceBridge.handles(extras.getString("action", "")) && extras.containsKey("payload_sha256")) {
            try {
                return reply(com.asterion.nexus.NexusPreferenceBridge.statusExact(context(),callerUid,requestId,
                    extras.getString("action",""),extras.getString("payload_sha256","")));
            } catch (Exception unavailable) {
                // No absent marker from a revoked caller or failed source
                // transaction; uncertainty alone never grants resubmission.
                return reply(new JSONObjectBuilder().put("ok",false).put("status","outcome_unknown")
                    .put("request_id",requestId).put("action",extras.getString("action",""))
                    .put("package","com.asterion.nexus").build());
            }
        }
        if ("asterion.v1.cancel".equals(method) || "asterion.v1.status".equals(method)) {
            JSONObject preference=com.asterion.nexus.NexusPreferenceBridge.status(context(),callerUid,requestId,
                "asterion.v1.cancel".equals(method));
            if(preference!=null)return reply(preference);

            final long identity=Binder.clearCallingIdentity();
            try{
                JSONObject download = NexusSignedDownloads.operation(context(), callerUid, requestId,
                    "asterion.v1.cancel".equals(method));
                if(download!=null)return reply(download);
            }finally{Binder.restoreCallingIdentity(identity);}
        }
        SharedPreferences receipts = context().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if ("asterion.v1.cancel".equals(method))
            return reply(new JSONObjectBuilder().put("ok", false)
                .put("status", "unsupported")
                .put("reason", "Read-only snapshots are immediate; no cancellable engine action exists")
                .build());
        if ("asterion.v1.status".equals(method)) {
            boolean saved = receipts.contains("id:" + requestId);
            return reply(new JSONObjectBuilder().put("ok", saved)
                .put("status", saved ? "completed" : "unknown_request")
                .put("request_id", requestId).build());
        }
        if (!"asterion.v1.invoke".equals(method))
            throw new SecurityException("Unknown bridge method");
        String action = extras.getString("action", "");
        if (!("status".equals(action) || "capabilities".equals(action) ||
              "diagnostics.summary".equals(action)))
            return reply(new JSONObjectBuilder().put("ok", false)
                .put("status", "rejected")
                .put("reason", "This partner bridge is read-only; action unsupported")
                .build());
        // Save an idempotent read receipt. It does not start an engine or
        // expose user content, and cannot be used to replay a side effect.
        String key = "id:" + requestId;
        String existing = receipts.getString(key, "");
        if (!existing.isEmpty() && !action.equals(existing))
            return reply(new JSONObjectBuilder().put("ok", false)
                .put("status", "rejected").put("reason", "request_id_collision").build());
        if (existing.isEmpty() && !receipts.edit().putString(key, action).commit())
            throw new IllegalStateException("Cannot persist read receipt");
        try {
            JSONObject result = processEvidence();
            result.put("download_route",com.asterion.nexus.NexusControlRouteObservation.status(context()));
            if ("capabilities".equals(action))
                result.put("capability_type", "read_only_process_and_exit_evidence");
            return reply(new JSONObjectBuilder().put("ok", true)
                .put("status", "completed")
                .put("action", action)
                .put("request_id", requestId)
                .put("evidence", result).build());
        } catch (Exception error) {
            return reply(new JSONObjectBuilder().put("ok", false)
                .put("status", "failed")
                .put("reason", "Unable to capture process snapshot").build());
        }
    }

    /** Avoid checked JSONExceptions in the fixed reply envelope. */
    private static final class JSONObjectBuilder {
        private final JSONObject obj = new JSONObject();
        JSONObjectBuilder put(String key, Object value) {
            try { obj.put(key, value); }
            catch (org.json.JSONException error) { throw new IllegalStateException(error); }
            return this;
        }
        JSONObject build() { return obj; }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
        String[] selectionArgs, String sortOrder) {
        throw new UnsupportedOperationException("No partner files or database are exported");
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only partner protocol");
    }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only partner protocol");
    }
    @Override public int update(Uri uri, ContentValues values, String selection,
        String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only partner protocol");
    }
}
