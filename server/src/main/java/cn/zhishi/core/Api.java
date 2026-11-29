package cn.zhishi.core;

import java.util.*;
import org.slf4j.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;


public class Api {
    private static final Logger log = LoggerFactory.getLogger(Api.class);

    public static class Problem extends cn.zhishi.common.ApiSupport.ApiProblem {
        public final int status;
        public Problem(int status, String message) { super(status, switch (status) { case 400 -> "VALIDATION_ERROR"; case 404 -> "RESOURCE_NOT_FOUND"; case 409 -> "CONFLICT"; default -> "BUSINESS_RULE_VIOLATION"; }, message); this.status = status; }
    }
    public static Problem bad(String message) { return new Problem(400, message); }
    public static Problem missing() { return new Problem(404, "未找到该资源"); }
    public static Problem conflict(String message) { return new Problem(409, message); }
    public static Map<String, Object> ok() { return Map.of("ok", true); }
    public static String uuid() { return UUID.randomUUID().toString(); }
    public static String identifier(Map<String, Object> data, String key) {
        return identifier(str(data, key, 36, true), key);
    }
    public static String identifier(String value, String key) {
        try {
            if (UUID.fromString(value).toString().equals(value)) return value;
        } catch (IllegalArgumentException ignored) {}
        throw bad(key + " 格式无效");
    }
    public static String str(Map<String, Object> data, String key, int limit, boolean required) {
        Object value = data.getOrDefault(key, "");
        if (!(value instanceof String text)) throw bad(key + " 必须为文本");
        return text(text, key, limit, required);
    }
    public static String text(String value, String label, int limit, boolean required) {
        String result = value.strip();
        if (result.length() > limit || required && result.isEmpty()) throw bad(label + " 长度无效");
        return result;
    }
    public static int integer(Map<String, Object> data, String key, int min, int max) {
        if (data.get(key) instanceof Integer value && value >= min && value <= max) return value;
        throw bad(key + " 超出允许范围");
    }
    public static List<String> strings(Map<String, Object> data, String key, int max, int limit) {
        if (!(data.get(key) instanceof List<?> items) || items.size() > max) throw bad(key + " 数量无效");
        return items.stream().map(item -> {
            if (!(item instanceof String value)) throw bad(key + " 必须为文本列表");
            return text(value, key, limit, true);
        }).toList();
    }
    public static String choice(Map<String, Object> data, String key, String... allowed) {
        String value = str(data, key, 25, true);
        if (!Arrays.asList(allowed).contains(value)) throw bad(key + " 无效");
        return value;
    }

}
