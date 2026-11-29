package com.fileshare.gui;

import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.shape.Circle;

import java.util.List;
import java.util.Map;

/** The window frame: sidebar navigation, page switching and the status indicator. */
public final class MainController {

    private final AppContext ctx;

    @FXML private ToggleGroup navGroup;
    @FXML private ToggleButton nearbyButton;
    @FXML private ToggleButton transfersButton;
    @FXML private ToggleButton historyButton;
    @FXML private ToggleButton settingsButton;
    @FXML private Node nearby;     // the four pages (roots of the included FXML files)
    @FXML private Node transfers;
    @FXML private Node history;
    @FXML private Node settings;
    @FXML private Label statusLabel;
    @FXML private Circle statusDot;

    public MainController(AppContext ctx) {
        this.ctx = ctx;
    }

    @FXML
    private void initialize() {
        List<Node> pages = List.of(nearby, transfers, history, settings);
        Map<Toggle, Node> pageOf = Map.of(nearbyButton, nearby, transfersButton, transfers,
                historyButton, history, settingsButton, settings);

        navGroup.selectedToggleProperty().addListener((obs, old, now) -> {
            if (now == null) {
                old.setSelected(true); // one page must always be selected
                return;
            }
            Node page = pageOf.get(now);
            for (Node p : pages) {
                p.setVisible(p == page);
                p.setManaged(p == page);
            }
        });
        navGroup.selectToggle(nearbyButton);
        for (Node p : pages) { // start on Nearby
            p.setVisible(p == nearby);
            p.setManaged(p == nearby);
        }

        statusLabel.textProperty().bind(ctx.statusText());
        ctx.statusLevel().addListener((obs, old, level) -> showLevel(level));
        showLevel(ctx.statusLevel().get());
    }

    private void showLevel(AppContext.StatusLevel level) {
        String style = switch (level) {
            case OK -> "dot-ok";
            case WARNING -> "dot-warn";
            case ERROR -> "dot-error";
        };
        statusDot.getStyleClass().setAll("dot", style);
    }
}