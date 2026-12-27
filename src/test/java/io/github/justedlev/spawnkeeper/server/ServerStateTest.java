package io.github.justedlev.spawnkeeper.server;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerStateTest {

    @ParameterizedTest
    @CsvSource({
            "STOPPED, STARTING",
            "STARTING, STOPPED RUNNING STOPPING CRASHED",
            "RUNNING, STOPPED STOPPING CRASHED",
            "STOPPING, STOPPED STOPPING CRASHED",
            "CRASHED, STARTING"
    })
    void allowsOnlyKnownChanges(ServerState state, String next) {
        assertEquals(
                next, Arrays.stream(ServerState.values())
                        .filter(state::canBecome)
                        .map(Enum::name)
                        .collect(Collectors.joining(" "))
        );
    }

    @ParameterizedTest
    @CsvSource({
            "STARTING, 0, STOPPED", "STARTING, 1, CRASHED",
            "RUNNING, 0, STOPPED", "RUNNING, 1, CRASHED", "RUNNING, -1, CRASHED",
            "STOPPING, 0, STOPPED", "STOPPING, 1, STOPPED", "STOPPING, 137, STOPPED"
    })
    void onlyUnexpectedErrorIsCrash(ServerState state, int code, ServerState next) {
        assertEquals(next, state.afterExit(code));
    }
}
