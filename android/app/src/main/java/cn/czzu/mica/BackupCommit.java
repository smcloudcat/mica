package cn.czzu.mica;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Map;

/**
 * 0.8.1 备份恢复的跨存储提交：先写入用户脚本文件，再一次性提交 SharedPreferences；
 * 任一步失败都尽量恢复脚本文件原状，并把失败阶段如实交回调用方。纯 Java 便于 JVM 单测。
 */
final class BackupCommit {
    interface Sink {
        /** 当前 userscripts.json 的字节；文件不存在时返回 null。 */
        byte[] readScripts() throws Exception;
        void writeScripts(byte[] bytes) throws Exception;
        /** 把脚本文件恢复为事务前的字节；previous 为 null 表示删除。 */
        void restoreScripts(byte[] previous) throws Exception;
        /** 一次提交所有键；只有全部成功才返回 true。 */
        boolean writePrefs(Map<String, String> values) throws Exception;
    }

    static final class Result {
        final boolean ok;
        final String stage;
        final boolean rollbackFailed;
        final ActionErrors.Code code;

        Result(boolean ok, String stage, boolean rollbackFailed, ActionErrors.Code code) {
            this.ok = ok;
            this.stage = stage;
            this.rollbackFailed = rollbackFailed;
            this.code = code;
        }
    }

    private BackupCommit() {}

    static Result commit(Sink sink, Map<String, String> prefs, byte[] scriptsNext) {
        boolean scriptsTouched = false;
        byte[] scriptsPrevious = null;
        if (scriptsNext != null) {
            try {
                scriptsPrevious = sink.readScripts();
                sink.writeScripts(scriptsNext);
                scriptsTouched = true;
            } catch (Exception failure) {
                // 脚本文件尚未写完（或写失败前已保留原文件）：偏好存储不被触碰。
                return new Result(false, "scripts", false, writeFailure(failure));
            }
        }
        try {
            if (!prefs.isEmpty() && !sink.writePrefs(prefs)) throw new IOException("prefs commit returned false");
        } catch (Exception failure) {
            boolean rollbackFailed = false;
            if (scriptsTouched) {
                try { sink.restoreScripts(scriptsPrevious); }
                catch (Exception restoreFailure) { rollbackFailed = true; }
            }
            return new Result(false, "prefs", rollbackFailed,
                rollbackFailed ? ActionErrors.Code.ROLLBACK_FAILED : writeFailure(failure));
        }
        return new Result(true, "", false, null);
    }

    static ActionErrors.Code writeFailure(Throwable failure) {
        ActionErrors.Code code = ActionErrors.classify(failure);
        return code == ActionErrors.Code.OPERATION_FAILED ? ActionErrors.Code.SAVE_FAILED : code;
    }

    static byte[] readFile(File file) throws IOException {
        if (!file.exists()) return null;
        if (!file.isFile()) throw new IOException("脚本存储不是普通文件");
        return Files.readAllBytes(file.toPath());
    }

    /** 原子写入：同目录临时文件 + fsync，再原子替换，不留半成品。 */
    static void writeAtomic(File file, byte[] bytes) throws IOException {
        File directory = file.getParentFile();
        if (directory == null || !directory.isDirectory()) throw new IOException("私有目录不可用");
        File temp = File.createTempFile(file.getName() + ".", ".txn", directory);
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) {
                output.write(bytes);
                output.getFD().sync();
            }
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (temp.exists() && !temp.delete() && file.exists()) temp.deleteOnExit();
        }
    }

    static void restoreFile(File file, byte[] previous) throws IOException {
        if (previous == null) {
            if (file.exists() && !file.delete()) throw new IOException("无法删除新写入的脚本文件");
        } else {
            writeAtomic(file, previous);
        }
    }
}
