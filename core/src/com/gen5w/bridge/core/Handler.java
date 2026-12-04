package com.gen5w.bridge.core;

import java.util.Map;

/** Answers requests for a ServerSession. One instance per connection; called on the session's thread only. */
public interface Handler {
    /**
     * The result for a request (any JSON value). Throw RpcException to answer with an error;
     * METHOD_NOT_FOUND for a method it does not know. params is never null.
     */
    Object handle(String method, Map<String, Object> params) throws RpcException;
}
