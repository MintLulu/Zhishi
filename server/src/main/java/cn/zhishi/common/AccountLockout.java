package cn.zhishi.common;

import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class AccountLockout {
    static final int MAX_FAILURES = 8;
    static final long LOCK_MS = 15 * 60_000L;
    private final ConcurrentHashMap<String, Failure> failures = new ConcurrentHashMap<>();

    public boolean allow(String accountNorm) {
        if (accountNorm == null || accountNorm.isBlank()) return true;
        prune();
        Failure current = failures.get(accountNorm);
        return current == null || current.lockedUntil <= System.currentTimeMillis();
    }

    public void recordFailure(String accountNorm) {
        if (accountNorm == null || accountNorm.isBlank()) return;
        prune();
        failures.compute(accountNorm, (key, previous) -> {
            int count = previous == null || previous.lockedUntil <= System.currentTimeMillis() && previous.count >= MAX_FAILURES
                ? 1 : previous.count + 1;
            long lockedUntil = count >= MAX_FAILURES ? System.currentTimeMillis() + LOCK_MS : 0L;
            return new Failure(count, lockedUntil);
        });
    }

    public void clear(String accountNorm) {
        if (accountNorm != null) failures.remove(accountNorm);
    }

    private void prune() {
        if (failures.size() <= 8_000) return;
        long now = System.currentTimeMillis();
        failures.entrySet().removeIf(entry -> entry.getValue().lockedUntil > 0 && entry.getValue().lockedUntil < now);
        if (failures.size() > 8_000) failures.clear();
    }

    private record Failure(int count, long lockedUntil) {}
}
