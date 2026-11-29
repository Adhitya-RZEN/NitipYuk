package id.nitipyuk.client.ui.auth;

import id.nitipyuk.client.ui.brand.BrandFonts;
import java.io.IOException;
import java.nio.file.Path;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.stage.Screen;
import javafx.stage.Stage;

/** The production JavaFX entry point for the authentication slice. */
public final class AuthenticationApplication extends Application {
    private AuthenticationController controller;
    private AuthenticationCapture capture;
    private AuthenticationController.DiscoveryLookup discoveryLookup;

    void setDiscoveryLookup(AuthenticationController.DiscoveryLookup discoveryLookup) {
        this.discoveryLookup = discoveryLookup;
    }

    @Override
    public void start(Stage stage) throws IOException {
        BrandFonts.load();
        FXMLLoader loader = new FXMLLoader(AuthenticationApplication.class.getResource("authentication.fxml"));
        if (discoveryLookup != null) {
            loader.setControllerFactory(type -> {
                if (type == AuthenticationController.class) {
                    return new AuthenticationController(discoveryLookup);
                }
                throw new IllegalStateException("Unexpected JavaFX controller: " + type.getName());
            });
        }
        Scene scene = new Scene(loader.load());
        controller = loader.getController();
        controller.setOwnerWindow(stage);
        scene.getStylesheets().add(AuthenticationApplication.class
                .getResource("/id/nitipyuk/client/ui/design-preview.css").toExternalForm());
        scene.getStylesheets().add(AuthenticationApplication.class
                .getResource("authentication.css").toExternalForm());

        Rectangle2D available = Screen.getPrimary().getVisualBounds();
        stage.setScene(scene);
        stage.setTitle("NitipYuk");
        stage.setMinWidth(Math.min(640, available.getWidth()));
        stage.setMinHeight(Math.min(540, available.getHeight()));
        stage.setWidth(Math.min(1280, available.getWidth()));
        stage.setHeight(Math.min(800, available.getHeight()));
        stage.centerOnScreen();
        stage.show();
        controller.requestInitialFocus();
        String captureDirectory = System.getProperty("nitipyuk.auth.captureDir");
        if (captureDirectory != null && !captureDirectory.isBlank()) {
            capture = new AuthenticationCapture(stage, controller, Path.of(captureDirectory));
            controller.onScreenChange(capture::screenChanged);
            capture.screenChanged();
        }
    }

    @Override
    public void stop() {
        if (capture != null) {
            capture.close();
        }
        if (controller != null) {
            controller.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
