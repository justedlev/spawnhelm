package io.github.justedlev.spawnhelm.ui;

import javafx.application.Platform;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Runs slow work outside the JavaFX thread and reports the result back on it.
 */
public final class Background {

    private final ExecutorService workers;
    private final Executor interfaceThread;

    /**
     * @param workers runs the work. Whoever has created it also shuts it down.
     */
    public Background(ExecutorService workers) {
        this(workers, Platform::runLater);
    }

    /**
     * @param interfaceThread runs the actions that receive the results
     */
    Background(ExecutorService workers, Executor interfaceThread) {
        this.workers = workers;
        this.interfaceThread = interfaceThread;
    }

    /**
     * Once the application ends, new work does not begin and is returned as canceled. Nothing is reported anymore, also
     * not for earlier work, because the window closes.
     */
    public <T> Future<?> run(Callable<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        try {
            return workers.submit(() -> {
                try {
                    T result = work.call();
                    report(() -> onSuccess.accept(result));
                } catch (Throwable e) {
                    // Without errors such as OutOfMemoryError, the interface would wait for a result forever.
                    report(() -> onError.accept(e));
                }
            });
        } catch (RejectedExecutionException e) {
            Future<?> refused = new CompletableFuture<>();
            refused.cancel(false);
            return refused;
        }
    }

    private void report(Runnable action) {
        interfaceThread.execute(() -> {
            if (!workers.isShutdown()) {
                action.run();
            }
        });
    }
}
