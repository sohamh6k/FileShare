package com.fileshare.gui;

import com.fileshare.gui.TransferManager.HistoryEntry;
import com.fileshare.util.Formatters;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.fxml.FXML;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

import java.time.format.DateTimeFormatter;
import java.util.function.Function;

/** History page: a plain table of this session's finished transfers. */
public final class HistoryController {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final AppContext ctx;

    @FXML private TableView<HistoryEntry> table;

    public HistoryController(AppContext ctx) {
        this.ctx = ctx;
    }

    @FXML
    private void initialize() {
        table.getColumns().add(column("Name", entry -> entry.name(), 260));
        table.getColumns().add(column("Direction", entry -> entry.direction(), 90));
        table.getColumns().add(column("Size", entry -> Formatters.bytes(entry.sizeBytes()), 90));
        table.getColumns().add(column("Date / time", entry -> TIME.format(entry.time()), 140));
        table.getColumns().add(column("Status", entry -> entry.status(), 240));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("Nothing yet"));
        table.setItems(ctx.transfers().history());
    }

    @FXML
    private void onClear() {
        ctx.transfers().history().clear(); // only the list: received files are never touched
    }

    private static TableColumn<HistoryEntry, String> column(String title, Function<HistoryEntry, String> text,
                                                            double width) {
        TableColumn<HistoryEntry, String> column = new TableColumn<>(title);
        column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(text.apply(cell.getValue())));
        column.setPrefWidth(width);
        return column;
    }
}