package cn.zhishi.ai;

import cn.zhishi.common.ApiSupport.ApiProblem;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class AiRequestLimit {
    private final int maxPerMinute;
    private final Map<String, Integer> counts = new HashMap<>();
    private final Semaphore inflight = new Semaphore(4);
    private long minute = -1;

    public AiRequestLimit(@Value("${app.ai-attempts-per-minute:10}") int maxPerMinute) {
        this.maxPerMinute = Math.max(1, maxPerMinute);
    }

    public <T> T run(String userId, Supplier<T> request) {
        if (!allowUser(userId)) throw new ApiProblem(429, "TOO_MANY_REQUESTS", "AI 请求过于频繁，请稍后再试");
        if (!inflight.tryAcquire()) throw new ApiProblem(429, "TOO_MANY_REQUESTS", "AI 服务繁忙，请稍后再试");
        try {
            return request.get();
        } finally {
            inflight.release();
        }
    }

    private synchronized boolean allowUser(String userId) {
        long current = System.currentTimeMillis() / 60_000;
        if (minute != current) {
            counts.clear();
            minute = current;
        }
        int previous = counts.getOrDefault(userId, 0);
        if (previous >= maxPerMinute) return false;
        counts.put(userId, previous + 1);
        return true;
    }
}
