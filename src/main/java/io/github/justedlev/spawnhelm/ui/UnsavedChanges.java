package io.github.justedlev.spawnhelm.ui;

import java.util.Iterator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Decides whether forms with unsaved changes can be left, and does the next step as soon as they can.
 *
 * <p>Saving can end later, so the step can begin after the method has returned. Only one step waits at a time. Others
 * are refused meanwhile, so none of them runs twice or before the first one. All methods belong to the interface
 * thread.
 */
final class UnsavedChanges {

    enum Choice {
        SAVE,
        DISCARD,
        STAY
    }

    /**
     * A form that can have unsaved changes.
     *
     * @param changed whether there are changes to save. Those that are being saved do not count.
     * @param saving  whether changes are being saved
     * @param save    saves the changes, or explains the problem to the user and keeps them. If they are already being
     *                saved, only waits for that. Always reports at the end whether it has succeeded.
     */
    record Form(String name, BooleanSupplier changed, BooleanSupplier saving, Consumer<Consumer<Boolean>> save) {
    }

    private final Function<List<String>, Choice> question;
    private final Runnable refusal;
    private final List<Form> forms;
    /**
     * Identifies the step that waits for saving, or null.
     */
    private Object waiting;

    /**
     * @param question asks the user, and receives the names of the changed forms
     * @param refusal  tells the user that another step still waits for saving
     */
    UnsavedChanges(Function<List<String>, Choice> question, Runnable refusal, Form... forms) {
        this.question = question;
        this.refusal = refusal;
        this.forms = List.of(forms);
    }

    /**
     * Whether a step would begin at once and without a question.
     */
    boolean canLeaveNow() {
        return waiting == null && forms.stream()
                .noneMatch(form -> form.saving().getAsBoolean() || form.changed().getAsBoolean());
    }

    boolean isWaiting() {
        return waiting != null;
    }

    /**
     * Forgets the step that waits for saving. The saving itself continues.
     */
    void abandon() {
        waiting = null;
    }

    void leave(Runnable next) {
        leave(
                next,
                () -> {
                }
        );
    }

    /**
     * Asks what to do if there are changes, and does the next step if the forms can be left. Discarded changes stay in
     * the forms until these are loaded again, so nothing is lost if the user then cancels the step.
     *
     * @param stay called instead if the user stays, if saving has failed, or if another step still waits
     */
    void leave(Runnable next, Runnable stay) {
        afterSaving(() -> decide(next, stay), stay);
    }

    /**
     * Does the next step as soon as nothing is being saved. Changes that the user has not saved do not matter.
     *
     * @param stay called instead if saving has failed, or if another step still waits
     */
    void afterSaving(Runnable next, Runnable stay) {
        save(forms.stream().filter(form -> form.saving().getAsBoolean()).toList(), next, stay);
    }

    private void decide(Runnable next, Runnable stay) {
        List<Form> changed = forms.stream().filter(form -> form.changed().getAsBoolean()).toList();
        if (changed.isEmpty()) {
            next.run();
            return;
        }
        switch (question.apply(changed.stream().map(Form::name).toList())) {
            // Leaves again, because the user can change something else during the saving.
            case SAVE -> save(changed, () -> leave(next, stay), stay);
            // Nothing to save, but another step can wait since the question was opened.
            case DISCARD -> save(List.of(), next, stay);
            case STAY -> stay.run();
        }
    }

    private void save(List<Form> remaining, Runnable next, Runnable stay) {
        if (waiting != null) {
            stay.run();
            refusal.run();
            return;
        }
        Object step = new Object();
        waiting = step;
        save(step, remaining.iterator(), next, stay);
    }

    /**
     * Stops at the first form that could not be saved, so the user sees its problem.
     */
    private void save(Object step, Iterator<Form> remaining, Runnable next, Runnable stay) {
        if (remaining.hasNext()) {
            remaining.next().save().accept(saved -> {
                if (waiting != step) {
                    return;
                }
                if (saved) {
                    save(step, remaining, next, stay);
                } else {
                    waiting = null;
                    stay.run();
                }
            });
        } else {
            waiting = null;
            next.run();
        }
    }
}
