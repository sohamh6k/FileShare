package com.fileshare.gui;

import com.fileshare.transfer.IncomingTransferRequest;
import com.fileshare.util.Formatters;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.stage.Modality;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

/**
 * Asks the user whether to accept an incoming transfer. The answer completes {@code decision}.
 * The dialog closes itself when the request expires or the receiver cancels the future.
 * Nothing is ever opened automatically.
 */
final class IncomingRequestDialog {

    private IncomingRequestDialog() {
    }

    static void show(AppContext ctx, IncomingTransferRequest request, CompletableFuture<Boolean> decision) {
        if (decision.isDone()) {
            return;
        }
        boolean folder = request.kind() == IncomingTransferRequest.Kind.FOLDER;

        Dialog<Boolean> dialog = new Dialog<>();
        dialog.initOwner(ctx.stage());
        dialog.initModality(Modality.NONE);
        dialog.setTitle("Incoming transfer");
        dialog.setHeaderText(request.senderName() + " wants to send you " + (folder ? "a folder" : "a file"));

        ButtonType acceptType = new ButtonType("Accept", ButtonBar.ButtonData.OK_DONE);
        ButtonType declineType = new ButtonType("Decline", ButtonBar.ButtonData.CANCEL_CLOSE);
        DialogPane pane = dialog.getDialogPane();
        pane.getButtonTypes().addAll(acceptType, declineType);
        ((Button) pane.lookupButton(acceptType)).setDefaultButton(false); // Enter must not accept by accident
        ((Button) pane.lookupButton(declineType)).setDefaultButton(true);

        Label countdown = new Label();
        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(8);
        int row = 0;
        addRow(grid, row++, "Sender", request.senderName() + "  (unverified)");
        addRow(grid, row++, "Address", request.senderAddress().getHostAddress());
        addRow(grid, row++, folder ? "Folder" : "File", request.fileName());
        addRow(grid, row++, "Size", Formatters.bytes(request.fileSize()));
        if (folder) {
            addRow(grid, row++, "Files", String.valueOf(request.fileCount()));
        }
        grid.add(countdown, 1, row);
        pane.setContent(grid);

        Runnable updateCountdown = () -> {
            long millis = Duration.between(
                    Instant.now(), request.expiresAt()).toMillis();

            long seconds = Math.max(0, (millis + 999) / 1000);

            countdown.setText("Expires in " + seconds + " s");
            pane.lookupButton(acceptType).setDisable(millis <= 0);
        };
        Timeline timer = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), e -> updateCountdown.run()));
        timer.setCycleCount(Animation.INDEFINITE);

        ctx.theme().register(pane);
        dialog.setResultConverter(type -> type == acceptType);
        dialog.setOnHidden(e -> {
            timer.stop();
            ctx.theme().unregister(pane);
            decision.complete(Boolean.TRUE.equals(dialog.getResult())); // closing without Accept = decline
        });
        // The receiver cancels the future when the request times out: close the dialog too.
        decision.whenComplete((answer, error) -> Platform.runLater(dialog::close));

        updateCountdown.run();
        timer.play();
        dialog.show();
    }

    private static void addRow(GridPane grid, int row, String name, String value) {
        Label key = new Label(name);
        key.getStyleClass().add("muted");
        Label text = new Label(value);
        text.setWrapText(true);
        text.setMaxWidth(360);
        grid.add(key, 0, row);
        grid.add(text, 1, row);
    }
}