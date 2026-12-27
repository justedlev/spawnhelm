package io.github.justedlev.spawnkeeper.ui;

import io.github.justedlev.spawnkeeper.files.TransferProgress;
import io.github.palexdev.materialfx.controls.MFXProgressBar;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.WindowEvent;

import java.io.InterruptedIOException;

/**
 * Exports or imports a server. The dialog stays open until the work has ended and, if it was canceled, until everything
 * is undone. Otherwise, the user could close the application before that.
 */
abstract class TransferDialog<T> extends Dialog<T> {

    /**
     * The slow part, which runs in the background.
     */
    interface Work<T> {
        T run(TransferProgress progress) throws Exception;
    }

    protected final UiContext context;
    protected final Texts texts;
    private final MFXProgressBar progress = new MFXProgressBar();
    private final Label status = InstallPlanPane.wrapped("", "label");
    private final VBox details = new VBox(12);
    private final Button actionButton;
    private final Button cancelButton;
    /**
     * Null before the first work.
     */
    private Background.Task task;
    private boolean working;
    private boolean possible = true;
    private volatile boolean canceled;

    /**
     * @param action the name of the button that calls {@link #begin}
     */
    TransferDialog(UiContext context, String title, String action) {
        this.context = context;
        texts = context.texts();
        ButtonType actionType = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(texts.get("action.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        setTitle(title);
        setHeaderText(null);
        progress.setId("transferProgress");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setVisible(false);
        status.setId("transferStatus");
        getDialogPane().setContent(new VBox(12, details, progress, status));
        getDialogPane().getButtonTypes().setAll(actionType, cancelType);
        context.dialogs().style(this);
        actionButton = (Button) getDialogPane().lookupButton(actionType);
        actionButton.getStyleClass().add("primary");
        actionButton.addEventFilter(
                ActionEvent.ACTION, event -> {
                    // The dialog stays open until the work has ended.
                    event.consume();
                    begin();
                }
        );
        cancelButton = (Button) getDialogPane().lookupButton(cancelType);
        cancelButton.addEventFilter(ActionEvent.ACTION, this::cancelInsteadOfClosing);
        setOnCloseRequest(this::cancelInsteadOfClosing);
        // The button of the window closes it even if the dialog refuses.
        getDialogPane().getScene().getWindow()
                .addEventFilter(WindowEvent.WINDOW_CLOSE_REQUEST, this::cancelInsteadOfClosing);
        // Only finished work sets a result. Without a converter, canceling would return the button itself.
        setResultConverter(button -> null);
    }

    /**
     * Called when the user presses the button.
     */
    abstract void begin();

    /**
     * Sets what is above the progress. It is disabled during the work.
     */
    void setDetails(Node... nodes) {
        details.getChildren().setAll(nodes);
    }

    void run(Background.Load load, String message, Work<T> work) {
        working = true;
        canceled = false;
        setBusy(true);
        progress.setProgress(0);
        showStatus(message);
        TransferProgress reporter = new Reporter();
        task = context.background().run(
                load, null, () -> {
                    Platform.runLater(() -> showBeginning(message));
                    return work.run(reporter);
                }, result -> {
                    working = false;
                    // Also if it was canceled too late: the work is done and nothing was undone.
                    setResult(result);
                    close();
                }, error -> {
                    working = false;
                    if (canceled) {
                        close();
                    } else {
                        setBusy(false);
                        showStatus(describe(error));
                    }
                }
        );
        if (task.isWaiting()) {
            progress.setVisible(false);
            showStatus(texts.get("work.waiting"));
        }
    }

    private void showBeginning(String message) {
        if (working && !canceled && !progress.isVisible()) {
            progress.setVisible(true);
            showStatus(message);
        }
    }

    /**
     * Returns the message to show for an error, and logs the error.
     */
    String describe(Throwable error) {
        return texts.describe(error);
    }

    /**
     * Called when the user cancels the work, for work that does not notice this by itself soon enough.
     */
    void interrupt() {
    }

    /**
     * Shows the next step, which reports its own progress or none. Can be called in the background.
     */
    void showStep(String message) {
        Platform.runLater(() -> {
            if (working && !canceled) {
                progress.setProgress(MFXProgressBar.INDETERMINATE_PROGRESS);
                showStatus(message);
            }
        });
    }

    /**
     * Whether the user has entered enough to begin.
     */
    void setPossible(boolean possible) {
        this.possible = possible;
        actionButton.setDisable(working || !possible);
    }

    void showStatus(String message) {
        status.setText(message);
        resize();
    }

    /**
     * Makes room for texts of another length.
     */
    void resize() {
        if (isShowing()) {
            getDialogPane().getScene().getWindow().sizeToScene();
        }
    }

    private void cancelInsteadOfClosing(Event event) {
        if (!working) {
            return;
        }
        if (task.cancelWaiting()) {
            // Nothing has begun, so the dialog can close at once.
            working = false;
            return;
        }
        event.consume();
        canceled = true;
        interrupt();
        cancelButton.setDisable(true);
        showStatus(texts.get("transfer.canceling"));
    }

    private void setBusy(boolean busy) {
        progress.setVisible(busy);
        details.setDisable(busy);
        actionButton.setDisable(busy || !possible);
    }

    /**
     * Called in the background, for every small part of the work.
     */
    private final class Reporter implements TransferProgress {

        private int shownPercent;

        @Override
        public void accept(double share) throws InterruptedIOException {
            if (canceled) {
                throw new InterruptedIOException("Canceled by the user");
            }
            int percent = (int) (share * 100);
            if (percent != shownPercent) {
                shownPercent = percent;
                Platform.runLater(() -> progress.setProgress(share));
            }
        }
    }
}
