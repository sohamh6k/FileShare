package com.fileshare.gui;

import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.scene.Parent;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies the stylesheet and the light/dark choice to windows. Dark is the CSS default;
 * light is the ".light" style class. Use from the FX thread only.
 */
public final class ThemeManager {

    private static final String STYLESHEET =
            ThemeManager.class.getResource("fileshare.css").toExternalForm();

    private final AppSettings settings;
    private final List<Parent> styled = new ArrayList<>();

    public ThemeManager(AppSettings settings) {
        this.settings = settings;
        settings.appearanceProperty().addListener((obs, old, now) -> refresh());
        Platform.getPreferences().colorSchemeProperty().addListener((obs, old, now) -> refresh());
    }

    /** Styles this root (a window's root or a DialogPane) and keeps it up to date. */
    public void register(Parent root) {
        if (!root.getStylesheets().contains(STYLESHEET)) {
            root.getStylesheets().add(STYLESHEET);
        }
        styled.add(root);
        refresh();
    }

    public void unregister(Parent root) {
        styled.remove(root);
    }

    private boolean isDark() {
        return switch (settings.getAppearance()) {
            case DARK -> true;
            case LIGHT -> false;
            case SYSTEM -> Platform.getPreferences().getColorScheme() == ColorScheme.DARK;
        };
    }

    private void refresh() {
        boolean dark = isDark();
        for (Parent root : styled) {
            root.getStyleClass().remove("light");
            if (!dark) {
                root.getStyleClass().add("light");
            }
        }
    }
}