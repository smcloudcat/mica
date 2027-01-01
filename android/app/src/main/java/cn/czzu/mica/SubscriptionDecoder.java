package cn.czzu.mica;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;

final class SubscriptionDecoder {
    private SubscriptionDecoder() {}

    static String decode(File executable, byte[] body, String format, String password) throws Exception {
        if (body.length > SafeHttp.PROFILE_LIMIT) throw new IllegalArgumentException("订阅不能超过 2 MiB");
        if (!List.of("auto", "base64", "aes", "age").contains(format)) throw new IllegalArgumentException("未知订阅格式");
        byte[] key = password.getBytes(StandardCharsets.UTF_8);
        if (key.length > 1024 || password.indexOf('\n') >= 0 || password.indexOf('\r') >= 0 || password.indexOf(0) >= 0)
            throw new IllegalArgumentException("订阅密码过长或含有无效字符");
        if (!executable.canExecute()) throw new IllegalStateException("订阅解码器不可用，请检查安装文件");
        ProcessBuilder command = new ProcessBuilder(executable.getAbsolutePath(), format);
        command.environment().put("GOTRACEBACK", "none");
        Process process = command.start();
        Timer timer = new Timer("mica-subscription-timeout", true);
        // Include pipe reads in the deadline, not just waitFor(). stderr is
        // never combined with decrypted data or forwarded to the UI.
        timer.schedule(new TimerTask() {
            public void run() { process.destroyForcibly(); }
        }, 30000);
        try (InputStream in = process.getInputStream(); InputStream errors = process.getErrorStream()) {
            try (OutputStream out = process.getOutputStream()) {
                out.write(key);
                out.write('\n');
                out.write(body);
            }
            byte[] result = SafeHttp.limited(in, SafeHttp.PROFILE_LIMIT);
            int status = process.waitFor();
            if (status == 2 && result.length > 0 && result.length < 200) throw new IllegalArgumentException(SafeHttp.text(result));
            if (status != 0) throw new IllegalStateException("订阅解码失败或超时");
            return SafeHttp.text(result);
        } finally {
            Arrays.fill(key, (byte) 0);
            timer.cancel();
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
