package com.mica.browser.download;

import com.mica.browser.update.UpdateTask;

/** Main-thread owner for one settings-sheet probe, independent of other sheet instances. */
public final class ExternalProbeOwner {
    private UpdateTask active;
    private boolean closed;

    public UpdateTask begin() {
        if (closed || active != null) return null;
        active = new UpdateTask(8000);
        return active;
    }

    /** Called on the UI executor; cancel after transport finish still silences queued results. */
    public boolean complete(UpdateTask task) {
        if (task == null || closed || active != task || task.isCancelled()) return false;
        active = null;
        return true;
    }

    public void close() {
        closed = true;
        if (active != null) active.cancel();
        active = null;
    }
}
