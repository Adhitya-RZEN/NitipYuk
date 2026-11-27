package id.nitipyuk.client;

import java.io.IOException;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

public final class SmokeApplication extends Application {
    @Override
    public void start(Stage stage) throws IOException {
        Parent view = FXMLLoader.load(SmokeApplication.class.getResource("smoke.fxml"));
        stage.setTitle("NitipYuk - Uji Fondasi");
        stage.setScene(new Scene(view, 440, 180));
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
