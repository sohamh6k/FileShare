package com.fileshare.gui;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.Stage;

import java.io.IOException;
import java.util.Map;

/**
 * The JavaFX application. Optional launch arguments (useful for testing two copies on one computer):
 * --port=50506  --name=Bob  --downloads=C:\Temp\Bob
 */
public final class FileShareApp extends Application {

    private AppContext ctx;

    @Override
    public void start(Stage stage) throws IOException {
        Map<String, String> options = getParameters().getNamed();
        ctx = new AppContext(stage, getHostServices(), parsePort(options.get("port")));
        ctx.applyStartupOptions(options.get("name"), options.get("downloads"));

        FXMLLoader loader = new FXMLLoader(getClass().getResource("main.fxml"));
        // Every controller has a constructor taking the AppContext.
        loader.setControllerFactory(type -> {
            try {
                return type.getConstructor(AppContext.class).newInstance(ctx);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot create controller " + type.getName(), e);
            }
        });
        Parent root = loader.load();
        ctx.theme().register(root);

        stage.setTitle("FileShare");
        stage.setScene(new Scene(root, 1000, 700));
        stage.setMinWidth(800);
        stage.setMinHeight(550);
        stage.setOnCloseRequest(event -> {
            if (!confirmQuit()) {
                event.consume();
            }
        });
        stage.show();

        ctx.startServicesAsync(() -> { }); // discovery and receiver start in the background
    }

    @Override
    public void stop() {
        if (ctx != null) {
            ctx.shutdown(); // goodbye to the network, abort transfers, close sockets
        }
    }

    private boolean confirmQuit() {
        if (!ctx.transfers().hasActive()) {
            return true;
        }
        ButtonType quit = new ButtonType("Quit", ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "Transfers are still in progress. Quitting cancels them "
                + "and removes their partial data.", quit, ButtonType.CANCEL);
        alert.setTitle("Quit FileShare?");
        alert.setHeaderText("Quit while transferring?");
        return ctx.showModal(alert).filter(button -> button == quit).isPresent();
    }

    private static int parsePort(String text) {
        if (text == null) {
            return AppContext.DEFAULT_PORT;
        }
        try {
            int port = Integer.parseInt(text);
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid --port value: " + text);
        }
    }
}