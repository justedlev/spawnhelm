package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.ui.UnsavedChanges.Choice;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnsavedChangesTest {

    private final FakeForm rules = new FakeForm();
    private final FakeForm launch = new FakeForm();
    private final List<List<String>> questions = new ArrayList<>();
    /**
     * What has happened to the steps, in this order.
     */
    private final List<String> events = new ArrayList<>();
    private Choice answer;
    private final UnsavedChanges changes = new UnsavedChanges(
            names -> {
                questions.add(names);
                return answer;
            },
            () -> events.add("refused"),
            rules.form("rules"),
            launch.form("launch")
    );

    @Test
    void doesNotAskWithoutChanges() {
        assertTrue(changes.canLeaveNow());
        leave(Choice.STAY, "next");
        assertEquals(List.of("next"), events);
        assertEquals(List.of(), questions);
    }

    @Test
    void asksOnceAndNamesOnlyChangedForms() {
        launch.changed = true;
        leave(Choice.DISCARD, "first");
        rules.changed = true;
        leave(Choice.DISCARD, "second");
        assertEquals(List.of("first", "second"), events);
        assertEquals(List.of(List.of("launch"), List.of("rules", "launch")), questions);
    }

    @Test
    void savesOnlyChangedForms() {
        launch.changed = true;
        leave(Choice.SAVE, "next");
        assertEquals(List.of("next"), events);
        assertEquals(0, rules.saves);
        assertEquals(1, launch.saves);
        assertFalse(launch.changed);
    }

    @Test
    void staysAtTheFirstFormThatCannotBeSaved() {
        rules.changed = true;
        rules.valid = false;
        launch.changed = true;
        leave(Choice.SAVE, "next");
        assertEquals(List.of("next stays"), events);
        assertTrue(rules.changed);
        assertEquals(0, launch.saves);
    }

    @Test
    void staysIfOnlyTheSecondFormCannotBeSaved() {
        rules.changed = true;
        launch.changed = true;
        launch.valid = false;
        leave(Choice.SAVE, "next");
        assertEquals(List.of("next stays"), events);
        assertFalse(rules.changed);
        assertTrue(launch.changed);
    }

    @Test
    void keepsChangesWhenStayingOrDiscarding() {
        rules.changed = true;
        leave(Choice.STAY, "first");
        leave(Choice.DISCARD, "second");
        assertEquals(List.of("first stays", "second"), events);
        assertEquals(0, rules.saves);
        // The step can still be canceled, so the form discards them when it is loaded again.
        assertTrue(rules.changed);
    }

    @Test
    void waitsForSlowSaveBeforeNextFormAndStep() {
        rules.changed = true;
        rules.slow = true;
        launch.changed = true;
        leave(Choice.SAVE, "next");
        assertTrue(changes.isWaiting());
        assertFalse(changes.canLeaveNow());
        assertEquals(List.of(), events);
        assertEquals(0, launch.saves);

        rules.finish(true);
        assertEquals(List.of("next"), events);
        assertEquals(1, launch.saves);
        assertFalse(changes.isWaiting());
        assertEquals(1, questions.size());
    }

    @Test
    void staysWhenSlowSaveFails() {
        rules.changed = true;
        rules.slow = true;
        leave(Choice.SAVE, "first");
        rules.finish(false);
        assertEquals(List.of("first stays"), events);
        assertFalse(changes.isWaiting());

        leave(Choice.SAVE, "second");
        rules.finish(true);
        assertEquals(List.of("first stays", "second"), events);
    }

    @Test
    void refusesOtherStepsWhileOneWaits() {
        rules.changed = true;
        rules.slow = true;
        leave(Choice.SAVE, "first");
        leave(Choice.SAVE, "second");
        changes.afterSaving(() -> events.add("third"), () -> events.add("third stays"));
        assertEquals(List.of("second stays", "refused", "third stays", "refused"), events);
        assertEquals(1, questions.size());
        assertEquals(1, rules.saves);

        events.clear();
        rules.finish(true);
        assertEquals(List.of("first"), events);
    }

    @Test
    void asksAgainAboutChangesMadeDuringSave() {
        rules.changed = true;
        rules.slow = true;
        leave(Choice.SAVE, "next");
        rules.changed = true;
        launch.changed = true;
        answer = Choice.STAY;
        rules.finish(true);
        assertEquals(List.of(List.of("rules"), List.of("rules", "launch")), questions);
        assertEquals(List.of("next stays"), events);
        assertEquals(0, launch.saves);
    }

    /**
     * The user has saved with the button, and then wants to leave.
     */
    @Test
    void waitsForSaveThatIsAlreadyRunning() {
        rules.changed = true;
        rules.slow = true;
        rules.save(saved -> events.add("saved"));
        assertFalse(changes.canLeaveNow());
        leave(Choice.STAY, "next");
        assertEquals(List.of(), events);
        rules.finish(true);
        assertEquals(List.of("saved", "next"), events);
        assertEquals(List.of(), questions);
        assertEquals(1, rules.saves);
    }

    @Test
    void waitingForSaveIgnoresOtherChanges() {
        launch.changed = true;
        changes.afterSaving(() -> events.add("next"), () -> events.add("stays"));
        assertEquals(List.of("next"), events);
        assertEquals(List.of(), questions);
        assertEquals(0, launch.saves);
    }

    @Test
    void forgetsAbandonedStep() {
        rules.changed = true;
        rules.slow = true;
        leave(Choice.SAVE, "first");
        changes.abandon();
        assertFalse(changes.isWaiting());
        rules.finish(true);
        assertEquals(List.of(), events);
        leave(Choice.STAY, "second");
        assertEquals(List.of("second"), events);
    }

    private void leave(Choice choice, String step) {
        answer = choice;
        changes.leave(() -> events.add(step), () -> events.add(step + " stays"));
    }

    private static final class FakeForm {

        private boolean changed;
        private boolean valid = true;
        /**
         * Whether saving only ends with {@link #finish}.
         */
        private boolean slow;
        private int saves;
        private final List<Consumer<Boolean>> waiting = new ArrayList<>();

        private UnsavedChanges.Form form(String name) {
            return new UnsavedChanges.Form(name, () -> changed, () -> !waiting.isEmpty(), this::save);
        }

        private void save(Consumer<Boolean> onEnd) {
            if (waiting.isEmpty()) {
                saves++;
                changed = !valid;
            }
            if (slow) {
                waiting.add(onEnd);
            } else {
                onEnd.accept(valid);
            }
        }

        private void finish(boolean saved) {
            List<Consumer<Boolean>> ended = List.copyOf(waiting);
            waiting.clear();
            changed |= !saved;
            ended.forEach(action -> action.accept(saved));
        }
    }
}
