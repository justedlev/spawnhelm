package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.model.ServerProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.MDC;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class LogScopeTest {

    private static ServerProfile profile(String id) {
        return new ServerProfile(id, "Anna", "Anna", "server.jar", 512, 512, "", "", "", false, false, false);
    }

    private static LogScope open(String id) {
        return LogScope.of(profile(id + "-0000-4000-8000-000000000000"));
    }

    private static String current() {
        return MDC.get("server");
    }

    @Test
    void restoresOuterScope() {
        try (var _ = open("11111111")) {
            try (var _ = open("22222222")) {
                assertEquals("Server 22222222", current());
            }
            assertEquals("Server 11111111", current());
            // As when a method that logs calls another one for the same server.
            try (var _ = open("11111111")) {
                assertEquals("Server 11111111", current());
            }
            assertEquals("Server 11111111", current());
        }
        assertNull(current());
    }

    @Test
    void leavesOtherContextAlone() {
        try (var _ = MDC.putCloseable("other", "value")) {
            try (var _ = open("11111111")) {
                assertEquals("value", MDC.get("other"));
            }
            assertEquals("value", MDC.get("other"));
        }
    }

    @Test
    void containsNothingFromEditedId() {
        try (var _ = LogScope.of(profile("Anna/private/token"))) {
            assertTrue(current().matches("Server [0-9a-f]{8}"), current());
        }
    }

    @Test
    void failedTaskLeavesNothingOnItsThread() throws Exception {
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> failed = pool.submit(() -> {
                try (var _ = open("11111111")) {
                    throw new IllegalStateException();
                }
            });
            assertThrows(ExecutionException.class, failed::get);
            assertNull(pool.submit(LogScopeTest::current).get());
        }
    }

    @Test
    void belongsToOneThread() throws Exception {
        CyclicBarrier together = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<String>> tasks = Stream.of("11111111", "22222222")
                    .map(id -> pool.submit(() -> {
                        try (var _ = open(id)) {
                            together.await();
                            String seen = current();
                            together.await();
                            return seen;
                        }
                    }))
                    .toList();
            assertEquals("Server 11111111", tasks.get(0).get());
            assertEquals("Server 22222222", tasks.get(1).get());
        }
        try (var _ = open("33333333"); ExecutorService inner = Executors.newVirtualThreadPerTaskExecutor()) {
            assertNull(inner.submit(LogScopeTest::current).get());
        }
    }
}
