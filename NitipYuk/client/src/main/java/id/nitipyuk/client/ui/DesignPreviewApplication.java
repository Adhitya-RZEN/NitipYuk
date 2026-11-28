package id.nitipyuk.client.ui;

import id.nitipyuk.client.ui.brand.BrandFonts;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.geometry.Rectangle2D;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.VBox;
import javafx.scene.layout.HBox;
import javafx.scene.layout.FlowPane;
import javafx.scene.transform.Scale;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;

/** A standalone, preview-only entry point with synthetic sample data. */
public final class DesignPreviewApplication extends Application {
    @Override
    public void start(Stage stage) throws IOException {
        BrandFonts.load();
        Parent view = FXMLLoader.load(DesignPreviewApplication.class.getResource("design-preview.fxml"));
        Rectangle2D available = Screen.getPrimary().getVisualBounds();
        double width = Math.min(1280, available.getWidth());
        double height = Math.min(800, available.getHeight());
        Scene scene = new Scene(view, width, height);
        stage.setTitle("NitipYuk — Pratinjau desain");
        stage.setScene(scene);
        stage.setMinWidth(Math.min(820, available.getWidth()));
        stage.setMinHeight(Math.min(600, available.getHeight()));
        stage.setWidth(width);
        stage.setHeight(height);
        stage.centerOnScreen();
        stage.show();

        String captureDirectory = System.getProperty("nitipyuk.preview.captureDir");
        if (captureDirectory != null && !captureDirectory.isBlank()) {
            capturePreview(stage, scene, view, new File(captureDirectory));
        }
    }

    private static void capturePreview(Stage stage, Scene scene, Parent view, File directory) {
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) {
                throw new IOException("Unable to create preview capture directory: " + directory);
            }
            double outputScaleX = stage.getOutputScaleX();
            double outputScaleY = stage.getOutputScaleY();
            Rectangle2D visibleBounds = Screen.getPrimary().getVisualBounds();
            System.out.printf("Preview runtime: available=%.0f x %.0f logical, stage=(%.0f, %.0f) %.0f x %.0f, "
                            + "scene=%.0f x %.0f, outputScale=%.2f x %.2f, withinAvailable=%s%n",
                    visibleBounds.getWidth(), visibleBounds.getHeight(), stage.getX(), stage.getY(),
                    stage.getWidth(), stage.getHeight(), scene.getWidth(), scene.getHeight(),
                    outputScaleX, outputScaleY, isWithin(stage, visibleBounds));

