package com.gen5w.bridge.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * The proof of concept's methods: bridge.hello and bridge.ping. No vehicle data, no commands. The
 * head unit app and the PC mock server both serve this. Since protocol 0.3 bridge.hello takes the
 * client's heartbeatMs and answers with the idle cut (Heartbeat), which ServerSession enforces.
 */
public final class EchoHandler implements Handler {
    /** Who is answering, reported by bridge.hello. */
    public static final class ServerInfo {
        public final String name;
        public final String version;
        public final String platform;
        public final String transport;

        public ServerInfo(String name, String version, String platform, String transport) {
            this.name = name;
            this.version = version;
            this.platform = platform;
            this.transport = transport;
        }
    }

    public static final List<String> METHODS = new ArrayList<String>(Arrays.asList("bridge.hello", "bridge.ping"));

    private final ServerInfo info;
    private final Clock clock;
    private final String instance;
    private final String connection;
    private long pings;

    /**
     * @param instance   random id of this server run (changes when the service restarts)
     * @param connection random id of this connection
     */
    public EchoHandler(ServerInfo info, Clock clock, String instance, String connection) {
        this.info = info;
        this.clock = clock;
        this.instance = instance;
        this.connection = connection;
    }

    public Object handle(String method, Map<String, Object> params) throws RpcException {
        if ("bridge.hello".equals(method)) return hello(params);
        if ("bridge.ping".equals(method)) return ping(params);
        throw new RpcException(Rpc.METHOD_NOT_FOUND, "method not found: " + method);
    }

    private Object hello(Map<String, Object> p) throws RpcException {
        Object v = p.get("protocol");
        if (v != null) {
            if (!(v instanceof String)) throw new RpcException(Rpc.INVALID_PARAMS, "protocol must be a string");
            if (!major((String) v).equals(major(Protocol.VERSION))) {
                throw new RpcException(Rpc.VERSION_UNSUPPORTED, "protocol " + v + " is not supported",
                        Json.obj("supported", Protocol.VERSION));
            }
        }
        Object client = p.get("client");
        if (client != null && Json.asObject(client) == null) throw new RpcException(Rpc.INVALID_PARAMS, "client must be an object");
        Object beat = p.get("heartbeatMs");
        if (beat != null && (!(beat instanceof Long) || ((Long) beat).longValue() < Heartbeat.MIN_MS
                || ((Long) beat).longValue() > Heartbeat.MAX_MS)) {
            throw new RpcException(Rpc.INVALID_PARAMS,
                    "heartbeatMs must be an integer from " + Heartbeat.MIN_MS + " to " + Heartbeat.MAX_MS);
        }
        Map<String, Object> r = Json.obj(
                "protocol", Protocol.VERSION,
                "server", Json.obj("name", info.name, "version", info.version, "platform", info.platform),
                "instance", instance,
                "connection", connection,
                "transport", info.transport,
                "auth", "none",
                "methods", new ArrayList<Object>(METHODS),
                "limits", Json.obj("maxFrameBytes", Long.valueOf(Protocol.MAX_FRAME_BYTES),
                        "maxPayloadChars", Long.valueOf(Protocol.MAX_PAYLOAD_CHARS)));
        if (beat != null) r.put("idleTimeoutMs", Long.valueOf(Heartbeat.idleTimeoutMs(((Long) beat).longValue())));
        return r;
    }

    private Object ping(Map<String, Object> p) throws RpcException {
        Map<String, Object> r = Json.obj();
        Object seq = p.get("seq");
        if (seq != null) {
            if (!(seq instanceof Long) || ((Long) seq).longValue() < 0 || ((Long) seq).longValue() > Protocol.MAX_SAFE_INTEGER) {
                throw new RpcException(Rpc.INVALID_PARAMS, "seq must be an integer from 0 to 2^53-1");
            }
            r.put("seq", seq);
        }
        Object payload = p.get("payload");
        if (payload != null) {
            if (!(payload instanceof String)) throw new RpcException(Rpc.INVALID_PARAMS, "payload must be a string");
            if (((String) payload).length() > Protocol.MAX_PAYLOAD_CHARS) {
                throw new RpcException(Rpc.INVALID_PARAMS, "payload over " + Protocol.MAX_PAYLOAD_CHARS + " chars");
            }
            r.put("payload", payload);
        }
        pings++;
        r.put("count", Long.valueOf(pings));
        r.put("uptimeMs", Long.valueOf(clock.nowMs()));
        r.put("instance", instance);
        return r;
    }

    private static String major(String version) {
        int dot = version.indexOf('.');
        return dot < 0 ? version : version.substring(0, dot);
    }

    /** A random id of 16 hex digits. */
    public static String randomId() {
        byte[] b = new byte[8];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            s.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        }
        return s.toString();
    }
}
