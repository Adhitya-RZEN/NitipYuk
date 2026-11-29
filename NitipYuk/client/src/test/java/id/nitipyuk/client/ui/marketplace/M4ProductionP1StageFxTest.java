package id.nitipyuk.client.ui.marketplace;

import static org.junit.jupiter.api.Assertions.*;

import id.nitipyuk.client.ui.auth.AuthenticationApplication;
import id.nitipyuk.client.ui.auth.AuthenticationController;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.DatePicker;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Labeled;
import javafx.scene.control.MenuButton;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.transform.Scale;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Opt-in real production Stage flow against the separately launched isolated TCP/SQLite server. */
@Timeout(240)
class M4ProductionP1StageFxTest {
    private static final AtomicBoolean TOOLKIT = new AtomicBoolean();
    private static final List<StageSession> OPEN = new ArrayList<>();

    @Test
    @EnabledIfSystemProperty(named = "nitipyuk.enableJavaFxRuntimeTests", matches = "true")
    void productionStagesExerciseMessagesBudgetReceiptAndNotifications() throws Exception {
        startToolkit();
        int port = Integer.parseInt(System.getProperty("nitipyuk.productionServer.port", "5054"));
        Path captures = Path.of(System.getProperty("nitipyuk.m4Screenshots", "evidence/wp-08-09/javafx"))
                .toAbsolutePath().normalize();
        Files.createDirectories(captures);
        String unique = Long.toString(System.currentTimeMillis());
        Path receipt = captures.resolve("synthetic-receipt-" + unique + ".png");
        Path downloaded = captures.resolve("synthetic-receipt-downloaded-" + unique + ".png");
        createReceipt(receipt);
        try {
            StageSession requester = registerLogin("m4_req_" + unique, "Mira Peminta", port, captures, 1440, 900);
            StageSession runner = registerLogin("m4_run_" + unique, "Ardi Runner", port, captures, 1240, 860);
            StageSession observer = registerLogin("m4_obs_" + unique, "Sari Pengamat", port, captures, 800, 840);

            await(() -> visibleButton(requester.stage(), "Buat titipan") != null, 15, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-dashboard-wide.png"));
            fx(() -> {
                MenuButton account = (MenuButton) lookup(requester.stage(), "#accountMenu");
                account.show();
                assertTrue(account.isShowing(), "account menu opens");
                account.hide();
                account.getItems().getFirst().fire();
                return null;
            });
            await(() -> enabledButton(requester.stage(), "Ubah profil") != null
                    && !present(requester.stage(), "#loadingIndicator"), 20, requester.stage());
            assertFalse(present(requester.stage(), "#profileEditor"), "profile opens in read mode");
            clickById(requester.stage(), "#editProfileButton");
            await(() -> textFieldEquals(requester.stage(), "#profileDisplayName", "Mira Peminta"), 10, requester.stage());
            setText(requester.stage(), "#profileUniversity", "Universitas Kampus Utara");
            setText(requester.stage(), "#profileFaculty", "Fakultas Rekayasa");
            setText(requester.stage(), "#profileDepartment", "Informatika");
            setText(requester.stage(), "#profileStudyProgram", "Teknik Informatika");
            setText(requester.stage(), "#profileEntryYear", Integer.toString(LocalDate.now().getYear() - 2));
            setArea(requester.stage(), "#profileBio", "Senang membantu teman di sekitar kampus.");
            assertTrue(textFieldEquals(requester.stage(), "#profileUniversity", "Universitas Kampus Utara"));
            assertTrue(textFieldEquals(requester.stage(), "#profileFaculty", "Fakultas Rekayasa"));
            assertTrue(textFieldEquals(requester.stage(), "#profileDepartment", "Informatika"));
            assertTrue(textFieldEquals(requester.stage(), "#profileStudyProgram", "Teknik Informatika"));
            assertTrue(textFieldEquals(requester.stage(), "#profileEntryYear", Integer.toString(LocalDate.now().getYear() - 2)));
            assertTrue(areaEquals(requester.stage(), "#profileBio", "Senang membantu teman di sekitar kampus."));
            clickText(requester.stage(), "Simpan perubahan");
            await(() -> visibleText(requester.stage(), "Perubahan profil tersimpan."), 20, requester.stage());
            await(() -> textFieldEquals(requester.stage(), "#profileUniversity", "Universitas Kampus Utara")
                    && textFieldEquals(requester.stage(), "#profileFaculty", "Fakultas Rekayasa")
                    && textFieldEquals(requester.stage(), "#profileDepartment", "Informatika")
                    && textFieldEquals(requester.stage(), "#profileStudyProgram", "Teknik Informatika")
                    && textFieldEquals(requester.stage(), "#profileEntryYear", Integer.toString(LocalDate.now().getYear() - 2))
                    && areaEquals(requester.stage(), "#profileBio", "Senang membantu teman di sekitar kampus."),
                    10, requester.stage());
            assertFalse(present(requester.stage(), "#profileEditor"), "successful save returns to read mode");
            await(() -> visibleText(requester.stage(), "Universitas Kampus Utara")
                    && visibleText(requester.stage(), "Senang membantu teman di sekitar kampus."), 10, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-profile-wide.png"));
            clickById(requester.stage(), "#homeNav");
            await(() -> visibleButton(requester.stage(), "Buat titipan") != null, 10, requester.stage());
            resize(requester, 810, 900);
            capture(requester.stage(), captures.resolve("post-qa-dashboard-compact.png"));
            resize(requester, 1440, 900);

            clickText(requester.stage(), "Buat titipan");
            await(() -> present(requester.stage(), "#title"), 5, requester.stage());
            fillOrder(requester.stage(), unique);
            capture(requester.stage(), captures.resolve("m4-create-order-wide.png"));
            clickText(requester.stage(), "Publikasikan titipan");
            await(() -> visibleText(requester.stage(), "Bekal Kampus " + unique), 20, requester.stage());
            clickById(requester.stage(), "#myOrdersNav");
            await(() -> visibleButton(requester.stage(), "Detail") != null, 15, requester.stage());
            fx(() -> {
                ToggleButton requested = lookupAll(requester.stage().getScene().getRoot(), ".role-tab").stream()
                        .filter(ToggleButton.class::isInstance).map(ToggleButton.class::cast)
                        .filter(tab -> "Saya minta".equals(tab.getText())).findFirst().orElseThrow();
                requested.fire();
                return null;
            });
            await(() -> enabledButton(requester.stage(), "Detail") != null, 10, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-my-orders-wide.png"));
            resize(requester, 810, 900);
            capture(requester.stage(), captures.resolve("post-qa-my-orders-compact.png"));
            resize(requester, 1440, 900);
            clickById(runner.stage(), "#exploreNav");
            await(() -> visibleButton(runner.stage(), "Detail") != null, 15, runner.stage());
            clickText(runner.stage(), "Detail");
            await(() -> visibleButton(runner.stage(), "Ambil titipan") != null, 10, runner.stage());
            clickById(requester.stage(), "#homeNav");
            await(() -> labelEquals(requester.stage(), "#dashboard-requested-count", "1")
                    && labelEquals(requester.stage(), "#dashboard-available-count", "1"), 15, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-dashboard-after-create.png"));
            dialogAction(runner.stage(), "Ambil titipan", "Ambil titipan", null);
            await(() -> visibleButton(runner.stage(), "Mulai pembelian") != null, 20, runner.stage());
            capture(runner.stage(), captures.resolve("m4-order-accepted-runner.png"));

            await(() -> labelEquals(requester.stage(), "#dashboard-requested-count", "1")
                    && labelEquals(requester.stage(), "#dashboard-available-count", "0"), 20, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-dashboard-after-accept.png"));
            clickById(requester.stage(), "#myOrdersNav");
            await(() -> visibleText(requester.stage(), "Diterima runner"), 20, requester.stage());
            clickText(requester.stage(), "Detail");
            await(() -> visibleButton(requester.stage(), "Buka percakapan") != null, 20, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-order-detail-wide.png"));
            clickText(requester.stage(), "Buka percakapan");
            await(() -> present(requester.stage(), "#messageComposer"), 15, requester.stage());
            await(() -> enabledButton(requester.stage(), "Kirim pesan") != null, 15, requester.stage());
            setArea(requester.stage(), "#messageComposer", "Titip beli roti dan air mineral, ya.");
            clickText(requester.stage(), "Kirim pesan");
            await(() -> visibleText(requester.stage(), "Pesan terkirim."), 15, requester.stage());
            clickById(runner.stage(), "#messagesNav");
            await(() -> accessibleButton(runner.stage(), "Bekal Kampus " + unique) != null, 15, runner.stage());
            clickAccessible(runner.stage(), "Bekal Kampus " + unique);
            await(() -> visibleText(runner.stage(), "Titip beli roti dan air mineral, ya."), 15, runner.stage());
            assertComposerInViewport(requester.stage());
            capture(requester.stage(), captures.resolve("m4-chat-requester-wide.png"));
            resize(requester, 810, 700);
            assertComposerInViewport(requester.stage());
            capture(requester.stage(), captures.resolve("v06-chat-compact.png"));
            resize(requester, 1440, 900);
            setArea(runner.stage(), "#messageComposer", "Siap, saya proses sekarang.");
            clickText(runner.stage(), "Kirim pesan");
            await(() -> visibleText(requester.stage(), "Siap, saya proses sekarang."), 15, requester.stage());

            clickById(runner.stage(), "#myOrdersNav");
            await(() -> visibleButton(runner.stage(), "Detail") != null, 15, runner.stage());
            clickText(runner.stage(), "Detail");
            await(() -> visibleButton(runner.stage(), "Ajukan perubahan anggaran") != null, 15, runner.stage());
            dialogAction(runner.stage(), "Ajukan perubahan anggaran", "OK", "30000");
            clickById(requester.stage(), "#notificationsNav");
            await(() -> visibleButton(requester.stage(), "Lihat titipan") != null, 20, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-notifications-unread.png"));
            clickText(requester.stage(), "Tandai dibaca");
            await(() -> fx(() -> lookupAll(requester.stage().getScene().getRoot(), ".notification-read").stream()
                    .filter(Parent.class::isInstance).map(Parent.class::cast)
                    .anyMatch(card -> lookupAll(card, ".label").stream()
                            .filter(Labeled.class::isInstance).map(Labeled.class::cast)
                            .anyMatch(label -> "Perubahan anggaran diajukan.".equals(label.getText())))),
                    15, requester.stage());
            capture(requester.stage(), captures.resolve("post-qa-notifications-read.png"));
            clickById(requester.stage(), "#myOrdersNav");
            await(() -> visibleButton(requester.stage(), "Detail") != null, 15, requester.stage());
            clickText(requester.stage(), "Detail");
            await(() -> visibleButton(requester.stage(), "Setujui") != null, 15, requester.stage());
            capture(requester.stage(), captures.resolve("m4-budget-request-wide.png"));
            clickText(requester.stage(), "Setujui");
            await(() -> visibleText(requester.stage(), "Disetujui ·")
                    && visibleText(requester.stage(), "Rp 30.000")
                    && !visibleText(requester.stage(), "Menyimpan pengajuan anggaran"), 20, requester.stage());
            capture(requester.stage(), captures.resolve("m4-budget-approved-wide.png"));

            clickById(runner.stage(), "#myOrdersNav");
            await(() -> visibleButton(runner.stage(), "Detail") != null, 15, runner.stage());
            clickText(runner.stage(), "Detail");
            await(() -> visibleButton(runner.stage(), "Mulai pembelian") != null, 15, runner.stage());
            clickText(runner.stage(), "Mulai pembelian");
            await(() -> visibleButton(runner.stage(), "Unggah bukti belanja") != null, 20, runner.stage());
            MarketplaceController.ReceiptFileChooser testFileSelection = (chooser, owner, save) ->
                    (save ? downloaded : receipt).toFile();
            fx(() -> {
                marketplace(runner.application()).setReceiptFileChooserForTesting(testFileSelection);
                marketplace(requester.application()).setReceiptFileChooserForTesting(testFileSelection);
                return null;
            });
            clickText(runner.stage(), "Unggah bukti belanja");
            await(() -> visibleDialogText(runner.stage(), "Pratinjau bukti belanja"), 15, runner.stage());
            captureDialog(runner.stage(), captures.resolve("m4-receipt-upload-preview.png"));
            clickDialogButton(runner.stage(), "Unggah bukti");
            await(() -> visibleText(runner.stage(), "Bukti belanja tersimpan."), 20, runner.stage());
            capture(runner.stage(), captures.resolve("m4-receipt-uploaded-wide.png"));

            clickById(requester.stage(), "#myOrdersNav");
            await(() -> visibleButton(requester.stage(), "Detail") != null, 15, requester.stage());
            clickText(requester.stage(), "Detail");
            await(() -> visibleButton(requester.stage(), "Lihat / unduh bukti") != null, 15, requester.stage());
            clickText(requester.stage(), "Lihat / unduh bukti");
            await(() -> visibleDialogText(requester.stage(), "Bukti belanja untuk Bekal Kampus " + unique), 20, requester.stage());
            captureDialog(requester.stage(), captures.resolve("m4-receipt-download-preview.png"));
            clickDialogButton(requester.stage(), "Simpan salinan");
            await(() -> Files.exists(downloaded), 20, requester.stage());
            assertArrayEquals(Files.readAllBytes(receipt), Files.readAllBytes(downloaded));
            capture(requester.stage(), captures.resolve("m4-receipt-preview-compact.png"));

            clickById(observer.stage(), "#messagesNav");
            await(() -> visibleText(observer.stage(), "Belum ada percakapan"), 15, observer.stage());
            clickById(observer.stage(), "#notificationsNav");
            await(() -> visibleText(observer.stage(), "Belum ada notifikasi"), 15, observer.stage());
            capture(observer.stage(), captures.resolve("m4-observer-notifications-compact.png"));
            clickById(requester.stage(), "#homeNav");
            for (String title : List.of("Roti bakar dari kantin", "Alat tulis untuk studio", "Teh dingin dan camilan")) {
                await(() -> enabledButton(requester.stage(), "Buat titipan") != null, 10, requester.stage());
                clickText(requester.stage(), "Buat titipan");
                await(() -> present(requester.stage(), "#title"), 10, requester.stage());
                fillOrder(requester.stage(), unique);
                setText(requester.stage(), "#title", title);
                clickText(requester.stage(), "Publikasikan titipan");
                await(() -> visibleText(requester.stage(), title), 15, requester.stage());
                clickById(requester.stage(), "#homeNav");
                await(() -> enabledButton(requester.stage(), "Buat titipan") != null, 10, requester.stage());
            }
            await(() -> labelEquals(requester.stage(), "#dashboard-available-count", "3"), 15, requester.stage());
            capture(requester.stage(), captures.resolve("v06-home-populated.png"));
            clickById(requester.stage(), "#exploreNav");
            await(() -> visibleText(requester.stage(), "Roti bakar dari kantin")
                    && visibleText(requester.stage(), "Teh dingin dan camilan"), 15, requester.stage());
            capture(requester.stage(), captures.resolve("v06-explore-wide.png"));
            resize(requester, 810, 760);
            setText(requester.stage(), "#exploreSearch", "alat tulis");
            clickText(requester.stage(), "Cari");
            await(() -> visibleText(requester.stage(), "Alat tulis untuk studio")
                    && !visibleText(requester.stage(), "Teh dingin dan camilan"), 15, requester.stage());
            capture(requester.stage(), captures.resolve("v06-explore-compact.png"));
            System.out.println("M4 production JavaFX stages: 3 authenticated users; real TCP/SQLite chat, budget decision, receipt integrity/save, notifications.");
            System.out.println("M4 production screenshots: " + captures);
        } finally {
            for (int index = OPEN.size() - 1; index >= 0; index--) close(OPEN.get(index));
            OPEN.clear();
            Files.deleteIfExists(receipt);
            Files.deleteIfExists(downloaded);
        }
    }

    private static StageSession registerLogin(String username, String displayName, int port, Path captures,
            double width, double height) throws Exception {
        Path folder = captures.resolve(username);
        Files.createDirectories(folder);
        StageSession session = fx(() -> {
            System.setProperty("nitipyuk.auth.captureDir", folder.toString());
            AuthenticationApplication app = new AuthenticationApplication();
            Stage stage = new Stage(); app.start(stage); stage.setWidth(width); stage.setHeight(height);
            return new StageSession(app, stage);
        });
        OPEN.add(session);
        setText(session.stage(), "#serverAddress", "127.0.0.1");
        setText(session.stage(), "#serverPort", Integer.toString(port));
        clickById(session.stage(), "#connectButton");
        await(() -> present(session.stage(), "#loginPane"), 20, session.stage());
        clickById(session.stage(), "#registerLink");
        setText(session.stage(), "#registerDisplayName", displayName);
        setText(session.stage(), "#registerUsername", username);
        setPassword(session.stage(), "#registerPassword", "Synthetic-M4-Only-2026!");
        clickById(session.stage(), "#registerButton");
        await(() -> visibleText(session.stage(), "Akun berhasil dibuat"), 30, session.stage());
        setPassword(session.stage(), "#loginPassword", "Synthetic-M4-Only-2026!");
        clickById(session.stage(), "#loginButton");
        await(() -> present(session.stage(), "#accountShell"), 30, session.stage());
        return session;
    }

    private static void fillOrder(Stage stage, String suffix) throws Exception {
        setText(stage, "#title", "Bekal Kampus " + suffix);
        setArea(stage, "#details", "Roti isi dan air mineral untuk istirahat.");
        setText(stage, "#purchaseLocation", "Kantin Utara, Kampus");
        setText(stage, "#privateDeliveryAddress", "Lobi perpustakaan kampus, meja informasi");
        setArea(stage, "#notes", "Temui di lobi perpustakaan.");
        setText(stage, "#budgetMinor", "25000"); setText(stage, "#feeMinor", "3000");
        fx(() -> {
            ((DatePicker) lookup(stage, ".date-picker")).setValue(LocalDate.now().plusDays(1));
            lookupAll(stage.getScene().getRoot(), ".text-field").stream().filter(TextField.class::isInstance)
                    .map(TextField.class::cast).filter(field -> "Waktu batas penerimaan".equals(field.getAccessibleText()))
                    .findFirst().orElseThrow().setText("17:00");
            return null;
        });
    }

    private static void dialogAction(Stage owner, String action, String confirm, String value) throws Exception {
        CountDownLatch handled = new CountDownLatch(1);
        fx(() -> {
            PauseTransition pause = new PauseTransition(javafx.util.Duration.millis(350));
            pause.setOnFinished(event -> {
                Stage dialog = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(other -> other != owner && other.isShowing() && other.getOwner() == owner).findFirst().orElseThrow();
                DialogPane pane = (DialogPane) dialog.getScene().getRoot();
                if (value != null) ((TextField) lookupAll(pane, ".text-field").stream().filter(TextField.class::isInstance).findFirst().orElseThrow()).setText(value);
                Button button = lookupAll(pane, ".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(candidate -> confirm.equals(candidate.getText())).findFirst().orElseThrow();
                button.fire(); handled.countDown();
            });
            pause.play();
            Button trigger = visibleButton(owner, action); assertNotNull(trigger, action); trigger.fire();
            return null;
        });
        assertTrue(handled.await(5, TimeUnit.SECONDS));
    }

    private static void clickDialogButton(Stage owner, String text) throws Exception {
        CountDownLatch handled = new CountDownLatch(1);
        fx(() -> {
            PauseTransition pause = new PauseTransition(javafx.util.Duration.millis(300));
            pause.setOnFinished(event -> {
                Stage dialog = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(other -> other != owner && other.isShowing() && other.getOwner() == owner).findFirst().orElseThrow();
                Button button = lookupAll(dialog.getScene().getRoot(), ".button").stream().filter(Button.class::isInstance)
                        .map(Button.class::cast).filter(candidate -> text.equals(candidate.getText())).findFirst().orElseThrow();
                button.fire(); handled.countDown();
            });
            pause.play(); return null;
        });
        assertTrue(handled.await(5, TimeUnit.SECONDS));
    }

    private static void createReceipt(Path file) throws IOException {
        BufferedImage image = new BufferedImage(700, 460, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(new java.awt.Color(0xF7F1EA)); graphics.fillRect(0, 0, 700, 460);
        graphics.setColor(java.awt.Color.WHITE); graphics.fillRoundRect(30, 20, 640, 420, 18, 18);
        graphics.setColor(new java.awt.Color(0x2E2340));
        graphics.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 28));
        graphics.drawString("NITIPYUK · BUKTI SINTETIS", 64, 82);
        graphics.setFont(new java.awt.Font("SansSerif", java.awt.Font.PLAIN, 20));
        graphics.drawString("Kantin Kampus Utara", 64, 132);
        graphics.drawString("Roti isi", 64, 208); graphics.drawString("Rp 8.000", 500, 208);
        graphics.drawString("Air mineral", 64, 252); graphics.drawString("Rp 4.000", 500, 252);
        graphics.setStroke(new java.awt.BasicStroke(2)); graphics.drawLine(64, 286, 634, 286);
        graphics.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 23));
        graphics.drawString("TOTAL", 64, 333); graphics.drawString("Rp 12.000", 480, 333);
        graphics.setFont(new java.awt.Font("SansSerif", java.awt.Font.PLAIN, 16));
        graphics.drawString("Data simulasi untuk pengujian lokal · Tidak ada transaksi nyata", 64, 386);
        graphics.dispose();
        assertTrue(ImageIO.write(image, "png", file.toFile()));
    }

    private static void capture(Stage stage, Path path) throws Exception {
        fx(() -> {
            Parent root = stage.getScene().getRoot(); root.applyCss(); root.layout();
            WritableImage snapshot = root.snapshot(new SnapshotParameters(), null);
            BufferedImage pixels = new BufferedImage((int) snapshot.getWidth(), (int) snapshot.getHeight(), BufferedImage.TYPE_INT_ARGB);
            int[] data = ((java.awt.image.DataBufferInt) pixels.getRaster().getDataBuffer()).getData();
            snapshot.getPixelReader().getPixels(0, 0, pixels.getWidth(), pixels.getHeight(), PixelFormat.getIntArgbInstance(), data, 0, pixels.getWidth());
            Files.createDirectories(path.getParent()); assertTrue(ImageIO.write(pixels, "png", path.toFile())); return null;
        });
        System.out.println("M4 production Stage screenshot: " + path);
    }
    private static void captureDialog(Stage owner, Path path) throws Exception {
        Stage dialog = fx(() -> Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(other -> other != owner && other.isShowing() && other.getOwner() == owner).findFirst().orElseThrow());
        capture(dialog, path);
    }

    private static void setText(Stage stage, String selector, String text) throws Exception { fx(() -> { ((TextField) lookup(stage, selector)).setText(text); return null; }); }
    private static void setArea(Stage stage, String selector, String text) throws Exception { fx(() -> { ((TextArea) lookup(stage, selector)).setText(text); return null; }); }
    private static void setPassword(Stage stage, String selector, String text) throws Exception { fx(() -> { ((PasswordField) lookup(stage, selector)).setText(text); return null; }); }
    private static void assertComposerInViewport(Stage stage) throws Exception {
        await(() -> fx(() -> {
            Node composer = lookup(stage, "#messageComposer");
            Node viewport = lookup(stage, "#accountScroll > .viewport");
            if (composer == null || viewport == null) return false;
            double bottom = composer.localToScene(composer.getBoundsInLocal()).getMaxY();
            return bottom <= viewport.localToScene(viewport.getBoundsInLocal()).getMaxY();
        }), 5, stage);
    }

    private static void resize(StageSession session, double width, double height) throws Exception {
        fx(() -> {
            session.stage().setWidth(width);
            session.stage().setHeight(height);
            return null;
        });
        await(() -> fx(() -> session.stage().getScene().getWidth() > width - 60
                && session.stage().getScene().getWidth() < width + 10
                && session.stage().getScene().getHeight() > height - 65
                && session.stage().getScene().getHeight() < height + 10), 4, session.stage());
        fx(() -> {
            session.stage().getScene().getRoot().applyCss();
            session.stage().getScene().getRoot().layout();
            return null;
        });
    }
    private static void clickById(Stage stage, String selector) throws Exception { fx(() -> { ((Button) lookup(stage, selector)).fire(); return null; }); }
    private static void clickText(Stage stage, String text) throws Exception { fx(() -> { Button button = visibleButton(stage, text); assertNotNull(button, "visible button " + text); button.fire(); return null; }); }
    private static Button visibleButton(Stage stage, String text) {
        return lookupAll(stage.getScene().getRoot(), ".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(M4ProductionP1StageFxTest::shown).filter(button -> text.equals(button.getText())).findFirst().orElse(null);
    }
    private static Button enabledButton(Stage stage, String text) {
        Button button = visibleButton(stage, text);
        return button != null && !button.isDisabled() ? button : null;
    }
    private static Button accessibleButton(Stage stage, String text) {
        return lookupAll(stage.getScene().getRoot(), ".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(M4ProductionP1StageFxTest::shown).filter(button -> button.getAccessibleText() != null
                        && button.getAccessibleText().contains(text)).findFirst().orElse(null);
    }
    private static void clickAccessible(Stage stage, String text) throws Exception {
        fx(() -> { Button button = accessibleButton(stage, text); assertNotNull(button); button.fire(); return null; });
    }
    private static boolean visibleText(Stage stage, String text) throws Exception {
        return fx(() -> lookupAll(stage.getScene().getRoot(), ".label").stream().filter(Labeled.class::isInstance)
                .map(Labeled.class::cast).anyMatch(label -> shown(label) && label.getText() != null && label.getText().contains(text)));
    }
    private static boolean visibleDialogText(Stage owner, String text) throws Exception {
        return fx(() -> Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(dialog -> dialog != owner && dialog.isShowing() && dialog.getOwner() == owner)
                .anyMatch(dialog -> dialog.getTitle() != null && dialog.getTitle().contains(text)
                        || lookupAll(dialog.getScene().getRoot(), ".label").stream()
                                .filter(Labeled.class::isInstance).map(Labeled.class::cast)
                                .anyMatch(label -> shown(label) && label.getText() != null && label.getText().contains(text))));
    }
    private static boolean present(Stage stage, String selector) throws Exception { return fx(() -> { Node node = lookup(stage, selector); return node != null && node.isVisible(); }); }
    private static boolean labelEquals(Stage stage, String selector, String expected) throws Exception {
        return fx(() -> {
            Node node = lookup(stage, selector);
            return node instanceof Labeled label && shown(label) && expected.equals(label.getText());
        });
    }
    private static boolean textFieldEquals(Stage stage, String selector, String expected) throws Exception {
        return fx(() -> {
            Node node = lookup(stage, selector);
            return node instanceof TextField field && expected.equals(field.getText());
        });
    }
    private static boolean areaEquals(Stage stage, String selector, String expected) throws Exception {
        return fx(() -> {
            Node node = lookup(stage, selector);
            return node instanceof TextArea area && expected.equals(area.getText());
        });
    }
    private static void await(Callable<Boolean> condition, int seconds, Stage stage) throws Exception {
        long limit = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        while (System.nanoTime() < limit) { if (condition.call()) return; Thread.sleep(50); }
        fail("Timed out after " + seconds + " seconds. Stage text: " + fx(() -> lookupAll(stage.getScene().getRoot(), ".label").stream()
                .filter(Labeled.class::isInstance).map(Labeled.class::cast).filter(M4ProductionP1StageFxTest::shown)
                .map(Labeled::getText).toList()));
    }
    private static boolean shown(Node node) { return node.isVisible() && node.isManaged(); }
    private static Node lookup(Stage stage, String selector) { return stage.getScene().getRoot().lookup(selector); }
    private static List<Node> lookupAll(Parent root, String selector) { return new ArrayList<>(root.lookupAll(selector)); }
    private static <T> T fx(Callable<T> callable) throws Exception {
        if (Platform.isFxApplicationThread()) return callable.call();
        var future = new java.util.concurrent.CompletableFuture<T>();
        Platform.runLater(() -> { try { future.complete(callable.call()); } catch (Throwable failure) { future.completeExceptionally(failure); } });
        return future.get(10, TimeUnit.SECONDS);
    }
    private static void startToolkit() throws Exception {
        if (TOOLKIT.compareAndSet(false, true)) {
            CountDownLatch ready = new CountDownLatch(1);
            try { Platform.startup(ready::countDown); }
            catch (IllegalStateException alreadyStarted) { ready.countDown(); }
            assertTrue(ready.await(15, TimeUnit.SECONDS));
        }
        Platform.setImplicitExit(false);
    }
    private static void close(StageSession session) {
        try { fx(() -> { session.application().stop(); session.stage().close(); return null; }); } catch (Exception ignored) { }
    }
    private static MarketplaceController marketplace(AuthenticationApplication application) throws Exception {
        var applicationController = AuthenticationApplication.class.getDeclaredField("controller");
        applicationController.setAccessible(true);
        AuthenticationController controller = (AuthenticationController) applicationController.get(application);
        var marketplace = AuthenticationController.class.getDeclaredField("marketplace");
        marketplace.setAccessible(true);
        return (MarketplaceController) marketplace.get(controller);
    }
    private record StageSession(AuthenticationApplication application, Stage stage) { }
}
