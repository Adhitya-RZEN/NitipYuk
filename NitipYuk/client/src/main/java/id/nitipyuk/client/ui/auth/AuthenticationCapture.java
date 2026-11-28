package id.nitipyuk.client.ui.auth;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.transform.Scale;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;

/** Optional local evidence capture for the real JavaFX scene using synthetic data. */
final class AuthenticationCapture implements AutoCloseable {
    private final Stage stage;
    private final AuthenticationController controller;
    private final Path directory;
    private final PauseTransition settle = new PauseTransition(Duration.millis(140));
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4), task -> {
                Thread thread = new Thread(task, "nitipyuk-capture-writer");
                thread.setDaemon(true);
                return thread;
            });
    private int index;

    AuthenticationCapture(Stage stage, AuthenticationController controller, Path directory) {
        this.stage = stage;
        this.controller = controller;
        this.directory = directory;
        settle.setOnFinished(event -> snapshot());
        stage.getScene().addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.F12 && event.isShortcutDown() && event.isShiftDown()) {
                event.consume();
                Platform.runLater(this::snapshot);
            }
        });
    }

    void screenChanged() {
        settle.playFromStart();
    }

    private void snapshot() {
        if (!stage.isShowing() || writer.getQueue().remainingCapacity() == 0 || controller.passwordEntered()) {
            return;
        }
        Scene scene = stage.getScene();
        Parent view = scene.getRoot();
        view.applyCss();
        view.layout();
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setTransform(new Scale(stage.getOutputScaleX(), stage.getOutputScaleY()));
        WritableImage raw = view.snapshot(parameters, null);
        int width = (int) raw.getWidth();
        int height = (int) raw.getHeight();
        BufferedImage pixels = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] buffer = ((DataBufferInt) pixels.getRaster().getDataBuffer()).getData();
        raw.getPixelReader().getPixels(0, 0, width, height, PixelFormat.getIntArgbInstance(), buffer, 0, width);
        String file = String.format(Locale.ROOT, "%02d-%s.png", ++index, controller.captureState());
        String focus = scene.getFocusOwner() == null ? "none" : scene.getFocusOwner().getId();
        try {
            writer.execute(() -> write(pixels, file, focus, width, height));
        } catch (RejectedExecutionException ignored) {
            // Window shutdown may retire the evidence writer.
        }
    }

    private void write(BufferedImage pixels, String file, String focus, int width, int height) {
        try {
            Files.createDirectories(directory);
            if (!ImageIO.write(pixels, "png", directory.resolve(file).toFile())) {
                throw new IOException("PNG encoding unavailable");
            }
            System.out.printf(Locale.ROOT, "Auth capture %s: %dx%d, focus=%s%n", file, width, height, focus);
        } catch (IOException ignored) {
            System.err.println("Authentication evidence capture could not be written.");
        }
    }

    @Override
    public void close() {
        settle.stop();
        writer.shutdown();
    }
}
