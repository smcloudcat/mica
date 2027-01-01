package cn.czzu.mica;

import org.junit.Test;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class MicaDownloadsTest {
    private static Response response(Request request, int status, String body) {
        return new Response.Builder().request(request).code(status).message("fixture").protocol(Protocol.HTTP_1_1)
            .body(ResponseBody.create(body, null)).build();
    }

    @Test public void ignoredRangeUsesTheOriginalBodyWithoutASecondRequest() throws Exception {
        Request first = new Request.Builder().url("https://download.example/once").header("Range", "bytes=0-0").build();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> { throw new AssertionError("unexpected second GET"); }).build();
        try (Response probe = response(first, 200, "original")) {
            Response body = MicaDownloads.singleResponse(new MicaDownloads.Item(), client, first.url().toString(), probe);
            assertSame(probe, body);
            assertEquals("original", body.body().string());
        }
    }

    @Test public void partialProbeAndRangeFallbackFetchTheWholeBody() throws Exception {
        // A literal address avoids DNS. The application interceptor never opens a socket.
        Request first = new Request.Builder().url("https://1.1.1.1/test").header("Range", "bytes=0-0").build();
        AtomicInteger count = new AtomicInteger();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            assertNull(chain.request().header("Range"));
            assertNull(chain.request().header("If-Range"));
            assertEquals("identity", chain.request().header("Accept-Encoding"));
            count.incrementAndGet();
            return response(chain.request(), 200, "whole");
        }).build();
        try (Response probe = response(first, 206, "w")) {
            for (Response source : new Response[]{probe, null}) {
                try (Response body = MicaDownloads.singleResponse(new MicaDownloads.Item(), client, first.url().toString(), source)) {
                    assertEquals("whole", body.body().string());
                }
            }
        }
        assertEquals(2, count.get());
    }

    @Test public void restartResetsSamplingBaselineBeforeBytesRewind() {
        MicaDownloads.Item item = new MicaDownloads.Item();
        item.bytes.set(8L * 1024 * 1024);
        item.speed = 2048;
        MicaDownloads.resetSampling(item, 1000L);
        assertEquals(8L * 1024 * 1024, item.lastBytes);
        assertEquals(1000L, item.lastSample);
        assertEquals(0L, item.speed);
        // A retry that cannot resume rewinds bytes to zero; the first sample must not go negative.
        item.bytes.set(0);
        MicaDownloads.resetSampling(item, 2000L);
        assertEquals(0L, MicaDownloads.speed(item.bytes.get(), item.lastBytes, 600L));
        assertEquals(0L, MicaDownloads.speed(512L, 1024L, 500L));
        assertEquals(1024L, MicaDownloads.speed(1024L, 512L, 500L));
        assertEquals(512000L, MicaDownloads.speed(1024L, 512L, 0L));
    }
}
