package io.github.justedlev.spawnkeeper.server;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;

/**
 * Holds the launches of a server at the moment when its process would be created.
 */
public final class BlockedLaunch implements AutoCloseable {

    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);

    private volatile boolean failing;

    public BlockedLaunch(Server server) {
        server.process().setLauncher(builder -> {
            reached.countDown();
            try {
                released.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            if (failing) {
                throw new IOException("No process for the test");
            }
            return builder.start();
        });
    }

    public void awaitReached() throws InterruptedException {
        reached.await();
    }

    /**
     * Lets this launch and all later ones fail.
     */
    public void fail() {
        failing = true;
        released.countDown();
    }

    /**
     * Lets this launch and all later ones go on.
     */
    @Override
    public void close() {
        released.countDown();
    }
}
