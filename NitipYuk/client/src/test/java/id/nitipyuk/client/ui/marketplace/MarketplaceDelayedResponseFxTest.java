package id.nitipyuk.client.ui.marketplace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import id.nitipyuk.client.auth.AuthenticationService;
import id.nitipyuk.client.auth.AuthenticationService.Connection;
import id.nitipyuk.client.auth.ServerEndpoint;
import id.nitipyuk.client.network.TcpClientConfig;
import id.nitipyuk.client.ui.brand.BrandFonts;
import id.nitipyuk.shared.auth.UserProfile;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.MessageType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolError;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.WireFrame;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Labeled;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.animation.PauseTransition;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Exercises the production marketplace controls over a real loopback TCP transport. */
@Timeout(30)
class MarketplaceDelayedResponseFxTest {
    private static final UUID RUNNER_ID = UUID.fromString("36a429d7-7890-4e8b-bb7c-d90a40647ce4");
    private static final UUID REQUESTER_ID = UUID.fromString("f6d1c50c-e1ae-42ce-a92a-6c39569a2016");
    private static final UUID ORDER_ID = UUID.fromString("8dba31f3-2c6b-4d83-8ed8-47339cb0f54b");
    private static final String USERNAME = "wp07.synthetic.runner";
    private static final String PASSWORD = "synthetic-only-password";
    private static final AtomicBoolean TOOLKIT_STARTED = new AtomicBoolean();

