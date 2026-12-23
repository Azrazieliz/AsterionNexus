package org.asterion.runtime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Driven by initial_recognition_genesis_smoke.py with a live signed test
 * candidate. Exercise the exact Java request path, not a reconstruction of
 * what a caller assumes the Android host requests.
 */
public final class InitialRecognitionObservationTest {
    private static int controls;
    private interface Attempt { void run() throws Exception; }
    private interface Change { void alter(JSONObject result) throws Exception; }

    private static void reject(Attempt action) throws Exception {
        try {
            action.run();
        } catch (IOException | org.json.JSONException refused) {
            controls++;
            return;
        }
        throw new AssertionError("Unexpected authority or malformed observation was accepted");
    }

    private static JSONObject selected(JSONObject result) throws Exception {
        return result.getJSONArray("outputs").getJSONObject(0);
    }

    private static JSONObject body(JSONObject query) throws Exception {
        return query.getJSONArray("records").getJSONObject(0).getJSONObject("value");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("E08 exact review mismatch");
    }

    private static void rejectPin(JSONObject result, JSONObject presentation, Change change) throws Exception {
        JSONObject altered = new JSONObject(result.toString());
        change.alter(altered);
        reject(() -> new InitialRecognitionObservation.Pin(altered, selected(altered), presentation));
    }

    private static void rejectDelivery(InitialRecognitionObservation.Pin pin, List<String> recorded,
                                       int phase, Change change) throws Exception {
        JSONObject altered = new JSONObject(recorded.get(phase));
        change.alter(altered);
        List<String> replies = new ArrayList<>(recorded);
        replies.set(phase, altered.toString());
        reject(() -> pin.load(request -> replies.remove(0)));
        check(replies.size() == recorded.size() - phase - 1);
    }

    private static void sourceExtent(InitialRecognitionObservation.Pin pin, List<String> recorded,
                                     long bytes) throws Exception {
        JSONObject replay = new JSONObject(recorded.get(1));
        body(replay).getJSONObject("source").put("size", bytes);
        List<String> replies = new ArrayList<>(recorded);
        replies.set(1, replay.toString());
        InitialRecognitionObservation observation = pin.load(request -> replies.remove(0));
        check(observation.size == bytes && replies.isEmpty());
    }

    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        JSONObject result = new JSONObject(reader.readLine()), presentation = new JSONObject(reader.readLine());
        JSONObject handle = selected(result);
        InitialRecognitionObservation.Pin pin = new InitialRecognitionObservation.Pin(result, handle, presentation);
        List<String> recorded = new ArrayList<>();
        InitialRecognitionObservation data = pin.load(request -> {
            System.out.println(request);
            System.out.flush();
            String reply = reader.readLine();
            if (reply == null) throw new IOException("Missing signed host response");
            recorded.add(reply);
            return reply;
        });
        check(recorded.size() == 3 && pin.current(result, handle, presentation));
        check(data.queries == 2 && data.width == 4 && data.height == 3 && data.masks.length == 24);
        check(data.depth.length == 12 && data.landmarks.length == 12 && data.boxes.length == 8);
        check("observation-correction".equals(data.role) && data.size == 87);
        JSONObject state = body(new JSONObject(recorded.get(1)));
        check(data.sha.equals(state.getJSONObject("source").getString("sha256")));
        JSONArray raw = state.getJSONObject("observations").getJSONObject("mask_logits").getJSONArray("values");
        for (int i = 0; i < data.masks.length; i++) check(data.masks[i] == (float)raw.getDouble(i));

        // A metadata-only readback must preserve the admitted size without
        // imposing the old edition's cap or allocating original-sized buffers.
        sourceExtent(pin, recorded, 1L << 19);
        sourceExtent(pin, recorded, (1L << 31) + 71);
        sourceExtent(pin, recorded, Long.MAX_VALUE);

