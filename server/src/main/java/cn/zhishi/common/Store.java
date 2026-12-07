package cn.zhishi.common;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class Store {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public Store(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    public List<Map<String, Object>> list(String sql, Object... args) {
        return jdbc.queryForList(sql, args).stream()
            .map(row -> (Map<String, Object>) new LinkedHashMap<>(row)).toList();
    }
    public Optional<Map<String, Object>> find(String sql, Object... args) {
        return list(sql, args).stream().findFirst();
    }
    public Map<String, Object> row(String sql, Object... args) { return find(sql, args).orElseThrow(ApiSupport::notFound); }
    public Map<String,Object> require(String sql, Object... args) { return row(sql, args); }
    public int run(String sql, Object... args) { return jdbc.update(sql, args); }
    public long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    public String json(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public Map<String,Object> jsonObject(Object value) {
        if (value == null) return null;
        try { return json.readValue(value.toString(), new TypeReference<Map<String,Object>>() {}); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public List<String> listJson(Object value) {
        if (value == null) return List.of();
        try { return json.readValue(value.toString(), new TypeReference<List<String>>() {}); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public Map<String, Object> decode(Map<String, Object> row, String... columns) {
        for (String col : columns) if (row.containsKey(col)) row.put(col, listJson(row.get(col)));
        return row;
    }
    public static boolean bool(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof Number n) return n.intValue() != 0;
        return false;
    }
    public Map<String, Object> booleans(Map<String, Object> row, String... columns) {
        for (String col : columns) if (row.containsKey(col)) row.put(col, bool(row.get(col)));
        return row;
    }
}
