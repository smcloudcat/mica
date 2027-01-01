package cn.czzu.mica;

import java.util.Map;

/** In-memory, bounded diagnostics. Never retain exceptions, endpoints or core output. */
final class ProxyDiagnostics {
    enum Phase {
        IDLE, RUNTIME_OWNER, DIRECT_ROUTE, BLOCK_ROUTE, RESTORE_TARGET, ISOLATE,
        STOP_PREVIOUS, CAPABILITY, RESOLVE_NODE, WRITE_CONFIG, SPAWN_CORE,
        WAIT_CONTROLLER, CONTROLLER_NOT_FOUND, CONTROLLER_AUTH_REJECTED,
        CONTROLLER_HTTP_REJECTED, CONTROLLER_BODY_INVALID,
        CONTROLLER_TIMEOUT, CORE_EXITED, CONFIRM_WEBVIEW, SAVE_RESUME, READY
    }
    private volatile Map<String,String> state = value(Phase.IDLE, "NONE", "NONE");
    void enter(Phase phase) { state = value(phase, "NONE", "NONE"); }
    void failure(Throwable error) {
        Map<String,String> current = state;
        state = Map.of("phase", current.get("phase"), "code", ActionErrors.classify(error).name(), "kind", kind(error), "coreExit", current.get("coreExit"));
    }
    void coreExited(int exitCode) {
        state = Map.of("phase", Phase.CORE_EXITED.name(), "code", "NONE", "kind", "NONE",
            "coreExit", exitCode >= 0 && exitCode <= 255 ? Integer.toString(exitCode) : "OTHER");
    }
    Map<String,String> snapshot() { return state; }
    private static Map<String,String> value(Phase phase, String code, String kind) {
        return Map.of("phase", phase.name(), "code", code, "kind", kind, "coreExit", "NONE");
    }
    private static String kind(Throwable error) {
        if (error instanceof java.net.ConnectException) return "CONNECT";
        if (error instanceof java.net.SocketTimeoutException) return "TIMEOUT";
        if (error instanceof java.io.InterruptedIOException) return "INTERRUPTED_IO";
        if (error instanceof java.io.EOFException) return "EOF";
        if (error instanceof java.net.SocketException) return "SOCKET";
        if (error instanceof java.io.IOException) return "IO";
        if (error instanceof InterruptedException) return "INTERRUPTED";
        if (error instanceof SecurityException) return "SECURITY";
        if (error instanceof IllegalArgumentException) return "INVALID";
        if (error instanceof IllegalStateException) return "STATE";
        return "OTHER";
    }
}
