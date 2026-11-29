package id.nitipyuk.client.ui.auth;

import id.nitipyuk.client.auth.AuthInput;
import id.nitipyuk.client.auth.AuthenticationService;
import id.nitipyuk.client.auth.AuthenticationService.Connection;
import id.nitipyuk.client.auth.ServerEndpoint;
import id.nitipyuk.client.auth.SessionEpoch;
import id.nitipyuk.client.discovery.ServerCandidate;
import id.nitipyuk.client.discovery.UdpDiscoveryClient;
import id.nitipyuk.client.network.TcpClientConfig;
import id.nitipyuk.client.ui.IconGlyph;
import id.nitipyuk.client.ui.ParticipantBadge;
import id.nitipyuk.client.ui.brand.BrandSvgView;
import id.nitipyuk.client.ui.marketplace.MarketplaceController;
import id.nitipyuk.client.ui.marketplace.MarketplaceController.Presentation;
import id.nitipyuk.shared.auth.ProfileUpdate;
import id.nitipyuk.shared.auth.UserProfile;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.AccessibleAttribute;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** Owns guest and authenticated navigation. UI state is accessed only on the JavaFX application thread. */
public final class AuthenticationController implements AutoCloseable {
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("invalid");
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");
    private static final PseudoClass CONNECTED = PseudoClass.getPseudoClass("connected");
    private static final PseudoClass PENDING = PseudoClass.getPseudoClass("pending");
    private static final String CONNECTION_ERROR = "Tidak dapat terhubung ke server. Periksa koneksi dan coba lagi.";
    private static final String CONNECTION_LOST = "Koneksi terputus. Hubungkan kembali, lalu masuk lagi.";
    private static final String REGISTRATION_UNKNOWN = "Belum dapat memastikan akun tersimpan. Setelah terhubung, "
            + "coba masuk dengan akun tersebut. Jika tidak berhasil, coba daftar kembali.";
    private static final String EDIT_UNKNOWN = "Belum dapat memastikan perubahan tersimpan. Setelah terhubung, "
            + "masuk kembali dan periksa profil.";

