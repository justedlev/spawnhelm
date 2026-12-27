package io.github.justedlev.spawnkeeper.server;

import io.github.justedlev.spawnkeeper.model.ServerProfile;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LogScopeTest {

    private static ServerProfile profile(String id) {
        return new ServerProfile(
                id + "-0000", "Anna", "Anna", "server.jar", 512, 512, "", "", "", false, false, false
        );
    }

    private static String current() {
        return MDC.get("server");
    }

    @Test
    void restoresOuterScope() {
        try (var _ = LogScope.of(profile("11111111"))) {
            try (var _ = LogScope.of(profile("22222222"))) {
                assertEquals("Server 22222222", current());
            }
            assertEquals("Server 11111111", current());
            // As when a method that logs calls another one for the same server.
            try (var _ = LogScope.of(profile("11111111"))) {
                assertEquals("Server 11111111", current());
            }
            assertEquals("Server 11111111", current());
        }
        assertNull(current());
    }

    @Test
    void endsWithFailedWork() {
        assertThrows(
                IllegalStateException.class, () -> {
                    try (var _ = LogScope.of(profile("11111111"))) {
                        throw new IllegalStateException();
                    }
                }
        );
        assertNull(current());
    }

    @Test
    void belongsToOneThread() throws Exception {
        CyclicBarrier together = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<String>> tasks = Stream.of("11111111", "22222222")
                    .map(id -> pool.submit(() -> {
                        try (var _ = LogScope.of(profile(id))) {
                            together.await();
                            String seen = current();
                            together.await();
                            return seen;
                        }
                    }))
                    .toList();
            assertEquals("Server 11111111", tasks.get(0).get());
            assertEquals("Server 22222222", tasks.get(1).get());
            // Both threads are used again.
            List<Future<String>> later = Stream.generate(() -> pool.submit(() -> {
                together.await();
                return current();
            })).limit(2).toList();
            for (Future<String> task : later) {
                assertNull(task.get());
            }
            try (var _ = LogScope.of(profile("33333333"))) {
                try (ExecutorService inner = Executors.newSingleThreadExecutor()) {
                    assertNull(inner.submit(LogScopeTest::current).get());
                }
            }
        }
    }
}
