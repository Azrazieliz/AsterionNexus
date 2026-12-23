package org.asterion.runtime;

import java.io.IOException;
import java.util.Arrays;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * An uncalibrated E08 observation is not a classification or a correction
 * offer. Resolve only the foreground result the owner actually selected.
 * Nothing here can invoke a learned operator, reopen an original, acquire
 * authority, enumerate outputs or promote a prediction.
 */
final class InitialRecognitionObservation {
    private static final String CONTRACT = "asterion.e08.produce/identification/1";
    private static final String OPERATION = "produce/identification";
    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    private static final int RESPONSE_LIMIT = 1 << 20;
    private static final int MAX_ELEMENTS = 65536;

    interface Reader { String request(String request) throws IOException; }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("E_INTEGRITY: E08 observation is incomplete, untrusted or no longer selected.");
    }

    private static String text(JSONObject value, String key) throws IOException {
        Object raw = value.opt(key);
        require(raw instanceof String && !((String)raw).isEmpty());
        return (String)raw;
    }

    private static String digest(JSONObject value, String key) throws IOException {
        String sha = text(value, key);
        require(SHA.matcher(sha).matches() && !sha.matches("0+"));
        return sha;
    }

    private static boolean objectOf(String namespace, String object) {
        return UUID.matcher(namespace).matches() && object.startsWith(namespace + ":") &&
                UUID.matcher(object.substring(namespace.length() + 1)).matches();
    }

    private static int extent(Object value, int bound) throws IOException {
        require((value instanceof Integer || value instanceof Long) &&
                ((Number)value).longValue() > 0 && ((Number)value).longValue() <= bound);
        return ((Number)value).intValue();
    }

    private static void local(JSONObject row) throws IOException {
        require(!row.has("hostView") && Boolean.FALSE.equals(row.opt("outputView")) &&
                "retained-native-production".equals(row.opt("state")));
    }

    static boolean candidate(JSONObject result) {
        if (result == null || !"unaccepted-candidate".equals(result.opt("state"))) return false;
        JSONObject inputs = result.optJSONObject("inputBinding");
        return inputs != null && CONTRACT.equals(inputs.opt("contract"));
    }

    /** Immutable pins copied from the exact selected handle, not a row number. */
    static final class Pin {
        final String namespace, revision, object, construction;

        private void owner(JSONObject value) throws IOException {
            require(namespace.equals(value.opt("namespace")) && revision.equals(value.opt("revision")));
        }

        private void match(JSONObject value) throws IOException {
            owner(value);
            require(object.equals(value.opt("object")));
        }

        Pin(JSONObject result, JSONObject handle, JSONObject presentation) throws Exception {
            require(candidate(result) && !result.has("taskCheckpoint") &&
                    Boolean.FALSE.equals(result.opt("published")));
            namespace = text(handle, "namespace");
            revision = digest(handle, "revision");
            object = text(handle, "object");
            construction = text(result, "construction");
            require(objectOf(namespace, object) && objectOf(namespace, construction) && !object.equals(construction));
            owner(result);
            local(handle);
            match(presentation);
            require("native".equals(presentation.opt("medium")));
            JSONArray outputs = result.getJSONArray("outputs");
            require(outputs.length() == 1 && outputs.getJSONObject(0) == handle);
            JSONArray objects = result.getJSONArray("objects");
            require(objects.length() == 2);
            boolean observed = false, constructed = false;
            for (int i = 0; i < objects.length(); i++) {
                JSONObject row = objects.getJSONObject(i);
                owner(row);
                local(row);
                String id = text(row, "object");
                require(id.equals(row.opt("id")));
                if (object.equals(id) && "owned:E08-result".equals(row.opt("type"))) observed = true;
                if (construction.equals(id) && "owned:E08-construction".equals(row.opt("type"))) constructed = true;
            }
            require(observed && constructed);
            JSONObject input = result.getJSONObject("inputBinding");
            owner(input);
            digest(input, "inputsDigest");
            JSONObject action = result.getJSONObject("actionResult");
            require(OPERATION.equals(action.opt("operation")) &&
                    Boolean.FALSE.equals(action.opt("canonicalPublication")) &&
                    Boolean.FALSE.equals(action.opt("operativeContentChanged")));
            JSONObject context = action.getJSONObject("context");
            require("asterion.action-context/1".equals(context.opt("schema")) &&
                    "produce".equals(context.opt("action")) && "local-owner".equals(context.opt("caller")) &&
                    JSONObject.NULL.equals(context.get("task")) && objectOf(namespace, text(context, "object")));
            owner(context.getJSONObject("owner"));
            owner(context.getJSONObject("receiver"));
            JSONObject invocation = result.getJSONObject("invocation");
            require("asterion.native/1".equals(invocation.opt("abi")) &&
                    Boolean.FALSE.equals(invocation.opt("outputPromotionAuthorized")) &&
                    invocation.getJSONArray("calls").length() > 0);
            digest(invocation, "body");
        }

        boolean current(JSONObject result, JSONObject handle, JSONObject presentation) {
            try {
                Pin other = new Pin(result, handle, presentation);
                return namespace.equals(other.namespace) && revision.equals(other.revision) &&
                        object.equals(other.object) && construction.equals(other.construction);
            } catch (Exception changed) { return false; }
        }

        private JSONObject request(String method) throws Exception {
            JSONObject budget = new JSONObject().put("work", 1 << 24).put("read_bytes", 4 << 20)
                    .put("output_bytes", RESPONSE_LIMIT).put("memory_bytes", 48 << 20)
                    .put("depth", 32).put("branches", 256);
            return new JSONObject().put("method", method).put("namespace", namespace)
                    .put("revision", revision).put("expected", revision).put("budget", budget);
        }

        private JSONObject read(Reader reader, JSONObject request) throws Exception {
            String response = reader.request(request.toString());
            require(response != null && response.length() <= RESPONSE_LIMIT);
            return new JSONObject(response);
        }

        private void retention(Reader reader) throws Exception {
            // The runtime checks membership in the generated pool, local
            // retention rights and all consumption receipts, even on page 1.
            JSONObject reply = read(reader, request("resultConsumption").put("object", object)
                    .put("after", 0).put("limit", 1));
            match(reply);
            require("asterion.result-consumption/1".equals(reply.opt("protocol")) &&
                    "observed-cross-file-use-not-feature-causality".equals(reply.opt("scope")) &&
                    reply.getJSONArray("recordedUses").length() <= 1);
        }

        InitialRecognitionObservation load(Reader reader) throws Exception {
            retention(reader);
            JSONObject reply = read(reader, request("nativeQuery").put("operation", "get")
                    .put("kind", "objects").put("id", object).put("pointer", "/payload"));
            owner(reply);
            JSONArray rows = reply.getJSONArray("records");
            require(Boolean.TRUE.equals(reply.opt("complete")) && JSONObject.NULL.equals(reply.get("next")) &&
                    rows.length() == 1);
            JSONObject row = rows.getJSONObject(0);
            require(object.equals(row.opt("id")) && "/payload".equals(row.opt("pointer")) &&
                    Boolean.TRUE.equals(row.opt("present")));
            InitialRecognitionObservation value = new InitialRecognitionObservation(this, row.getJSONObject("value"));
            retention(reader);
            return value;
        }
    }

    private static final class Fields {
        private final JSONObject values;
        private int remaining = MAX_ELEMENTS;

        Fields(JSONObject values) throws IOException {
            require(values.length() == 9);
            this.values = values;
        }

        int dimension(String name, int axis, int bound) throws Exception {
            return extent(values.getJSONObject(name).getJSONArray("shape").get(axis), bound);
        }

        float[] field(String name, int... shape) throws Exception {
            JSONObject tensor = values.getJSONObject(name);
            JSONArray dimensions = tensor.getJSONArray("shape"), data = tensor.getJSONArray("values");
            require("float32".equals(tensor.opt("dtype")) && dimensions.length() == shape.length);
            int size = 1;
            for (int i = 0; i < shape.length; i++) {
                require(extent(dimensions.get(i), remaining) == shape[i] && size <= remaining / shape[i]);
                size *= shape[i];
            }
            require(data.length() == size);
            remaining -= size;
            float[] result = new float[size];
            for (int i = 0; i < size; i++) {
                Object value = data.get(i);
                require(value instanceof Number);
                float scalar = ((Number)value).floatValue();
                require(!Float.isInfinite(scalar) && !Float.isNaN(scalar));
                result[i] = scalar;
            }
            return result;
        }
    }

    final int queries, width, height;
    final long size;
    final String role, sha, mime;
    final float[] masks, depth, depthVariance, boxes, variance, knownness, classes, landmarks, features;

    private InitialRecognitionObservation(Pin pin, JSONObject state) throws Exception {
        require("asterion.initial-recognition-observation/1".equals(state.opt("schema")) &&
                "executable.results".equals(state.opt("role")) &&
                pin.revision.equals(state.opt("source_revision")) && pin.construction.equals(state.opt("construction")) &&
                "trained_candidate".equals(state.opt("acquisitionState")) &&
                Boolean.FALSE.equals(state.opt("canonical_write")) && "pending".equals(state.opt("empiricalAcceptance")));
        JSONObject rights = state.getJSONObject("outputRights");
        require(pin.revision.equals(rights.opt("originRevision")) &&
                "retain-already-computed-output".equals(rights.opt("effect")));
        JSONArray modes = rights.getJSONArray("modes");
        boolean local = false;
        for (int i = 0; i < modes.length(); i++) local |= "local".equals(modes.opt(i));
        require(local);
        JSONObject identification = state.getJSONObject("identification");
        require(identification.length() == 4 && "deferred-review".equals(identification.opt("status")) &&
                JSONObject.NULL.equals(identification.get("identity")) &&
                JSONObject.NULL.equals(identification.get("probability")) &&
                "independent-calibration-and-canonical-comparison-required".equals(identification.opt("reason")));
        role = text(state, "observationRole");
        require(Arrays.asList("native-observation", "native-conditioning", "observation-correction").contains(role));
        // A selected original can belong to a separate input package. It
        // is not reopened and grants no right to fetch its bytes or labels.
        JSONObject source = state.getJSONObject("source");
        require(objectOf(text(source, "namespace"), text(source, "object")));
        digest(source, "revision");
        sha = digest(source, "sha256");
        // This is retained source metadata, not permission to read the
        // original. The native producer enforced its signed input ceiling.
        Object sourceSize = source.get("size");
        require((sourceSize instanceof Integer || sourceSize instanceof Long) &&
                ((Number)sourceSize).longValue() > 0);
        size = ((Number)sourceSize).longValue();
        mime = text(source, "mime");
        require(Arrays.asList("image/png", "image/jpeg", "image/webp").contains(mime));
        Fields fields = new Fields(state.getJSONObject("observations"));
        queries = fields.dimension("mask_logits", 1, 128);
        height = fields.dimension("mask_logits", 2, 256);
        width = fields.dimension("mask_logits", 3, 256);
        require(height * width <= 16384);
        masks = fields.field("mask_logits", 1, queries, height, width);
        depth = fields.field("relative_inverse_depth", 1, 1, height, width);
        depthVariance = fields.field("depth_variance", 1, 1, height, width);
        boxes = fields.field("boxes", 1, queries, 4);
        variance = fields.field("variance", 1, queries, 4);
        knownness = fields.field("knownness", 1, queries);
        classes = fields.field("class_logits", 1, queries, fields.dimension("class_logits", 2, 4096));
        features = fields.field("features", 1, queries, fields.dimension("features", 2, 4096));
        landmarks = fields.field("landmarks", 1, queries, fields.dimension("landmarks", 2, 1024), 3);
    }
}
