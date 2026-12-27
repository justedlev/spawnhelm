package io.github.justedlev.spawnkeeper;

import javafx.application.Platform;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.DialogPane;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.List;

/**
 * The complete application in a process of its own, started like a user does. Its windows only exist in memory.
 *
 * <p>Prints one line when it shows something: {@link #WINDOW} for the main window, or the text of an error. After it
 * receives a line, it closes that window like a user. If the line is {@link #START}, it starts the selected server
 * instead.
 */
final class ObservedCopy {

    static final String WINDOW = "main window";
    static final String START = "start";

    public static void main(String[] args) {
        Thread observer = new Thread(ObservedCopy::observe, "observer");
        observer.setDaemon(true);
        observer.start();
        SpawnkeeperLauncher.main(args);
    }

    private static void observe() {
        try {
            while (!isStarted()) {
                Thread.sleep(50);
            }
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
            while (START.equals(input.readLine())) {
                Platform.runLater(() -> Window.getWindows().forEach(
                        window -> ((ButtonBase) window.getScene().lookup("#startButton")).fire()));
            }
        } catch (InterruptedException | IOException e) {
            throw new IllegalStateException(e);
        }
        Platform.runLater(() -> List.copyOf(Window.getWindows()).forEach(window -> {
            if (window.getScene().getRoot() instanceof DialogPane) {
                window.hide();
            } else {
                Platform.exit();
            }
        }));
    }

    /**
     * Whether JavaFX runs, so that the observer can look for the first window.
     */
    private static boolean isStarted() {
        try {
            Platform.runLater(ObservedCopy::describeWindow);
            return true;
        } catch (IllegalStateException e) {
            // The application has not started JavaFX yet.
            return false;
        }
    }

    private static void describeWindow() {
        Window.getWindows().stream()
                .filter(Window::isShowing)
                .findFirst()
                .ifPresentOrElse(
                        window -> System.out.println(
                                window instanceof Stage && window.getScene().getRoot() instanceof DialogPane pane
                                        ? pane.getContentText()
                                        : WINDOW
                        ),
                        // Runs again after the events that are waiting, such as the start of the application.
                        () -> Platform.runLater(ObservedCopy::describeWindow)
                );
    }
}
