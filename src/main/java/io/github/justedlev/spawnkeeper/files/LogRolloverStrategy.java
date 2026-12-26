package io.github.justedlev.spawnkeeper.files;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.appender.rolling.RollingFileManager;
import org.apache.logging.log4j.core.appender.rolling.RolloverDescription;
import org.apache.logging.log4j.core.appender.rolling.RolloverDescriptionImpl;
import org.apache.logging.log4j.core.appender.rolling.RolloverStrategy;
import org.apache.logging.log4j.core.appender.rolling.action.AbstractAction;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Hands full log files to {@link LogArchives}, as {@code LogRolloverStrategy} in {@code log4j2-spawnkeeper.xml}. The
 * strategies of Log4j also rename or delete files of the user with similar names. After an interrupted compression,
 * they leave a damaged archive and never compress the log again.
 */
@Plugin(name = "LogRolloverStrategy", category = Core.CATEGORY_NAME, printObject = true)
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class LogRolloverStrategy implements RolloverStrategy {

    private final int archives;

    /**
     * Log4j calls this for the element in the configuration.
     */
    @PluginFactory
    public static LogRolloverStrategy create(@PluginAttribute("archives") int archives) {
        return new LogRolloverStrategy(archives);
    }

    @Override
    public RolloverDescription rollover(RollingFileManager manager) {
        Path log = Path.of(manager.getFileName());
        LogArchives files = new LogArchives(log.getParent(), archives);
        return new RolloverDescriptionImpl(
                manager.getFileName(), true,
                // The thread that logs waits for this one. If it fails, Log4j goes on with the same file.
                new AbstractAction() {
                    @Override
                    public boolean execute() throws IOException {
                        files.add(log);
                        return true;
                    }
                },
                // Runs in the background. The next full file waits for it, so only one thread changes the archives.
                new AbstractAction() {
                    @Override
                    public boolean execute() throws IOException {
                        files.tidy();
                        return true;
                    }
                }
        );
    }
}
