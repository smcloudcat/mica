package cn.czzu.mica;

import com.google.gson.JsonObject;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class VideoRoomTest {
    private static JsonObject action(String command) {
        JsonObject payload = new JsonObject();
        payload.addProperty("command", command);
        return payload;
    }

    private static JsonObject seek(Object seconds, Object duration) {
        JsonObject payload = action("seek");
        if (seconds instanceof Number) payload.addProperty("seconds", (Number) seconds);
        else if (seconds instanceof String) payload.addProperty("seconds", (String) seconds);
        if (duration instanceof Number) payload.addProperty("duration", (Number) duration);
        else if (duration instanceof String) payload.addProperty("duration", (String) duration);
        return payload;
    }

    private static void rejectsAction(JsonObject payload) {
        try { VideoRoom.action(payload); fail("accepted " + payload); }
        catch (IllegalArgumentException expected) {}
    }

    @Test public void sampleIsTheOnlyNonSeekCommand() {
        assertEquals(Map.of("command", "sample"), VideoRoom.action(action("sample")));
        for (String command : new String[]{"skip", "pip", "fullscreen", "pause", "", "SAMPLE"})
            rejectsAction(action(command));
        rejectsAction(new JsonObject());
        JsonObject numeric = new JsonObject();
        numeric.addProperty("command", 1);
        rejectsAction(numeric);
        JsonObject emptyCommand = new JsonObject();
        emptyCommand.addProperty("command", "");
        rejectsAction(emptyCommand);
    }

    @Test public void seekRequiresFiniteInRangeSecondsAndBoundedDuration() {
        Map<String, Object> valid = VideoRoom.action(seek(0, 1));
        assertEquals("seek", valid.get("command"));
        assertEquals(0.0, (Double) valid.get("seconds"), 0.0);
        assertEquals(1.0, (Double) valid.get("duration"), 0.0);
        Map<String, Object> edge = VideoRoom.action(seek(599999.5, 604800));
        assertEquals(599999.5, (Double) edge.get("seconds"), 0.0);
        for (JsonObject bad : new JsonObject[]{
            seek(-1, 100), seek(100, 100), seek(101, 100), seek(0, 0), seek(0, 604801),
            seek(Double.NaN, 100), seek(10, Double.NaN), seek(Double.POSITIVE_INFINITY, 100),
            seek(10, Double.POSITIVE_INFINITY), seek("10", 100), seek(10, "100"),
            seek(null, 100), seek(10, null), action("seek")
        }) rejectsAction(bad);
    }

    private static void rejectsParse(String raw) {
        assertNull(String.valueOf(raw), VideoRoom.parse(raw));
    }

    @Test public void parseAcceptsOnlyExactThreeFieldPlaybackSamples() {
        Map<String, Object> first = VideoRoom.parse("{\"playing\":true,\"position\":0,\"duration\":1}");
        assertEquals(Boolean.TRUE, first.get("playing"));
        assertEquals(0.0, (Double) first.get("position"), 0.0);
        assertEquals(1.0, (Double) first.get("duration"), 0.0);
        Map<String, Object> last = VideoRoom.parse("{\"duration\":604800,\"position\":604800,\"playing\":false}");
        assertEquals(Boolean.FALSE, last.get("playing"));
        assertEquals(604800.0, (Double) last.get("position"), 0.0);
        assertEquals(604800.0, (Double) last.get("duration"), 0.0);
    }

    @Test public void parseRejectsMissingExtraMistypedOrOutOfRangeFields() {
        rejectsParse(null);
        rejectsParse("");
        rejectsParse("null");
        rejectsParse("[]");
        rejectsParse("{\"playing\":true,\"position\":1,\"duration\":10");
        rejectsParse("{\"playing\":true,\"position\":1,\"duration\":10} trailing");
        rejectsParse("{\"playing\":true,\"position\":1,\"duration\":10,\"extra\":1}");
        rejectsParse("{\"playing\":true,\"position\":1}");
        rejectsParse("{\"playing\":true,\"position\":1,\"duration\":10,\"command\":\"seek\"}");
        rejectsParse("{\"playing\":\"true\",\"position\":1,\"duration\":10}");
        rejectsParse("{\"playing\":1,\"position\":1,\"duration\":10}");
        rejectsParse("{\"playing\":true,\"position\":\"1\",\"duration\":10}");
        rejectsParse("{\"playing\":true,\"position\":1,\"duration\":\"10\"}");
        rejectsParse("{\"playing\":true,\"position\":-1,\"duration\":10}");
        rejectsParse("{\"playing\":true,\"position\":11,\"duration\":10}");
        rejectsParse("{\"playing\":true,\"position\":0,\"duration\":0}");
        rejectsParse("{\"playing\":true,\"position\":0,\"duration\":604801}");
        rejectsParse("{\"playing\":true,\"position\":null,\"duration\":10}");
        rejectsParse("{\"playing\":true,\"position\":1,\"duration\":10,\"x\":".concat("x".repeat(250)).concat("}"));
        rejectsParse("x".repeat(257));
    }
}
