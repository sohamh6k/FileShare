package com.fileshare.gui;

import javafx.fxml.FXML;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.stage.DirectoryChooser;

import java.io.File;
import java.nio.file.Path;

/**
 * Settings page. Appearance and discoverability apply immediately; the other values are
 * validated and applied together with "Apply" (which restarts the receiver and discovery).
 */
public final class SettingsController {

    private final AppContext ctx;

    @FXML private TextField nameField;
    @FXML private ComboBox<AppSettings.Appearance> appearanceBox;
    @FXML private TextField downloadField;
    @FXML private CheckBox discoverableCheck;
    @FXML private TextField timeoutField;
    @FXML private TextField maxSizeField;
    @FXML private TextField maxFilesField;
    @FXML private CheckBox autoAcceptCheck;
    @FXML private Label messageLabel;

    public SettingsController(AppContext ctx) {
        this.ctx = ctx;
    }

    @FXML
    private void initialize() {
        AppSettings settings = ctx.settings();
        nameField.setText(settings.deviceName());
        downloadField.setText(settings.downloadDirectory().toString());
        timeoutField.setText(String.valueOf(settings.requestTimeoutSeconds()));
        maxSizeField.setText(String.valueOf(settings.maxTransferMegabytes()));
        maxFilesField.setText(String.valueOf(settings.maxFileCount()));

        appearanceBox.getItems().setAll(AppSettings.Appearance.values());
        appearanceBox.valueProperty().bindBidirectional(settings.appearanceProperty());
        discoverableCheck.selectedProperty().bindBidirectional(settings.discoverableProperty());

        autoAcceptCheck.setSelected(false); // always off, and locked: no device can be verified yet
        autoAcceptCheck.setDisable(true);
    }

    @FXML
    private void onBrowse() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Choose the download location");
        File chosen = chooser.showDialog(ctx.stage());
        if (chosen != null) {
            downloadField.setText(chosen.getAbsolutePath());
        }
    }

    @FXML
    private void onApply() {
        if (ctx.transfers().hasActiveIncoming()) {
            messageLabel.setText("Finish or cancel the incoming transfers first, then apply again.");
            return;
        }
        if (downloadField.getText().isBlank()) {
            messageLabel.setText("Please enter a download location.");
            return;
        }
        try {
            ctx.settings().update(nameField.getText(), Path.of(downloadField.getText().trim()),
                    Integer.parseInt(timeoutField.getText().trim()),
                    Long.parseLong(maxSizeField.getText().trim()),
                    Integer.parseInt(maxFilesField.getText().trim()));
        } catch (NumberFormatException e) {
            messageLabel.setText("Please enter whole numbers for the timeout and the limits.");
            return;
        } catch (IllegalArgumentException e) { // invalid name, limits or path
            messageLabel.setText(e.getMessage());
            return;
        }
        messageLabel.setText("Applying…");
        ctx.startServicesAsync(() -> messageLabel.setText("Settings applied."));
    }
}