    @Test
    @EnabledIfSystemProperty(named = "nitipyuk.enableJavaFxRuntimeTests", matches = "true")
    void delayedCommittedTransitionKeepsJavaFxResponsiveAndRecoversWithoutStaleNavigation() throws Exception {
        startToolkit();
        Path screenshotDirectory = Path.of(System.getProperty("nitipyuk.wp07.screenshots",
                "target/wp07-javafx-screenshots")).toAbsolutePath().normalize();
        Files.createDirectories(screenshotDirectory);
        AtomicReference<MarketplaceController> controllerRef = new AtomicReference<>();
        AtomicReference<Stage> stageRef = new AtomicReference<>();
        AtomicReference<ScrollPane> scrollRef = new AtomicReference<>();
        AtomicInteger keyEventCount = new AtomicInteger();

        try (LoopbackPeer peer = new LoopbackPeer();
                AuthenticationService service = new AuthenticationService(shortTimeoutConfig())) {
            peer.start();
            ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", Integer.toString(peer.port()));
            Connection connection = service.connect(endpoint).get(3, TimeUnit.SECONDS);
            UserProfile profile = connection.login(USERNAME, PASSWORD).get(3, TimeUnit.SECONDS);

            fx(() -> {
                BrandFonts.load();
                MarketplaceController controller = new MarketplaceController(ignored -> { });
                Stage stage = new Stage();
                ScrollPane scroll = new ScrollPane(controller.view());
                scroll.setFitToWidth(true);
                scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
                scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
                scroll.getStyleClass().add("content-scroll");
                StackPane root = new StackPane(scroll);
                root.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                    if (event.getCode() == KeyCode.F6) {
                        keyEventCount.incrementAndGet();
                    }
                });
                Scene scene = new Scene(root, 1120, 760);
                scene.getStylesheets().add(MarketplaceDelayedResponseFxTest.class
                        .getResource("/id/nitipyuk/client/ui/design-preview.css").toExternalForm());
                scene.getStylesheets().add(MarketplaceDelayedResponseFxTest.class
                        .getResource("/id/nitipyuk/client/ui/auth/authentication.css").toExternalForm());
                stage.setTitle("NitipYuk — WP-07 production marketplace controls");
                stage.setScene(scene);
                stage.setWidth(1120);
                stage.setHeight(760);
                stage.show();
                controller.setOwnerWindow(stage);
                controller.setSession(connection, profile, endpoint);
                controller.showMyOrders();
                controllerRef.set(controller);
                stageRef.set(stage);
                scrollRef.set(scroll);
                return null;
            });

            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Mulai pembelian") != null,
                    Duration.ofSeconds(5));

            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Mulai pembelian").fire();
                return null;
            });
            assertTrue(peer.transitionCommitted.await(3, TimeUnit.SECONDS),
                    "the test peer should commit the transition before withholding its response");

            long fxResponsiveStarted = System.nanoTime();
            fx(() -> {
                assertTrue(containsText(stageRef.get().getScene().getRoot(), "Menyimpan titipan…"));
                Event.fireEvent(stageRef.get().getScene().getRoot(),
                        new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F6,
                                false, false, false, false));
                return null;
            });
            assertTrue(Duration.ofNanos(System.nanoTime() - fxResponsiveStarted).toMillis() < 250,
                    "the JavaFX event queue should dispatch while the server response is held");
            assertEquals(1, keyEventCount.get(), "JavaFX should dispatch a keyboard event while networking is pending");
            fx(() -> {
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-01-transition-loading.png"));
                return null;
            });

            awaitFx(() -> visibleRecoveryButton(stageRef.get().getScene().getRoot(), "Periksa hasil") != null
                            && !containsText(stageRef.get().getScene().getRoot(), "Menyimpan titipan…")
                            && containsText(stageRef.get().getScene().getRoot(),
                                    "Belum dapat memastikan hasil tindakan"),
                    Duration.ofSeconds(3));
            fx(() -> {
                Stage stage = stageRef.get();
                saveSnapshot(stage, screenshotDirectory.resolve("wp07-02-unknown-outcome.png"));
                assertTrue(containsText(stage.getScene().getRoot(), "Belum dapat memastikan hasil tindakan"),
                        collectText(stage.getScene().getRoot()));
                return null;
            });

            fx(() -> {
                controllerRef.get().showExplore();
                return null;
            });
            peer.releaseTransition.countDown();
            awaitFx(() -> "Jelajahi".equals(controllerRef.get().currentTitle())
                            && visibleRecoveryButton(stageRef.get().getScene().getRoot(), "Periksa hasil") != null
                            && containsText(stageRef.get().getScene().getRoot(), "Belum ada titipan tersedia")
                            && !containsText(stageRef.get().getScene().getRoot(), "Memuat penawaran…"),
                    Duration.ofSeconds(5));
            fx(() -> {
                assertEquals("Jelajahi", controllerRef.get().currentTitle(),
                        "a late mutation reply must not restore the submitted detail screen");
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-03-late-reply-kept-explore.png"));
                connection.disconnect();
                controllerRef.get().clearSession();
                return null;
            });

            Connection reauthenticated = service.connect(endpoint).get(3, TimeUnit.SECONDS);
            UserProfile signedInAgain = reauthenticated.login(USERNAME, PASSWORD).get(3, TimeUnit.SECONDS);
            UserProfile canonicalProfile = reauthenticated.getProfile().get(3, TimeUnit.SECONDS);
            assertEquals(profile.id(), signedInAgain.id());
            assertEquals(profile.id(), canonicalProfile.id());
            assertTrue(peer.reconnected.await(3, TimeUnit.SECONDS),
                    "reauthentication should use a second TCP connection at the same endpoint");
            fx(() -> {
                controllerRef.get().setSession(reauthenticated, canonicalProfile, endpoint);
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> visibleRecoveryButton(stageRef.get().getScene().getRoot(), "Periksa hasil") != null
                            && !containsText(stageRef.get().getScene().getRoot(), "Memuat pesananmu…"),
                    Duration.ofSeconds(5));
            fx(() -> {
                visibleRecoveryButton(stageRef.get().getScene().getRoot(), "Periksa hasil").fire();
                return null;
            });

            assertTrue(peer.operationStatusRequested.await(3, TimeUnit.SECONDS));
            awaitFx(() -> "Detail Titipan".equals(controllerRef.get().currentTitle())
                            && button(stageRef.get().getScene().getRoot(), "Catat pembelian & mulai antar") != null
                            && containsText(stageRef.get().getScene().getRoot(), "Tindakan sebelumnya sudah tersimpan."),
                    Duration.ofSeconds(5));
            fx(() -> {
                assertEquals("PURCHASING", peer.orderStatus);
                assertEquals(3, peer.orderVersion.get());
                assertNull(visibleRecoveryButton(stageRef.get().getScene().getRoot(), "Periksa hasil"),
                        "the recovery banner should clear after the committed result is resolved");
                scrollRef.get().setVvalue(1.0);
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-04-recovered-canonical-detail.png"));
                return null;
            });

            fx(() -> {
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null,
                    Duration.ofSeconds(5));
            peer.holdNextOrderDetail.set(true);
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            assertTrue(peer.orderDetailHeld.await(2, TimeUnit.SECONDS),
                    "the order detail response should be held until after navigation changes");
            fx(() -> {
                controllerRef.get().showExplore();
                return null;
            });
            peer.releaseOrderDetail.countDown();
            assertTrue(peer.orderDetailReplySent.await(2, TimeUnit.SECONDS),
                    "the valid detail response should arrive before the request timeout");
            assertFalse(peer.orderDetailReleaseDeadlineExceeded.get(),
                    "navigation should release the held frame before the peer's 800 ms deadline");
            assertTrue(peer.orderDetailReplyDelayMillis.get() < 1_500,
                    "the delayed detail frame should be written before the 1.5-second client timeout");
            awaitFx(() -> "Jelajahi".equals(controllerRef.get().currentTitle())
                            && button(stageRef.get().getScene().getRoot(), "Buat titipan") != null
                            && button(stageRef.get().getScene().getRoot(), "Muat ulang") != null
                            && containsText(stageRef.get().getScene().getRoot(), "Belum ada titipan tersedia")
                            && !containsText(stageRef.get().getScene().getRoot(),
                                    "Beli alat tulis di Koperasi Kampus"),
                    Duration.ofSeconds(5));
            fx(() -> {
                assertEquals("Jelajahi", controllerRef.get().currentTitle(),
                        "a valid detail response from the prior screen must not replace Explore");
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-05-valid-late-detail-kept-explore.png"));
                return null;
            });

            peer.orderStatus = "ACCEPTED";
            peer.orderVersion.set(4);
            peer.orderTitle = "Beli alat tulis di Koperasi Kampus";
            fx(() -> {
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Mulai pembelian") != null,
                    Duration.ofSeconds(5));
            peer.conflictNextTransition.set(true);
            peer.failNextOrderDetail.set(true);
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Mulai pembelian").fire();
                return null;
            });
            assertTrue(peer.conflictRefreshRead.await(3, TimeUnit.SECONDS),
                    "the UI should fetch the canonical order after VERSION_CONFLICT");
            awaitFx(() -> "Detail Titipan".equals(controllerRef.get().currentTitle())
                            && containsText(stageRef.get().getScene().getRoot(),
                                    "Titipan berubah. Muat ulang sebelum melanjutkan.")
                            && containsText(stageRef.get().getScene().getRoot(), "Server sedang sibuk.")
                            && button(stageRef.get().getScene().getRoot(), "Muat ulang dari server") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                assertEquals("ACCEPTED", peer.orderStatus);
                assertEquals(5, peer.orderVersion.get());
                scrollRef.get().setVvalue(0.0);
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-06-version-conflict-refresh-failure.png"));
                button(stageRef.get().getScene().getRoot(), "Muat ulang dari server").fire();
                return null;
            });
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(), "Titipan versi terbaru dari server")
                            && containsText(stageRef.get().getScene().getRoot(),
                                    "Titipan berubah. Data terbaru sudah dimuat. Periksa informasi sebelum melanjutkan.")
                            && !containsText(stageRef.get().getScene().getRoot(), "Server sedang sibuk.")
                            && button(stageRef.get().getScene().getRoot(), "Muat ulang dari server") == null
                            && button(stageRef.get().getScene().getRoot(), "Mulai pembelian") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-07-version-conflict-refresh.png"));
                scrollRef.get().setVvalue(1.0);
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-08-version-conflict-notice.png"));
                return null;
            });

            fx(() -> {
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Mulai pembelian") != null,
                    Duration.ofSeconds(5));
            peer.conflictNextTransition.set(true);
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Mulai pembelian").fire();
                return null;
            });
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(),
                            "Titipan berubah. Data terbaru sudah dimuat. Periksa informasi sebelum melanjutkan.")
                            && button(stageRef.get().getScene().getRoot(), "Muat ulang dari server") == null
                            && button(stageRef.get().getScene().getRoot(), "Mulai pembelian") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-version-conflict-direct-refresh.png"));
                return null;
            });

            peer.failNextOrderDetail.set(true);
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Mulai pembelian").fire();
                return null;
            });
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(),
                            "Tahap pembelian dimulai.")
                            && containsText(stageRef.get().getScene().getRoot(), "Server sedang sibuk.")
                            && button(stageRef.get().getScene().getRoot(), "Coba muat ulang") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-09-confirmed-action-detail-read-failure.png"));
                button(stageRef.get().getScene().getRoot(), "Coba muat ulang").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Catat pembelian & mulai antar") != null
                            && containsText(stageRef.get().getScene().getRoot(), "Tahap pembelian dimulai.")
                            && !containsText(stageRef.get().getScene().getRoot(), "Server sedang sibuk."),
                    Duration.ofSeconds(5));
            fx(() -> {
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-10-confirmed-action-detail-retry-recovered.png"));
                return null;
            });

            peer.orderStatus = "ACCEPTED";
            peer.orderVersion.set(8);
            fx(() -> {
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Mulai pembelian") != null,
                    Duration.ofSeconds(5));
            peer.conflictNextTransition.set(true);
            peer.notFoundNextOrderDetail.set(true);
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Mulai pembelian").fire();
                return null;
            });
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(),
                            "Titipan tidak tersedia atau kamu tidak memiliki akses.")
                            && containsText(stageRef.get().getScene().getRoot(), "Detail belum tersedia")
                            && !containsText(stageRef.get().getScene().getRoot(),
                                    "Titipan berubah. Muat ulang sebelum melanjutkan.")
                            && button(stageRef.get().getScene().getRoot(), "Muat ulang dari server") == null
                            && button(stageRef.get().getScene().getRoot(), "Coba muat ulang") == null,
                    Duration.ofSeconds(5));
            fx(() -> {
                saveSnapshot(stageRef.get(), screenshotDirectory.resolve("wp07-11-conflict-order-no-longer-available.png"));
                return null;
            });

            fx(() -> {
                controllerRef.get().showMessages();
                return null;
            });
            awaitFx(() -> accessibleButton(stageRef.get().getScene().getRoot(),
                            "Buka percakapan titipan Titipan versi terbaru dari server dengan Dina Pemesan") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                accessibleButton(stageRef.get().getScene().getRoot(),
                        "Buka percakapan titipan Titipan versi terbaru dari server dengan Dina Pemesan").fire();
                return null;
            });
            awaitFx(() -> stageRef.get().getScene().getRoot().lookup("#messageComposer") instanceof TextArea
                            && button(stageRef.get().getScene().getRoot(), "Kirim pesan") != null
                            && !button(stageRef.get().getScene().getRoot(), "Kirim pesan").isDisabled(),
                    Duration.ofSeconds(5));
            fx(() -> {
                ((TextArea) stageRef.get().getScene().getRoot().lookup("#messageComposer"))
                        .setText("Pesan pemulihan setelah penolakan.");
                button(stageRef.get().getScene().getRoot(), "Kirim pesan").fire();
                return null;
            });
            assertTrue(peer.messageRejected.await(3, TimeUnit.SECONDS));
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(),
                            "Tindakan ini tidak sesuai dengan tahap titipan.")
                            && button(stageRef.get().getScene().getRoot(), "Kirim pesan") != null
                            && !button(stageRef.get().getScene().getRoot(), "Kirim pesan").isDisabled()
                            && button(stageRef.get().getScene().getRoot(), "Kirim ulang pesan tersimpan") == null,
                    Duration.ofSeconds(5));
            fx(() -> {
                TextArea composer = (TextArea) stageRef.get().getScene().getRoot().lookup("#messageComposer");
                assertFalse(composer.isDisabled());
                assertEquals("Pesan pemulihan setelah penolakan.", composer.getText());
                button(stageRef.get().getScene().getRoot(), "Kirim pesan").fire();
                return null;
            });
            assertTrue(peer.messageAccepted.await(3, TimeUnit.SECONDS));
            assertFalse(Objects.equals(peer.rejectedMessageOperationId.get(), peer.acceptedMessageOperationId.get()),
                    "a definite rejection is resolved and a fresh operation ID is used for the next send");
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(), "Pesan terkirim."), Duration.ofSeconds(5));
            awaitFx(() -> messageViewIdle(stageRef.get(), "Kirim pesan"), Duration.ofSeconds(5));

            peer.transientMessageStep.set(0);
            fx(() -> {
                ((TextArea) stageRef.get().getScene().getRoot().lookup("#messageComposer"))
                        .setText("Pesan tersimpan yang harus dicoba ulang persis.");
                button(stageRef.get().getScene().getRoot(), "Kirim pesan").fire();
                return null;
            });
            assertTrue(peer.transientMessageUnknown.await(3, TimeUnit.SECONDS));
            awaitFx(() -> messageViewIdle(stageRef.get(), "Kirim ulang pesan tersimpan")
                            && containsText(stageRef.get().getScene().getRoot(), "Pesan belum dapat dipastikan."),
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Kirim ulang pesan tersimpan").fire();
                return null;
            });
            assertTrue(peer.transientMessageBusy.await(3, TimeUnit.SECONDS));
            awaitFx(() -> messageViewIdle(stageRef.get(), "Kirim ulang pesan tersimpan"),
                    Duration.ofSeconds(5));
            fx(() -> {
                TextArea composer = (TextArea) stageRef.get().getScene().getRoot().lookup("#messageComposer");
                assertTrue(composer.isDisabled(), "the exact payload remains locked while the result is unknown");
                assertEquals("Pesan tersimpan yang harus dicoba ulang persis.", composer.getText());
                button(stageRef.get().getScene().getRoot(), "Kirim ulang pesan tersimpan").fire();
                return null;
            });
            assertTrue(peer.transientMessageAccepted.await(3, TimeUnit.SECONDS));
            assertEquals(3, peer.transientMessageOperationIds.size());
            assertTrue(peer.transientMessageOperationIds.stream().distinct().count() == 1,
                    "unknown and transient rejections must retry with the same operation ID");
            assertEquals(3, peer.transientMessagePayloads.size());
            assertTrue(peer.transientMessagePayloads.stream().distinct().count() == 1,
                    "each retry must preserve the exact original message payload");
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(), "Pesan terkirim."), Duration.ofSeconds(5));
            awaitFx(() -> messageViewIdle(stageRef.get(), "Kirim pesan"), Duration.ofSeconds(5));

            peer.wrongFrameNextMessage.set(true);
            fx(() -> {
                ((TextArea) stageRef.get().getScene().getRoot().lookup("#messageComposer"))
                        .setText("Pesan dengan respons frame yang tidak sesuai.");
                button(stageRef.get().getScene().getRoot(), "Kirim pesan").fire();
                return null;
            });
            assertTrue(peer.wrongFrameMessageReplySent.await(3, TimeUnit.SECONDS));
            awaitFx(() -> messageViewIdle(stageRef.get(), "Kirim ulang pesan tersimpan")
                            && containsText(stageRef.get().getScene().getRoot(), "Pesan belum dapat dipastikan."),
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Kirim ulang pesan tersimpan").fire();
                return null;
            });
            assertTrue(peer.wrongFrameMessageRetryAccepted.await(3, TimeUnit.SECONDS));
            assertEquals(peer.wrongFrameMessageOperationId.get(), peer.wrongFrameRetryOperationId.get(),
                    "an I/O/protocol-frame failure must keep the original message operation ID");
            assertEquals(peer.wrongFrameMessagePayload.get(), peer.wrongFrameRetryPayload.get(),
                    "an I/O/protocol-frame failure must keep the original message payload");
            awaitFx(() -> containsText(stageRef.get().getScene().getRoot(), "Pesan terkirim."), Duration.ofSeconds(5));

            peer.orderStatus = "ACCEPTED";
            peer.orderVersion.set(9);
            peer.holdNextBudgetProposal.set(true);
            fx(() -> {
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null, Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Ajukan perubahan anggaran") != null,
                    Duration.ofSeconds(5));
            submitBudgetProposal(stageRef.get(), "65000");
            assertTrue(peer.budgetProposalHeld.await(3, TimeUnit.SECONDS));
            fx(() -> {
                controllerRef.get().showNotifications();
                return null;
            });
            peer.releaseBudgetProposal.countDown();
            assertTrue(peer.budgetProposalReplySent.await(3, TimeUnit.SECONDS));
            awaitFx(() -> "Notifikasi".equals(controllerRef.get().currentTitle())
                            && containsText(stageRef.get().getScene().getRoot(), "Belum ada notifikasi")
                            && !containsText(stageRef.get().getScene().getRoot(), "Perubahan anggaran"),
                    Duration.ofSeconds(5));
            fx(() -> {
                assertEquals("Notifikasi", controllerRef.get().currentTitle(),
                        "a delayed budget failure must not replace a newer notification screen");
                return null;
            });
            fx(() -> {
                controllerRef.get().showMyOrders();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Detail") != null, Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Detail").fire();
                return null;
            });
            awaitFx(() -> button(stageRef.get().getScene().getRoot(), "Ulangi pengajuan tersimpan") != null,
                    Duration.ofSeconds(5));
            fx(() -> {
                button(stageRef.get().getScene().getRoot(), "Ulangi pengajuan tersimpan").fire();
                return null;
            });
            assertTrue(peer.budgetProposalRetryAccepted.await(3, TimeUnit.SECONDS));
            assertEquals(peer.budgetOperationId.get(), peer.budgetRetryOperationId.get(),
                    "a transient budget rejection must retain the operation ID for exact retry");
            assertEquals(peer.budgetOperationPayload.get(), peer.budgetRetryPayload.get(),
                    "a transient budget rejection must retain the exact request payload");
        } finally {
            fx(() -> {
                if (controllerRef.get() != null) {
                    controllerRef.get().close();
                }
                if (stageRef.get() != null) {
                    stageRef.get().close();
                }
                return null;
            });
        }
    }

    @AfterAll
    static void stopToolkit() {
        if (TOOLKIT_STARTED.get()) {
            Platform.exit();
        }
    }

    private static TcpClientConfig shortTimeoutConfig() {
        return new TcpClientConfig(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofMillis(1_500),
                Duration.ofSeconds(2), Duration.ofSeconds(8), Duration.ofSeconds(20),
                Duration.ofSeconds(3), Duration.ofSeconds(1), 32, 32, 1024 * 1024);
    }

    private static void startToolkit() throws Exception {
        if (TOOLKIT_STARTED.compareAndSet(false, true)) {
            CountDownLatch initialized = new CountDownLatch(1);
            Platform.startup(initialized::countDown);
            assertTrue(initialized.await(5, TimeUnit.SECONDS), "JavaFX toolkit should initialize");
            Platform.setImplicitExit(false);
        }
    }

    private static <T> T fx(java.util.concurrent.Callable<T> action) throws Exception {
        java.util.concurrent.FutureTask<T> task = new java.util.concurrent.FutureTask<>(action);
        Platform.runLater(task);
        return task.get(3, TimeUnit.SECONDS);
    }

    private static void awaitFx(java.util.concurrent.Callable<Boolean> condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (fx(condition)) {
                return;
            }
            Thread.sleep(25);
        }
        assertTrue(fx(condition), "JavaFX condition was not met before deadline");
    }

    private static Button button(Node root, String text) {
        return root.lookupAll(".button").stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(candidate -> text.equals(candidate.getText()))
                .findFirst().orElse(null);
    }

    private static Button accessibleButton(Node root, String accessibleText) {
        return root.lookupAll(".button").stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(candidate -> accessibleText.equals(candidate.getAccessibleText()))
                .findFirst().orElse(null);
    }

    private static boolean messageViewIdle(Stage stage, String enabledButtonText) {
        Node root = stage.getScene().getRoot();
        Button action = button(root, enabledButtonText);
        return action != null && !action.isDisabled()
                && !containsText(root, "Memuat percakapan…") && !containsText(root, "Memuat pesan…");
    }

    private static Button visibleRecoveryButton(Node root, String text) {
        Button candidate = button(root, text);
        if (candidate == null || !candidate.isVisible() || !candidate.isManaged()) {
            return null;
        }
        Node banner = candidate.getParent();
        return banner != null && banner.isVisible() && banner.isManaged() ? candidate : null;
    }

    private static boolean containsText(Node root, String expected) {
        return collectText(root).contains(expected);
    }

    private static String collectText(Node node) {
        StringBuilder result = new StringBuilder();
        if (node instanceof Labeled labeled && labeled.getText() != null) {
            result.append(labeled.getText()).append('\n');
        } else if (node instanceof Text text && text.getText() != null) {
            result.append(text.getText()).append('\n');
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                result.append(collectText(child));
            }
        }
        return result.toString();
    }

    private static void saveSnapshot(Stage stage, Path destination) throws IOException {
        Scene scene = stage.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        WritableImage image = scene.snapshot(new WritableImage((int) scene.getWidth(), (int) scene.getHeight()));
        PixelReader pixels = image.getPixelReader();
        BufferedImage buffered = new BufferedImage((int) image.getWidth(), (int) image.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < buffered.getHeight(); y++) {
            for (int x = 0; x < buffered.getWidth(); x++) {
                buffered.setRGB(x, y, pixels.getArgb(x, y));
            }
        }
        Files.createDirectories(destination.getParent());
        assertTrue(ImageIO.write(buffered, "png", destination.toFile()), "PNG writer should be available");
    }

    private static void submitBudgetProposal(Stage owner, String amount) throws Exception {
        CountDownLatch dialogHandled = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        fx(() -> {
            PauseTransition pause = new PauseTransition(javafx.util.Duration.millis(250));
            pause.setOnFinished(event -> {
                try {
                    Stage dialog = Window.getWindows().stream().filter(Stage.class::isInstance)
                            .map(Stage.class::cast)
                            .filter(candidate -> candidate != owner && candidate.isShowing()
                                    && candidate.getOwner() == owner)
                            .findFirst().orElseThrow();
                    TextField input = dialog.getScene().getRoot().lookupAll(".text-field").stream()
                            .filter(TextField.class::isInstance).map(TextField.class::cast)
                            .findFirst().orElseThrow();
                    input.setText(amount);
                    Button confirm = dialog.getScene().getRoot().lookupAll(".button").stream()
                            .filter(Button.class::isInstance).map(Button.class::cast)
                            .filter(candidate -> "OK".equals(candidate.getText()))
                            .findFirst().orElseThrow();
                    confirm.fire();
                } catch (Throwable problem) {
                    failure.set(problem);
                } finally {
                    dialogHandled.countDown();
                }
            });
            pause.play();
            Button trigger = button(owner.getScene().getRoot(), "Ajukan perubahan anggaran");
            assertTrue(trigger != null);
            trigger.fire();
            return null;
        });
        assertTrue(dialogHandled.await(5, TimeUnit.SECONDS), "the budget input dialog should be handled");
        if (failure.get() != null) {
            throw new AssertionError("could not submit the synthetic budget proposal", failure.get());
        }
    }

    private static final class LoopbackPeer implements AutoCloseable {
        private final ServerSocket listener;
        private final Thread worker;
        private final CountDownLatch transitionCommitted = new CountDownLatch(1);
        private final CountDownLatch releaseTransition = new CountDownLatch(1);
        private final CountDownLatch operationStatusRequested = new CountDownLatch(1);
        private final CountDownLatch reconnected = new CountDownLatch(1);
        private final CountDownLatch orderDetailHeld = new CountDownLatch(1);
        private final CountDownLatch releaseOrderDetail = new CountDownLatch(1);
        private final CountDownLatch orderDetailReplySent = new CountDownLatch(1);
        private final CountDownLatch conflictRefreshRead = new CountDownLatch(1);
        private final CountDownLatch messageRejected = new CountDownLatch(1);
        private final CountDownLatch messageAccepted = new CountDownLatch(1);
        private final CountDownLatch transientMessageUnknown = new CountDownLatch(1);
        private final CountDownLatch transientMessageBusy = new CountDownLatch(1);
        private final CountDownLatch transientMessageAccepted = new CountDownLatch(1);
        private final CountDownLatch wrongFrameMessageReplySent = new CountDownLatch(1);
        private final CountDownLatch wrongFrameMessageRetryAccepted = new CountDownLatch(1);
        private final java.util.concurrent.CopyOnWriteArrayList<String> transientMessageOperationIds =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        private final java.util.concurrent.CopyOnWriteArrayList<String> transientMessagePayloads =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        private final CountDownLatch budgetProposalHeld = new CountDownLatch(1);
        private final CountDownLatch releaseBudgetProposal = new CountDownLatch(1);
        private final CountDownLatch budgetProposalReplySent = new CountDownLatch(1);
        private final CountDownLatch budgetProposalRetryAccepted = new CountDownLatch(1);
        private final AtomicInteger acceptedConnections = new AtomicInteger();
        private final AtomicInteger orderVersion = new AtomicInteger(2);
        private final AtomicInteger transientMessageStep = new AtomicInteger(-1);
        private final AtomicReference<String> operationId = new AtomicReference<>();
        private final AtomicReference<String> rejectedMessageOperationId = new AtomicReference<>();
        private final AtomicReference<String> acceptedMessageOperationId = new AtomicReference<>();
        private final AtomicReference<String> budgetOperationId = new AtomicReference<>();
        private final AtomicReference<String> budgetRetryOperationId = new AtomicReference<>();
        private final AtomicReference<String> budgetOperationPayload = new AtomicReference<>();
        private final AtomicReference<String> budgetRetryPayload = new AtomicReference<>();
        private final AtomicReference<String> wrongFrameMessageOperationId = new AtomicReference<>();
        private final AtomicReference<String> wrongFrameMessagePayload = new AtomicReference<>();
        private final AtomicReference<String> wrongFrameRetryOperationId = new AtomicReference<>();
        private final AtomicReference<String> wrongFrameRetryPayload = new AtomicReference<>();
        private final AtomicBoolean holdNextOrderDetail = new AtomicBoolean();
        private final AtomicBoolean failNextOrderDetail = new AtomicBoolean();
        private final AtomicBoolean notFoundNextOrderDetail = new AtomicBoolean();
        private final AtomicBoolean delayedOrderDetailReply = new AtomicBoolean();
        private final AtomicBoolean orderDetailReleaseDeadlineExceeded = new AtomicBoolean();
        private final AtomicBoolean conflictNextTransition = new AtomicBoolean();
        private final AtomicBoolean expectConflictRefresh = new AtomicBoolean();
        private final AtomicBoolean rejectNextMessage = new AtomicBoolean(true);
        private final AtomicBoolean wrongFrameNextMessage = new AtomicBoolean();
        private final AtomicBoolean holdNextBudgetProposal = new AtomicBoolean();
        private final AtomicLong orderDetailHeldAtNanos = new AtomicLong();
        private final AtomicLong orderDetailReplyDelayMillis = new AtomicLong();
        private volatile String orderStatus = "ACCEPTED";
        private volatile String orderTitle = "Beli alat tulis di Koperasi Kampus";
        private volatile boolean closed;
        private volatile Socket clientSocket;

        private LoopbackPeer() throws IOException {
            listener = new ServerSocket(0, 4, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
            worker = new Thread(this::serve, "wp07-javafx-loopback-peer");
            worker.setDaemon(true);
        }

        private int port() {
            return listener.getLocalPort();
        }

        private void start() {
            worker.start();
        }

        private void serve() {
            try {
                while (!closed) {
                    try (Socket socket = listener.accept()) {
                        clientSocket = socket;
                        if (acceptedConnections.incrementAndGet() > 1) {
                            reconnected.countDown();
                        }
                        socket.setSoTimeout(15_000);
                        while (!closed) {
                            WireFrame frame = FrameCodec.read(socket.getInputStream());
                            if (frame == null) {
                                break;
                            }
                            ProtocolEnvelope request = ProtocolEnvelope.fromJsonBytes(frame.payload());
                            if (request.type() != MessageType.REQUEST) {
                                throw new IOException("Expected a protocol request frame");
                            }
                            if ("ORDER_TRANSITION".equals(request.action())
                                    && conflictNextTransition.compareAndSet(true, false)) {
                                orderVersion.incrementAndGet();
                                orderTitle = "Titipan versi terbaru dari server";
                                expectConflictRefresh.set(true);
                                ProtocolEnvelope conflict = ProtocolEnvelope.failure(request.requestId(),
                                        request.action(), new ProtocolError(ProtocolErrorCode.VERSION_CONFLICT,
                                                "Synthetic concurrent order update"));
                                FrameCodec.write(new WireFrame(FrameType.JSON, conflict.toJsonBytes()),
                                        socket.getOutputStream());
                                continue;
                            }
                            if ("ORDER_GET".equals(request.action())
                                    && failNextOrderDetail.compareAndSet(true, false)) {
                                if (expectConflictRefresh.compareAndSet(true, false)) {
                                    conflictRefreshRead.countDown();
                                }
                                ProtocolEnvelope unavailable = ProtocolEnvelope.failure(request.requestId(),
                                        request.action(), new ProtocolError(ProtocolErrorCode.SERVER_BUSY,
                                                "Synthetic temporary read failure"));
                                FrameCodec.write(new WireFrame(FrameType.JSON, unavailable.toJsonBytes()),
                                        socket.getOutputStream());
                                continue;
                            }
                            if ("ORDER_GET".equals(request.action())
                                    && notFoundNextOrderDetail.compareAndSet(true, false)) {
                                ProtocolEnvelope unavailable = ProtocolEnvelope.failure(request.requestId(),
                                        request.action(), new ProtocolError(ProtocolErrorCode.NOT_FOUND,
                                                "Synthetic no-longer-visible order"));
                                FrameCodec.write(new WireFrame(FrameType.JSON, unavailable.toJsonBytes()),
                                        socket.getOutputStream());
                                continue;
                            }
                            if ("MESSAGE_SEND".equals(request.action())
                                    && rejectNextMessage.compareAndSet(true, false)) {
                                rejectedMessageOperationId.set(request.operationId());
                                ProtocolEnvelope rejected = ProtocolEnvelope.failure(request.requestId(),
                                        request.action(), new ProtocolError(ProtocolErrorCode.INVALID_TRANSITION,
                                                "Synthetic definite chat rejection"));
                                FrameCodec.write(new WireFrame(FrameType.JSON, rejected.toJsonBytes()),
                                        socket.getOutputStream());
                                messageRejected.countDown();
                                continue;
                            }
                            if ("MESSAGE_SEND".equals(request.action()) && transientMessageStep.get() >= 0) {
                                int step = transientMessageStep.getAndIncrement();
                                if (step >= 0 && step < 2) {
                                    transientMessageOperationIds.add(request.operationId());
                                    transientMessagePayloads.add(request.payload().toString());
                                    ProtocolErrorCode code = step == 0
                                            ? ProtocolErrorCode.INTERNAL_ERROR : ProtocolErrorCode.SERVER_BUSY;
                                    ProtocolEnvelope ambiguous = ProtocolEnvelope.failure(request.requestId(),
                                            request.action(), new ProtocolError(code,
                                                    "Synthetic ambiguous mutation reply"));
                                    FrameCodec.write(new WireFrame(FrameType.JSON, ambiguous.toJsonBytes()),
                                            socket.getOutputStream());
                                    (step == 0 ? transientMessageUnknown : transientMessageBusy).countDown();
                                    continue;
                                }
                                if (step == 2) {
                                    transientMessageOperationIds.add(request.operationId());
                                    transientMessagePayloads.add(request.payload().toString());
                                }
                            }
                            if ("MESSAGE_SEND".equals(request.action())
                                    && wrongFrameNextMessage.compareAndSet(true, false)) {
                                wrongFrameMessageOperationId.set(request.operationId());
                                wrongFrameMessagePayload.set(request.payload().toString());
                                ProtocolEnvelope response = ProtocolEnvelope.success(request.requestId(),
                                        request.action(), object());
                                byte[] binaryPayload = FrameCodec.encodeBinaryPayload(response.toJsonBytes(),
                                        new byte[] {1});
                                FrameCodec.write(new WireFrame(FrameType.BINARY, binaryPayload),
                                        socket.getOutputStream());
                                wrongFrameMessageReplySent.countDown();
                                continue;
                            }
                            if ("BUDGET_PROPOSE".equals(request.action())) {
                                if (holdNextBudgetProposal.compareAndSet(true, false)) {
                                    budgetOperationId.set(request.operationId());
                                    budgetOperationPayload.set(request.payload().toString());
                                    budgetProposalHeld.countDown();
                                    if (!releaseBudgetProposal.await(5, TimeUnit.SECONDS)) {
                                        throw new IOException("Timed out waiting to release synthetic budget reply");
                                    }
                                    ProtocolEnvelope busy = ProtocolEnvelope.failure(request.requestId(),
                                            request.action(), new ProtocolError(ProtocolErrorCode.SERVER_BUSY,
                                                    "Synthetic delayed budget precheck"));
                                    FrameCodec.write(new WireFrame(FrameType.JSON, busy.toJsonBytes()),
                                            socket.getOutputStream());
                                    budgetProposalReplySent.countDown();
                                    continue;
                                }
                                budgetRetryOperationId.set(request.operationId());
                                budgetRetryPayload.set(request.payload().toString());
                            }
                            JsonObject payload = response(request);
                            FrameCodec.write(new WireFrame(FrameType.JSON,
                                    ProtocolEnvelope.success(request.requestId(), request.action(), payload).toJsonBytes()),
                                    socket.getOutputStream());
                            if ("ORDER_GET".equals(request.action())
                                    && delayedOrderDetailReply.compareAndSet(true, false)) {
                                orderDetailReplyDelayMillis.set(TimeUnit.NANOSECONDS.toMillis(
                                        System.nanoTime() - orderDetailHeldAtNanos.get()));
                                orderDetailReplySent.countDown();
                            }
                            if ("MESSAGE_SEND".equals(request.action())) {
                                acceptedMessageOperationId.set(request.operationId());
                                messageAccepted.countDown();
                                if (transientMessageStep.get() == 3) transientMessageAccepted.countDown();
                                if (wrongFrameMessageOperationId.get() != null
                                        && wrongFrameMessageOperationId.get().equals(request.operationId())) {
                                    wrongFrameRetryOperationId.set(request.operationId());
                                    wrongFrameRetryPayload.set(request.payload().toString());
                                    wrongFrameMessageRetryAccepted.countDown();
                                }
                            }
                            if ("BUDGET_PROPOSE".equals(request.action())) {
                                budgetProposalRetryAccepted.countDown();
                            }
                        }
                    }
                }
            } catch (IOException failure) {
                if (!closed) {
                    throw new IllegalStateException("Loopback peer failed", failure);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private JsonObject response(ProtocolEnvelope request) throws InterruptedException {
            return switch (request.action()) {
                case "HELLO" -> withNumber("protocolVersion", 1);
                case "PING" -> withBoolean("pong", true);
                case "LOGIN", "PROFILE_GET" -> profilePayload();
                case "ORDER_LIST", "MY_ORDERS" -> orderPage(request.action());
                case "DASHBOARD_SUMMARY" -> dashboardSummary();
                case "ORDER_GET" -> orderDetailPayload();
                case "BUDGET_GET" -> budgetInfoPayload();
                case "BUDGET_PROPOSE" -> object();
                case "MESSAGE_LIST" -> messagePage(request);
                case "NOTIFICATION_LIST" -> notificationPage(request);
                case "MESSAGE_SEND" -> object();
                case "ORDER_TRANSITION" -> commitAndDelay(request);
                case "OPERATION_STATUS" -> committedStatus(request);
                default -> throw new IllegalArgumentException("Unexpected test request action: " + request.action());
            };
        }

        private JsonObject commitAndDelay(ProtocolEnvelope request) throws InterruptedException {
            operationId.set(request.operationId());
            orderStatus = "PURCHASING";
            int version = orderVersion.incrementAndGet();
            JsonObject result = receipt("PURCHASING", version);
            transitionCommitted.countDown();
            releaseTransition.await(8, TimeUnit.SECONDS);
            return result;
        }

        private JsonObject committedStatus(ProtocolEnvelope request) {
            operationStatusRequested.countDown();
            String requestedId = request.payload().get("operationId").getAsString();
            if (operationId.get() == null || !Objects.equals(operationId.get(), requestedId)) {
                throw new IllegalStateException("No committed transition is available");
            }
            JsonObject result = object();
            result.addProperty("state", "COMMITTED");
            result.add("result", receipt(orderStatus, orderVersion.get()));
            return result;
        }

        private JsonObject dashboardSummary() {
            JsonObject result = object();
            result.addProperty("requestedActive", 0);
            result.addProperty("helpedActive", 1);
            result.addProperty("available", 0);
            return result;
        }

        private JsonObject profilePayload() {
            JsonObject profile = object();
            profile.addProperty("id", RUNNER_ID.toString());
            profile.addProperty("username", USERNAME);
            profile.addProperty("displayName", "Rani Runner");
            for (String field : List.of("university", "faculty", "department", "studyProgram", "entryYear", "bio")) {
                profile.add(field, com.google.gson.JsonNull.INSTANCE);
            }
            JsonObject wrapper = object();
            wrapper.add("profile", profile);
            return wrapper;
        }

        private JsonObject budgetInfoPayload() {
            JsonObject wrapper = object();
            wrapper.addProperty("orderId", ORDER_ID.toString());
            wrapper.addProperty("budgetMinor", 50_000);
            wrapper.addProperty("feeMinor", 3_000);
            return wrapper;
        }

        private JsonObject messagePage(ProtocolEnvelope request) {
            JsonObject wrapper = object();
            wrapper.add("messages", new JsonArray());
            wrapper.addProperty("page", request.payload().get("page").getAsInt());
            wrapper.addProperty("pageSize", request.payload().get("pageSize").getAsInt());
            wrapper.addProperty("totalItems", 0);
            wrapper.addProperty("hasMore", false);
            return wrapper;
        }

        private JsonObject notificationPage(ProtocolEnvelope request) {
            JsonObject wrapper = object();
            wrapper.add("notifications", new JsonArray());
            wrapper.addProperty("page", request.payload().get("page").getAsInt());
            wrapper.addProperty("pageSize", request.payload().get("pageSize").getAsInt());
            wrapper.addProperty("totalItems", 0);
            wrapper.addProperty("hasMore", false);
            return wrapper;
        }

        private JsonObject orderPage(String action) {
            JsonArray items = new JsonArray();
            if ("MY_ORDERS".equals(action)) {
                items.add(orderListItem());
            } else if ("ACCEPTED".equals(orderStatus)) {
                items.add(orderListItem());
            }
            JsonObject wrapper = object();
            wrapper.add("orders", items);
            wrapper.addProperty("page", 0);
            wrapper.addProperty("pageSize", 10);
            wrapper.addProperty("totalItems", items.size());
            wrapper.addProperty("hasMore", false);
            return wrapper;
        }

        private JsonObject orderListItem() {
            JsonObject value = object();
            value.addProperty("id", ORDER_ID.toString());
            value.addProperty("publicCode", "NY-WP07SYNTHETICORDER1");
            value.addProperty("requesterId", REQUESTER_ID.toString());
            value.addProperty("requesterDisplayName", "Dina Pemesan");
            value.addProperty("runnerId", RUNNER_ID.toString());
            value.addProperty("runnerDisplayName", "Rani Runner");
            value.addProperty("title", orderTitle);
            value.addProperty("purchaseLocation", "Koperasi Kampus, Area Utama");
            value.addProperty("budgetMinor", 50_000);
            value.addProperty("feeMinor", 3_000);
            value.addProperty("status", orderStatus);
            value.addProperty("deadlineMs", System.currentTimeMillis() + 3_600_000);
            value.addProperty("version", orderVersion.get());
            value.addProperty("createdAtMs", 1_800_000_000_000L);
            value.addProperty("updatedAtMs", 1_800_000_000_500L);
            value.addProperty("acceptedAtMs", 1_800_000_000_250L);
            return value;
        }

        private JsonObject orderSummary() {
            JsonObject value = orderListItem();
            value.addProperty("details", "Pensil dan buku catatan untuk kegiatan belajar.");
            value.addProperty("privateDeliveryAddress", "Area perpustakaan kampus");
            value.addProperty("notes", "Titik temu dekat taman kampus.");
            JsonObject cost = value.getAsJsonObject();
            cost.add("actualCostMinor", com.google.gson.JsonNull.INSTANCE);
            return value;
        }

        private JsonObject orderDetailPayload() throws InterruptedException {
            if (expectConflictRefresh.compareAndSet(true, false)) {
                conflictRefreshRead.countDown();
            }
            if (holdNextOrderDetail.compareAndSet(true, false)) {
                orderDetailHeldAtNanos.set(System.nanoTime());
                delayedOrderDetailReply.set(true);
                orderDetailHeld.countDown();
                if (!releaseOrderDetail.await(800, TimeUnit.MILLISECONDS)) {
                    orderDetailReleaseDeadlineExceeded.set(true);
                }
            }
            JsonObject wrapper = object();
            wrapper.add("order", orderSummary());
            return wrapper;
        }

        private JsonObject receipt(String status, int version) {
            JsonObject result = object();
            result.addProperty("orderId", ORDER_ID.toString());
            result.addProperty("publicCode", "NY-WP07SYNTHETICORDER1");
            result.addProperty("status", status);
            result.addProperty("version", version);
            return result;
        }

        private static JsonObject object() {
            return new JsonObject();
        }

        private static JsonObject withNumber(String name, Number value) {
            JsonObject object = object();
            object.addProperty(name, value);
            return object;
        }

        private static JsonObject withBoolean(String name, boolean value) {
            JsonObject object = object();
            object.addProperty(name, value);
            return object;
        }

        @Override
        public void close() throws Exception {
            closed = true;
            releaseTransition.countDown();
            releaseBudgetProposal.countDown();
            listener.close();
            if (clientSocket != null) {
                clientSocket.close();
            }
            worker.join(1500);
            assertTrue(!worker.isAlive(), "loopback peer thread should stop");
        }
    }
}
