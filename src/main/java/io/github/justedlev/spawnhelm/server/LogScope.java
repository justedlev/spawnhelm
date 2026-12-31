package io.github.justedlev.spawnhelm.server;

import io.github.justedlev.spawnhelm.model.ServerProfile;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;

/**
 * Names the server in all messages that the current thread logs until the scope is closed. Then the previous server is
 * back, or none. {@link MDC#putCloseable} would forget the server of an outer scope.
 *
 * <p>Other threads do not get the server. Work that runs on one opens a scope of its own.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogScope implements AutoCloseable {

    /**
     * {@code logback.xml} puts its value before each message.
     */
    private static final String KEY = "server";

    /**
     * Null if there was none.
     */
    private final String previous;

    public static LogScope of(ServerProfile profile) {
        LogScope scope = new LogScope(MDC.get(KEY));
        MDC.put(KEY, profile.logName());
        return scope;
    }

    @Override
    public void close() {
        if (previous == null) {
            MDC.remove(KEY);
        } else {
            MDC.put(KEY, previous);
        }
    }
}
