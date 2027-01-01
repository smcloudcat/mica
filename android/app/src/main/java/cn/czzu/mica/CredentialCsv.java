package cn.czzu.mica;

import com.google.gson.JsonObject;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

final class CredentialCsv {
    static final int MAX_BYTES = 2 * 1024 * 1024, MAX_ROWS = 10000;
    private static final String HEADER_ERROR = "请选择包含 name,url,username,password（可选 note）表头的 Chrome 密码 CSV";
    private static final String FORMAT_ERROR = "CSV 格式无效，请检查分隔符和双引号；未导入任何密码";
    private CredentialCsv() {}
    static final class InvalidCsv extends IllegalArgumentException {
        InvalidCsv(String message) { this(ActionErrors.Code.INVALID_INPUT,message); }
        InvalidCsv(ActionErrors.Code code, String message) { super(message,new ActionErrors.Failure(code,message)); }
    }

    static final class Plan {
        final List<Map<String,Object>> rows;
        final Map<String,Integer> counts = new LinkedHashMap<>();
        Plan(List<Map<String,Object>> current) {
            rows = new ArrayList<>(current);
            for (String key : List.of("total","added","duplicate","conflict","invalid","capacity")) counts.put(key,0);
        }
        void increment(String key) { counts.put(key,counts.get(key) + 1); }
        String summary() {
            return "新增 " + counts.get("added") + " 条；跳过重复 " + counts.get("duplicate") + " 条、冲突 " + counts.get("conflict")
                + " 条、无效 " + counts.get("invalid") + " 条、超出容量 " + counts.get("capacity") + " 条。";
        }
    }
    private static List<String> accountKey(Map<String,Object> row) {
        okhttp3.HttpUrl url = okhttp3.HttpUrl.get(String.valueOf(row.get("url")));
        return List.of(url.scheme(),url.host(),Integer.toString(url.port()),String.valueOf(row.get("username")));
    }
    static Plan plan(byte[] bytes, List<Map<String,Object>> current, long now) {
        if (bytes == null) throw new InvalidCsv("密码 CSV 内容无效");
        if (bytes.length > MAX_BYTES) throw new InvalidCsv(ActionErrors.Code.CAPACITY_EXCEEDED,"密码 CSV 不能超过 2 MiB");
        String text;
        try { text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (Exception invalid) { throw new InvalidCsv("请选择 UTF-8 编码的密码 CSV"); }
        if (text.startsWith("\ufeff")) text = text.substring(1);
        Plan plan = new Plan(current);
        Map<List<String>,String> seen = new HashMap<>();
        for (Map<String,Object> row : current) seen.put(accountKey(row),String.valueOf(row.get("password")));
        try (CSVParser parser = CSVFormat.RFC4180.builder().setIgnoreEmptyLines(true).get().parse(new StringReader(text))) {
            Iterator<CSVRecord> records = parser.iterator();
            if (!records.hasNext()) throw new InvalidCsv(HEADER_ERROR);
            List<String> header = new ArrayList<>();
            for (String name : records.next()) header.add(name.trim().toLowerCase(Locale.ROOT));
            if (header.size() < 4 || header.size() > 5 || new HashSet<>(header).size() != header.size()
                    || !header.containsAll(List.of("name","url","username","password"))
                    || !List.of("name","url","username","password","note").containsAll(header)) throw new InvalidCsv(HEADER_ERROR);
            while (records.hasNext()) {
                CSVRecord record = records.next();
                plan.increment("total");
                if (plan.counts.get("total") > MAX_ROWS) throw new InvalidCsv(ActionErrors.Code.CAPACITY_EXCEEDED,"密码 CSV 最多包含 10000 条记录，未导入任何密码");
                int size = 0; for (String value : record) size += value.length();
                if (size > 16384) throw new InvalidCsv(FORMAT_ERROR);
                if (record.size() != header.size()) { plan.increment("invalid"); continue; }
                JsonObject draft = new JsonObject();
                for (int i = 0; i < header.size(); i++) draft.addProperty(header.get(i).equals("name") ? "label" : header.get(i),record.get(i));
                Map<String,Object> row;
                try { row = CredentialVault.upsert(List.of(),draft,now).get(0); }
                catch (IllegalArgumentException invalid) { plan.increment("invalid"); continue; }
                List<String> key = accountKey(row);
                String password = String.valueOf(row.get("password"));
                if (seen.containsKey(key)) { plan.increment(password.equals(seen.get(key)) ? "duplicate" : "conflict"); continue; }
                seen.put(key,password);
                if (plan.rows.size() >= CredentialVault.MAX_CREDENTIALS) { plan.increment("capacity"); continue; }
                plan.rows.add(row); plan.increment("added");
            }
            return plan;
        } catch (InvalidCsv validation) { throw validation; }
        catch (Exception malformed) { throw new InvalidCsv(FORMAT_ERROR); }
    }
}
