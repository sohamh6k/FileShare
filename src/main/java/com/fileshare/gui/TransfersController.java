package com.fileshare.gui;

import com.fileshare.transfer.TransferProgress;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** Transfers page: one card per transfer of this session. */
public final class TransfersController {

    private final AppContext ctx;

    @FXML private ListView<TransferRow> list;

    public TransfersController(AppContext ctx) {
        this.ctx = ctx;
    }

    @FXML
    private void initialize() {
        list.setItems(ctx.transfers().rows());
        list.setCellFactory(view -> new TransferCell(ctx));
        list.setPlaceholder(new Label("No transfers yet"));
        list.setSelectionModel(null);
    }

    @FXML
    private void onClearFinished() {
        ctx.transfers().clearFinished();
    }

    /** Builds its controls once and re-binds them to whichever row it currently shows. */
    private static final class TransferCell extends ListCell<TransferRow> {

        private final AppContext ctx;
        private final Label direction = new Label();
        private final Label title = new Label();
        private final ProgressBar bar = new ProgressBar();
        private final Label detail = new Label();
        private final Button open = new Button("Open folder");
        private final Button cancel = new Button("Cancel");
        private final VBox box;

        TransferCell(AppContext ctx) {
            this.ctx = ctx;
            direction.getStyleClass().add("muted");
            title.getStyleClass().add("card-title");
            detail.getStyleClass().add("muted");
            bar.setMaxWidth(Double.MAX_VALUE);
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox top = new HBox(10, direction, title, spacer, open, cancel);
            box = new VBox(8, top, bar, detail);
            box.getStyleClass().add("card");
        }

        @Override
        protected void updateItem(TransferRow row, boolean empty) {
            super.updateItem(row, empty);
            bar.progressProperty().unbind();
            detail.textProperty().unbind();
            cancel.visibleProperty().unbind();
            cancel.managedProperty().unbind();
            open.visibleProperty().unbind();
            open.managedProperty().unbind();

            if (empty || row == null) {
                setGraphic(null);
                return;
            }
            direction.setText(row.getDirection() == TransferProgress.Direction.SEND ? "↑ Sending" : "↓ Receiving");
            title.setText(row.getName());
            bar.progressProperty().bind(row.progressProperty());
            detail.textProperty().bind(row.detailProperty());

            BooleanBinding active = Bindings.createBooleanBinding(() -> !row.isFinished(), row.stateProperty());
            cancel.visibleProperty().bind(active);
            cancel.managedProperty().bind(active);
            BooleanBinding canOpen = Bindings.createBooleanBinding(
                    () -> row.getDirection() == TransferProgress.Direction.RECEIVE
                            && row.getState() == TransferRow.State.COMPLETED,
                    row.stateProperty());
            open.visibleProperty().bind(canOpen);
            open.managedProperty().bind(canOpen);

            cancel.setOnAction(e -> row.requestCancel());
            open.setOnAction(e -> ctx.openFolderOf(row.getSavedPath()));
            setGraphic(box);
        }
    }
}