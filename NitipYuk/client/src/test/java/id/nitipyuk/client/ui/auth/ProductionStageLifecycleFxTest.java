package id.nitipyuk.client.ui.auth;

import id.nitipyuk.client.discovery.UdpDiscoveryClient;
import id.nitipyuk.shared.discovery.DiscoveryProtocol;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.transform.Scale;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Production FXML/Stage walkthrough against an independently running loopback server and SQLite database. */
@Timeout(180)
class ProductionStageLifecycleFxTest {
    private static final AtomicBoolean TOOLKIT_STARTED = new AtomicBoolean();
    private static final String PRIVATE_ADDRESS = "Lobi Perpustakaan Kampus Utara, meja informasi";
    private static final Map<Stage, AuthenticationApplication> APPLICATIONS = new HashMap<>();

    @Test
    @EnabledIfSystemProperty(named = "nitipyuk.enableJavaFxRuntimeTests", matches = "true")
    void threeIndependentProductionStagesCompleteAndPersistAnOrderLifecycle() throws Exception {
        startToolkit();
        int port = Integer.parseInt(System.getProperty("nitipyuk.productionServer.port", "5054"));
        Path rootCaptureDirectory = Path.of(System.getProperty("nitipyuk.productionScreenshots",
                "target/m3-production-stage-screenshots")).toAbsolutePath().normalize();
        Files.createDirectories(rootCaptureDirectory);
        String suffix = Long.toString(System.currentTimeMillis());
        List<AppSession> sessions = new ArrayList<>();
        try {
            AppSession requester = registerAndLogin(rootCaptureDirectory.resolve("requester"), "m3_req_" + suffix,
                    "Mira Peminta", port, 1450, 930);
            sessions.add(requester);
            AppSession runner = registerAndLogin(rootCaptureDirectory.resolve("runner"), "m3_run_" + suffix,
                    "Ardi Runner", port, 1240, 900);
            sessions.add(runner);
            AppSession observer = registerAndLogin(rootCaptureDirectory.resolve("observer"), "m3_view_" + suffix,
                    "Sari Pengamat", port, 810, 900);
            sessions.add(observer);

            await(() -> visibleText(requester.stage(), "Buat titipan"), Duration.ofSeconds(20), requester.stage());
            captureNamed(requester, "dashboard-wide.png");
            clickText(requester.stage(), "Buat titipan");
            await(() -> nodePresent(requester.stage(), "#title"),
                    Duration.ofSeconds(5), requester.stage());
            populateCreateForm(requester.stage());
            captureNamed(requester, "create-order-wide.png");
            clickText(requester.stage(), "Publikasikan titipan");
            await(() -> visibleText(requester.stage(), "Bekal kuliah di Kantin Utara")
                            && visibleText(requester.stage(), "Tersedia"),
                    Duration.ofSeconds(15), requester.stage());
            captureNamed(requester, "requester-detail-open-wide.png");

            clickText(requester.stage(), "Ubah titipan");
            await(() -> nodePresent(requester.stage(), "#title"),
                    Duration.ofSeconds(5), requester.stage());
            assertTrue(fx(() -> ((TextField) lookup(requester.stage(), "#title")).getText()
                    .equals("Bekal kuliah di Kantin Utara")));
            captureNamed(requester, "edit-order-wide.png");
            String updatedDetails = "Nasi ayam dan air mineral untuk waktu istirahat siang (diperbarui).";
            setTextArea(requester.stage(), "#details", updatedDetails);
            clickText(requester.stage(), "Simpan perubahan");
            await(() -> visibleText(requester.stage(), updatedDetails),
                    Duration.ofSeconds(15), requester.stage());
            assertTrue(visibleText(requester.stage(), "Perubahan titipan tersimpan."),
                    "the requester should receive a successful edit result after the server commit");
            captureNamed(requester, "edit-order-saved-wide.png");

            clickById(observer.stage(), "#exploreNav");
            await(() -> visibleButton(observer.stage(), "Detail") != null,
                    Duration.ofSeconds(10), observer.stage());
            clickText(observer.stage(), "Detail");
            await(() -> visibleText(observer.stage(), "Bekal kuliah di Kantin Utara"),
                    Duration.ofSeconds(10), observer.stage());
            assertTrue(visibleText(observer.stage(), updatedDetails),
                    "a separate production session should read the committed edit from the server");
            assertFalse(visibleText(observer.stage(), PRIVATE_ADDRESS),
                    "a nonparticipant must not see the private delivery address");
            captureNamed(observer, "observer-public-detail-compact.png");

            clickById(runner.stage(), "#exploreNav");
            await(() -> visibleButton(runner.stage(), "Detail") != null,
                    Duration.ofSeconds(10), runner.stage());
            clickText(runner.stage(), "Detail");
            await(() -> visibleButton(runner.stage(), "Ambil titipan") != null,
                    Duration.ofSeconds(10), runner.stage());
            assertFalse(visibleText(runner.stage(), PRIVATE_ADDRESS),
                    "the address must remain hidden until the runner accepts the order");
            captureNamed(runner, "runner-public-detail-wide.png");
            runDialogAction(runner.stage(), "Ambil titipan", "Ambil titipan", null,
                    runner.captureDirectory().resolve("accept-order-dialog.png"));
            await(() -> visibleText(runner.stage(), "Diterima runner")
                            && visibleButton(runner.stage(), "Mulai pembelian") != null
                            && visibleText(runner.stage(), PRIVATE_ADDRESS),
                    Duration.ofSeconds(15), runner.stage());
            captureNamed(runner, "runner-accepted-wide.png");

            clickText(runner.stage(), "Mulai pembelian");
            await(() -> visibleButton(runner.stage(), "Catat pembelian & mulai antar") != null,
                    Duration.ofSeconds(15), runner.stage());
            captureNamed(runner, "runner-purchasing-wide.png");
            runDialogAction(runner.stage(), "Catat pembelian & mulai antar", "OK", "18000",
                    runner.captureDirectory().resolve("record-purchase-dialog.png"));
            await(() -> visibleText(runner.stage(), "Sedang diantar")
                            && visibleText(runner.stage(), "Rp 18.000")
                            && visibleButton(runner.stage(), "Tandai sudah diserahkan") != null,
                    Duration.ofSeconds(15), runner.stage());
            captureNamed(runner, "runner-delivering-wide.png");

            clickText(runner.stage(), "Tandai sudah diserahkan");
            await(() -> visibleText(runner.stage(), "Menunggu konfirmasi")
                            && visibleButton(runner.stage(), "Lihat riwayat") != null,
                    Duration.ofSeconds(15), runner.stage());
            captureNamed(runner, "runner-awaiting-confirmation-wide.png");

            clickById(observer.stage(), "#exploreNav");
            await(() -> visibleText(observer.stage(), "Belum ada titipan tersedia"),
                    Duration.ofSeconds(10), observer.stage());
            assertFalse(visibleText(observer.stage(), PRIVATE_ADDRESS));
            assertTrue(visibleButton(observer.stage(), "Detail") == null,
                    "an accepted order is no longer offered to the independent observer");
            captureNamed(observer, "observer-empty-explore-compact.png");

            clickById(requester.stage(), "#myOrdersNav");
            await(() -> visibleButton(requester.stage(), "Detail") != null,
                    Duration.ofSeconds(10), requester.stage());
            await(() -> fx(() -> {
                Node card = lookup(requester.stage(), ".order-card");
                return card != null && card.getBoundsInParent().getWidth() >= 650
                        && card.getBoundsInParent().getWidth() <= 740;
            }), Duration.ofSeconds(5), requester.stage());
            captureNamed(requester, "my-orders-wide.png");
            clickText(requester.stage(), "Detail");
            await(() -> visibleButton(requester.stage(), "Konfirmasi sudah diterima") != null
                            && visibleText(requester.stage(), "Menunggu konfirmasi"),
                    Duration.ofSeconds(10), requester.stage());
            captureNamed(requester, "requester-awaiting-confirmation-wide.png");
            runDialogAction(requester.stage(), "Konfirmasi sudah diterima", "Ya, sudah diterima", null,
                    requester.captureDirectory().resolve("confirm-received-dialog.png"));
            await(() -> visibleText(requester.stage(), "Selesai") && visibleText(requester.stage(), "Rp 21.000"),
                    Duration.ofSeconds(15), requester.stage());
            captureNamed(requester, "completed-detail-wide.png");
            fx(() -> {
                ScrollPane scroll = (ScrollPane) lookup(requester.stage(), ".content-scroll");
                scroll.setVvalue(1.0);
                return null;
            });
            assertTrue(nodePresent(requester.stage(), ".market-timeline-horizontal"),
                    "the wide production Stage should use a connected horizontal timeline");
            captureNamed(requester, "completed-progress-wide.png");
            fx(() -> {
                ((ScrollPane) lookup(requester.stage(), ".content-scroll")).setVvalue(0.0);
                return null;
            });

            clickText(requester.stage(), "Lihat riwayat");
            await(() -> visibleEntryCount(requester.stage()) == 7,
                    Duration.ofSeconds(10), requester.stage());
            captureNamed(requester, "order-history-wide.png");
            assertTrue(visibleText(requester.stage(), "Detail titipan diperbarui."),
                    "the history should include the committed edit alongside lifecycle transitions");
            assertTrue(visibleText(requester.stage(), "Peminta mengonfirmasi penerimaan titipan."));

            clickText(requester.stage(), "Kembali ke detail");
            await(() -> visibleText(requester.stage(), "Ringkasan biaya"),
                    Duration.ofSeconds(5), requester.stage());
            resize(requester, 810, 900);
            captureNamed(requester, "completed-detail-compact.png");
            fx(() -> {
                ((ScrollPane) lookup(requester.stage(), ".content-scroll")).setVvalue(1.0);
                return null;
            });
            assertTrue(nodePresent(requester.stage(), ".market-timeline-vertical"),
                    "the compact production Stage should use a connected vertical timeline");
            captureNamed(requester, "completed-progress-compact.png");

            System.out.println("M3 production Stage verification: 3 independent JavaFX sessions; "
                    + "real loopback TCP/SQLite create, accept, purchase, delivery, confirmation, history; "
                    + "private-address visibility and accepted-offer filtering checked.");
            System.out.println("M3 production screenshots: " + rootCaptureDirectory);
        } finally {
            for (int index = sessions.size() - 1; index >= 0; index--) {
                close(sessions.get(index));
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "nitipyuk.enableJavaFxRuntimeTests", matches = "true")
    void productionConnectionStageDisplaysAndSelectsAValidatedLoopbackCandidate() throws Exception {
        startToolkit();
        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        int tcpCandidatePort = 49_873;
        Path captureDirectory = Path.of(System.getProperty("nitipyuk.discoveryScreenshots",
                "target/wp10-discovery-stage-screenshots")).toAbsolutePath().normalize();
        Files.createDirectories(captureDirectory);
        AtomicReference<Throwable> peerFailure = new AtomicReference<>();

        try (DatagramSocket responder = new DatagramSocket(new InetSocketAddress(loopback, 0))) {
            responder.setSoTimeout(7_000);
            int udpPort = responder.getLocalPort();
            Thread responderThread = new Thread(() -> {
                try {
                    byte[] buffer = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
                    DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                    responder.receive(request);
                    byte[] requestBytes = Arrays.copyOfRange(request.getData(), request.getOffset(),
                            request.getOffset() + request.getLength());
                    DiscoveryProtocol.Request decoded = DiscoveryProtocol.decodeRequest(requestBytes);
                    byte[] response = DiscoveryProtocol.encodeResponse(decoded.nonce(), tcpCandidatePort);
                    responder.send(new DatagramPacket(response, response.length, request.getAddress(), request.getPort()));
                } catch (Throwable failure) {
                    if (!responder.isClosed()) peerFailure.set(failure);
                }
            }, "nitipyuk-test-loopback-discovery-peer");
            responderThread.setDaemon(true);
            responderThread.start();
            AppSession session = null;
            try {
                session = fx(() -> {
                    System.setProperty("nitipyuk.auth.captureDir", captureDirectory.toString());
                    AuthenticationApplication application = new AuthenticationApplication();
                    application.setDiscoveryLookup(timeout -> UdpDiscoveryClient.discoverAt(loopback, udpPort, timeout));
                    Stage stage = new Stage();
                    application.start(stage);
                    stage.setWidth(900);
                    stage.setHeight(720);
                    APPLICATIONS.put(stage, application);
                    return new AppSession(application, stage, captureDirectory);
                });
                AppSession active = session;

                clickById(active.stage(), "#discoverButton");
                String candidateLabel = loopback.getHostAddress() + ":" + tcpCandidatePort;
                await(() -> visibleButton(active.stage(), candidateLabel) != null,
                        Duration.ofSeconds(8), active.stage());
                assertTrue(peerFailure.get() == null, "the loopback peer should return one nonce-matched candidate");
                assertTrue(visible(active.stage(), "#connectPane"));
                assertTrue(visible(active.stage(), "#connectButton"),
                        "the explicit connect action should remain visible with a discovery candidate present");
                assertTrue(fx(() -> ((Label) ((VBox) lookup(active.stage(), "#discoveryCandidates"))
                        .getChildren().getFirst()).isWrapText()),
                        "discovery guidance should wrap instead of truncating at compact Stage widths");
                assertEquals("Pilih server tepercaya untuk mengisi alamat.",
                        fx(() -> ((Label) ((VBox) lookup(active.stage(), "#discoveryCandidates"))
                                .getChildren().getFirst()).getText()));
                assertFalse(visible(active.stage(), "#loginPane"),
                        "a discovery hint must not authenticate or connect on its own");
                captureNamed(active, "discovery-candidate-wide.png");

                clickText(active.stage(), candidateLabel);
                await(() -> fx(() -> "127.0.0.1".equals(
                                ((TextField) lookup(active.stage(), "#serverAddress")).getText())
                                && Integer.toString(tcpCandidatePort)
                                        .equals(((TextField) lookup(active.stage(), "#serverPort")).getText())),
                        Duration.ofSeconds(3), active.stage());
                assertTrue(fx(() -> active.stage().getScene().getFocusOwner()
                        == lookup(active.stage(), "#connectButton")),
                        "candidate selection should return keyboard focus to the explicit TCP connect action");
                assertTrue(visibleText(active.stage(), "Alamat siap. Tekan Hubungkan untuk verifikasi server."),
                        "candidate selection should retain a concise, readable connection notice");
                assertFalse(visible(active.stage(), "#loginPane"));
                captureNamed(active, "discovery-candidate-selected-wide.png");
                System.out.println("Production JavaFX discovery UI: loopback protocol candidate displayed and copied to manual endpoint; TCP connect remained explicit.");
            } finally {
                if (session != null) close(session);
                responder.close();
                responderThread.join(Duration.ofSeconds(2).toMillis());
                assertFalse(responderThread.isAlive(), "the scripted loopback discovery peer must stop");
            }
        }
    }

    private static AppSession registerAndLogin(Path directory, String username, String displayName, int port,
            double width, double height) throws Exception {
        AppSession session = fx(() -> {
            Files.createDirectories(directory);
            System.setProperty("nitipyuk.auth.captureDir", directory.toString());
            AuthenticationApplication application = new AuthenticationApplication();
            Stage stage = new Stage();
            application.start(stage);
            APPLICATIONS.put(stage, application);
            stage.setWidth(width);
            stage.setHeight(height);
            return new AppSession(application, stage, directory);
        });
        try {
            setText(session.stage(), "#serverAddress", "127.0.0.1");
            setText(session.stage(), "#serverPort", Integer.toString(port));
            clickById(session.stage(), "#connectButton");
            await(() -> visible(session.stage(), "#loginPane"), Duration.ofSeconds(15), session.stage());
            clickById(session.stage(), "#registerLink");
            await(() -> visible(session.stage(), "#registerPane"), Duration.ofSeconds(5), session.stage());
            setText(session.stage(), "#registerDisplayName", displayName);
            setText(session.stage(), "#registerUsername", username);
            setPassword(session.stage(), "#registerPassword", "Synthetic-Only-2026!");
            clickById(session.stage(), "#registerButton");
            await(() -> visible(session.stage(), "#loginPane") && visibleText(session.stage(), "Akun berhasil dibuat"),
                    Duration.ofSeconds(25), session.stage());
            setPassword(session.stage(), "#loginPassword", "Synthetic-Only-2026!");
            clickById(session.stage(), "#loginButton");
            await(() -> visible(session.stage(), "#accountShell")
                            && nodePresent(session.stage(), "#exploreNav"),
                    Duration.ofSeconds(25), session.stage());
            captureNamed(session, "authenticated-dashboard.png");
            return session;
        } catch (Exception failure) {
            close(session);
            throw failure;
        }
    }

    private static void populateCreateForm(Stage stage) throws Exception {
        setText(stage, "#title", "Bekal kuliah di Kantin Utara");
        setTextArea(stage, "#details", "Nasi ayam dan air mineral untuk waktu istirahat siang.");
        setText(stage, "#purchaseLocation", "Kantin Utama, Kampus Utara");
        setText(stage, "#privateDeliveryAddress", PRIVATE_ADDRESS);
        setTextArea(stage, "#notes", "Temui di dekat pintu timur.");
        setText(stage, "#budgetMinor", "25000");
        setText(stage, "#feeMinor", "3000");
        fx(() -> {
            DatePicker date = (DatePicker) lookup(stage, ".date-picker");
            date.setValue(LocalDate.now().plusDays(1));
            TextField time = lookupAll(stage.getScene().getRoot(), ".text-field").stream()
                    .filter(TextField.class::isInstance).map(TextField.class::cast)
                    .filter(field -> "Waktu batas penerimaan".equals(field.getAccessibleText()))
                    .findFirst().orElseThrow();
            time.setText("17:00");
            return null;
        });
    }

    private static void runDialogAction(Stage owner, String actionText, String confirmText, String fieldValue,
            Path screenshot) throws Exception {
        CountDownLatch dialogPrepared = new CountDownLatch(1);
        AtomicBoolean dialogTextWraps = new AtomicBoolean();
        AtomicBoolean actionLabelFits = new AtomicBoolean();
        fx(() -> {
            PauseTransition ready = new PauseTransition(javafx.util.Duration.millis(300));
            ready.setOnFinished(event -> {
                Stage dialog = Window.getWindows().stream()
                        .filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(window -> window != owner && window.isShowing() && window.getOwner() == owner)
                        .findFirst().orElseThrow();
                DialogPane pane = (DialogPane) dialog.getScene().getRoot();
                pane.applyCss();
                pane.layout();
                if (fieldValue != null) {
                    TextField input = lookupAll(pane, ".text-field").stream().filter(TextField.class::isInstance)
                            .map(TextField.class::cast).findFirst().orElseThrow();
                    input.setText(fieldValue);
                }
                Labeled content = lookupAll(pane, ".content.label").stream()
                        .filter(Labeled.class::isInstance).map(Labeled.class::cast).findFirst().orElse(null);
                Button confirm = lookupAll(pane, ".button").stream().filter(Button.class::isInstance)
                        .map(Button.class::cast).filter(button -> confirmText.equals(button.getText()))
                        .findFirst().orElseThrow();
                dialogTextWraps.set(content != null && content.isWrapText()
                        && content.getMaxWidth() <= 480.0);
                actionLabelFits.set(confirm.getMinWidth() >= 160.0);
                saveStage(dialog, screenshot);
                dialogPrepared.countDown();
                confirm.fire();
            });
            ready.play();
            Button action = lookupAll(owner.getScene().getRoot(), ".button").stream()
                    .filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(ProductionStageLifecycleFxTest::shown)
                    .filter(button -> actionText.equals(button.getText())).findFirst().orElseThrow();
            action.fire();
            return null;
        });
        assertTrue(dialogPrepared.await(3, TimeUnit.SECONDS), "the production dialog should be prepared for capture");
        assertTrue(dialogTextWraps.get(), "dialog explanatory text should wrap within its readable width");
        assertTrue(actionLabelFits.get(), "dialog action buttons should reserve enough width for full labels");
    }

    private static void resize(AppSession session, double width, double height) throws Exception {
        fx(() -> {
            session.stage().setWidth(width);
            session.stage().setHeight(height);
            session.stage().getScene().getRoot().applyCss();
            session.stage().getScene().getRoot().layout();
            return null;
        });
    }

    private static void captureNamed(AppSession session, String name) throws Exception {
        int before = pngCount(session.captureDirectory());
        fx(() -> {
            authenticationCapture(session.application()).screenChanged();
            return null;
        });
        Path latest = null;
        BufferedImage image = null;
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        long previousSize = -1;
        while (System.nanoTime() < deadline) {
            if (pngCount(session.captureDirectory()) > before) {
                latest = latestCapture(session.captureDirectory());
                if (latest != null) {
                    long size = Files.size(latest);
                    if (size == previousSize) {
                        try {
                            image = javax.imageio.ImageIO.read(latest.toFile());
                            if (image != null) {
                                break;
                            }
                        } catch (IOException stillWriting) {
                            // The production capture writer is asynchronous; wait for a complete PNG chunk stream.
                        }
                    }
                    previousSize = size;
                }
            }
            Thread.sleep(40);
        }
        assertNotNull(latest, "the production screenshot writer should create an image");
        assertNotNull(image, "the production screenshot should be fully written");
        Path destination = session.captureDirectory().resolve(name);
        Files.copy(latest, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        System.out.printf("Production Stage screenshot %s: %dx%d%n", destination, image.getWidth(), image.getHeight());
    }

    private static Path latestCapture(Path directory) throws IOException {
        try (var paths = Files.list(directory)) {
            return paths.filter(path -> path.getFileName().toString().matches("[0-9]{2}-.*\\.png"))
                    .max(Comparator.comparing(path -> path.getFileName().toString())).orElse(null);
        }
    }

    private static void saveStage(Stage stage, Path destination) {
        try {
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
            Files.createDirectories(destination.getParent());
            assertTrue(javax.imageio.ImageIO.write(pixels, "png", destination.toFile()));
        } catch (IOException failure) {
            throw new IllegalStateException("Could not save production dialog screenshot", failure);
        }
    }

    private static AuthenticationCapture authenticationCapture(AuthenticationApplication application) {
        try {
            Field capture = AuthenticationApplication.class.getDeclaredField("capture");
            capture.setAccessible(true);
            return (AuthenticationCapture) capture.get(application);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Production screenshot capture is unavailable", failure);
        }
    }

    private static int pngCount(Path directory) {
        try (var paths = Files.list(directory)) {
            return Math.toIntExact(paths.filter(path -> path.getFileName().toString().matches("[0-9]{2}-.*\\.png"))
                    .count());
        } catch (IOException failure) {
            return 0;
        }
    }

    private static int visibleEntryCount(Stage stage) throws Exception {
        return Math.toIntExact(fx(() -> lookupAll(stage.getScene().getRoot(), ".market-history-entry").stream()
                .filter(ProductionStageLifecycleFxTest::shown).count()));
    }

    private static void setText(Stage stage, String selector, String value) throws Exception {
        fx(() -> {
            ((TextField) lookup(stage, selector)).setText(value);
            return null;
        });
    }

    private static void setTextArea(Stage stage, String selector, String value) throws Exception {
        fx(() -> {
            ((TextArea) lookup(stage, selector)).setText(value);
            return null;
        });
    }

    private static void setPassword(Stage stage, String selector, String value) throws Exception {
        fx(() -> {
            ((PasswordField) lookup(stage, selector)).setText(value);
            return null;
        });
    }

    private static void clickById(Stage stage, String selector) throws Exception {
        fx(() -> {
            ((Button) lookup(stage, selector)).fire();
            return null;
        });
    }

    private static void clickText(Stage stage, String text) throws Exception {
        fx(() -> {
            Button button = lookupAll(stage.getScene().getRoot(), ".button").stream()
                    .filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(ProductionStageLifecycleFxTest::shown)
                    .filter(candidate -> text.equals(candidate.getText())).findFirst().orElse(null);
            assertNotNull(button, "visible production button: " + text);
            button.fire();
            return null;
        });
    }

    private static Button visibleButton(Stage stage, String text) throws Exception {
        return fx(() -> lookupAll(stage.getScene().getRoot(), ".button").stream()
                .filter(Button.class::isInstance).map(Button.class::cast)
                .filter(ProductionStageLifecycleFxTest::shown)
                .filter(button -> text.equals(button.getText())).findFirst().orElse(null));
    }

    private static boolean visible(Stage stage, String selector) throws Exception {
        return fx(() -> {
            Node node = lookup(stage, selector);
            return node != null && shown(node);
        });
    }

    private static boolean nodePresent(Stage stage, String selector) throws Exception {
        return fx(() -> lookup(stage, selector) != null);
    }

    private static boolean visibleText(Stage stage, String text) throws Exception {
        return fx(() -> containsText(stage.getScene().getRoot(), text));
    }

    private static boolean containsText(Node node, String text) {
        if (!shown(node)) {
            return false;
        }
        if (node instanceof Labeled labeled && labeled.getText() != null && labeled.getText().contains(text)) {
            return true;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                if (containsText(child, text)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Node lookup(Stage stage, String selector) {
        Node found = lookupAll(stage.getScene().getRoot(), selector).stream()
                .filter(ProductionStageLifecycleFxTest::shown).findFirst().orElse(null);
        if (found != null || !selector.startsWith("#")) {
            return found;
        }
        try {
            Field controllerField = AuthenticationApplication.class.getDeclaredField("controller");
            controllerField.setAccessible(true);
            AuthenticationController controller = (AuthenticationController) controllerField
                    .get(APPLICATIONS.get(stage));
            Field controlField = AuthenticationController.class.getDeclaredField(selector.substring(1));
            controlField.setAccessible(true);
            Object control = controlField.get(controller);
            return control instanceof Node node ? node : null;
        } catch (ReflectiveOperationException failure) {
            return null;
        }
    }

    private static List<Node> lookupAll(Node root, String selector) {
        return List.copyOf(root.lookupAll(selector));
    }

    private static boolean shown(Node node) {
        for (Node current = node; current != null; current = current.getParent()) {
            if (!current.isVisible()) {
                return false;
            }
        }
        return true;
    }

    private static void await(CheckedBooleanSupplier condition, Duration timeout, Stage diagnosticStage)
            throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(40);
        }
        String visible = fx(() -> visibleTextDump(diagnosticStage.getScene().getRoot()));
        assertTrue(false, "production JavaFX condition timed out; visible screen text:\n" + visible);
    }

    @FunctionalInterface
    private interface CheckedBooleanSupplier {
        boolean getAsBoolean() throws Exception;
    }

    private static String visibleTextDump(Node node) {
        if (!shown(node)) {
            return "";
        }
        StringBuilder output = new StringBuilder();
        if (node instanceof Labeled labeled && labeled.getText() != null) {
            output.append(labeled.getText()).append('\n');
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                output.append(visibleTextDump(child));
            }
        }
        return output.toString();
    }

    private static void startToolkit() throws InterruptedException {
        if (!TOOLKIT_STARTED.compareAndSet(false, true)) {
            return;
        }
        CountDownLatch ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        assertTrue(ready.await(10, TimeUnit.SECONDS), "JavaFX toolkit should start");
        Platform.setImplicitExit(false);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        CompletableFuture<T> complete = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                complete.complete(action.call());
            } catch (Throwable failure) {
                complete.completeExceptionally(failure);
            }
        });
        return complete.get(15, TimeUnit.SECONDS);
    }

    private static void close(AppSession session) throws Exception {
        if (session == null) {
            return;
        }
        fx(() -> {
            session.application().stop();
            session.stage().close();
            return null;
        });
    }

    private record AppSession(AuthenticationApplication application, Stage stage, Path captureDirectory) { }
}
