package io.github.justedlev.spawnhelm.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerSessionTest {

    private static final String PREFIX = "[12:00:00] [Server thread/INFO]: ";
    private static final String READY = PREFIX + "Done (1.234s)! For help, type \"help\"";
    private static final String SAVED = PREFIX + "Saved the game";
    private static final String OLD_JAVA = "java.lang.UnsupportedClassVersionError: net/minecraft/server/Main";

    private final ServerSession session = ServerSession.none().next();

    private static void handle(ServerSession target, String line) {
        target.handle(line, number -> true);
    }

    private static ServerSession crashed() {
        ServerSession result = ServerSession.none().next();
        result.exited(1);
        return result;
    }

    @Test
    void nothingIsActiveBeforeFirstLaunch() {
        ServerSession none = ServerSession.none();
        assertEquals(ServerState.STOPPED, none.state());
        assertFalse(none.stop());
        assertFalse(none.restartRequested());
    }

    @Test
    void runsAfterReadyLineAndStops() {
        assertEquals(ServerState.STARTING, session.state());
        handle(session, READY);
        assertEquals(ServerState.RUNNING, session.state());
        assertTrue(session.stop());
        assertEquals(ServerState.STOPPING, session.state());
        // The server is told only once.
        assertFalse(session.stop());
        handle(session, READY);
        assertEquals(ServerState.STOPPING, session.state());
        session.exited(0);
        assertEquals(ServerState.STOPPED, session.state());
        assertFalse(session.restartRequested());
    }

    @Test
    void onlyUnexpectedErrorIsCrash() {
        session.exited(0);
        assertEquals(ServerState.STOPPED, session.state());
        assertEquals(ServerState.CRASHED, crashed().state());
        assertTrue(crashed().canRestartAfterCrash());

        // A server that was killed also reports an error.
        ServerSession stopped = ServerSession.none().next();
        stopped.stop();
        stopped.exited(137);
        assertEquals(ServerState.STOPPED, stopped.state());
        assertFalse(stopped.canRestartAfterCrash());
    }

    @Test
    void requestedRestartRemainsAfterEnd() {
        handle(session, READY);
        assertTrue(session.restart());
        session.exited(1);
        assertEquals(ServerState.STOPPED, session.state());
        assertTrue(session.restartRequested());

        ServerSession next = session.nextRestart();
        assertEquals(ServerState.STARTING, next.state());
        assertFalse(next.automatic());
        assertFalse(next.restartRequested());
        next.failed();
        assertEquals(ServerState.CRASHED, next.state());
    }

    @Test
    void restartWhileStoppingDoesNotStopAgain() {
        session.stop();
        assertFalse(session.restart());
        assertTrue(session.restartRequested());
        assertFalse(session.stop());
        assertFalse(session.restartRequested());
    }

    @Test
    void stopGivesUpRestartAfterCrash() {
        ServerSession crashed = crashed();
        crashed.restartAfterCrash();
        assertTrue(crashed.restartRequested());
        assertTrue(crashed.nextRestart().automatic());
        assertFalse(crashed.stop());
        assertFalse(crashed.restartRequested());
        assertEquals(ServerState.CRASHED, crashed.state());
    }

    @Test
    void closingGivesUpRestartButNotServer() {
        handle(session, READY);
        session.restart();
        session.cancelRestart();
        assertEquals(ServerState.STOPPING, session.state());
        assertFalse(session.restartRequested());
    }

    @Test
    void failedLaunchLeavesStateAsBefore() {
        session.restart();
        session.failed();
        assertEquals(ServerState.STOPPED, session.state());
        assertFalse(session.restartRequested());

        ServerSession afterCrash = crashed().next();
        assertFalse(afterCrash.automatic());
        afterCrash.failed();
        assertEquals(ServerState.CRASHED, afterCrash.state());
    }

    @Test
    void canceledLaunchKeepsRestart() {
        ServerSession launch = crashed().next();
        launch.restart();
        launch.canceled();
        assertEquals(ServerState.STOPPED, launch.state());
        assertTrue(launch.restartRequested());
    }

    @Test
    void needsNewerJavaUntilNextProcessExists() {
        handle(session, OLD_JAVA);
        session.exited(1);
        assertTrue(session.needsNewerJava());
        assertFalse(session.canRestartAfterCrash());
        ServerSession next = session.next();
        assertTrue(next.needsNewerJava());
        next.processCreated();
        assertFalse(next.needsNewerJava());
    }

    @Test
    void tracksPlayersUntilEnd() {
        handle(session, PREFIX + "Steve joined the game");
        handle(session, PREFIX + "alex joined the game");
        assertEquals(List.of("alex", "Steve"), session.players());
        handle(session, PREFIX + "Steve left the game");
        assertEquals(List.of("alex"), session.players());
        session.exited(0);
        assertEquals(List.of(), session.players());
    }

    @Test
    void onlyConfirmationOfWaitingCommandCounts() {
        handle(session, SAVED);
        assertFalse(session.saved());
        session.beginSaving(7);
        session.handle(SAVED, number -> number < 7);
        assertFalse(session.saved());
        session.handle(SAVED, number -> number <= 7);
        assertTrue(session.saved());

        session.beginSaving(8);
        assertFalse(session.saved());
        session.endSaving();
        handle(session, SAVED);
        assertFalse(session.saved());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Done (1.234s)! For help, type \"help\"",
            "Saved the game",
            "Alex joined the game",
            "Steve left the game"
    })
    void chatChangesNothing(String message) {
        handle(session, PREFIX + "Steve joined the game");
        session.beginSaving(1);
        handle(session, PREFIX + "<Steve> " + message);
        assertEquals(ServerState.STARTING, session.state());
        assertFalse(session.saved());
        assertEquals(List.of("Steve"), session.players());
    }

    /**
     * Whatever an earlier process still reports, only its own session could change.
     */
    @Test
    void earlierSessionChangesNothingLater() {
        session.beginSaving(1);
        session.exited(1);
        ServerSession next = session.next();
        next.processCreated();
        next.beginSaving(1);
        for (String line : List.of(READY, SAVED, OLD_JAVA, PREFIX + "Steve joined the game")) {
            handle(session, line);
        }
        session.stop();
        assertEquals(ServerState.STARTING, next.state());
        assertFalse(next.saved());
        assertFalse(next.needsNewerJava());
        assertEquals(List.of(), next.players());
        assertEquals(ServerState.CRASHED, session.state());
        assertFalse(session.saved());
        assertEquals(List.of(), session.players());
    }
}
