package io.github.justedlev.spawnhelm.ui;

import io.github.justedlev.spawnhelm.UserException;
import io.github.justedlev.spawnhelm.server.Workers;
import javafx.application.Platform;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Runs slow work outside the JavaFX thread and reports the result back on it.
 *
 * <p>Exactly one action follows on work: the one for its result, for its error, or for its cancellation. Once the
 * application ends, none follows anymore, because the window closes. New work then does not begin and is returned as
 * canceled.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class Background {

    private final Workers workers;
    /**
     * Runs the actions that receive the results.
     */
    private final Executor interfaceThread;
    /**
     * Heavy work whose end was not reported yet. Only used on the interface thread.
     */
    private final Set<Task<?>> heavy = new HashSet<>();

    /**
     * @param workers runs the work. Whoever has created it also shuts it down.
     */
    public Background(Workers workers) {
        this(workers, Platform::runLater);
    }

    /**
     * Runs light work, such as reading for the window. Nothing follows if it is canceled.
     */
    public <T> Future<?> run(Callable<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        Task<T> task = new Task<>(
                work,
                null,
                onSuccess,
                onError,
                () -> {
                }
        );
        start(task, workers::run);
        return task;
    }

    /**
     * Runs heavy work, such as a download or a backup. Only a few run at the same time, and more wait for their turn.
     * If too much is waiting, the work fails with a {@link UserException}. Call this on the interface thread.
     *
     * @param onWaiting  receives true if the work has to wait, before this method returns, and false when it begins.
     *                   Not called for work that begins at once.
     * @param onCanceled called when canceled work has really ended, so its files do not change anymore. Work that is
     *                   canceled after its end, but before its result has arrived, counts as canceled too.
     */
    public <T> Task<?> runHeavy(
            Callable<T> work,
            Consumer<Boolean> onWaiting,
            Consumer<T> onSuccess,
            Consumer<Throwable> onError,
            Runnable onCanceled
    ) {
        Task<T> task = new Task<>(work, onWaiting, onSuccess, onError, onCanceled);
        heavy.add(task);
        start(task, workers::runHeavy);
        if (workers.isWaiting(task)) {
            task.waited = true;
            onWaiting.accept(true);
        }
        return task;
    }

    /**
     * Whether any heavy work is running or waiting. Call this on the interface thread.
     */
    boolean hasHeavyWork() {
        return !heavy.isEmpty();
    }

    private void start(Task<?> task, Consumer<FutureTask<?>> runner) {
        try {
            runner.accept(task);
        } catch (RejectedExecutionException e) {
            if (workers.isShutdown()) {
                task.cancel(false);
            } else {
                task.refuse();
            }
        }
    }

    private void report(Runnable action) {
        interfaceThread.execute(() -> {
            if (!workers.isShutdown()) {
                action.run();
            }
        });
    }

    /**
     * Work that was given to {@link Background}.
     */
    public final class Task<T> extends FutureTask<T> {

        /**
         * Null for light work, which almost never has to wait.
         */
        private final Consumer<Boolean> onWaiting;
        private final Consumer<T> onSuccess;
        private final Consumer<Throwable> onError;
        private final Runnable onCanceled;
        /**
         * Only used on the interface thread.
         */
        private boolean waited;
        /**
         * Also true if the cancellation came after the end, unlike {@link #isCancelled}.
         */
        private volatile boolean canceled;

        private Task(
                Callable<T> work,
                Consumer<Boolean> onWaiting,
                Consumer<T> onSuccess,
                Consumer<Throwable> onError,
                Runnable onCanceled
        ) {
            super(() -> {
                try {
                    return work.call();
                } catch (InterruptedException e) {
                    // The threads belong to somebody else, who may have interrupted them on purpose.
                    Thread.currentThread().interrupt();
                    throw e;
                }
            });
            this.onWaiting = onWaiting;
            this.onSuccess = onSuccess;
            this.onError = onError;
            this.onCanceled = onCanceled;
        }

        @Override
        public void run() {
            if (onWaiting != null) {
                report(this::showBeginning);
            }
            super.run();
            report(this::finish);
        }

        /**
         * Work that is waiting never begins. Work that is running continues until it has noticed the interruption.
         */
        @Override
        public boolean cancel(boolean interrupt) {
            canceled = true;
            boolean changed = super.cancel(interrupt);
            if (changed && workers.remove(this)) {
                report(this::finish);
            }
            return changed;
        }

        /**
         * Cancels the work only if it has not begun, for work that must not be interrupted.
         *
         * @return whether it was still waiting
         */
        boolean cancelWaiting() {
            if (!workers.remove(this)) {
                return false;
            }
            cancel(false);
            report(this::finish);
            return true;
        }

        private void showBeginning() {
            if (waited && !canceled) {
                onWaiting.accept(false);
            }
        }

        private void refuse() {
            setException(new UserException("error.background.full"));
            report(this::finish);
        }

        private void finish() {
            heavy.remove(this);
            if (canceled) {
                onCanceled.run();
            } else if (state() == State.SUCCESS) {
                onSuccess.accept(resultNow());
            } else {
                // Also errors such as OutOfMemoryError. The interface would wait for a result forever otherwise.
                onError.accept(exceptionNow());
            }
        }
    }
}
