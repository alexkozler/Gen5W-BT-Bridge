package com.gen5w.bridge.core;

/**
 * An error answer: thrown by a Handler to send it, and by ClientSession.call when the other side
 * answered with an error.
 */
public final class RpcException extends Exception {
    private static final long serialVersionUID = 1L;

    public final int code;
    public final Object data;

    public RpcException(int code, String message) {
        this(code, message, null);
    }

    public RpcException(int code, String message, Object data) {
        super(message);
        this.code = code;
        this.data = data;
    }

    @Override
    public String toString() {
        return "RpcException " + code + ": " + getMessage();
    }
}
