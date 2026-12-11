package com.mica.browser.plugin;

import java.io.File;
import java.io.IOException;

/** Same-filesystem directory publication. Never copy into a live plugin directory. */
final class PluginInstallTransaction {
    interface Mover { boolean move(File from, File to); }
    private PluginInstallTransaction() {}

    static void publish(File payload, File destination, File backup) throws IOException {
        publish(payload, destination, backup, File::renameTo);
    }

    // The caller serializes readers and mutations. A failed publish restores the old directory.
    static void publish(File payload, File destination, File backup, Mover mover) throws IOException {
        boolean hadOld = destination.exists();
        if (hadOld && !mover.move(destination, backup)) {
            throw new IOException("Cannot back up installed plugin");
        }
        if (!mover.move(payload, destination)) {
            if (hadOld && !mover.move(backup, destination)) {
                // Keep the backup intact for recovery on the next store access.
                throw new IOException("Cannot publish plugin; previous version retained in " + backup);
            }
            throw new IOException("Cannot publish plugin; previous version restored");
        }
    }
}
