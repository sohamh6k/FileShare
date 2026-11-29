package com.fileshare.gui;

import javafx.application.Application;

/** Starts the GUI. Kept separate from FileShareApp so it also runs from the plain classpath. */
public final class GuiLauncher {

    private GuiLauncher() {
    }

    public static void main(String[] args) {
        Application.launch(FileShareApp.class, args);
    }
}