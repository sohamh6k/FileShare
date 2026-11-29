package com.fileshare.gui;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.ListChangeListener;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Nearby page: radar, device cards, drop zone, manual connection and sending. */
public final class NearbyController {

    private final AppContext ctx;
    private RadarView radar;

    @FXML private VBox root;
    @FXML private CheckBox visibleCheck;
    @FXML private StackPane radarHolder;
    @FXML private FlowPane cardsPane;
    @FXML private Label emptyLabel;
    @FXML private VBox dropZone;

    public NearbyController(AppContext ctx) {
        this.ctx = ctx;
    }

    @FXML
    private void initialize() {
        radar = new RadarView(item -> ctx.selectedDevice().set(item));
        radarHolder.getChildren().add(radar);
        radar.play();
        root.visibleProperty().addListener((obs, was, visible) -> { // no animation while the page is hidden
            if (visible) {
                radar.play();
            } else {
                radar.pause();
            }
        });

        visibleCheck.selectedProperty().bindBidirectional(ctx.settings().discoverableProperty());
        emptyLabel.visibleProperty().bind(Bindings.isEmpty(ctx.devices()));

        ctx.devices().forEach(radar::add);
        ctx.devices().addListener((ListChangeListener<DeviceItem>) change -> {
            while (change.next()) {
                change.getRemoved().forEach(radar::remove);
                change.getAddedSubList().forEach(radar::add);
            }
            rebuildCards();
        });
        ctx.selectedDevice().addListener((obs, old, now) -> {
            radar.setSelected(now);
            refreshCardSelection();
        });

        installDropTarget(dropZone, () -> true, this::chooseRecipientAndSend);
        rebuildCards();
    }

    // ---------- device cards ----------

    private void rebuildCards() {
        cardsPane.getChildren().setAll(ctx.devices().stream().map(this::createCard).toList());
        refreshCardSelection();
    }

    private void refreshCardSelection() {
        for (Node card : cardsPane.getChildren()) {
            card.getStyleClass().remove("selected");
            if (card.getUserData().equals(ctx.selectedDevice().get())) {
                card.getStyleClass().add("selected");
            }
        }
    }

    private VBox createCard(DeviceItem item) {
        Label name = new Label(item.name());
        name.getStyleClass().add("card-title");
        Label address = new Label(item.address() + ":" + item.port());
        Label status = new Label(item.statusText());
        status.getStyleClass().add("muted");
        status.setWrapText(true);

        Button files = new Button("Files…");
        files.setOnAction(e -> chooseAndSend(item, false));
        Button folder = new Button("Folder…");
        folder.setOnAction(e -> chooseAndSend(item, true));
        HBox buttons = new HBox(8, files, folder);
        files.setDisable(!item.canSend());
        folder.setDisable(!item.canSend());
        if (item.isManual()) {
            Button remove = new Button("Remove");
            remove.setOnAction(e -> {
                ctx.devices().remove(item);
                if (item.equals(ctx.selectedDevice().get())) {
                    ctx.selectedDevice().set(null);
                }
            });
            buttons.getChildren().add(remove);
        }

        VBox card = new VBox(6, name, address, status, buttons);
        card.getStyleClass().add("card");
        card.setPrefWidth(250);
        card.setUserData(item);
        card.setOnMouseClicked(e -> ctx.selectedDevice().set(item));
        installDropTarget(card, item::canSend, paths -> confirmAndSend(paths, item));
        return card;
    }

    // ---------- choosing what to send ----------

    @FXML
    private void onChooseFiles() {
        List<Path> paths = chooseFiles();
        if (!paths.isEmpty()) {
            chooseRecipientAndSend(paths);
        }
    }

    @FXML
    private void onChooseFolder() {
        List<Path> paths = chooseFolder();
        if (!paths.isEmpty()) {
            chooseRecipientAndSend(paths);
        }
    }

    private void chooseAndSend(DeviceItem device, boolean folder) {
        List<Path> paths = folder ? chooseFolder() : chooseFiles();
        if (!paths.isEmpty()) {
            confirmAndSend(paths, device);
        }
    }

    private List<Path> chooseFiles() {
        List<File> files = new FileChooser().showOpenMultipleDialog(ctx.stage());
        return files == null ? List.of() : files.stream().map(File::toPath).toList();
    }

