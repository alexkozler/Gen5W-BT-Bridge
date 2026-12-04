package com.gen5w.bridge.core;

import java.util.Map;

/**
 * JSON-RPC 2.0 envelopes as used by the bridge (docs/protocol.md): parsing one frame into a Message,
 * and building the frames to send. Only by-name params (an object) are supported, no batches.
 */
public final class Rpc {
    private Rpc() {}

    // JSON-RPC 2.0's own codes
    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;

    // The bridge's codes, in JSON-RPC's implementation-defined range -32000..-32099
    public static final int FEATURE_UNAVAILABLE = -32001;
    public static final int UNAUTHORIZED = -32002;
    public static final int SERVICE_UNAVAILABLE = -32003;
    public static final int NOT_PERMITTED_NOW = -32004;
    public static final int COMMAND_TIMEOUT = -32005;
    public static final int OUTCOME_UNCONFIRMED = -32006;
    public static final int FRAME_TOO_LARGE = -32010;
    public static final int RATE_LIMITED = -32011;
    public static final int VERSION_UNSUPPORTED = -32012;

    public static final int KIND_REQUEST = 1;
    public static final int KIND_NOTIFICATION = 2;
    public static final int KIND_RESPONSE = 3;
    public static final int KIND_INVALID = 4;

    /** One parsed frame. For KIND_INVALID, errorCode/errorMessage say what to answer and id is the id if one was readable. */
    public static final class Message {
        public int kind;
        public Object id; // Long or String; null when absent or unreadable
        public String method;
        public Map<String, Object> params; // never null for requests and notifications
        public Object result;
        public boolean isError;
        public int errorCode;
        public String errorMessage;
        public Object errorData;
    }

    public static Message parse(String frame) {
        Message m = new Message();
        Object v;
        try {
            v = Json.parse(frame);
        } catch (Json.SyntaxException e) {
            return invalid(m, PARSE_ERROR, "parse error: " + e.getMessage());
        }
        Map<String, Object> o = Json.asObject(v);
        if (o == null) {
            return invalid(m, INVALID_REQUEST, Json.asArray(v) != null ? "batches are not supported" : "not an object");
        }
        boolean hasId = o.containsKey("id");
        Object id = o.get("id");
        // "id": null is only meaningful in an error response to a frame whose id could not be read
        boolean nullId = hasId && id == null;
        if (hasId && !nullId) {
            if (validId(id)) m.id = id;
            else return invalid(m, INVALID_REQUEST, "id must be an integer from 0 to 2^53-1 or a string of up to 64 chars");
        }
        if (!"2.0".equals(o.get("jsonrpc"))) return invalid(m, INVALID_REQUEST, "jsonrpc must be \"2.0\"");

        if (o.containsKey("method")) {
            Object meth = o.get("method");
            if (!(meth instanceof String) || ((String) meth).length() == 0
                    || ((String) meth).length() > Protocol.MAX_NAME_CHARS) {
                return invalid(m, INVALID_REQUEST, "method must be a string of 1 to 64 chars");
            }
            m.method = (String) meth;
            if (nullId) return invalid(m, INVALID_REQUEST, "a request id cannot be null");
            if (m.method.startsWith("rpc.")) return invalid(m, METHOD_NOT_FOUND, "rpc.* methods are reserved");
            if (o.containsKey("result") || o.containsKey("error")) return invalid(m, INVALID_REQUEST, "a request has no result or error");
            if (!o.containsKey("params") || o.get("params") == null) {
                m.params = new java.util.LinkedHashMap<String, Object>();
            } else {
                m.params = Json.asObject(o.get("params"));
                if (m.params == null) return invalid(m, INVALID_PARAMS, "params must be an object");
            }
            m.kind = hasId ? KIND_REQUEST : KIND_NOTIFICATION;
            return m;
        }

        // a response
        if (!hasId) return invalid(m, INVALID_REQUEST, "no method and no id");
        boolean hasResult = o.containsKey("result");
        boolean hasError = o.containsKey("error");
        if (hasResult == hasError) return invalid(m, INVALID_REQUEST, "a response has exactly one of result and error");
        if (hasError) {
            Map<String, Object> e = Json.asObject(o.get("error"));
            if (e == null || !(e.get("code") instanceof Long) || !(e.get("message") instanceof String)) {
                return invalid(m, INVALID_REQUEST, "error must have an integer code and a string message");
            }
            m.isError = true;
            m.errorCode = ((Long) e.get("code")).intValue();
            m.errorMessage = (String) e.get("message");
            m.errorData = e.get("data");
        } else {
            m.result = o.get("result");
        }
        m.kind = KIND_RESPONSE;
        return m;
    }

    private static boolean validId(Object id) {
        if (id instanceof Long) {
            long l = ((Long) id).longValue();
            return l >= 0 && l <= Protocol.MAX_SAFE_INTEGER;
        }
        return id instanceof String && ((String) id).length() <= Protocol.MAX_NAME_CHARS;
    }

    private static Message invalid(Message m, int code, String message) {
        m.kind = KIND_INVALID;
        m.errorCode = code;
        m.errorMessage = message;
        return m;
    }

    // ---- building frames ----

    public static String request(Object id, String method, Map<String, Object> params) {
        Map<String, Object> o = Json.obj("jsonrpc", "2.0", "id", id, "method", method);
        if (params != null) o.put("params", params);
        return Json.write(o);
    }

    public static String notification(String method, Map<String, Object> params) {
        Map<String, Object> o = Json.obj("jsonrpc", "2.0", "method", method);
        if (params != null) o.put("params", params);
        return Json.write(o);
    }

    public static String result(Object id, Object result) {
        return Json.write(Json.obj("jsonrpc", "2.0", "id", id, "result", result));
    }

    public static String error(Object id, int code, String message, Object data) {
        Map<String, Object> e = Json.obj("code", Long.valueOf(code), "message", message);
        if (data != null) e.put("data", data);
        return Json.write(Json.obj("jsonrpc", "2.0", "id", id, "error", e));
    }
}