    @FXML private HBox guestHeader, messageBar, accountHeading;
    @FXML private StackPane guestBrand, sidebarBrand;
    @FXML private ScrollPane guestScroll, accountScroll;
    @FXML private VBox guestCard, connectPane, loginPane, registerPane, guestMessageSlot;
    @FXML private VBox discoveryCandidates;
    @FXML private BorderPane accountShell;
    @FXML private HBox workspaceNav;
    @FXML private VBox accountContent, homePane, profilePane, accountMessageSlot, profileSummary, profileEditor;
    @FXML private TextField serverAddress, serverPort, loginUsername, registerDisplayName, registerUsername;
    @FXML private PasswordField loginPassword, registerPassword;
    @FXML private TextField profileDisplayName, profileUniversity, profileFaculty, profileDepartment,
            profileStudyProgram, profileEntryYear;
    @FXML private TextArea profileBio;
    @FXML private Button connectButton, loginButton, registerButton, changeServerButton;
    @FXML private Button homeNav, exploreNav, myOrdersNav, messagesNav, notificationsNav, saveProfileButton;
    @FXML private MenuButton accountMenu;
    private Button editProfileButton;
    @FXML private Label accountPageTitle, flowMessage, connectionStatus, activityText;
    @FXML private Region statusDot;
    @FXML private ProgressIndicator loadingIndicator;
    private final AuthenticationService service;
    private final DiscoveryLookup discoveryLookup;
    private final SessionEpoch epoch = new SessionEpoch();
    private MarketplaceController marketplace;
    private Connection connection;
    private ServerEndpoint endpoint;
    private UserProfile profile;
    private Page page = Page.CONNECT;
    private Work pending;
    private boolean closed;
    private final ExecutorService discoveryWorker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "nitipyuk-udp-discovery"); thread.setDaemon(true); return thread;
    });
    private Runnable screenChanged = () -> { };

    public AuthenticationController() {
        this(new AuthenticationService(TcpClientConfig.defaults()), UdpDiscoveryClient::discover);
    }

    AuthenticationController(AuthenticationService service) {
        this(service, UdpDiscoveryClient::discover);
    }

    AuthenticationController(DiscoveryLookup discoveryLookup) {
        this(new AuthenticationService(TcpClientConfig.defaults()), discoveryLookup);
    }

    AuthenticationController(AuthenticationService service, DiscoveryLookup discoveryLookup) {
        this.service = Objects.requireNonNull(service, "service");
        this.discoveryLookup = Objects.requireNonNull(discoveryLookup, "discoveryLookup");
    }

    @FXML
    private void initialize() throws IOException {
        guestCard.setMaxHeight(Region.USE_PREF_SIZE);
        guestBrand.getChildren().setAll(new BrandSvgView(BrandSvgView.PRIMARY_WORDMARK, 160, 49));
        BrandSvgView wordmark = new BrandSvgView(BrandSvgView.PRIMARY_WORDMARK, 146, 43);
        BrandSvgView icon = new BrandSvgView(BrandSvgView.APP_ICON, 33, 33);
        sidebarBrand.getChildren().setAll(wordmark, icon);

        marketplace = new MarketplaceController(this::marketplacePresentationChanged);
        homePane.getChildren().setAll(marketplace.view());

        navigationIcon(homeNav, "Beranda", "home");
        navigationIcon(exploreNav, "Jelajahi", "search");
        navigationIcon(myOrdersNav, "Pesanan Saya", "bag");
        navigationIcon(messagesNav, "Pesan", "chat");
        navigationIcon(notificationsNav, "Notifikasi", "bell");
        accountMenu.setGraphic(new IconGlyph("user", "#615B54"));
        accountMenu.getItems().get(0).setGraphic(new IconGlyph("user", "#615B54"));
        accountMenu.getItems().get(1).setGraphic(new IconGlyph("arrow-right", "#615B54"));
        marketplace.bindViewportHeight(Bindings.createDoubleBinding(
                () -> accountScroll.getViewportBounds().getHeight(), accountScroll.viewportBoundsProperty()));
        accountShell.widthProperty().addListener((source, old, width) ->
                setCompact(width.doubleValue() < 1030, wordmark, icon));

        connectPane.disableProperty().bind(loadingIndicator.visibleProperty());
        loginPane.disableProperty().bind(loadingIndicator.visibleProperty());
        registerPane.disableProperty().bind(loadingIndicator.visibleProperty());
        accountContent.disableProperty().bind(loadingIndicator.visibleProperty());
        homeNav.disableProperty().bind(loadingIndicator.visibleProperty());
        exploreNav.disableProperty().bind(loadingIndicator.visibleProperty());
        myOrdersNav.disableProperty().bind(loadingIndicator.visibleProperty());
        messagesNav.disableProperty().bind(loadingIndicator.visibleProperty());
        notificationsNav.disableProperty().bind(loadingIndicator.visibleProperty());
        accountMenu.getItems().getFirst().disableProperty().bind(loadingIndicator.visibleProperty());

        for (TextField field : List.of(serverAddress, serverPort, loginUsername, loginPassword, registerDisplayName,
                registerUsername, registerPassword, profileDisplayName, profileUniversity, profileFaculty,
                profileDepartment, profileStudyProgram, profileEntryYear)) {
            field.textProperty().addListener((source, old, newValue) -> {
                field.pseudoClassStateChanged(INVALID, false);
                field.setAccessibleHelp(null);
            });
        }
        profileBio.textProperty().addListener((source, old, newValue) -> {
            profileBio.pseudoClassStateChanged(INVALID, false);
            profileBio.setAccessibleHelp(null);
        });
        bindDefault(connectButton, connectPane);
        bindDefault(loginButton, loginPane);
        bindDefault(registerButton, registerPane);
        bindDefault(saveProfileButton, profileEditor);
        show(Page.CONNECT);
    }

    void requestInitialFocus() {
        focus(serverAddress);
    }

    void onScreenChange(Runnable handler) {
        screenChanged = handler;
    }

    boolean passwordEntered() {
        return !loginPassword.getText().isEmpty() || !registerPassword.getText().isEmpty();
    }

    String captureState() {
        if (page == Page.HOME && marketplace != null) {
            return "home-" + marketplace.captureState();
        }
        String stage = page.name().toLowerCase(Locale.ROOT);
        return pending == null ? stage : stage + "-" + pending.name().toLowerCase(Locale.ROOT);
    }

    @FXML
    private void connect() {
        if (pending != null || page != Page.CONNECT) {
            return;
        }
        ServerEndpoint endpoint;
        try {
            endpoint = ServerEndpoint.parse(serverAddress.getText(), serverPort.getText());
        } catch (IllegalArgumentException error) {
            invalid(error.getMessage().startsWith("Masukkan port") ? serverPort : serverAddress, error.getMessage());
            return;
        }
        long submitted = start(Work.CONNECT);
        complete(submitted, service.connect(endpoint), (opened, failure) -> {
            finish();
            if (failure != null) {
                message(CONNECTION_ERROR, true);
                focus(serverAddress);
                return;
            }
            connection = opened;
            this.endpoint = endpoint;
            opened.termination().whenComplete((ignored, reason) -> Platform.runLater(() -> {
                if (!closed && connection == opened) {
                    loseConnection();
                }
            }));
            show(Page.LOGIN);
            focus(loginUsername);
        });
    }

    @FXML
    private void discoverServers() {
        if (pending != null || page != Page.CONNECT) return;
        long submitted = start(Work.DISCOVERY);
        discoveryCandidates.getChildren().setAll(discoveryMessageLabel("Mencari server di jaringan privat…"));
        complete(submitted, CompletableFuture.supplyAsync(() -> {
            try { return discoveryLookup.discover(Duration.ofSeconds(2)); }
            catch (IOException failure) { throw new CompletionException(failure); }
        }, discoveryWorker), (candidates, failure) -> {
            finish();
            discoveryCandidates.getChildren().clear();
            if (failure != null) {
                discoveryCandidates.getChildren().add(discoveryMessageLabel(
                        "Pencarian belum berhasil. Masukkan alamat IP dan port secara manual."));
                message("Pencarian server gagal. Alamat manual tetap tersedia.", true);
                return;
            }
            if (candidates.isEmpty()) {
                discoveryCandidates.getChildren().add(discoveryMessageLabel(
                        "Server tidak ditemukan. Masukkan alamat IP dan port secara manual."));
                return;
            }
            discoveryCandidates.getChildren().add(discoveryMessageLabel(
                    "Pilih server tepercaya untuk mengisi alamat."));
            for (ServerCandidate candidate : candidates) {
                Button option = new Button(candidate.endpointLabel());
                option.setAccessibleText("Gunakan alamat server yang ditemukan " + candidate.endpointLabel());
                option.getStyleClass().add("button-outline"); option.setMaxWidth(Double.MAX_VALUE);
                option.setOnAction(event -> {
                    serverAddress.setText(candidate.address().getHostAddress());
                    serverPort.setText(Integer.toString(candidate.tcpPort()));
                    message("Alamat siap. Tekan Hubungkan untuk verifikasi server.", false);
                    focus(connectButton);
                });
                discoveryCandidates.getChildren().add(option);
            }
        });
    }

    @FXML
    private void showRegistration() {
        if (pending == null && connection != null && page == Page.LOGIN) {
            epoch.advance();
            loginPassword.clear();
            clearMessage();
            show(Page.REGISTER);
            focus(registerDisplayName);
        }
    }

    @FXML
    private void showLogin() {
        if (pending == null && connection != null && page == Page.REGISTER) {
            epoch.advance();
            registerPassword.clear();
            clearMessage();
            show(Page.LOGIN);
            focus(loginUsername);
        }
    }

    @FXML
    private void register() {
        if (pending != null || connection == null || page != Page.REGISTER) {
            return;
        }
        String password = registerPassword.getText();
        registerPassword.clear();
        String displayName = validate(registerDisplayName, AuthInput::displayName);
        String username = displayName == null ? null : validate(registerUsername, AuthInput::username);
        if (username == null || !validatePassword(registerPassword, password)) {
            return;
        }
        long submitted = start(Work.REGISTER);
        complete(submitted, connection.register(username, displayName, password), (created, failure) -> {
            if (failure != null) {
                ProtocolErrorCode code = code(failure);
                if (code == ProtocolErrorCode.USERNAME_TAKEN) {
                    finish();
                    message("Username sudah digunakan. Jika ini akunmu, pilih Masuk.", true);
                    focus(registerUsername);
                } else if (definiteAuthRejection(code)) {
                    finish();
                    message(rejectionMessage(code), true);
                    focus(registerPassword);
                } else {
                    loseConnection();
                }
                return;
            }
            finish();
            registerDisplayName.clear();
            registerUsername.clear();
            loginUsername.setText(created.username());
            show(Page.LOGIN);
            message("Akun berhasil dibuat. Masuk dengan password yang baru kamu daftarkan.", false);
            focus(loginPassword);
        });
    }

    @FXML
    private void login() {
        if (pending != null || connection == null || page != Page.LOGIN) {
            return;
        }
        String password = loginPassword.getText();
        loginPassword.clear();
        String username = validate(loginUsername, AuthInput::username);
        if (username == null || !validatePassword(loginPassword, password)) {
            return;
        }
        Connection opened = connection;
        long submitted = start(Work.LOGIN);
        complete(submitted, opened.login(username, password), (authenticated, failure) -> {
            if (failure != null) {
                ProtocolErrorCode code = code(failure);
                if (definiteAuthRejection(code) || code == ProtocolErrorCode.INVALID_CREDENTIALS) {
                    finish();
                    message(code == ProtocolErrorCode.INVALID_CREDENTIALS
                            ? "Username atau password tidak sesuai." : rejectionMessage(code), true);
                    focus(loginPassword);
                } else {
                    loseConnection();
                }
                return;
            }
            // Only the active connection can refresh a successful login into the authenticated workspace.
            pending = Work.SYNC;
            renderStatus();
            complete(submitted, opened.getProfile(), (canonical, refreshFailure) -> {
                if (refreshFailure != null || !sameIdentity(authenticated, canonical)) {
                    loseConnection();
                    return;
                }
                finish();
                marketplace.setSession(opened, canonical, endpoint);
                setProfile(canonical);
                show(Page.HOME);
                focus(homeNav);
            });
        });
    }

    @FXML
    private void openHome() {
        if (profile != null && pending == null) {
            epoch.advance();
            clearMessage();
            marketplace.showDashboard();
            if (page != Page.HOME) {
                show(Page.HOME);
            }
            focus(homeNav);
        }
    }

    @FXML
    private void openExplore() {
        if (profile != null && pending == null) {
            epoch.advance();
            clearMessage();
            marketplace.showExplore();
            if (page != Page.HOME) {
                show(Page.HOME);
            }
            focus(exploreNav);
        }
    }

    @FXML
    private void openMyOrders() {
        if (profile != null && pending == null) {
            epoch.advance();
            clearMessage();
            marketplace.showMyOrders();
            if (page != Page.HOME) {
                show(Page.HOME);
            }
            focus(myOrdersNav);
        }
    }

    @FXML private void openMessages() { openMarketplaceSection(marketplace::showMessages, messagesNav); }
    @FXML private void openNotifications() { openMarketplaceSection(marketplace::showNotifications, notificationsNav); }

    private void openMarketplaceSection(Runnable action, Button nav) {
        if (profile != null && pending == null) {
            epoch.advance(); clearMessage();
            if (page != Page.HOME) show(Page.HOME);
            action.run();
            focus(nav);
        }
    }

    @FXML
    private void openProfile() {
        if (profile != null && pending == null) {
            epoch.advance();
            clearMessage();
            setProfileEditing(false);
            show(Page.PROFILE);
            refreshProfile();
        }
    }

    private void beginProfileEdit() {
        if (profile == null || pending != null || page != Page.PROFILE) return;
        populateProfileEditor(profile);
        clearMessage();
        setProfileEditing(true);
        focus(profileDisplayName);
    }

    @FXML
    private void cancelProfileEdit() {
        setProfileEditing(false);
        clearMessage();
        focus(editProfileButton);
    }

    private void setProfileEditing(boolean editing) {
        manage(profileEditor, editing);
        manage(profileSummary, !editing);
    }

    private void refreshProfile() {
        if (profile != null && pending == null && page == Page.PROFILE) {
            profileRequest(Work.PROFILE_READ, connection.getProfile());
        }
    }

    @FXML
    private void saveProfile() {
        if (profile != null && pending == null && page == Page.PROFILE && profileEditor.isVisible()) {
            String displayName = validate(profileDisplayName, AuthInput::displayName);
            if (displayName == null) return;
            OptionalProfileField university = optionalProfileField(profileUniversity, 120, "Universitas");
            if (!university.valid()) return;
            OptionalProfileField faculty = optionalProfileField(profileFaculty, 120, "Fakultas");
            if (!faculty.valid()) return;
            OptionalProfileField department = optionalProfileField(profileDepartment, 120, "Departemen");
            if (!department.valid()) return;
            OptionalProfileField studyProgram = optionalProfileField(profileStudyProgram, 120, "Program studi");
            if (!studyProgram.valid()) return;
            Integer entryYear;
            try {
                entryYear = AuthInput.entryYear(profileEntryYear.getText());
            } catch (IllegalArgumentException error) {
                invalid(profileEntryYear, error.getMessage());
                return;
            }
            String bio;
            try {
                bio = AuthInput.optionalProfileText(profileBio.getText(), 280, "Bio singkat", true);
            } catch (IllegalArgumentException error) {
                invalid(profileBio, error.getMessage());
                return;
            }
            ProfileUpdate update = new ProfileUpdate(displayName, university.value(), faculty.value(),
                    department.value(), studyProgram.value(),
                    entryYear, bio);
            profileRequest(Work.PROFILE_SAVE, connection.updateProfile(update));
        }
    }

    private OptionalProfileField optionalProfileField(TextField field, int maxLength, String label) {
        try {
            return new OptionalProfileField(AuthInput.optionalProfileText(field.getText(), maxLength, label, false), true);
        } catch (IllegalArgumentException error) {
            invalid(field, error.getMessage());
            return new OptionalProfileField(null, false);
        }
    }

    private void profileRequest(Work work, CompletableFuture<UserProfile> request) {
        UserProfile expected = profile;
        long submitted = start(work);
        complete(submitted, request, (canonical, failure) -> {
            if (failure != null) {
                ProtocolErrorCode code = code(failure);
                if (code == ProtocolErrorCode.AUTH_REQUIRED
                        || code == null || code == ProtocolErrorCode.INTERNAL_ERROR) {
                    loseConnection();
                } else {
                    finish();
                    message(rejectionMessage(code), true);
                    focus(work == Work.PROFILE_SAVE ? profileDisplayName : editProfileButton);
                }
                return;
            }
            if (!sameIdentity(expected, canonical)) {
                loseConnection();
                return;
            }
            finish();
            setProfile(canonical);
            if (work == Work.PROFILE_SAVE) {
                setProfileEditing(false);
                message("Perubahan profil tersimpan.", false);
            }
            focus(editProfileButton);
        });
    }

    @FXML
    private void logout() {
        if (connection == null || profile == null) {
            return;
        }
        Connection opened = connection;
        clearIdentity();
        long submitted = start(Work.LOGOUT);
        show(Page.LOGIN);
        complete(submitted, opened.logout(), (ignored, failure) -> {
            if (failure != null) {
                loseConnection();
                return;
            }
            finish();
            message("Kamu sudah keluar dari akun.", false);
            focus(loginUsername);
        });
    }

    @FXML
    private void changeServer() {
        if (pending == Work.REGISTER || pending == Work.PROFILE_SAVE) {
            loseConnection();
        } else {
            disconnect(null, false);
        }
    }

    private long start(Work work) {
        long submitted = epoch.advance();
        clearMessage();
        pending = work;
        renderStatus();
        return submitted;
    }

    private void finish() {
        pending = null;
        renderStatus();
    }

    private <T> void complete(long submitted, CompletableFuture<T> future, BiConsumer<T, Throwable> callback) {
        future.whenComplete((result, failure) -> Platform.runLater(() -> {
            if (!closed && epoch.accepts(submitted)) {
                callback.accept(result, failure);
            } else if (result instanceof Connection stale) {
                stale.disconnect();
            }
        }));
    }

    private void loseConnection() {
        String text = pending == Work.REGISTER ? REGISTRATION_UNKNOWN
                : pending == Work.PROFILE_SAVE ? EDIT_UNKNOWN : CONNECTION_LOST;
        disconnect(text, true);
    }

    private void disconnect(String text, boolean error) {
        epoch.advance();
        Connection old = connection;
        connection = null;
        pending = null;
        clearIdentity();
        loginPassword.clear();
        registerPassword.clear();
        if (old != null) {
            old.disconnect();
        }
        show(Page.CONNECT);
        clearMessage();
        if (text != null) {
            message(text, error);
        }
        focus(serverAddress);
    }

    private void show(Page next) {
        page = next;
        boolean account = next == Page.HOME || next == Page.PROFILE;
        manage(guestHeader, !account);
        manage(guestScroll, !account);
        manage(connectPane, next == Page.CONNECT);
        manage(loginPane, next == Page.LOGIN);
        manage(registerPane, next == Page.REGISTER);
        manage(changeServerButton, next == Page.LOGIN || next == Page.REGISTER);
        manage(accountShell, account);
        manage(homePane, next == Page.HOME);
        manage(profilePane, next == Page.PROFILE);
        guestMessageSlot.getChildren().remove(messageBar);
        accountMessageSlot.getChildren().remove(messageBar);
        (account ? accountMessageSlot : guestMessageSlot).getChildren().add(messageBar);
        manage(messageBar.getParent(), messageBar.isVisible());
        accountPageTitle.setText(next == Page.PROFILE ? "Profil" : marketplace.currentTitle());
        MarketplaceController.Section section = marketplace.currentSection();
        select(homeNav, next == Page.HOME && section == MarketplaceController.Section.DASHBOARD);
        select(exploreNav, next == Page.HOME && section == MarketplaceController.Section.EXPLORE);
        select(myOrdersNav, next == Page.HOME && section == MarketplaceController.Section.MY_ORDERS);
        select(messagesNav, next == Page.HOME && section == MarketplaceController.Section.MESSAGES);
        select(notificationsNav, next == Page.HOME && section == MarketplaceController.Section.NOTIFICATIONS);
        accountMenu.pseudoClassStateChanged(PseudoClass.getPseudoClass("profile-active"), next == Page.PROFILE);
        updatePageHeading();
        renderStatus();
        screenChanged.run();
    }

    private void renderStatus() {
        manage(loadingIndicator, pending != null);
        manage(activityText, pending != null);
        activityText.setText(pending == null ? "" : pending.label);
        boolean ready = profile != null && pending != Work.LOGOUT;
        statusDot.pseudoClassStateChanged(CONNECTED, ready);
        statusDot.pseudoClassStateChanged(PENDING, pending != null && !ready);
        connectionStatus.setText(ready ? "Terhubung" : pending == Work.CONNECT ? "Menghubungkan"
                : connection != null ? "Perlu masuk" : "Belum terhubung");
    }

    private void setProfile(UserProfile canonical) {
        profile = canonical;
        updateAccountMenu(workspaceNav.getStyleClass().contains("compact"));
        renderProfileSummary(canonical);
        populateProfileEditor(canonical);
        if (marketplace != null) {
            marketplace.setProfile(canonical);
        }
    }

    private void populateProfileEditor(UserProfile canonical) {
        profileDisplayName.setText(canonical.displayName());
        profileUniversity.setText(Objects.requireNonNullElse(canonical.university(), ""));
        profileFaculty.setText(Objects.requireNonNullElse(canonical.faculty(), ""));
        profileDepartment.setText(Objects.requireNonNullElse(canonical.department(), ""));
        profileStudyProgram.setText(Objects.requireNonNullElse(canonical.studyProgram(), ""));
        profileEntryYear.setText(canonical.entryYear() == null ? "" : canonical.entryYear().toString());
        profileBio.setText(Objects.requireNonNullElse(canonical.bio(), ""));
    }

    private void renderProfileSummary(UserProfile canonical) {
        Label name = profileLabel(canonical.displayName(), "profile-identity");
        Label username = profileLabel("@" + canonical.username(), "body-secondary");
        VBox identity = new VBox(4, name, username);
        HBox.setHgrow(identity, javafx.scene.layout.Priority.ALWAYS);
        editProfileButton = new Button("Ubah profil");
        editProfileButton.setId("editProfileButton");
        editProfileButton.getStyleClass().add("button-outline");
        editProfileButton.setOnAction(event -> beginProfileEdit());
        HBox heading = new HBox(16, new ParticipantBadge(canonical.displayName()), identity, editProfileButton);
        heading.setAlignment(Pos.CENTER_LEFT);
        heading.getStyleClass().add("profile-summary-heading");

        GridPane facts = new GridPane();
        facts.setHgap(24);
        facts.setVgap(12);
        for (int index = 0; index < 2; index++) {
            ColumnConstraints column = new ColumnConstraints();
            column.setPercentWidth(50);
            facts.getColumnConstraints().add(column);
        }
        facts.add(profileFact("Universitas", canonical.university()), 0, 0);
        facts.add(profileFact("Fakultas", canonical.faculty()), 1, 0);
        facts.add(profileFact("Departemen", canonical.department()), 0, 1);
        facts.add(profileFact("Program studi", canonical.studyProgram()), 1, 1);
        facts.add(profileFact("Tahun masuk", Objects.toString(canonical.entryYear(), null)), 0, 2);
        VBox bio = profileFact("Tentang saya", canonical.bio());
        bio.setId("profileSummaryBio");
        profileSummary.getChildren().setAll(heading,
                profileLabel("Akademik · Hanya untukmu", "editorial-kicker"), facts, bio);
    }

    private static VBox profileFact(String caption, String value) {
        VBox fact = new VBox(4, profileLabel(caption, "field-hint"),
                profileLabel(Objects.requireNonNullElse(value, "Belum diisi"), "profile-value"));
        fact.getStyleClass().add("profile-fact");
        return fact;
    }

    private static Label profileLabel(String value, String style) {
        Label label = new Label(value);
        label.setWrapText(true);
        label.getStyleClass().add(style);
        return label;
    }

    private void clearIdentity() {
        profile = null;
        if (marketplace != null) {
            marketplace.clearSession();
        }
        profileSummary.getChildren().clear();
        setProfileEditing(false);
        updateAccountMenu(false);
        profileDisplayName.clear();
        profileUniversity.clear();
        profileFaculty.clear();
        profileDepartment.clear();
        profileStudyProgram.clear();
        profileEntryYear.clear();
        profileBio.clear();
    }

    private void clearMessage() {
        message("", false);
    }

    private void message(String text, boolean error) {
        flowMessage.setText(text);
        flowMessage.setAccessibleText(text);
        flowMessage.notifyAccessibleAttributeChanged(AccessibleAttribute.TEXT);
        messageBar.pseudoClassStateChanged(ERROR, error);
        manage(messageBar, !text.isEmpty());
        manage(messageBar.getParent(), !text.isEmpty());
    }

    private String validate(TextField field, Function<String, String> validator) {
        try {
            return validator.apply(field.getText());
        } catch (IllegalArgumentException error) {
            invalid(field, error.getMessage());
            return null;
        }
    }

    private boolean validatePassword(PasswordField field, String password) {
        try {
            AuthInput.validatePassword(password);
            return true;
        } catch (IllegalArgumentException error) {
            invalid(field, error.getMessage());
            return false;
        }
    }

    private void invalid(TextField field, String detail) {
        field.pseudoClassStateChanged(INVALID, true);
        field.setAccessibleHelp(detail);
        message(field.getAccessibleText() + ": " + detail, true);
        focus(field);
    }

    private void invalid(TextArea field, String detail) {
        field.pseudoClassStateChanged(INVALID, true);
        field.setAccessibleHelp(detail);
        message("Bio singkat: " + detail, true);
        focus(field);
    }

    private void focus(Node node) {
        long submitted = epoch.current();
        Platform.runLater(() -> {
            if (!closed && epoch.accepts(submitted) && node.isVisible() && !node.isDisabled()) {
                node.requestFocus();
            }
        });
    }

    private static void bindDefault(Button button, Node pane) {
        button.defaultButtonProperty().bind(Bindings.and(pane.visibleProperty(), button.disabledProperty().not()));
    }

    private static void navigationIcon(Button button, String text, String glyph) {
        button.setAccessibleText(text);
        button.setTooltip(new Tooltip(text));
        button.setGraphic(new IconGlyph(glyph, "#615B54"));
    }

    private static void select(Button button, boolean selected) {
        button.getStyleClass().remove("active");
        if (selected) {
            button.getStyleClass().add("active");
        }
        ((IconGlyph) button.getGraphic()).setColor(selected ? "#8D3021" : "#615B54");
    }

    private void setCompact(boolean compact, BrandSvgView wordmark, BrandSvgView icon) {
        workspaceNav.getStyleClass().remove("compact");
        if (compact) workspaceNav.getStyleClass().add("compact");
        manage(wordmark, !compact);
        manage(icon, compact);
        for (Button nav : List.of(homeNav, exploreNav, myOrdersNav, messagesNav, notificationsNav)) {
            nav.setText(compact ? "" : nav.getAccessibleText());
            nav.setContentDisplay(compact ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.LEFT);
            nav.setAlignment(Pos.CENTER);
        }
        updateAccountMenu(compact);
        accountHeading.getStyleClass().remove("compact-heading");
        if (compact) accountHeading.getStyleClass().add("compact-heading");
        accountContent.getStyleClass().remove("compact-page");
        if (compact) {
            accountContent.getStyleClass().add("compact-page");
        }
    }

    private void updateAccountMenu(boolean compact) {
        accountMenu.setText(compact ? "" : profile == null ? "Akun" : profile.displayName());
        accountMenu.setContentDisplay(compact ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.LEFT);
    }

    private void updatePageHeading() {
        String route = marketplace.captureState();
        manage(accountHeading, page == Page.PROFILE || !List.of("dashboard", "explore").contains(route));
    }

    private static void manage(Node node, boolean active) {
        node.setManaged(active);
        node.setVisible(active);
    }

    private static boolean sameIdentity(UserProfile expected, UserProfile response) {
        return response != null && expected.id().equals(response.id()) && expected.username().equals(response.username());
    }

    private static ProtocolErrorCode code(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause instanceof AuthenticationService.Rejected rejected ? rejected.code() : null;
    }

    private static boolean definiteAuthRejection(ProtocolErrorCode code) {
        return code == ProtocolErrorCode.INVALID_REQUEST || code == ProtocolErrorCode.AUTH_RATE_LIMITED
                || code == ProtocolErrorCode.SERVER_BUSY;
    }

    private static String rejectionMessage(ProtocolErrorCode code) {
        return code == ProtocolErrorCode.AUTH_RATE_LIMITED ? "Terlalu banyak percobaan. Tunggu sebentar, lalu coba lagi."
                : code == ProtocolErrorCode.SERVER_BUSY ? "Server sedang sibuk. Coba lagi sebentar lagi."
                : "Server menolak permintaan. Periksa isian dan coba lagi.";
    }

    @Override
    public void close() {
        closed = true;
        epoch.advance();
        connection = null;
        loginPassword.clear();
        registerPassword.clear();
        clearIdentity();
        if (marketplace != null) {
            marketplace.close();
        }
        discoveryWorker.shutdownNow();
        service.close();
    }

    void setOwnerWindow(javafx.stage.Window owner) {
        marketplace.setOwnerWindow(owner);
    }

    private void marketplacePresentationChanged(Presentation presentation) {
        if (closed || profile == null || page != Page.HOME) {
            return;
        }
        accountPageTitle.setText(presentation.title());
        updatePageHeading();
        select(homeNav, presentation.selectedSection() == MarketplaceController.Section.DASHBOARD);
        select(exploreNav, presentation.selectedSection() == MarketplaceController.Section.EXPLORE);
        select(myOrdersNav, presentation.selectedSection() == MarketplaceController.Section.MY_ORDERS);
        select(messagesNav, presentation.selectedSection() == MarketplaceController.Section.MESSAGES);
        select(notificationsNav, presentation.selectedSection() == MarketplaceController.Section.NOTIFICATIONS);
        screenChanged.run();
    }

    private static Label discoveryMessageLabel(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        return label;
    }

    private record OptionalProfileField(String value, boolean valid) { }

    private enum Page { CONNECT, LOGIN, REGISTER, HOME, PROFILE }

    private enum Work {
        CONNECT("Mencoba terhubung ke server…"),
        DISCOVERY("Mencari server di jaringan privat…"),
        REGISTER("Mendaftarkan akun…"),
        LOGIN("Memeriksa username dan password…"),
        SYNC("Memuat profil…"),
        PROFILE_READ("Memuat profil…"),
        PROFILE_SAVE("Menyimpan perubahan profil…"),
        LOGOUT("Mengakhiri sesi…");

        private final String label;

        Work(String label) {
            this.label = label;
        }
    }

    @FunctionalInterface
    interface DiscoveryLookup {
        List<ServerCandidate> discover(Duration timeout) throws IOException;
    }
}