    private List<Path> chooseFolder() {
        File folder = new DirectoryChooser().showDialog(ctx.stage());
        return folder == null ? List.of() : List.of(folder.toPath());
    }

    /** The recipient is the selected device, or is chosen afterwards in a small dialog. */
    private void chooseRecipientAndSend(List<Path> paths) {
        DeviceItem selected = ctx.selectedDevice().get();
        if (selected != null && selected.canSend()) {
            confirmAndSend(paths, selected);
            return;
        }
        List<DeviceItem> candidates = ctx.devices().stream().filter(DeviceItem::canSend).toList();
        if (candidates.isEmpty()) {
            Alert info = new Alert(Alert.AlertType.INFORMATION,
                    "Files can only be sent to FileShare on this computer for now. Use \"Connect manually…\" "
                            + "with 127.0.0.1 (for example your own port to test), or start a second copy.");
            info.setHeaderText("No recipient available");
            ctx.showModal(info);
            return;
        }
        ChoiceDialog<DeviceItem> chooser = new ChoiceDialog<>(candidates.get(0), candidates);
        chooser.setTitle("Choose recipient");
        chooser.setHeaderText("Who should receive " + describe(paths) + "?");
        ctx.showModal(chooser).ifPresent(device -> confirmAndSend(paths, device));
    }

    private void confirmAndSend(List<Path> paths, DeviceItem device) {
        ButtonType send = new ButtonType("Send", ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, null, send, ButtonType.CANCEL);
        alert.setTitle("Send to " + device.name());
        alert.setHeaderText("Send " + describe(paths) + " to " + device.name() + "?");
        alert.setContentText("The receiver must accept each file; a folder needs a single acceptance.\n"
                + "This device is not verified.");
        if (ctx.showModal(alert).filter(button -> button == send).isPresent()) {
            ctx.transfers().send(paths, device);
        }
    }

    private static String describe(List<Path> paths) {
        if (paths.size() == 1) {
            Path only = paths.get(0);
            String kind = Files.isDirectory(only, LinkOption.NOFOLLOW_LINKS) ? "folder" : "file";
            return kind + " \"" + only.getFileName() + "\"";
        }
        return paths.size() + " items";
    }

    // ---------- manual connection (localhost only) ----------

    @FXML
    private void onConnectManually() {
        TextField host = new TextField("127.0.0.1");
        TextField port = new TextField(String.valueOf(ctx.port()));
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.addRow(0, new Label("Address"), host);
        grid.addRow(1, new Label("Port"), port);
        Label hint = new Label("For now only localhost (127.0.0.1) is accepted: transfers stay on this computer.");
        hint.setWrapText(true);
        hint.setMaxWidth(320);
        grid.add(hint, 0, 2, 2, 1);

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Connect manually");
        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (ctx.showModal(dialog).filter(button -> button == ButtonType.OK).isEmpty()) {
            return;
        }

        String address = host.getText().trim();
        if (!LocalHost.isLocalhostText(address)) {
            error("Only localhost or 127.x.x.x can be used for now.");
            return;
        }
        try {
            int number = Integer.parseInt(port.getText().trim());
            if (number < 1 || number > 65535) {
                throw new NumberFormatException();
            }
            ctx.addManualDevice(number);
        } catch (NumberFormatException e) {
            error("The port must be a number between 1 and 65535.");
        }
    }

    private void error(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message);
        alert.setHeaderText("Cannot connect");
        ctx.showModal(alert);
    }

    // ---------- drag and drop ----------

    private static void installDropTarget(Node node, BooleanSupplier enabled, Consumer<List<Path>> onDrop) {
        node.setOnDragOver(event -> {
            if (enabled.getAsBoolean() && event.getDragboard().hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        node.setOnDragEntered(event -> {
            if (enabled.getAsBoolean() && event.getDragboard().hasFiles()
                    && !node.getStyleClass().contains("drag-over")) {
                node.getStyleClass().add("drag-over");
            }
        });
        node.setOnDragExited(event -> node.getStyleClass().remove("drag-over"));
        node.setOnDragDropped(event -> {
            boolean accepted = enabled.getAsBoolean() && event.getDragboard().hasFiles();
            if (accepted) {
                List<Path> paths = event.getDragboard().getFiles().stream().map(File::toPath).toList();
                Platform.runLater(() -> onDrop.accept(paths)); // dialogs must not open inside the drop handler
            }
            event.setDropCompleted(accepted);
            event.consume();
        });
    }
}