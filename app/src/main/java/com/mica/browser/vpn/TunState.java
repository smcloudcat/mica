package com.mica.browser.vpn;

import java.util.ArrayList;
import java.util.List;

/** Process-local status only; RUNNING means native initialization has actually completed. */
public final class TunState {
    public enum Status { STOPPED, STARTING, RUNNING, STOPPING, FAILED }

    public static volatile Status status = Status.STOPPED;
    public static volatile boolean running;
    public static volatile String lastError = "";
    public static volatile int socksPort;
    private static final List<String> LOG = new ArrayList<>();

    private TunState() {}

    public static boolean isActive() {
        Status current = status;
        return current == Status.STARTING || current == Status.RUNNING || current == Status.STOPPING;
    }

    static synchronized void update(Status next, int port, String error) {
        // Publish dependent fields before the volatile status/running fields.
        socksPort = next == Status.RUNNING ? port : 0;
        lastError = error == null ? "" : error;
        running = next == Status.RUNNING;
        status = next;
        LOG.add(0, next.name() + (lastError.isEmpty() ? "" : ": " + lastError));
        while (LOG.size() > 40) LOG.remove(LOG.size() - 1);
    }

    public static synchronized List<String> logs() {
        return new ArrayList<>(LOG);
    }

    /** A core restart (even onto the same port) invalidates the captured session. */
    static boolean coreMatches(boolean running, int currentPort, int capturedPort,
                               long currentSession, long capturedSession) {
        return running && capturedPort > 0 && capturedPort <= 65535
                && currentPort == capturedPort && currentSession == capturedSession;
    }
}
