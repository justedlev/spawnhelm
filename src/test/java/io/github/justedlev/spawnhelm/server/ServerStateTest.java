package io.github.justedlev.spawnhelm.server;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerStateTest {

    @Test
    void onlyStartingAndRunningServersCanStop() {
        assertEquals(
                List.of(ServerState.STARTING, ServerState.RUNNING),
                Arrays.stream(ServerState.values()).filter(ServerState::canStop).toList()
        );
    }
}