            VBox navigation = (VBox) scene.lookup("#navigation");
            Button explore = navigation.getChildren().stream()
                    .filter(Button.class::isInstance)
                    .map(Button.class::cast)
                    .filter(button -> "Jelajahi".equals(button.getAccessibleText()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Explore navigation button was not created"));
            Button home = navigation.getChildren().stream()
                    .filter(Button.class::isInstance)
                    .map(Button.class::cast)
                    .filter(button -> "Beranda".equals(button.getAccessibleText()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Home navigation button was not created"));
            Button create = (Button) scene.lookup("#createButton");
            int wideWidth = (int) Math.min(1280, visibleBounds.getWidth());
            int wideHeight = (int) Math.min(800, visibleBounds.getHeight());
            int compactWithSearchWidth = (int) Math.min(1024, visibleBounds.getWidth());
            int compactWidth = (int) Math.min(960, visibleBounds.getWidth());
            int compactHeight = (int) Math.min(700, visibleBounds.getHeight());
            List<PreviewCapture> captures = List.of(
                    new PreviewCapture(wideWidth, wideHeight,
                            captureName(wideWidth, wideHeight, "dashboard"), () -> { }),
                    new PreviewCapture(wideWidth, wideHeight,
                            captureName(wideWidth, wideHeight, "explore"), explore::fire),
                    new PreviewCapture(wideWidth, wideHeight,
                            captureName(wideWidth, wideHeight, "focus"), () -> {
                        create.requestFocus();
                        if (scene.getFocusOwner() != create) {
                            throw new IllegalStateException("Primary action did not receive JavaFX focus");
                        }
                    }),
                    new PreviewCapture(compactWithSearchWidth, compactHeight,
                            captureName(compactWithSearchWidth, compactHeight, "compact-search"), explore::fire),
                    new PreviewCapture(compactWidth, compactHeight,
                            captureName(compactWidth, compactHeight, "compact-explore"), () -> { }),
                    new PreviewCapture(compactWidth, compactHeight,
                            captureName(compactWidth, compactHeight, "compact-dashboard"), home::fire));
            captureNext(stage, scene, view, directory, captures, 0);
        } catch (Exception exception) {
            exception.printStackTrace(System.err);
            stage.close();
            Platform.exit();
        }
    }

    private static void captureNext(Stage stage, Scene scene, Parent view, File directory,
            List<PreviewCapture> captures, int index) {
        if (index == captures.size()) {
            System.out.printf("Captured %d JavaFX runtime screenshots at %s%n",
                    captures.size(), directory.getAbsolutePath());
            stage.close();
            Platform.exit();
            return;
        }

        PreviewCapture capture = captures.get(index);
        capture.prepare().run();
        stage.setWidth(capture.width());
        stage.setHeight(capture.height());
        PauseTransition settle = new PauseTransition(Duration.millis(250));
        settle.setOnFinished(event -> {
            try {
                view.applyCss();
                view.layout();
                logResponsiveLayout(scene, capture.filename());
                SnapshotParameters parameters = new SnapshotParameters();
                parameters.setTransform(new Scale(stage.getOutputScaleX(), stage.getOutputScaleY()));
                WritableImage image = view.snapshot(parameters, null);
                File output = new File(directory, capture.filename());
                if (!ImageIO.write(toBufferedImage(image), "png", output)) {
                    throw new IOException("No PNG writer is available for JavaFX preview capture");
                }
                System.out.printf("Screenshot %s: stage=(%.0f, %.0f) %.0f x %.0f, scene=%.0f x %.0f, "
                                + "image=%d x %d, focus=%s, withinAvailable=%s%n",
                        capture.filename(), stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(),
                        scene.getWidth(), scene.getHeight(), (int) image.getWidth(), (int) image.getHeight(),
                        scene.getFocusOwner() == null
                                ? "none" : scene.getFocusOwner().getClass().getSimpleName(),
                        isWithin(stage, Screen.getPrimary().getVisualBounds()));
                captureNext(stage, scene, view, directory, captures, index + 1);
            } catch (Exception exception) {
                exception.printStackTrace(System.err);
                stage.close();
                Platform.exit();
            }
        });
        settle.play();
    }

    private static String captureName(int width, int height, String view) {
        return "preview-" + width + "x" + height + "-" + view + ".png";
    }

    private static boolean isWithin(Stage stage, Rectangle2D available) {
        return stage.getX() >= available.getMinX() && stage.getY() >= available.getMinY()
                && stage.getX() + stage.getWidth() <= available.getMaxX()
                && stage.getY() + stage.getHeight() <= available.getMaxY();
    }

    private static void logResponsiveLayout(Scene scene, String captureName) {
        Node content = scene.lookup("#pageContent");
        Node search = scene.lookup("#searchField");
        Node metrics = scene.lookup("#metric-grid");
        if (metrics instanceof HBox row) {
            String widths = row.getChildren().stream()
                    .map(child -> String.format("%.0f", child.getBoundsInParent().getWidth()))
                    .collect(Collectors.joining(","));
            System.out.printf("Layout %s: pageWidth=%.0f metricsWidth=%.0f metricCardWidths=[%s] searchVisible=%s%n",
                    captureName, content.getBoundsInLocal().getWidth(), row.getWidth(), widths,
                    search.isVisible());
        }
        Node offers = scene.lookup("#offer-grid");
        if (offers == null) {
            offers = scene.lookup("#home-offer-grid");
        }
        if (offers instanceof FlowPane grid && !grid.getChildren().isEmpty()) {
            double firstY = grid.getChildren().getFirst().getLayoutY();
            long firstRowCount = grid.getChildren().stream()
                    .filter(child -> Math.abs(child.getLayoutY() - firstY) < 1)
                    .count();
            String placements = grid.getChildren().stream()
                    .map(child -> String.format("%.0f@%.0f", child.getBoundsInParent().getWidth(),
                            child.getLayoutY()))
                    .collect(Collectors.joining(","));
            System.out.printf("Layout %s: offerGridWidth=%.0f height=%.0f firstRowColumns=%d cards=[%s]%n",
                    captureName, grid.getWidth(), grid.getHeight(), firstRowCount, placements);
        }
    }

    private record PreviewCapture(double width, double height, String filename, Runnable prepare) { }

    private static BufferedImage toBufferedImage(WritableImage image) {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        PixelReader pixels = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                output.setRGB(x, y, pixels.getArgb(x, y));
            }
        }
        return output;
    }

    public static void main(String[] args) {
        launch(args);
    }
}