        // Construction, copied or switched handle, host/dependency output,
        // ambiguous results, stale presentation and publication must all fail.
        reject(() -> new InitialRecognitionObservation.Pin(result, new JSONObject(handle.toString()), presentation));
        reject(() -> new InitialRecognitionObservation.Pin(result, result.getJSONArray("objects").getJSONObject(0), presentation));
        reject(() -> new InitialRecognitionObservation.Pin(result, handle,
                new JSONObject(presentation.toString()).put("revision", "old")));
        rejectPin(result, presentation, r -> selected(r).put("outputView", true));
        rejectPin(result, presentation, r -> selected(r).put("hostView", true));
        rejectPin(result, presentation, r -> selected(r).put("object", r.get("construction")));
        rejectPin(result, presentation, r -> r.getJSONArray("outputs").put(selected(r)));
        rejectPin(result, presentation, r -> r.getJSONArray("objects").getJSONObject(0).put("type", "other"));
        rejectPin(result, presentation, r -> r.put("taskCheckpoint", new JSONObject()));
        rejectPin(result, presentation, r -> r.put("published", true));
        rejectPin(result, presentation, r -> r.getJSONObject("actionResult").put("canonicalPublication", true));
        rejectPin(result, presentation, r -> r.getJSONObject("actionResult").put("operativeContentChanged", true));
        rejectPin(result, presentation, r -> r.getJSONObject("actionResult").put("operation", "other"));
        rejectPin(result, presentation, r -> r.getJSONObject("actionResult").getJSONObject("context")
                .getJSONObject("receiver").put("namespace", "foreign"));
        rejectPin(result, presentation, r -> r.getJSONObject("inputBinding").put("revision", "old"));
        rejectPin(result, presentation, r -> r.getJSONObject("inputBinding").put("contract", "other"));
        rejectPin(result, presentation, r -> r.getJSONObject("invocation").put("outputPromotionAuthorized", true));

        rejectDelivery(pin, recorded, 0, r -> r.put("revision", "wrong"));
        rejectDelivery(pin, recorded, 2, r -> r.put("object", result.get("construction")));
        rejectDelivery(pin, recorded, 1, r -> r.put("namespace", "other"));
        rejectDelivery(pin, recorded, 1, r -> r.put("complete", false));
        rejectDelivery(pin, recorded, 1, r -> r.getJSONArray("records").put(new JSONObject()));
        rejectDelivery(pin, recorded, 1, r -> r.getJSONArray("records").getJSONObject(0).put("id", "other"));
        rejectDelivery(pin, recorded, 1, r -> r.getJSONArray("records").getJSONObject(0).put("pointer", "/"));
        rejectDelivery(pin, recorded, 1, r -> body(r).put("construction", pin.object));
        rejectDelivery(pin, recorded, 1, r -> body(r).put("canonical_write", true));
        rejectDelivery(pin, recorded, 1, r -> body(r).put("empiricalAcceptance", "accepted"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("outputRights").put("modes", new JSONArray().put("share")));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("outputRights").put("originRevision", "old"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("identification").put("identity", "invented"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("identification").remove("probability"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("identification").put("probability", .9));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("source").put("sha256", "incomplete"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("source").put("size", 0));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("source").put("size", -1));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("source").put("size", 87.5));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("source").put("size", "87"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("observations").remove("knownness"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("observations").getJSONObject("boxes")
                .getJSONArray("shape").put(1, Integer.MAX_VALUE));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("observations").getJSONObject("mask_logits")
                .getJSONArray("shape").put(2, "3"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("observations").getJSONObject("features")
                .getJSONArray("values").put(0, Double.MAX_VALUE));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("observations").getJSONObject("relative_inverse_depth")
                .getJSONArray("values").put(0, "0.5"));
        rejectDelivery(pin, recorded, 1, r -> body(r).getJSONObject("observations").getJSONObject("landmarks")
                .getJSONArray("values").put(2.0));
        reject(() -> pin.load(request -> { throw new IOException("local use refused"); }));
        reject(() -> pin.load(request -> new String(new char[(1 << 20) + 1])));
        check(!pin.current(result, handle, presentation.put("object", pin.construction)));
        System.out.println("PASS selected local E08 review: 3 bounded reads, " + controls + " refusal controls");
    }
}
