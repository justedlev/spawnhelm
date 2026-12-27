package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.server.Server;
import javafx.application.Platform;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Runs slow work outside the JavaFX thread and reports the result back on it. Work that loads the computer for a long
 * time has a limit, and waits for its turn without a thread. All other work begins at once.
 *
 * <p>Exactly one action follows on the interface thread: the one for the result, the one for the error, or
 * {@link Task#onCanceled} if the work was canceled before the report. Nothing follows if the application is ending and
 * the work does not begin anymore, because the window closes.
 *
 * <p>Work must never wait for other work that runs here, because both could need the same limit.
 */
public final class Background {

    /**
     * What the work loads, and how much of it runs at the same time.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public enum Load {
        /**
         * Short work and reading for the window. It never waits.
         */
        LIGHT(Integer.MAX_VALUE),
        /**
         * Copies or compresses whole worlds, servers, or mods. A second one lets a small server pass a large one, and
         * more would only make a disk slower. Work that can run without a dialog in front of the window must reserve
         * its server, so that closing the window never forgets what waits here.
         */
        FILES(2),
        /**
         * Downloads and installs servers, mods, and updates. Separate from the files, so that a slow connection does
         * not delay a backup.
         */
        DOWNLOADS(2);

        private final int limit;
    }

    private final ExecutorService workers;
    private final Executor interfaceThread;
    /**
     * How much work has begun and not ended. Guarded by this object, like the waiting work.
     */
    private final Map<Load, Integer> running = new EnumMap<>(Load.class);
    /**
     * The oldest one is the first.
     */
    private final Set<Task> waiting = new LinkedHashSet<>();

    /**
     * @param workers runs the work. It must not have a limit or a queue of its own. Whoever has created it also shuts
     *                it down, and waiting work does not begin after that.
     */
    public Background(ExecutorService workers) {
        this(workers, Platform::runLater);
    }

    /**
     * @param interfaceThread runs the actions that receive the results. Tests use it to do without JavaFX.
     */
    public Background(ExecutorService workers, Executor interfaceThread) {
        this.workers = workers;
        this.interfaceThread = interfaceThread;
    }

    /**
     * Runs work that has no limit.
     */
    public <T> Task run(Callable<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        return run(Load.LIGHT, null, work, onSuccess, onError);
    }

    /**
     * Runs the work as soon as its limit allows it. Once the application is ending, it is returned as canceled.
     *
     * @param server the server for which {@link #waiting(Load, Server)} finds the work, or null
     */
    public <T> Task run(
            Load load, Server server, Callable<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError
    ) {
        // Keeps every Throwable. Without errors such as OutOfMemoryError, the interface would wait forever.
        FutureTask<T> job = new FutureTask<>(work);
        Task task = new Task(
                load, server, job, () -> {
            if (job.state() == FutureTask.State.SUCCESS) {
                onSuccess.accept(job.resultNow());
            } else {
                onError.accept(job.exceptionNow());
            }
        }
        );
        synchronized (this) {
            if (workers.isShutdown()) {
                task.canceled = true;
            } else if (running(load) < load.limit) {
                begin(task);
            } else {
                waiting.add(task);
            }
        }
        return task;
    }

    /**
     * Finds the oldest work for the server that has not begun.
     */
    synchronized Optional<Task> waiting(Load load, Server server) {
        return waiting.stream().filter(task -> task.load == load && task.server == server).findFirst();
    }

    synchronized boolean hasWaiting() {
        return !waiting.isEmpty();
    }

    /**
     * Cancels everything that has not begun.
     */
    void cancelWaiting() {
        List<Task> canceled;
        synchronized (this) {
            canceled = new ArrayList<>(waiting);
        }
        canceled.forEach(Task::cancelWaiting);
    }

    private int running(Load load) {
        return running.getOrDefault(load, 0);
    }

    /**
     * Only called with the lock of this object, like {@link #running(Load)}.
     */
    private void begin(Task task) {
        try {
            workers.execute(task::work);
            running.merge(task.load, 1, Integer::sum);
        } catch (RejectedExecutionException e) {
            task.canceled = true;
        }
    }

    private synchronized void end(Load load) {
        running.merge(load, -1, Integer::sum);
        // After the shutdown, each one is refused, so nothing is left.
        while (running(load) < load.limit) {
            Optional<Task> next = waiting.stream().filter(task -> task.load == load).findFirst();
            if (next.isEmpty()) {
                return;
            }
            // Removed last, so it is not lost if there is no memory for a new thread.
            begin(next.get());
            waiting.remove(next.get());
        }
    }

    private synchronized boolean leaveQueue(Task task) {
        return waiting.remove(task);
    }

    private synchronized boolean isWaiting(Task task) {
        return waiting.contains(task);
    }

    /**
     * Work that was given to {@link #run}. Its methods belong to the interface thread, so nothing changes between a
     * cancellation and the report.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public final class Task {

        private final Load load;
        /**
         * Null if the work is not about a server, or nobody has to find it.
         */
        private final Server server;
        private final FutureTask<?> job;
        private final Runnable outcome;
        /**
         * Also set by the thread that refuses waiting work.
         */
        private volatile boolean canceled;
        private Runnable afterCancel = () -> {
        };

        /**
         * Whether the work has not begun, because its limit is reached.
         */
        boolean isWaiting() {
            return Background.this.isWaiting(this);
        }

        public boolean isCanceled() {
            return canceled;
        }

        /**
         * Sets what happens once the canceled work has ended or will never begin. Until then, it may still be undoing
         * its changes. Set it directly after the work was given to {@link #run}.
         */
        void onCanceled(Runnable action) {
            afterCancel = action;
        }

        /**
         * Prevents the work from beginning, or interrupts its thread. Its result is never reported, also if it ends
         * successfully because it did not notice the interruption in time. The interruption reaches no other work on
         * the same thread.
         */
        void cancel() {
            if (!cancelWaiting()) {
                canceled = true;
                job.cancel(true);
            }
        }

        /**
         * Cancels the work only if it has not begun, for work that must not be interrupted.
         *
         * @return whether it was canceled
         */
        boolean cancelWaiting() {
            if (!leaveQueue(this)) {
                return false;
            }
            canceled = true;
            interfaceThread.execute(this::report);
            return true;
        }

        private void work() {
            // Waits for a cancellation that is just interrupting this thread. The pool clears a status that is left.
            job.run();
            try {
                end(load);
            } finally {
                interfaceThread.execute(this::report);
            }
        }

        private void report() {
            if (canceled) {
                afterCancel.run();
            } else {
                outcome.run();
            }
        }
    }
}
