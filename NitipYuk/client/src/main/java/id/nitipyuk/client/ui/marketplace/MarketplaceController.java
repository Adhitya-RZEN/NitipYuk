package id.nitipyuk.client.ui.marketplace;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import id.nitipyuk.client.auth.AuthenticationService;
import id.nitipyuk.client.auth.ServerEndpoint;
import id.nitipyuk.client.order.MutationReceipt;
import id.nitipyuk.client.order.OperationStatus;
import id.nitipyuk.client.order.OrderClientService;
import id.nitipyuk.client.order.OrderPage;
import id.nitipyuk.client.order.PendingMutationRegistry;
import id.nitipyuk.client.order.PendingOrderMutation;
import id.nitipyuk.client.ui.IconGlyph;
import id.nitipyuk.client.ui.ParticipantBadge;
import id.nitipyuk.shared.auth.UserProfile;
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.order.DashboardSummary;
import id.nitipyuk.shared.order.OrderHistoryEntry;
import id.nitipyuk.shared.order.OrderListItem;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.order.OrderSummary;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.P1Actions;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ObservableDoubleValue;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.Separator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.stage.Window;
import javafx.stage.FileChooser;
import javafx.stage.FileChooser.ExtensionFilter;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Production order workspace. It sends only server-backed actions; preview fixtures are not imported. */
public final class MarketplaceController implements AutoCloseable {
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("invalid");
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");
    private static final int PAGE_SIZE = 10;
    private static final int MESSAGE_PAGE_SIZE = 4;
    private static final int EVENT_MESSAGE = 1;
    private static final int EVENT_ORDER = 1 << 1;
    private static final int EVENT_MARKETPLACE = 1 << 2;
    private static final DateTimeFormatter LOCAL_DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("id-ID"));
    private static final NumberFormat RUPIAH = NumberFormat.getIntegerInstance(Locale.forLanguageTag("id-ID"));
    private static final String VERSION_CONFLICT_NOTICE = "Titipan berubah. Muat ulang sebelum melanjutkan.";
    private static final String VERSION_CONFLICT_REFRESHED_NOTICE =
            "Titipan berubah. Data terbaru sudah dimuat. Periksa informasi sebelum melanjutkan.";

    private final VBox view = new VBox(16);
    private final FlowPane recoveryBanner = new FlowPane(10, 10);
    private final Label recoveryText = new Label();
    private final Button checkOutcomeButton = new Button("Periksa hasil");
    private final Button retryOperationButton = new Button("Ulangi tindakan tersimpan");
    private final HBox activityRow = new HBox(9);
    private final ProgressIndicator loading = new ProgressIndicator();
    private final Label activity = new Label();
    private String exploreQuery = "";
    private final DoubleProperty viewportHeight = new SimpleDoubleProperty(560);
    private final VBox screenBody = new VBox(16);
    private final Consumer<Presentation> presentationChanged;
    private AuthenticationService.Connection connection;
    private ServerEndpoint endpoint;
    private UserProfile profile;
    private OrderClientService orders;
    private final PendingMutationRegistry pendingMutations = new PendingMutationRegistry();
    private OrderSummary selectedOrder;
    private UUID detailRequestId;
    private String detailNoticeToRestore;
    private boolean detailNoticeToRestoreIsError;
    private Screen currentScreen = Screen.DASHBOARD;
    private Screen returnScreen = Screen.EXPLORE;
    private Screen listOrigin = Screen.EXPLORE;
    private OrderClientService.Scope orderScope = OrderClientService.Scope.ALL;
    private OrderClientService.StatusGroup statusGroup = OrderClientService.StatusGroup.ACTIVE;
    private Section navigationSection = Section.DASHBOARD;
    private int pageIndex;
    private long sessionGeneration;
    private long requestGeneration;
    private long navigationGeneration;
    private boolean busy;
    private boolean operationRequestInFlight;
    private boolean canonicalRefreshRequired;
    private boolean detailReadRetryPending;
    private String notice;
    private boolean noticeIsError;
    private FormDraft draft;
    private Window ownerWindow;
    private UUID selectedMessageOrderId;
    private OrderListItem selectedMessageOrder;
    private PendingMessage pendingMessage;
    private PendingReceiptUpload pendingReceiptUpload;
    private PendingBudgetMutation pendingBudgetMutation;
    private int messagePageIndex;
    private int messagePageCount = 1;
    private JsonObject currentBudgetInfo;
    private UUID budgetLoadingOrderId;
    private long budgetRequestGeneration;
    private boolean budgetLoadFailed;
    private final CoalescedUiEvents serverEvents = new CoalescedUiEvents(Platform::runLater,
            this::handleServerEventEffects);
    private ReceiptFileChooser receiptFileChooser = (chooser, owner, save) ->
            save ? chooser.showSaveDialog(owner) : chooser.showOpenDialog(owner);
    private final ThreadPoolExecutor fileWorker = new ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> {
                Thread thread = new Thread(task, "nitipyuk-m4-file-worker");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    public MarketplaceController(Consumer<Presentation> presentationChanged) {
        this.presentationChanged = Objects.requireNonNull(presentationChanged, "presentationChanged");
        RUPIAH.setGroupingUsed(true);
        buildWorkspace();
        showScreen(Screen.DASHBOARD);
    }

    public Node view() {
        return view;
    }

    public void bindViewportHeight(ObservableDoubleValue height) {
        viewportHeight.bind(height);
    }

    public void setOwnerWindow(Window window) {
        ownerWindow = window;
    }

    public void setSession(AuthenticationService.Connection connection, UserProfile profile, ServerEndpoint endpoint) {
        sessionGeneration++;
        resetServerEventQueue(sessionGeneration);
        requestGeneration++;
        this.connection = Objects.requireNonNull(connection, "connection");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        orders = new OrderClientService(connection, profile.id(), endpoint);
        if (pendingMessage != null && (!pendingMessage.actorId().equals(profile.id())
                || !pendingMessage.endpoint().equals(endpoint))) {
            pendingMessage = null;
        }
        if (pendingReceiptUpload != null && (!pendingReceiptUpload.actorId().equals(profile.id())
                || !pendingReceiptUpload.endpoint().equals(endpoint))) {
            pendingReceiptUpload = null;
        }
        if (pendingBudgetMutation != null && (!pendingBudgetMutation.actorId().equals(profile.id())
                || !pendingBudgetMutation.endpoint().equals(endpoint))) pendingBudgetMutation = null;
        long activeSession = sessionGeneration;
        connection.setEventHandler(event -> enqueueServerEvent(event, activeSession));
        if (draft != null && (!draft.actorId.equals(profile.id()) || !draft.serverEndpoint.equals(endpoint))) {
            draft = null;
        }
        busy = false;
        operationRequestInFlight = false;
        canonicalRefreshRequired = false;
        notice = null;
        renderRecoveryBanner();
        showScreen(Screen.DASHBOARD);
    }

    public void setProfile(UserProfile profile) {
        this.profile = Objects.requireNonNull(profile, "profile");
        if (orders != null && !orders.actorId().equals(profile.id())) {
            clearSession();
        }
        renderRecoveryBanner();
    }

    public void clearSession() {
        sessionGeneration++;
        resetServerEventQueue(sessionGeneration);
        requestGeneration++;
        connection = null;
        profile = null;
        endpoint = null;
        orders = null;
        selectedOrder = null;
        exploreQuery = "";
        detailRequestId = null;
        detailNoticeToRestore = null;
        detailNoticeToRestoreIsError = false;
        detailReadRetryPending = false;
        busy = false;
        screenBody.getChildren().clear();
        setActivity(null);
        operationRequestInFlight = false;
        canonicalRefreshRequired = false;
        renderRecoveryBanner();
    }

    public void showDashboard() {
        showScreen(Screen.DASHBOARD);
    }

    public void showExplore() {
        pageIndex = 0;
        showScreen(Screen.EXPLORE);
    }

    public void showMyOrders() {
        pageIndex = 0;
        showScreen(Screen.MY_ORDERS);
    }

    public void showMessages() {
        selectedMessageOrderId = null;
        showScreen(Screen.MESSAGES);
    }

    public void showNotifications() {
        showScreen(Screen.NOTIFICATIONS);
    }

    public String captureState() {
        return switch (currentScreen) {
            case DASHBOARD -> "dashboard";
            case EXPLORE -> "explore";
            case CREATE -> "order-create";
            case EDIT -> "order-edit";
            case DETAIL -> "order-detail";
            case MY_ORDERS -> "my-orders";
            case HISTORY -> "order-history";
            case MESSAGES -> "messages";
            case NOTIFICATIONS -> "notifications";
        };
    }

    public String currentTitle() {
        return currentScreen.title;
    }

    public Section currentSection() {
        return switch (currentScreen) {
            case DASHBOARD -> Section.DASHBOARD;
            case EXPLORE -> Section.EXPLORE;
            case CREATE, EDIT, DETAIL, HISTORY -> navigationSection;
            case MY_ORDERS -> Section.MY_ORDERS;
            case MESSAGES -> Section.MESSAGES;
            case NOTIFICATIONS -> Section.NOTIFICATIONS;
        };
    }

    private void buildWorkspace() {
        view.getStyleClass().add("market-workspace");
        view.setFillWidth(true);
        recoveryBanner.getStyleClass().add("market-recovery-banner");
        recoveryBanner.setAlignment(Pos.CENTER_LEFT);
        recoveryText.setWrapText(true);
        recoveryText.setMinWidth(0);
        recoveryText.setPrefWidth(420);
        recoveryText.setMaxWidth(520);
        recoveryBanner.widthProperty().addListener((observable, oldWidth, width) -> {
            double available = Math.max(200, width.doubleValue() - 28);
            recoveryText.setPrefWidth(Math.min(520, available));
        });
        checkOutcomeButton.getStyleClass().add("button-outline");
        retryOperationButton.getStyleClass().add("button-primary");
        checkOutcomeButton.setOnAction(event -> checkPendingOutcome());
        retryOperationButton.setOnAction(event -> retryPendingOperation());
        recoveryBanner.getChildren().setAll(recoveryText, checkOutcomeButton, retryOperationButton);
        loading.setMaxSize(18, 18);
        loading.setPrefSize(18, 18);
        loading.setAccessibleText("Memuat data titipan");
        activityRow.setAlignment(Pos.CENTER_LEFT);
        activityRow.getStyleClass().add("market-activity");
        activityRow.getChildren().setAll(loading, activity);
        screenBody.setFillWidth(true);
        view.getChildren().setAll(recoveryBanner, activityRow, screenBody);
        renderRecoveryBanner();
        setActivity(null);
    }

    private void showScreen(Screen screen) {
        if (orders == null && screen != Screen.DASHBOARD) {
            return;
        }
        if (screen != Screen.DETAIL) {
            detailRequestId = null;
            detailNoticeToRestore = null;
            detailNoticeToRestoreIsError = false;
            detailReadRetryPending = false;
        }
        currentScreen = screen;
        if (screen == Screen.DASHBOARD) {
            navigationSection = Section.DASHBOARD;
        } else if (screen == Screen.EXPLORE) {
            navigationSection = Section.EXPLORE;
        } else if (screen == Screen.MY_ORDERS) {
            navigationSection = Section.MY_ORDERS;
        }
        navigationGeneration++;
        requestGeneration++;
        notice = null;
        setActivity(null);
        presentationChanged.accept(new Presentation(screen.title, currentSection(), captureState()));
        renderRecoveryBanner();
        screenBody.getChildren().clear();
        switch (screen) {
            case DASHBOARD -> renderDashboard();
            case EXPLORE -> renderExplore();
            case CREATE -> renderForm(false);
            case EDIT -> renderForm(true);
            case DETAIL -> renderDetail();
            case MY_ORDERS -> renderMyOrders();
            case HISTORY -> renderHistory();
            case MESSAGES -> renderMessages();
            case NOTIFICATIONS -> renderNotifications();
        }
    }

    private void renderDashboard() {
        VBox intro = editorialIntro("Titipan di sekitar kampus",
                "Minta bantuan belanja atau ambil titipan yang sesuai dengan perjalananmu.");
        intro.getChildren().add(buttonRow(primaryButton("Buat titipan", () -> openForm(false)),
                outlineButton("Jelajahi semua", this::showExplore)));
        GridPane metricGrid = responsiveGrid(12, 10, 325, 220);
        metricGrid.getStyleClass().add("editorial-stats");
        Label requested = metricValue("—");
        Label helped = metricValue("—");
        Label available = metricValue("—");
        requested.setId("dashboard-requested-count");
        helped.setId("dashboard-helped-count");
        available.setId("dashboard-available-count");
        metricGrid.add(metricCard("Titipan yang saya minta", requested), 0, 0);
        metricGrid.add(metricCard("Titipan yang saya bantu", helped), 1, 0);
        metricGrid.add(metricCard("Titipan terbuka", available), 2, 0);
        GridPane lead = pairedSections(intro, metricGrid, 780, 55);
        lead.getStyleClass().add("editorial-lead");
        screenBody.getChildren().setAll(lead);

        Label latestHeading = new Label("Penawaran terbaru");
        latestHeading.getStyleClass().add("section-title");
        screenBody.getChildren().add(latestHeading);
        GridPane cards = responsiveGrid(24, 20, 900, 545);
        screenBody.getChildren().add(cards);
        if (!requireSession()) {
            return;
        }
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat ringkasan dan penawaran…");
        CompletableFuture<OrderPage<OrderListItem>> availableRequest = orders.browse(0, 6);
        CompletableFuture<DashboardSummary> summaryRequest = orders.dashboardSummary();
        CompletableFuture.allOf(availableRequest, summaryRequest).whenComplete((ignored, failure) ->
                Platform.runLater(() -> {
                    if (!accepts(session, request)) {
                        return;
                    }
                    setActivity(null);
                    if (failure != null) {
                        showReadFailure(failure);
                        return;
                    }
                    OrderPage<OrderListItem> offerPage = availableRequest.join();
                    DashboardSummary summary = summaryRequest.join();
                    requested.setText(Long.toString(summary.requestedActive()));
                    helped.setText(Long.toString(summary.helpedActive()));
                    available.setText(Long.toString(summary.available()));
                    cards.getChildren().clear();
                    for (OrderListItem item : offerPage.items()) {
                        cards.getChildren().add(orderCard(item, () -> openDetail(item.id(), Screen.DASHBOARD)));
                    }
                    if (offerPage.items().isEmpty()) {
                        screenBody.getChildren().add(emptyState("Belum ada titipan tersedia",
                                "Coba muat ulang nanti, atau buat titipanmu sendiri."));
                    }
                    reflow(cards, cards.getWidth(), 900, 545);
                }));
        reflow(metricGrid, 350, 325, 220);
    }

    private void renderExplore() {
        VBox intro = editorialIntro("Jelajahi titipan",
                "Bandingkan lokasi pembelian, batas waktu, dan imbalan sebelum membuka detail.");
        VBox controls = new VBox(buttonRow(primaryButton("Buat titipan", () -> openForm(false)),
                outlineButton("Muat ulang", () -> loadExplore(pageIndex))));
        controls.setAlignment(Pos.BOTTOM_LEFT);
        GridPane lead = pairedSections(intro, controls, 690, 69);
        lead.getStyleClass().add("editorial-lead");
        TextField search = new TextField(exploreQuery);
        search.setId("exploreSearch");
        search.setAccessibleText("Cari nama titipan atau lokasi");
        search.setPromptText("Cari nama titipan atau lokasi");
        search.setTextFormatter(new javafx.scene.control.TextFormatter<>(change ->
                change.getControlNewText().codePointCount(0, change.getControlNewText().length()) <= 120
                        ? change : null));
        Runnable applySearch = () -> {
            exploreQuery = search.getText().strip();
            loadExplore(0);
            Node field = screenBody.lookup("#exploreSearch");
            if (field != null) field.requestFocus();
        };
        search.setOnAction(event -> applySearch.run());
        HBox.setHgrow(search, Priority.ALWAYS);
        HBox searchBar = new HBox(8, search, outlineButton("Cari", applySearch));
        searchBar.setMaxWidth(580);
        searchBar.setAlignment(Pos.CENTER_LEFT);
        if (!exploreQuery.isBlank()) searchBar.getChildren().add(outlineButton("Hapus pencarian", () -> {
            search.clear();
            applySearch.run();
        }));
        screenBody.getChildren().setAll(lead, searchBar);
        GridPane cards = responsiveGrid(24, 20, 900, 545);
        screenBody.getChildren().add(cards);
        screenBody.getChildren().add(pageControls(() -> loadExplore(Math.max(0, pageIndex - 1)),
                () -> loadExplore(pageIndex + 1)));
        loadExplore(pageIndex, cards);
    }

    private void loadExplore(int page) {
        pageIndex = page;
        showScreen(Screen.EXPLORE);
    }

    private void loadExplore(int page, GridPane cards) {
        if (!requireSession()) {
            return;
        }
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat penawaran…");
        orders.browse(page, PAGE_SIZE, exploreQuery).whenComplete((result, failure) -> Platform.runLater(() -> {
            if (!accepts(session, request)) {
                return;
            }
            setActivity(null);
            if (failure != null) {
                showReadFailure(failure);
                return;
            }
            cards.getChildren().clear();
            for (OrderListItem item : result.items()) {
                cards.getChildren().add(orderCard(item, () -> openDetail(item.id(), Screen.EXPLORE)));
            }
            if (result.items().isEmpty()) {
                screenBody.getChildren().add(emptyState(exploreQuery.isBlank()
                                ? "Belum ada titipan tersedia" : "Tidak ada hasil",
                        exploreQuery.isBlank() ? "Penawaran baru akan muncul di sini setelah dipublikasikan."
                                : "Coba nama barang atau lokasi lain."));
            }
            pageIndex = result.page();
            updatePageControls(result);
            reflow(cards, cards.getWidth(), 900, 545);
        }));
    }

    private void renderMyOrders() {
        screenBody.getChildren().setAll(pageIntro("Pantau titipan yang kamu minta dan yang kamu bantu."));
        FlowPane filters = new FlowPane(12, 10);
        filters.getStyleClass().add("market-filter-row");
        filters.setAlignment(Pos.CENTER_LEFT);
        HBox roles = new HBox(4);
        roles.getStyleClass().add("role-tabs");
        for (OrderClientService.Scope role : OrderClientService.Scope.values()) {
            ToggleButton tab = new ToggleButton(scopeLabel(role));
            tab.setSelected(role == orderScope);
            tab.getStyleClass().add("role-tab");
            tab.setOnAction(event -> {
                if (role == orderScope) {
                    tab.setSelected(true);
                    return;
                }
                orderScope = role;
                pageIndex = 0;
                refreshMyOrders();
                screenBody.lookupAll(".role-tab").stream().filter(node ->
                        node instanceof ToggleButton button && button.isSelected())
                        .findFirst().ifPresent(Node::requestFocus);
            });
            roles.getChildren().add(tab);
        }
        ComboBox<OrderClientService.StatusGroup> group = new ComboBox<>();
        group.getItems().setAll(OrderClientService.StatusGroup.ALL, OrderClientService.StatusGroup.ACTIVE,
                OrderClientService.StatusGroup.HISTORY);
        group.setValue(statusGroup);
        group.setAccessibleText("Kelompok status titipan");
        group.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(OrderClientService.StatusGroup item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : groupLabel(item));
            }
        });
        group.setButtonCell(new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(OrderClientService.StatusGroup item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : groupLabel(item));
            }
        });
        group.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null && newValue != statusGroup) {
                statusGroup = newValue;
                pageIndex = 0;
                refreshMyOrders();
            }
        });
        filters.getChildren().setAll(roles, group, outlineButton("Muat ulang", this::refreshMyOrders));
        screenBody.getChildren().add(filters);
        VBox cards = new VBox(0);
        cards.getStyleClass().add("my-order-list");
        cards.setMaxWidth(Double.MAX_VALUE);
        screenBody.getChildren().add(cards);
        screenBody.getChildren().add(pageControls(() -> loadMyOrders(Math.max(0, pageIndex - 1)),
                () -> loadMyOrders(pageIndex + 1)));
        loadMyOrders(pageIndex, cards);
    }

    private void loadMyOrders(int page) {
        pageIndex = page;
        showScreen(Screen.MY_ORDERS);
    }

    private void refreshMyOrders() {
        pageIndex = 0;
        showScreen(Screen.MY_ORDERS);
    }

    private void loadMyOrders(int page, VBox cards) {
        if (!requireSession()) {
            return;
        }
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat pesananmu…");
        orders.myOrders(page, PAGE_SIZE, orderScope, statusGroup).whenComplete((result, failure) ->
                Platform.runLater(() -> {
                    if (!accepts(session, request)) {
                        return;
                    }
                    setActivity(null);
                    if (failure != null) {
                        showReadFailure(failure);
                        return;
                    }
                    cards.getChildren().clear();
                    for (OrderListItem item : result.items()) {
                        cards.getChildren().add(myOrderRow(item, () -> openDetail(item.id(), Screen.MY_ORDERS)));
                    }
                    if (result.items().isEmpty()) {
                        screenBody.getChildren().add(emptyState(statusGroup == OrderClientService.StatusGroup.HISTORY
                                        ? "Belum ada riwayat titipan" : "Belum ada titipan aktif",
                                "Titipan yang sesuai akan muncul di sini setelah tersimpan di server."));
                    }
                    pageIndex = result.page();
                    updatePageControls(result);
                }));
    }

    private void renderDetail() {
        if (selectedOrder == null) {
            screenBody.getChildren().setAll(pageHeader("Detail titipan", "", outlineButton("Kembali", this::goBack)));
            addNoticeAtTop();
            screenBody.getChildren().add(emptyState("Detail belum tersedia",
                    detailRequestId == null ? "Kembali ke daftar titipan untuk melanjutkan."
                            : "Coba muat ulang atau kembali ke daftar titipan."));
            if (detailRequestId != null) {
                screenBody.getChildren().add(primaryButton("Coba muat ulang", this::retryCurrentRead));
            }
            return;
        }
        OrderSummary order = selectedOrder;
        screenBody.getChildren().setAll(pageHeader(order.title(), "Kode titipan · " + order.publicCode(),
                outlineButton("Kembali", this::goBack)));
        addNoticeAtTop();
        if (canonicalRefreshRequired && notice == null) {
            addInlineNotice("Status belum diperbarui. Muat ulang sebelum melanjutkan.", true);
        }

        Node actions = detailActions(order);
        if (actions != null) screenBody.getChildren().add(actions);
        if (order.runnerId() != null) screenBody.getChildren().add(fulfillmentProgress(order.status()));

        VBox information = detailInformation(order);
        VBox summary = new VBox(14);
        summary.getChildren().add(detailCostSummary(order));
        summary.getChildren().add(budgetPanel(order));
        summary.getChildren().add(receiptPanel(order));
        screenBody.getChildren().add(detailLayout(information, summary));
    }

    private VBox detailInformation(OrderSummary order) {
        VBox card = detailPanel("Informasi titipan");
        Label status = new Label(statusLabel(order.status()));
        status.getStyleClass().addAll("status-pill", statusClass(order.status()));
        status.setAccessibleText("Status titipan: " + statusLabel(order.status()));
        card.getChildren().add(status);

        Label itemHeading = sectionHeading("Barang dan lokasi");
        card.getChildren().add(itemHeading);
        GridPane facts = new GridPane();
        facts.setHgap(18);
        facts.setVgap(14);
        facts.setMaxWidth(Double.MAX_VALUE);
        Node location = labeledValue("Lokasi pembelian", order.purchaseLocation());
        Node deadline = labeledValue("Batas penerimaan", formatDeadline(order.deadlineMs()));
        Node code = labeledValue("Kode titipan", order.publicCode());
        facts.add(location, 0, 0);
        facts.add(deadline, 1, 0);
        facts.add(code, 0, 1, 2, 1);
        reflowDetailFacts(order, facts, facts.getWidth());
        facts.widthProperty().addListener((observable, oldWidth, width) ->
                reflowDetailFacts(order, facts, width.doubleValue()));
        card.getChildren().add(facts);

        if (!order.details().isBlank() || !order.notes().isBlank()) {
            card.getChildren().add(new Separator());
            card.getChildren().add(sectionHeading("Rincian pengantaran"));
            if (!order.details().isBlank()) {
                card.getChildren().add(labeledValue("Barang yang diminta", order.details()));
            }
            if (!order.notes().isBlank()) {
                card.getChildren().add(labeledValue("Catatan untuk runner", order.notes()));
            }
        }
        if (order.privateDeliveryAddress() != null || order.runnerDisplayName() != null) {
            card.getChildren().add(new Separator());
            card.getChildren().add(sectionHeading("Pihak yang bertransaksi"));
            if (order.privateDeliveryAddress() != null) {
                card.getChildren().add(labeledValue("Alamat pengantaran", order.privateDeliveryAddress()));
            }
            if (order.runnerDisplayName() != null) {
                card.getChildren().add(labeledValue("Runner", order.runnerDisplayName()));
            }
        }
        return card;
    }

    private VBox detailCostSummary(OrderSummary order) {
        VBox card = detailPanel("Ringkasan biaya");
        card.getStyleClass().add("market-cost-panel");
        card.getChildren().add(amountSummaryRow("Anggaran belanja", money(order.budgetMinor())));
        card.getChildren().add(amountSummaryRow("Imbalan runner", money(order.feeMinor())));
        card.getChildren().add(new Separator());
        if (order.actualCostMinor() == null) {
            card.getChildren().add(totalSummary("Perkiraan total",
                    money(estimatedTotal(order.budgetMinor(), order.feeMinor()))));
        } else {
            card.getChildren().add(amountSummaryRow("Biaya pembelian aktual", money(order.actualCostMinor())));
            card.getChildren().add(totalSummary("Total akhir",
                    money(finalTotal(order.actualCostMinor(), order.feeMinor()))));
        }
        return card;
    }

    private Node detailActions(OrderSummary order) {
        FlowPane actions = new FlowPane(10, 10);
        actions.setAlignment(Pos.CENTER_LEFT);
        actions.setMaxWidth(Double.MAX_VALUE);
        if (canonicalRefreshRequired) {
            actions.getChildren().add(contextual(outlineButton("Muat ulang dari server", this::refreshCurrentOrder), order));
        } else {
            if (isRequester(order) && order.status() == OrderStatus.OPEN && !isExpired(order)) {
                actions.getChildren().add(contextual(outlineButton("Ubah titipan", () -> openForm(true)), order));
                actions.getChildren().add(contextual(outlineButton("Batalkan titipan", () -> cancel(order)), order));
            } else if (orders != null && !orders.actorId().equals(order.requesterId())
                    && order.status() == OrderStatus.OPEN && !isExpired(order)) {
                actions.getChildren().add(contextual(primaryButton("Ambil titipan", () -> accept(order)), order));
            } else if (isAssignedRunner(order) && order.status() == OrderStatus.ACCEPTED) {
                actions.getChildren().add(contextual(outlineButton("Batalkan penugasan", () -> cancel(order)), order));
            } else if (isAssignedRunner(order) && order.status() == OrderStatus.PURCHASING) {
                actions.getChildren().add(contextual(
                        outlineButton("Batalkan jika pembelian gagal", () -> cancel(order)), order));
            }
            if (isAssignedRunner(order)) {
                switch (order.status()) {
                    case ACCEPTED -> actions.getChildren().add(contextual(primaryButton(
                            "Mulai pembelian", () -> transition(order, OrderStatus.PURCHASING, null)), order));
                    case PURCHASING -> actions.getChildren().add(contextual(primaryButton(
                            "Catat pembelian & mulai antar", () -> recordPurchase(order)), order));
                    case DELIVERING -> actions.getChildren().add(contextual(primaryButton(
                            "Tandai sudah diserahkan", () -> transition(order, OrderStatus.DELIVERED, null)), order));
                    default -> { }
                }
            }
            if (isRequester(order) && order.status() == OrderStatus.DELIVERED) {
                actions.getChildren().add(contextual(
                        primaryButton("Konfirmasi sudah diterima", () -> confirmReceived(order)), order));
            }
            if (isParticipant(order)) {
                actions.getChildren().add(contextual(outlineButton("Lihat riwayat", () -> openHistory(order)), order));
                if (order.runnerId() != null) {
                    actions.getChildren().add(contextual(outlineButton("Buka percakapan", () -> openConversation(order)), order));
                }
            }
        }
        if (actions.getChildren().isEmpty()) {
            return null;
        }
        VBox panel = detailPanel("Tindakan");
        panel.getChildren().add(actions);
        return panel;
    }

    private void openConversation(OrderSummary order) {
        selectedMessageOrder = messageOrderItem(order);
        selectedMessageOrderId = order.id();
        showScreen(Screen.MESSAGES);
    }

    private Node receiptPanel(OrderSummary order) {
        if (!isParticipant(order) || order.runnerId() == null) return new Region();
        VBox panel = detailPanel("Bukti belanja");
        Label explanation = new Label("Bukti belanja tersedia bagi pemesan dan runner.");
        explanation.setWrapText(true);
        panel.getChildren().add(explanation);
        PendingReceiptUpload pending = currentPendingReceiptUpload();
        boolean sameOrderPending = pending != null && pending.orderId().equals(order.id());
        if (isAssignedRunner(order) && !hasPendingReceiptUpload() && (order.status() == OrderStatus.PURCHASING
                || order.status() == OrderStatus.DELIVERING)) {
            Button upload = outlineButton("Unggah bukti belanja", () -> chooseReceipt(order));
            upload.setAccessibleText("Pilih bukti belanja untuk " + order.title());
            panel.getChildren().add(upload);
        }
        Button download = outlineButton("Lihat / unduh bukti", () -> downloadReceipt(order));
        download.setAccessibleText("Lihat bukti belanja titipan " + order.title());
        panel.getChildren().add(download);
        if (sameOrderPending) {
            Label pendingNotice = new Label("Hasil unggah belum dapat dipastikan. Ulangi berkas yang sama untuk memastikan tidak ada duplikat.");
            pendingNotice.setWrapText(true);
            panel.getChildren().addAll(pendingNotice, outlineButton("Ulangi unggah tersimpan", () -> retryReceiptUpload(order)));
        } else if (pending != null) {
            Label pendingLabel = new Label("Selesaikan unggah bukti yang tertunda sebelum memilih berkas lain.");
            pendingLabel.setWrapText(true);
            panel.getChildren().addAll(pendingLabel, outlineButton("Buka titipan tertunda", () ->
                    openDetail(pending.orderId(), Screen.MY_ORDERS)));
        }
        return panel;
    }

    private Node budgetPanel(OrderSummary order) {
        if (!isParticipant(order) || order.runnerId() == null) return new Region();
        VBox panel = detailPanel("Perubahan anggaran");
        Label explanation = new Label("Anggaran yang diajukan aktif setelah disetujui pemesan.");
        explanation.setWrapText(true);
        panel.getChildren().add(explanation);
        if (currentBudgetInfo != null && order.id().toString().equals(safeString(currentBudgetInfo, "orderId", ""))) {
            JsonObject request = currentBudgetInfo.has("request") && currentBudgetInfo.get("request").isJsonObject()
                    ? currentBudgetInfo.getAsJsonObject("request") : null;
            if (request == null) {
                panel.getChildren().add(new Label("Belum ada pengajuan perubahan anggaran."));
            } else {
                String state = safeString(request, "state", "UNKNOWN");
                long amount = safeLong(request, "proposedBudgetMinor", -1);
                String stateText = switch (state) {
                    case "PENDING" -> "Menunggu keputusan";
                    case "APPROVED" -> "Disetujui";
                    case "REJECTED" -> "Ditolak";
                    case "CLEARED", "CANCELLED" -> "Ditutup";
                    default -> "Status belum tersedia";
                };
                Label status = new Label(stateText + (amount >= 0 ? " · " + money(amount) : ""));
                status.getStyleClass().add("editorial-kicker");
                status.setWrapText(true);
                panel.getChildren().add(status);
                String proposer = safeString(request, "proposerDisplayName", "Peserta titipan");
                panel.getChildren().add(new Label("Diajukan oleh " + proposer));
                if ("PENDING".equals(state) && isRequester(order)) {
                    panel.getChildren().add(new HBox(8,
                            primaryButton("Setujui", () -> decideBudget(order, request, "APPROVE")),
                            outlineButton("Tolak", () -> decideBudget(order, request, "REJECT"))));
                }
            }
        } else if (order.id().equals(budgetLoadingOrderId)) {
            panel.getChildren().add(new Label("Memuat status pengajuan…"));
        } else if (budgetLoadFailed) {
            panel.getChildren().addAll(new Label("Status pengajuan belum dapat dimuat."),
                    outlineButton("Coba muat ulang", () -> loadBudget(order)));
        } else {
            panel.getChildren().add(new Label("Memuat status pengajuan…"));
            loadBudget(order);
        }
        PendingBudgetMutation pending = currentPendingBudgetMutation();
        boolean sameOrderPending = pending != null && pending.orderId().equals(order.id());
        if (isAssignedRunner(order) && pending == null && order.actualCostMinor() == null
                && (order.status() == OrderStatus.ACCEPTED || order.status() == OrderStatus.PURCHASING)) {
            panel.getChildren().add(outlineButton("Ajukan perubahan anggaran", () -> proposeBudget(order)));
        }
        if (sameOrderPending) {
            Label pendingNotice = new Label("Hasil pengajuan belum dapat dipastikan. Ulangi tindakan tersimpan dengan data yang sama.");
            pendingNotice.setWrapText(true);
            panel.getChildren().addAll(pendingNotice, outlineButton("Ulangi pengajuan tersimpan", () -> retryBudgetMutation(order)));
        } else if (pending != null) {
            Label pendingLabel = new Label("Selesaikan tindakan anggaran yang tertunda sebelum membuat perubahan lain.");
            pendingLabel.setWrapText(true);
            panel.getChildren().addAll(pendingLabel, outlineButton("Buka titipan tertunda", () ->
                    openDetail(pending.orderId(), Screen.MY_ORDERS)));
        }
        return panel;
    }

    private PendingBudgetMutation currentPendingBudgetMutation() {
        return pendingBudgetMutation != null && profile != null && endpoint != null
                && pendingBudgetMutation.actorId().equals(profile.id())
                && pendingBudgetMutation.endpoint().equals(endpoint) ? pendingBudgetMutation : null;
    }

    private boolean canStartBudgetMutation(OrderSummary order) {
        if (!mutationContextStillCurrent(order, sessionGeneration) || busy) return false;
        if (currentPendingBudgetMutation() != null) {
            showNotice("Selesaikan tindakan anggaran yang tertunda sebelum membuat perubahan lain.", true);
            return false;
        }
        return true;
    }

    private PendingReceiptUpload currentPendingReceiptUpload() {
        return pendingReceiptUpload != null && profile != null && endpoint != null
                && pendingReceiptUpload.actorId().equals(profile.id())
                && pendingReceiptUpload.endpoint().equals(endpoint) ? pendingReceiptUpload : null;
    }

    private boolean hasPendingReceiptUpload() {
        return currentPendingReceiptUpload() != null;
    }

    private boolean isVisibleOrderDetail(UUID orderId, long expectedSession, long expectedNavigation) {
        return expectedSession == sessionGeneration && expectedNavigation == navigationGeneration
                && profile != null && connection != null && currentScreen == Screen.DETAIL
                && selectedOrder != null && orderId.equals(selectedOrder.id());
    }

    private boolean isVisibleMessageContext(UUID orderId, long expectedSession, long expectedNavigation) {
        return expectedSession == sessionGeneration && expectedNavigation == navigationGeneration
                && profile != null && connection != null && currentScreen == Screen.MESSAGES
                && orderId.equals(selectedMessageOrderId);
    }

    private void loadBudget(OrderSummary order) {
        if (connection == null || order.id().equals(budgetLoadingOrderId)) return;
        long session = sessionGeneration;
        long request = ++budgetRequestGeneration;
        budgetLoadingOrderId = order.id(); budgetLoadFailed = false;
        JsonObject payload = new JsonObject(); payload.addProperty("orderId", order.id().toString());
        connection.requestJson(P1Actions.BUDGET_GET, payload).whenComplete((result, failure) -> Platform.runLater(() -> {
            if (request != budgetRequestGeneration) return;
            if (order.id().equals(budgetLoadingOrderId)) budgetLoadingOrderId = null;
            if (session != sessionGeneration || currentScreen != Screen.DETAIL || selectedOrder == null
                    || !order.id().equals(selectedOrder.id())) return;
            if (failure != null) {
                currentBudgetInfo = null;
                budgetLoadFailed = true;
                showNotice("Status pengajuan anggaran belum dapat dimuat.", true);
            } else currentBudgetInfo = result;
            renderDetail();
        }));
    }

    private void proposeBudget(OrderSummary order) {
        if (!canStartBudgetMutation(order)) return;
        long session = sessionGeneration;
        TextInputDialog dialog = new TextInputDialog("");
        styleDialog(dialog); dialog.setTitle("Ajukan perubahan anggaran");
        dialog.setHeaderText("Masukkan anggaran belanja baru dalam rupiah.");
        dialog.setContentText("Anggaran (Rp):");
        var answer = dialog.showAndWait();
        if (answer.isEmpty() || !mutationContextStillCurrent(order, session)
                || !canStartBudgetMutation(order)) return;
        answer.ifPresent(value -> {
            try {
                long amount = Long.parseLong(value.strip());
                if (amount <= order.budgetMinor()) throw new NumberFormatException();
                Math.addExact(amount, order.feeMinor());
                JsonObject payload = new JsonObject(); payload.addProperty("orderId", order.id().toString());
                payload.addProperty("expectedVersion", order.version()); payload.addProperty("proposedBudgetMinor", amount);
                pendingBudgetMutation = new PendingBudgetMutation(profile.id(), endpoint, order.id(),
                        UUID.randomUUID(), P1Actions.BUDGET_PROPOSE, payload);
                retryBudgetMutation(order);
            } catch (NumberFormatException | ArithmeticException invalid) { showNotice("Masukkan nominal rupiah yang valid.", true); }
        });
    }

    private void decideBudget(OrderSummary order, JsonObject request, String decision) {
        if (!canStartBudgetMutation(order)) return;
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order.id().toString());
        payload.addProperty("budgetRequestId", safeString(request, "id", ""));
        payload.addProperty("expectedVersion", order.version());
        payload.addProperty("expectedRequestVersion", safeLong(request, "requestVersion", -1));
        payload.addProperty("decision", decision);
        pendingBudgetMutation = new PendingBudgetMutation(profile.id(), endpoint, order.id(), UUID.randomUUID(),
                P1Actions.BUDGET_DECIDE, payload);
        retryBudgetMutation(order);
    }

    private void retryBudgetMutation(OrderSummary order) {
        PendingBudgetMutation pending = pendingBudgetMutation;
        if (pending == null || connection == null || !pending.actorId().equals(profile.id())
                || !pending.endpoint().equals(endpoint) || !pending.orderId().equals(order.id())) return;
        long session = sessionGeneration;
        long navigation = navigationGeneration;
        setActivity("Menyimpan pengajuan anggaran…");
        connection.requestJson(pending.action(), pending.operationId().toString(), pending.payload())
                .whenComplete((result, failure) -> Platform.runLater(() -> {
                    if (session != sessionGeneration || !pending.equals(pendingBudgetMutation) || connection == null) return;
                    boolean visibleOrigin = isVisibleOrderDetail(order.id(), session, navigation);
                    if (visibleOrigin) setActivity(null);
                    if (failure != null) {
                        ProtocolErrorCode rejected = errorCode(failure);
                        if (isPersistedP1MutationRejection(rejected)) {
                            pendingBudgetMutation = null;
                            if (visibleOrigin) {
                                invalidateBudgetInfo(order.id());
                                showNotice(messageFor(rejected), true);
                                refreshCurrentOrder();
                            }
                            return;
                        }
                        if (visibleOrigin) {
                            showNotice("Pengajuan belum dapat dipastikan. Periksa ulang tindakan tersimpan.", true);
                            renderDetail();
                        }
                        return;
                    }
                    pendingBudgetMutation = null;
                    if (visibleOrigin) {
                        invalidateBudgetInfo(order.id());
                        showNotice("Status anggaran diperbarui.", false);
                        refreshCurrentOrder();
                    }
                }));
    }

    private void chooseReceipt(OrderSummary order) {
        long session = sessionGeneration;
        long navigation = navigationGeneration;
        if (hasPendingReceiptUpload() || !mutationContextStillCurrent(order, session)) {
            if (hasPendingReceiptUpload()) showNotice("Ulangi unggah tersimpan sebelum memilih bukti lain.", true);
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Pilih bukti belanja");
        chooser.getExtensionFilters().add(new ExtensionFilter("Gambar JPEG atau PNG", "*.jpg", "*.jpeg", "*.png"));
        java.io.File file = receiptFileChooser.choose(chooser, ownerWindow, false);
        if (file == null || !isVisibleOrderDetail(order.id(), session, navigation)
                || !mutationContextStillCurrent(order, session) || hasPendingReceiptUpload()) return;
        setActivity("Memeriksa bukti belanja…");
        fileWorker.execute(() -> {
            try {
                if (Files.size(file.toPath()) < 1 || Files.size(file.toPath()) > 5L * 1024 * 1024) {
                    throw new IOException("Ukuran gambar harus maksimal 5 MB.");
                }
                byte[] bytes = Files.readAllBytes(file.toPath());
                ReceiptImage image = validateReceipt(bytes);
                JsonObject payload = attachmentPayload(order.id(), bytes, image.contentType());
                Image preview = previewImage(bytes);
                Platform.runLater(() -> {
                    if (!isVisibleOrderDetail(order.id(), session, navigation)) return;
                    setActivity(null);
                    if (!mutationContextStillCurrent(order, session) || hasPendingReceiptUpload()) return;
                    pendingReceiptUpload = new PendingReceiptUpload(profile.id(), endpoint, order.id(), UUID.randomUUID(),
                            payload, bytes, image.contentType());
                    showReceiptPreview(order, bytes, image.contentType(), true, preview, session, navigation);
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    if (isVisibleOrderDetail(order.id(), session, navigation)) {
                        setActivity(null);
                        showNotice("Berkas tidak dapat digunakan: " + safeMessage(failure), true);
                    }
                });
            }
        });
    }

    private void retryReceiptUpload(OrderSummary order) {
        PendingReceiptUpload pending = pendingReceiptUpload;
        if (pending == null || connection == null || !pending.actorId().equals(profile.id())
                || !pending.endpoint().equals(endpoint) || !pending.orderId().equals(order.id())) return;
        long session = sessionGeneration;
        long navigation = navigationGeneration;
        setActivity("Mengunggah bukti belanja…");
        connection.requestBinaryUpload(P1Actions.ATTACHMENT_UPLOAD, pending.operationId().toString(),
                pending.payload(), pending.bytes()).whenComplete((result, failure) -> Platform.runLater(() -> {
            if (session != sessionGeneration || !pending.equals(pendingReceiptUpload) || connection == null) return;
            boolean visibleOrigin = isVisibleOrderDetail(order.id(), session, navigation);
            if (visibleOrigin) setActivity(null);
            if (failure != null) {
                ProtocolErrorCode rejected = errorCode(failure);
                if (isPersistedP1MutationRejection(rejected)) {
                    pendingReceiptUpload = null;
                    if (visibleOrigin) {
                        showNotice(messageFor(rejected), true);
                        refreshCurrentOrder();
                    }
                    return;
                }
                if (visibleOrigin) {
                    showNotice("Hasil unggah belum dapat dipastikan. Gunakan ulangi unggah tersimpan.", true);
                    renderDetail();
                }
                return;
            }
            pendingReceiptUpload = null;
            if (visibleOrigin) {
                showNotice("Bukti belanja tersimpan.", false);
                refreshCurrentOrder();
            }
        }));
    }

    private void downloadReceipt(OrderSummary order) {
        if (!requireSession()) return;
        long session = sessionGeneration;
        long navigation = navigationGeneration;
        setActivity("Memuat bukti belanja…");
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order.id().toString());
        connection.requestBinaryDownload(P1Actions.ATTACHMENT_DOWNLOAD, payload).whenComplete((download, failure) -> {
            if (failure != null) {
                Platform.runLater(() -> {
                    if (isVisibleOrderDetail(order.id(), session, navigation)) {
                        setActivity(null);
                        showNotice("Bukti belanja belum dapat dimuat. Periksa koneksi atau hak akses.", true);
                    }
                });
                return;
            }
            if (!isVisibleOrderDetail(order.id(), session, navigation)) return;
            byte[] bytes = download.bytes();
            fileWorker.execute(() -> {
                try {
                    JsonObject metadata = download.envelope().payload();
                    String contentType = safeString(metadata, "contentType", "");
                    String expected = safeString(metadata, "sha256", "");
                    if (!order.id().toString().equals(safeString(metadata, "orderId", ""))
                            || safeString(metadata, "attachmentId", "").isBlank()
                            || bytes.length != safeLong(metadata, "size", -1)
                            || !MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII), sha256(bytes).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                        throw new IOException("Pemeriksaan integritas bukti gagal.");
                    }
                    validateReceipt(bytes, contentType);
                    Image preview = previewImage(bytes);
                    Platform.runLater(() -> {
                        if (!isVisibleOrderDetail(order.id(), session, navigation)) return;
                        setActivity(null);
                        showReceiptPreview(order, bytes, contentType, false, preview, session, navigation);
                    });
                } catch (Exception invalid) {
                    Platform.runLater(() -> {
                        if (isVisibleOrderDetail(order.id(), session, navigation)) {
                            setActivity(null);
                            showNotice("Bukti belanja rusak atau formatnya tidak didukung.", true);
                        }
                    });
                }
            });
        });
    }

    private void showReceiptPreview(OrderSummary order, byte[] bytes, String contentType, boolean upload, Image image,
            long expectedSession, long expectedNavigation) {
        UUID stagedUploadId = upload && pendingReceiptUpload != null
                ? pendingReceiptUpload.operationId() : null;
        ImageView preview = new ImageView(image);
        preview.setPreserveRatio(true);
        double imageWidth = ownerWindow == null ? 680 : Math.min(680, Math.max(320, ownerWindow.getWidth() - 72));
        preview.setFitWidth(imageWidth);
        preview.setFitHeight(470);
        Dialog<ButtonType> dialog = new Dialog<>();
        styleDialog(dialog);
        dialog.getDialogPane().setPrefWidth(imageWidth + 28);
        dialog.setTitle(upload ? "Pratinjau bukti belanja" : "Bukti belanja");
        Label caption = new Label(upload ? "Pastikan gambar jelas sebelum disimpan." : "Bukti belanja untuk " + order.title());
        caption.setWrapText(true);
        VBox content = new VBox(12, preview, caption);
        content.setPadding(new Insets(14));
        dialog.getDialogPane().setContent(content);
        ButtonType save = new ButtonType(upload ? "Unggah bukti" : "Simpan salinan", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save,
                new ButtonType("Batal", javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE));
        var choice = dialog.showAndWait();
        if (!isVisibleOrderDetail(order.id(), expectedSession, expectedNavigation)) {
            clearUnsentReceiptUpload(stagedUploadId);
            return;
        }
        if (choice.filter(save::equals).isEmpty()) {
            clearUnsentReceiptUpload(stagedUploadId);
            return;
        }
        if (upload) {
            if (mutationContextStillCurrent(order, expectedSession)) retryReceiptUpload(order);
            else clearUnsentReceiptUpload(stagedUploadId);
        } else {
            saveReceipt(order, bytes, contentType, expectedSession, expectedNavigation);
        }
    }

    private void clearUnsentReceiptUpload(UUID operationId) {
        if (operationId != null && pendingReceiptUpload != null
                && operationId.equals(pendingReceiptUpload.operationId())) {
            UUID orderId = pendingReceiptUpload.orderId();
            pendingReceiptUpload = null;
            if (currentScreen == Screen.DETAIL && selectedOrder != null && orderId.equals(selectedOrder.id())) {
                renderDetail();
            }
        }
    }

    private void saveReceipt(OrderSummary order, byte[] bytes, String contentType, long expectedSession,
            long expectedNavigation) {
        if (!isVisibleOrderDetail(order.id(), expectedSession, expectedNavigation)) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Simpan bukti belanja");
        chooser.setInitialFileName("bukti-" + order.publicCode() + ("image/png".equals(contentType) ? ".png" : ".jpg"));
        java.io.File destination = receiptFileChooser.choose(chooser, ownerWindow, true);
        if (destination == null || !isVisibleOrderDetail(order.id(), expectedSession, expectedNavigation)) return;
        byte[] copy = bytes.clone();
        setActivity("Menyimpan bukti belanja…");
        fileWorker.execute(() -> {
            Path target = destination.toPath();
            Path temp = null;
            try {
                temp = Files.createTempFile(target.getParent(), ".nitipyuk-", ".tmp");
                Files.write(temp, copy);
                try { Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (java.nio.file.AtomicMoveNotSupportedException unsupported) { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING); }
                Platform.runLater(() -> {
                    if (!isVisibleOrderDetail(order.id(), expectedSession, expectedNavigation)) return;
                    setActivity(null);
                    showNotice("Bukti belanja berhasil disimpan.", false);
                });
            } catch (Exception failure) {
                if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
                Platform.runLater(() -> {
                    if (!isVisibleOrderDetail(order.id(), expectedSession, expectedNavigation)) return;
                    setActivity(null);
                    showNotice("Bukti belanja tidak dapat disimpan: " + safeMessage(failure), true);
                });
            }
        });
    }

    private static JsonObject attachmentPayload(UUID orderId, byte[] bytes, String contentType) {
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", orderId.toString()); payload.addProperty("size", bytes.length);
        payload.addProperty("contentType", contentType); payload.addProperty("sha256", sha256(bytes));
        return payload;
    }

    void setReceiptFileChooserForTesting(ReceiptFileChooser chooser) {
        receiptFileChooser = Objects.requireNonNull(chooser, "chooser");
    }

    @FunctionalInterface
    interface ReceiptFileChooser {
        java.io.File choose(FileChooser chooser, Window owner, boolean save);
    }

    private static ReceiptImage validateReceipt(byte[] bytes) throws IOException {
        String type = bytes.length >= 8 && (bytes[0] & 255) == 137 && bytes[1] == 80 ? "image/png" : "image/jpeg";
        return validateReceipt(bytes, type);
    }

    private static ReceiptImage validateReceipt(byte[] bytes, String type) throws IOException {
        if (bytes.length == 0 || bytes.length > 5 * 1024 * 1024 || !("image/png".equals(type) || "image/jpeg".equals(type))) throw new IOException("Format/ukuran tidak valid");
        boolean png = bytes.length >= 8 && (bytes[0] & 255) == 137 && bytes[1] == 80 && bytes[2] == 78 && bytes[3] == 71;
        boolean jpeg = bytes.length >= 3 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
        if (("image/png".equals(type) && !png) || ("image/jpeg".equals(type) && !jpeg)) throw new IOException("Signature tidak cocok");
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) throw new IOException("Format gambar tidak didukung");
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Format gambar tidak didukung");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (format.equals("jpg")) format = "jpeg";
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (!type.substring("image/".length()).equals(format) || width < 1 || height < 1
                        || width > 6000 || height > 6000 || (long) width * height > 12_000_000L
                        || reader.read(0) == null) throw new IOException("Gambar tidak valid");
            } finally { reader.dispose(); }
        }
        return new ReceiptImage(type);
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static Image previewImage(byte[] bytes) throws IOException {
        Image image = new Image(new ByteArrayInputStream(bytes), 760, 560, true, true);
        if (image.isError()) throw new IOException("Gambar tidak dapat dipratinjau", image.getException());
        return image;
    }

    private Node fulfillmentProgress(OrderStatus status) {
        VBox section = new VBox(8);
        section.getStyleClass().add("market-fulfillment-section");
        section.getChildren().add(sectionHeading("Perjalanan titipan"));
        if (status == OrderStatus.CANCELLED || status == OrderStatus.EXPIRED) {
            Label terminal = new Label(status == OrderStatus.CANCELLED
                    ? "Pemenuhan dibatalkan" : "Batas waktu terlewati");
            terminal.getStyleClass().add("market-fulfillment-terminal");
            terminal.setAccessibleText("Perjalanan titipan berakhir: " + statusLabel(status));
            section.getChildren().add(terminal);
            return section;
        }
        OrderStatus[] steps = {OrderStatus.ACCEPTED, OrderStatus.PURCHASING, OrderStatus.DELIVERING,
                OrderStatus.DELIVERED, OrderStatus.COMPLETED};
        String[] labels = {"Runner menerima", "Pembelian dimulai", "Pengantaran dimulai",
                "Menunggu konfirmasi", "Penerimaan dikonfirmasi"};
        int current = java.util.Arrays.asList(steps).indexOf(status);
        section.setAccessibleText("Perjalanan titipan: " + statusLabel(status));
        VBox track = new VBox();
        track.getStyleClass().add("market-fulfillment-progress");
        section.getChildren().add(track);
        boolean[] compact = {true};
        track.getChildren().setAll(verticalTimeline(steps, labels, current));
        section.widthProperty().addListener((observable, oldWidth, width) -> {
            boolean nextCompact = width.doubleValue() < 760;
            if (nextCompact != compact[0]) {
                compact[0] = nextCompact;
                track.getChildren().setAll(nextCompact
                        ? verticalTimeline(steps, labels, current)
                        : horizontalTimeline(steps, labels, current));
            }
        });
        return section;
    }

    private HBox horizontalTimeline(OrderStatus[] steps, String[] labels, int current) {
        HBox timeline = new HBox(0);
        timeline.getStyleClass().add("market-timeline-horizontal");
        timeline.setAccessibleText(timelineDescription(steps, labels, current));
        for (int index = 0; index < steps.length; index++) {
            VBox item = timelineStep(index, labels[index], index, current, true);
            HBox.setHgrow(item, Priority.ALWAYS);
            timeline.getChildren().add(item);
            if (index < steps.length - 1) {
                Region connector = timelineConnector(index < current, false);
                HBox.setHgrow(connector, Priority.ALWAYS);
                timeline.getChildren().add(connector);
            }
        }
        return timeline;
    }

    private VBox verticalTimeline(OrderStatus[] steps, String[] labels, int current) {
        VBox timeline = new VBox();
        timeline.getStyleClass().add("market-timeline-vertical");
        timeline.setAccessibleText(timelineDescription(steps, labels, current));
        for (int index = 0; index < steps.length; index++) {
            HBox item = new HBox(12);
            item.getStyleClass().add("market-timeline-vertical-step");
            Label marker = timelineMarker(index, index, current);
            VBox copy = new VBox(2);
            Label title = new Label(labels[index]);
            title.getStyleClass().add("market-timeline-title");
            Label state = new Label(timelineState(index, current));
            state.getStyleClass().addAll("market-timeline-state", timelineStateClass(index, current));
            copy.getChildren().addAll(title, state);
            item.getChildren().addAll(marker, copy);
            item.setAccessibleText("Tahap " + (index + 1) + " dari " + steps.length + ": " + labels[index]
                    + ", " + timelineState(index, current));
            timeline.getChildren().add(item);
            if (index < steps.length - 1) {
                Region connector = timelineConnector(index < current, true);
                connector.setTranslateX(13);
                timeline.getChildren().add(connector);
            }
        }
        return timeline;
    }

    private VBox timelineStep(int index, String label, int number, int current, boolean horizontal) {
        VBox step = new VBox(7);
        step.getStyleClass().add("market-timeline-step");
        step.setAlignment(horizontal ? Pos.CENTER : Pos.CENTER_LEFT);
        step.setMinWidth(horizontal ? 70 : 0);
        Label marker = timelineMarker(index, number, current);
        Label title = new Label(label);
        title.getStyleClass().add("market-timeline-title");
        title.setWrapText(true);
        title.setMaxWidth(Double.MAX_VALUE);
        Label state = new Label(timelineState(index, current));
        state.getStyleClass().addAll("market-timeline-state", timelineStateClass(index, current));
        step.getChildren().addAll(marker, title, state);
        step.setAccessibleText("Tahap " + (index + 1) + " dari 5: " + label + ", " + timelineState(index, current));
        return step;
    }

    private Label timelineMarker(int index, int number, int current) {
        Label marker = new Label(Integer.toString(number + 1));
        marker.getStyleClass().addAll("market-timeline-marker", timelineStateClass(index, current));
        marker.setAccessibleText("Tahap " + (number + 1) + ", " + timelineState(index, current));
        return marker;
    }

    private Region timelineConnector(boolean completed, boolean vertical) {
        Region connector = new Region();
        connector.getStyleClass().add("market-timeline-connector");
        if (completed) {
            connector.getStyleClass().add("complete");
        }
        if (vertical) {
            connector.getStyleClass().add("vertical");
        }
        return connector;
    }

    private static String timelineState(int index, int current) {
        if (index < current) {
            return "Selesai";
        }
        if (index > current) {
            return "Berikutnya";
        }
        if (current == 3) {
            return "Menunggu konfirmasi";
        }
        return current == 4 ? "Selesai" : "Tahap saat ini";
    }

    private static String timelineStateClass(int index, int current) {
        return index < current ? "complete" : index == current ? "current" : "upcoming";
    }

    private static String timelineDescription(OrderStatus[] steps, String[] labels, int current) {
        StringBuilder description = new StringBuilder("Tahapan pemenuhan: ");
        for (int index = 0; index < steps.length; index++) {
            if (index > 0) {
                description.append("; ");
            }
            description.append(labels[index]).append(' ').append(timelineState(index, current));
        }
        return description.toString();
    }

    private GridPane detailLayout(Node information, Node summary) {
        GridPane layout = new GridPane();
        layout.getStyleClass().add("market-detail-layout");
        layout.setHgap(16);
        layout.setVgap(16);
        layout.setMaxWidth(Double.MAX_VALUE);
        layout.add(information, 0, 0);
        layout.add(summary, 0, 1);
        GridPane.setHgrow(information, Priority.ALWAYS);
        GridPane.setHgrow(summary, Priority.ALWAYS);
        information.setAccessibleText("Informasi titipan");
        summary.setAccessibleText("Ringkasan biaya dan tindakan");
        boolean[] stacked = {true};
        layout.widthProperty().addListener((observable, oldWidth, width) -> {
            boolean nextStacked = width.doubleValue() < 860;
            if (nextStacked != stacked[0]) {
                stacked[0] = nextStacked;
                layout.getColumnConstraints().clear();
                layout.getRowConstraints().clear();
                layout.getChildren().clear();
                if (nextStacked) {
                    layout.getColumnConstraints().add(percentColumn(100));
                    layout.add(information, 0, 0);
                    layout.add(summary, 0, 1);
                } else {
                    layout.getColumnConstraints().addAll(percentColumn(62), percentColumn(38));
                    layout.add(information, 0, 0);
                    layout.add(summary, 1, 0);
                }
                GridPane.setHgrow(information, Priority.ALWAYS);
                GridPane.setHgrow(summary, Priority.ALWAYS);
            }
        });
        return layout;
    }

    private static ColumnConstraints percentColumn(double width) {
        ColumnConstraints column = new ColumnConstraints();
        column.setPercentWidth(width);
        column.setHgrow(Priority.ALWAYS);
        column.setMinWidth(0);
        return column;
    }

    private void reflowDetailFacts(OrderSummary order, GridPane facts, double width) {
        if (width <= 0) {
            return;
        }
        boolean compact = width < 470;
        facts.getColumnConstraints().clear();
        facts.getChildren().clear();
        if (compact) {
            facts.getColumnConstraints().add(percentColumn(100));
            facts.add(labeledValue("Lokasi pembelian", order.purchaseLocation()), 0, 0);
            facts.add(labeledValue("Batas penerimaan", formatDeadline(order.deadlineMs())), 0, 1);
            facts.add(labeledValue("Kode titipan", order.publicCode()), 0, 2);
        } else {
            facts.getColumnConstraints().addAll(percentColumn(50), percentColumn(50));
            facts.add(labeledValue("Lokasi pembelian", order.purchaseLocation()), 0, 0);
            facts.add(labeledValue("Batas penerimaan", formatDeadline(order.deadlineMs())), 1, 0);
            facts.add(labeledValue("Kode titipan", order.publicCode()), 0, 1, 2, 1);
        }
    }

    private VBox detailPanel(String heading) {
        VBox panel = new VBox(14);
        panel.getStyleClass().add("market-detail-card");
        panel.setMaxWidth(Double.MAX_VALUE);
        panel.getChildren().add(sectionHeading(heading));
        return panel;
    }

    private Label sectionHeading(String text) {
        Label heading = new Label(text);
        heading.getStyleClass().add("market-detail-section-heading");
        return heading;
    }

    private Node amountSummaryRow(String caption, String amount) {
        HBox row = new HBox(12);
        row.getStyleClass().add("market-cost-row");
        Label label = new Label(caption);
        label.getStyleClass().add("body-secondary");
        label.setWrapText(true);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label value = new Label(amount);
        value.getStyleClass().add("market-cost-value");
        value.setWrapText(true);
        value.setAccessibleText(caption + ": " + amount);
        row.getChildren().addAll(label, spacer, value);
        return row;
    }

    private Node totalSummary(String caption, String amount) {
        VBox total = new VBox(4);
        total.getStyleClass().add("market-cost-total");
        Label label = new Label(caption);
        label.getStyleClass().add("field-hint");
        Label value = new Label(amount);
        value.getStyleClass().add("market-cost-total-value");
        value.setWrapText(true);
        value.setAccessibleText(caption + ": " + amount);
        total.getChildren().addAll(label, value);
        return total;
    }

    private Button contextual(Button button, OrderSummary order) {
        button.setAccessibleText(button.getText() + " untuk " + order.title());
        button.setAccessibleHelp("Titipan " + order.publicCode());
        return button;
    }

    private void transition(OrderSummary order, OrderStatus target, Long actualCostMinor) {
        if (!canStartMutation() || !mutationContextStillCurrent(order, sessionGeneration)) {
            return;
        }
        PendingOrderMutation retained;
        try {
            JsonObject payload = orders.newTransition(order.id(), order.version(), target, actualCostMinor).payload();
            retained = beginMutation(OrderActions.ORDER_TRANSITION, payload);
        } catch (IllegalArgumentException invalid) {
            showNotice("Biaya pembelian tidak valid. Masukkan jumlah Rupiah antara Rp 0 dan anggaran.", true);
            return;
        }
        if (retained == null) {
            return;
        }
        submitMutation(retained, transitionSuccessText(target),
                (receipt, text) -> openDetail(receipt.orderId(), Screen.MY_ORDERS, text));
    }

    private void recordPurchase(OrderSummary order) {
        if (!canStartMutation() || !mutationContextStillCurrent(order, sessionGeneration)) {
            return;
        }
        long session = sessionGeneration;
        TextInputDialog dialog = new TextInputDialog(order.actualCostMinor() == null
                ? "" : Long.toString(order.actualCostMinor()));
        styleDialog(dialog);
        dialog.setTitle("Catat biaya pembelian");
        dialog.setHeaderText("Masukkan jumlah sesuai pembelian. Nilainya tidak boleh melebihi anggaran.");
        dialog.setContentText("Biaya aktual dalam Rupiah:");
        var answer = dialog.showAndWait();
        if (answer.isEmpty() || !mutationContextStillCurrent(order, session)) {
            return;
        }
        String input = answer.orElse("").strip();
        if (!input.matches("[0-9]{1,19}")) {
            showNotice("Masukkan biaya aktual sebagai angka Rupiah bulat.", true);
            return;
        }
        final long actualCost;
        try {
            actualCost = Long.parseLong(input);
        } catch (NumberFormatException invalid) {
            showNotice("Biaya aktual melampaui batas angka yang didukung.", true);
            return;
        }
        if (actualCost < 0 || actualCost > order.budgetMinor()) {
            showNotice("Biaya aktual harus berada antara Rp 0 dan anggaran " + money(order.budgetMinor()) + ".", true);
            return;
        }
        if (!mutationContextStillCurrent(order, session)) {
            return;
        }
        transition(order, OrderStatus.DELIVERING, actualCost);
    }

    private void confirmReceived(OrderSummary order) {
        if (!canStartMutation()) {
            return;
        }
        long session = sessionGeneration;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        styleDialog(confirm);
        confirm.setTitle("Konfirmasi penerimaan");
        confirm.setHeaderText("Apakah titipan sudah kamu terima?");
        confirm.setContentText("Pembayaran tidak diproses di aplikasi.");
        confirm.getButtonTypes().setAll(javafx.scene.control.ButtonType.CANCEL,
                new javafx.scene.control.ButtonType("Ya, sudah diterima", javafx.scene.control.ButtonBar.ButtonData.OK_DONE));
        if (confirm.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL).getButtonData()
                != javafx.scene.control.ButtonBar.ButtonData.OK_DONE
                || !mutationContextStillCurrent(order, session)) {
            return;
        }
        PendingOrderMutation operation = beginMutation(OrderActions.ORDER_CONFIRM,
                orders.newConfirmation(order.id(), order.version()).payload());
        if (operation == null) {
            return;
        }
        submitMutation(operation, "Penerimaan dikonfirmasi.",
                (receipt, text) -> openDetail(receipt.orderId(), Screen.MY_ORDERS, text));
    }

    private static String transitionSuccessText(OrderStatus target) {
        return switch (target) {
            case PURCHASING -> "Tahap pembelian dimulai.";
            case DELIVERING -> "Pembelian tercatat dan tahap pengantaran dimulai.";
            case DELIVERED -> "Penyerahan titipan tercatat.";
            default -> "Perubahan status tersimpan.";
        };
    }

    private void loadDetail(UUID orderId, long session, long request, String successNotice) {
        if (!requireSession()) {
            return;
        }
        setActivity("Memuat detail titipan…");
        orders.detail(orderId).whenComplete((result, failure) -> Platform.runLater(() -> {
            if (!accepts(session, request)) {
                return;
            }
            setActivity(null);
            if (failure != null) {
                showDetailReadFailure(failure);
                return;
            }
            detailRequestId = null;
            selectedOrder = result;
            if (detailReadRetryPending) {
                restoreDetailNoticeAfterRead();
            } else if (successNotice != null) {
                notice = successNotice;
                noticeIsError = false;
                clearDetailNoticeRestore();
            }
            renderDetail();
        }));
    }

    private void renderHistory() {
        if (selectedOrder == null) {
            screenBody.getChildren().setAll(pageHeader("Riwayat titipan", "", outlineButton("Kembali", this::goBack)),
                    emptyState("Titipan tidak dipilih", "Pilih titipan untuk melihat riwayat."));
            addNoticeAtTop();
            return;
        }
        OrderSummary order = selectedOrder;
        screenBody.getChildren().setAll(pageHeader(order.title(), "Perubahan status · " + order.publicCode(),
                outlineButton("Kembali ke detail", () -> showScreen(Screen.DETAIL))));
        addNoticeAtTop();
        VBox entries = new VBox(8);
        entries.getStyleClass().add("market-history-list");
        entries.setMaxWidth(980);
        screenBody.getChildren().add(entries);
        screenBody.getChildren().add(pageControls(() -> loadHistory(Math.max(0, pageIndex - 1)),
                () -> loadHistory(pageIndex + 1)));
        loadHistory(pageIndex, entries);
    }

    private void renderMessages() {
        screenBody.getChildren().clear();

        VBox conversations = new VBox(0);
        conversations.getStyleClass().add("message-order-list");
        VBox conversationListPanel = new VBox(10);
        conversationListPanel.getStyleClass().add("message-list-panel");
        conversationListPanel.setPrefWidth(270);
        conversationListPanel.setMinWidth(182);
        conversationListPanel.setMaxWidth(270);
        Label listHeading = sectionHeading("Percakapan");
        listHeading.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(listHeading, Priority.ALWAYS);
        Button reload = outlineButton("", this::showMessages);
        reload.setGraphic(new IconGlyph("refresh", "#615B54"));
        reload.setAccessibleText("Muat ulang percakapan");
        reload.setTooltip(new Tooltip("Muat ulang percakapan"));
        HBox listHeader = new HBox(6, listHeading, reload);
        listHeader.setAlignment(Pos.CENTER_LEFT);
        ScrollPane listScroll = messageScroll(conversations);
        VBox.setVgrow(listScroll, Priority.ALWAYS);
        conversationListPanel.getChildren().addAll(listHeader, listScroll);

        VBox conversation = new VBox(10);
        conversation.getStyleClass().add("message-conversation");
        conversation.setMinWidth(0);
        HBox split = new HBox(16, conversationListPanel, conversation);
        split.getStyleClass().add("message-split-pane");
        split.setFillHeight(true);
        split.prefHeightProperty().bind(javafx.beans.binding.Bindings.max(285, viewportHeight.subtract(114)));
        HBox.setHgrow(conversation, Priority.ALWAYS);
        screenBody.getChildren().add(split);
        loadMessageOrders(conversations);

        if (selectedMessageOrderId == null || selectedMessageOrder == null) {
            conversation.getChildren().add(emptyState("Pilih percakapan",
                    "Pilih titipan di sisi kiri untuk membaca pesan dan melanjutkan koordinasi."));
            return;
        }

        OrderListItem selected = selectedMessageOrder;
        HBox pageHeader = new HBox(12);
        pageHeader.setAlignment(Pos.CENTER_LEFT);
        VBox context = new VBox(4);
        String participant = messageParticipant(selected);
        Label title = new Label(participant);
        title.setWrapText(true);
        title.getStyleClass().add("market-page-heading");
        Label identity = new Label(selected.title() + " · " + statusLabel(selected.status()));
        identity.setWrapText(true);
        identity.getStyleClass().add("body-secondary");
        context.getChildren().addAll(title, identity);
        pageHeader.getChildren().addAll(new ParticipantBadge(participant), context);
        pageHeader.getStyleClass().add("conversation-heading");
        conversation.getChildren().add(pageHeader);

        VBox history = new VBox(10);
        history.getStyleClass().add("message-history");
        history.setFillWidth(true);
        ScrollPane scroll = messageScroll(history);
        scroll.getStyleClass().add("message-history-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        TextArea composer = new TextArea();
        composer.setId("messageComposer");
        composer.setPromptText("Tulis pesan untuk peserta titipan…");
        composer.setAccessibleText("Pesan untuk " + selected.title());
        composer.setWrapText(true);
        composer.setPrefRowCount(2);
        composer.setMinWidth(0);
        composer.setMaxHeight(78);
        boolean terminal = orderTerminal(selected.status());
        Button send = primaryButton("Kirim pesan", () -> submitMessage(selected.id(), composer, history));
        send.setMinWidth(Region.USE_PREF_SIZE);
        send.setAccessibleText("Kirim pesan untuk titipan " + selected.title());
        HBox composerActions = new HBox(10, composer, send);
        composerActions.getStyleClass().add("conversation-composer");
        composerActions.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(composer, Priority.ALWAYS);
        if (terminal) {
            composer.setDisable(true);
            composer.setPromptText("Titipan selesai; pesan baru tidak tersedia.");
            composerActions.getChildren().remove(send);
        }
        composer.getStyleClass().add("chat-input");
        VBox composerArea = new VBox(4, composerActions);
        composerArea.setId("chatComposerArea");
        conversation.getChildren().addAll(scroll, composerArea);
        addNoticeAtTop();
        if (currentPendingMessage() != null && currentPendingMessage().orderId().equals(selected.id())) {
            PendingMessage pending = currentPendingMessage();
            VBox retry = new VBox(8);
            retry.getStyleClass().add("message-retry");
            Label retryText = new Label(pending.outcomeUnknown()
                    ? "Hasil pesan belum dapat dipastikan. Kirim ulang pesan yang sama untuk memastikan tidak ada duplikat."
                    : "Pesan sebelumnya ditolak. Perbaiki lalu kirim lagi jika diperlukan.");
            retryText.setWrapText(true);
            retryText.getStyleClass().add("body-secondary");
            retry.getChildren().add(retryText);
            if (pending.outcomeUnknown()) {
                retry.getChildren().add(outlineButton("Kirim ulang pesan tersimpan", () -> retryPendingMessage(history)));
            }
            conversation.getChildren().add(retry);
            composer.setText(pending.text());
            if (pending.outcomeUnknown()) {
                composer.setDisable(true);
                send.setDisable(true);
            }
        } else if (currentPendingMessage() != null && currentPendingMessage().outcomeUnknown()) {
            composer.setDisable(true);
            send.setDisable(true);
            conversation.getChildren().add(emptyState("Ada pesan yang belum dipastikan",
                    "Kembali ke daftar pesan dan buka percakapan yang tertunda untuk mengulang dengan aman."));
            conversation.getChildren().add(outlineButton("Kembali ke daftar pesan", () -> {
                selectedMessageOrderId = null;
                selectedMessageOrder = null;
                showScreen(Screen.MESSAGES);
            }));
        }
        loadConversation(selected.id(), history, scroll);
    }

    private String messageParticipant(OrderListItem order) {
        return orders.actorId().equals(order.requesterId())
                ? Objects.requireNonNullElse(order.runnerDisplayName(), "Runner") : order.requesterDisplayName();
    }

    private static ScrollPane messageScroll(Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.getStyleClass().add("content-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(54);
        return scroll;
    }

    private void loadMessageOrders(VBox target) {
        if (!requireSession()) return;
        long session = sessionGeneration;
        long navigation = navigationGeneration;
        setActivity("Memuat percakapan…");
        orders.myOrders(0, PAGE_SIZE, OrderClientService.Scope.ALL, OrderClientService.StatusGroup.ALL)
                .whenComplete((result, failure) -> Platform.runLater(() -> {
                    if (session != sessionGeneration || navigation != navigationGeneration
                            || currentScreen != Screen.MESSAGES) return;
                    setActivity(null);
                    target.getChildren().clear();
                    if (failure != null) {
                        target.getChildren().add(emptyState("Pesan belum dapat dimuat",
                                "Periksa koneksi lalu coba muat ulang."));
                        target.getChildren().add(outlineButton("Coba lagi", this::showMessages));
                        return;
                    }
                    List<OrderListItem> eligible = result.items().stream().filter(item -> item.runnerId() != null).toList();
                    if (eligible.isEmpty()) {
                        target.getChildren().add(emptyState("Belum ada percakapan",
                                "Chat tersedia setelah titipan memiliki runner."));
                        return;
                    }
                    for (OrderListItem item : eligible) {
                        String participant = messageParticipant(item);
                        Button open = new Button();
                        open.setMaxWidth(Double.MAX_VALUE);
                        open.setPrefHeight(62);
                        open.setMaxHeight(Region.USE_PREF_SIZE);
                        open.setAccessibleText("Buka percakapan titipan " + item.title() + " dengan " + participant);
                        open.getStyleClass().add("message-order-card");
                        if (selectedMessageOrderId != null && selectedMessageOrderId.equals(item.id())) {
                            open.getStyleClass().add("selected");
                        }
                        VBox content = new VBox(3);
                        Label person = new Label(participant);
                        person.setMinWidth(0);
                        person.getStyleClass().add("message-participant");
                        Label orderTitle = new Label(item.title());
                        orderTitle.setMinWidth(0);
                        orderTitle.getStyleClass().add("body-secondary");
                        content.getChildren().addAll(person, orderTitle);
                        HBox row = new HBox(10, new ParticipantBadge(participant), content);
                        row.setAlignment(Pos.CENTER_LEFT);
                        row.setFillHeight(false);
                        open.setGraphic(row);
                        open.setTooltip(new Tooltip(participant + " · " + item.title()));
                        open.setOnAction(event -> {
                            selectedMessageOrder = item;
                            selectedMessageOrderId = item.id();
                            notice = null;
                            showScreen(Screen.MESSAGES);
                        });
                        target.getChildren().add(open);
                    }
                    if (result.hasMore()) {
                        Label hint = new Label("Menampilkan 10 titipan pertama. Cari titipan di Pesanan Saya untuk membuka percakapan lainnya.");
                        hint.setWrapText(true);
                        hint.getStyleClass().add("body-secondary");
                        target.getChildren().add(hint);
                    }
                }));
    }

    private void loadConversation(UUID orderId, VBox target, ScrollPane scroll) {
        if (!requireSession()) return;
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat pesan…");
        JsonObject firstPayload = pagingPayload(orderId, 0, MESSAGE_PAGE_SIZE);
        connection.requestJson(P1Actions.MESSAGE_LIST, firstPayload).thenCompose(first -> {
            int total = safeInt(first, "totalItems", 0);
            int lastPage = total <= MESSAGE_PAGE_SIZE ? 0 : Math.max(0, (total - 1) / MESSAGE_PAGE_SIZE);
            return lastPage == 0 ? CompletableFuture.completedFuture(first)
                    : connection.requestJson(P1Actions.MESSAGE_LIST, pagingPayload(orderId, lastPage, MESSAGE_PAGE_SIZE));
        }).whenComplete((result, failure) -> Platform.runLater(() ->
                renderConversationPage(orderId, target, scroll, result, failure, session, request, -1)));
    }

    private void loadConversationPage(UUID orderId, VBox target, ScrollPane scroll, int page) {
        if (!requireSession() || page < 0 || page >= messagePageCount) return;
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat riwayat pesan…");
        connection.requestJson(P1Actions.MESSAGE_LIST, pagingPayload(orderId, page, MESSAGE_PAGE_SIZE))
                .whenComplete((result, failure) -> Platform.runLater(() -> {
                    renderConversationPage(orderId, target, scroll, result, failure, session, request, page);
                }));
    }

    private void renderConversationPage(UUID orderId, VBox target, ScrollPane scroll,
            JsonObject result, Throwable failure, long session, long request, int requestedPage) {
            if (!accepts(session, request) || currentScreen != Screen.MESSAGES
                    || !orderId.equals(selectedMessageOrderId)) return;
            setActivity(null);
            target.getChildren().clear();
            if (failure != null) {
                target.getChildren().add(emptyState("Pesan belum dapat dimuat",
                        "Percakapan hanya terlihat oleh peserta titipan. Periksa koneksi lalu coba lagi."));
                target.getChildren().add(outlineButton("Muat ulang pesan", () -> loadConversation(orderId, target, scroll)));
                return;
            }
            int total = safeInt(result, "totalItems", 0);
            messagePageCount = Math.max(1, (total + MESSAGE_PAGE_SIZE - 1) / MESSAGE_PAGE_SIZE);
            messagePageIndex = requestedPage < 0 ? messagePageCount - 1
                    : Math.min(requestedPage, messagePageCount - 1);
            if (messagePageCount > 1) {
                HBox pageControls = new HBox(8);
                pageControls.setAlignment(Pos.CENTER_LEFT);
                Button older = outlineButton("Pesan sebelumnya", () -> loadConversationPage(orderId, target, scroll, messagePageIndex - 1));
                older.setDisable(messagePageIndex <= 0);
                Button newer = outlineButton("Pesan lebih baru", () -> loadConversationPage(orderId, target, scroll, messagePageIndex + 1));
                newer.setDisable(messagePageIndex >= messagePageCount - 1);
                Label pageStatus = new Label("Halaman " + (messagePageIndex + 1) + " dari " + messagePageCount);
                pageStatus.getStyleClass().add("body-secondary");
                pageControls.getChildren().addAll(older, pageStatus, newer);
                target.getChildren().add(pageControls);
            }
            JsonArray messages = jsonArray(result.get("messages"));
            if (messages.isEmpty()) {
                target.getChildren().add(emptyState("Belum ada pesan", "Mulai percakapan dengan pesan pertama."));
            } else {
                for (JsonElement element : messages) {
                    if (element != null && element.isJsonObject()) target.getChildren().add(messageBubble(element.getAsJsonObject()));
                }
            }
            Platform.runLater(() -> scroll.setVvalue(1.0));
    }

    private Node messageBubble(JsonObject message) {
        String senderId = safeString(message, "senderId", "");
        boolean own = profile != null && profile.id().toString().equals(senderId);
        VBox bubble = new VBox(4);
        bubble.getStyleClass().addAll("message-bubble", own ? "message-own" : "message-other");
        Label by = new Label(own ? "Kamu" : safeString(message, "senderDisplayName", "Peserta"));
        by.getStyleClass().add("message-sender");
        Label text = new Label(safeString(message, "text", ""));
        text.setWrapText(true);
        text.setMaxWidth(Double.MAX_VALUE);
        text.getStyleClass().add("body-primary");
        long time = safeLong(message, "createdAtMs", 0);
        Label timestamp = new Label(time <= 0 ? "" : LOCAL_DATE_TIME.format(Instant.ofEpochMilli(time)
                .atZone(ZoneId.systemDefault())));
        timestamp.getStyleClass().add("body-secondary");
        text.getStyleClass().add("chat-message-text");
        timestamp.getStyleClass().add("chat-timestamp");
        bubble.getChildren().addAll(by, text, timestamp);
        bubble.setMaxWidth(620);
        HBox row = new HBox(bubble);
        row.setAlignment(own ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        row.setMaxWidth(Double.MAX_VALUE);
        row.setAccessibleText(by.getText() + ": " + text.getText() + (timestamp.getText().isBlank() ? "" : ", " + timestamp.getText()));
        return row;
    }

    private void submitMessage(UUID orderId, TextArea composer, VBox history) {
        if (selectedMessageOrder != null && orderId.equals(selectedMessageOrder.id())
                && orderTerminal(selectedMessageOrder.status())) {
            showNotice("Titipan telah berakhir. Riwayat pesan tetap dapat dibaca.", true);
            return;
        }
        String text = cleanText(composer.getText());
        if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > 2000) {
            showNotice("Tulis pesan antara 1–2.000 karakter.", true);
            composer.requestFocus();
            return;
        }
        PendingMessage existing = currentPendingMessage();
        if (existing != null && existing.outcomeUnknown()) {
            if (existing.orderId().equals(orderId)) {
                retryPendingMessage(history);
            } else {
                showNotice("Selesaikan pesan tertunda pada percakapan asal terlebih dahulu.", true);
            }
            return;
        }
        pendingMessage = new PendingMessage(profile.id(), endpoint, orderId, UUID.randomUUID(), text);
        sendPendingMessage(history);
    }

    private void retryPendingMessage(VBox history) {
        PendingMessage pending = currentPendingMessage();
        if (pending != null && pending.outcomeUnknown() && connection != null) sendPendingMessage(history);
    }

    private PendingMessage currentPendingMessage() {
        return pendingMessage != null && profile != null && endpoint != null
                && profile.id().equals(pendingMessage.actorId()) && endpoint.equals(pendingMessage.endpoint())
                ? pendingMessage : null;
    }

    private void sendPendingMessage(VBox history) {
        if (pendingMessage == null || connection == null || busy) return;
        PendingMessage pending = pendingMessage;
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", pending.orderId().toString());
        payload.addProperty("text", pending.text());
        long session = sessionGeneration;
        long navigation = navigationGeneration;
        setActivity("Mengirim pesan…");
        connection.requestJson(P1Actions.MESSAGE_SEND, pending.operationId().toString(), payload)
                .whenComplete((result, failure) -> Platform.runLater(() -> {
                    if (session != sessionGeneration || connection == null || !pending.equals(pendingMessage)) return;
                    boolean visibleOrigin = isVisibleMessageContext(pending.orderId(), session, navigation);
                    if (visibleOrigin) setActivity(null);
                    if (failure != null) {
                        ProtocolErrorCode rejected = errorCode(failure);
                        if (isPersistedP1MutationRejection(rejected)) {
                            pendingMessage = pending.knownRejected();
                            notice = messageFor(rejected);
                            noticeIsError = true;
                            if (visibleOrigin) {
                                renderMessages();
                            }
                            return;
                        }
                        notice = "Pesan belum dapat dipastikan. Saat tersambung, kirim ulang pesan tersimpan.";
                        noticeIsError = true;
                        if (visibleOrigin) {
                            renderMessages();
                        }
                        return;
                    }
                    pendingMessage = null;
                    notice = "Pesan terkirim.";
                    noticeIsError = false;
                    if (visibleOrigin) {
                        renderMessages();
                    }
                }));
    }

    private void renderNotifications() {
        screenBody.getChildren().setAll(pageIntro("Perubahan titipan dan pesan dari peserta."));
        addNoticeAtTop();
        VBox list = new VBox(8);
        list.getStyleClass().add("notification-list");
        list.setMaxWidth(980);
        screenBody.getChildren().add(list);
        if (!requireSession()) return;
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat notifikasi…");
        connection.requestJson(P1Actions.NOTIFICATION_LIST, pagingPayload(0, PAGE_SIZE))
                .whenComplete((result, failure) -> Platform.runLater(() -> {
                    if (!accepts(session, request) || currentScreen != Screen.NOTIFICATIONS) return;
                    setActivity(null);
                    list.getChildren().clear();
                    if (failure != null) {
                        list.getChildren().add(emptyState("Notifikasi belum dapat dimuat",
                                "Periksa koneksi dan muat ulang setelah tersambung."));
                        list.getChildren().add(outlineButton("Coba lagi", this::showNotifications));
                        return;
                    }
                    JsonArray values = jsonArray(result.get("notifications"));
                    if (values.isEmpty()) {
                        list.getChildren().add(emptyState("Belum ada notifikasi", "Aktivitas titipan dan pesan akan muncul di sini."));
                        return;
                    }
                    for (JsonElement element : values) {
                        if (element == null || !element.isJsonObject()) continue;
                        JsonObject notification = element.getAsJsonObject();
                        String kind = safeString(notification, "kind", "ORDER_STATUS");
                        String notificationId = safeString(notification, "id", "");
                        String orderId = safeString(notification, "orderId", "");
                        boolean read = notification.has("read") && notification.get("read").isJsonPrimitive()
                                && notification.get("read").getAsJsonPrimitive().isBoolean()
                                && notification.get("read").getAsBoolean();
                        VBox card = new VBox(6);
                        card.getStyleClass().addAll("notification-card", notificationStyle(kind),
                                read ? "notification-read" : "notification-unread");
                        HBox top = new HBox(8);
                        top.setAlignment(Pos.CENTER_LEFT);
                        Label tag = new Label(notificationKind(kind));
                        tag.getStyleClass().addAll("notification-kind", notificationStyle(kind));
                        top.getChildren().addAll(new IconGlyph(notificationIcon(kind), notificationColor(kind)), tag);
                        Region spacer = new Region();
                        HBox.setHgrow(spacer, Priority.ALWAYS);
                        long time = safeLong(notification, "occurredAtMs", 0);
                        Label timestamp = new Label(time <= 0 ? "" : LOCAL_DATE_TIME.format(Instant.ofEpochMilli(time)
                                .atZone(ZoneId.systemDefault())));
                        timestamp.getStyleClass().add("body-secondary");
                        Label readState = new Label(read ? "Dibaca" : "Belum dibaca");
                        readState.getStyleClass().add(read ? "notification-status-read" : "notification-status-unread");
                        top.getChildren().addAll(spacer, readState, timestamp);
                        String orderTitle = safeString(notification, "title", "Titipan");
                        String actor = safeString(notification, "actorDisplayName", "Peserta");
                        String detail = safeString(notification, "summary", "Ada aktivitas baru.");
                        Label title = new Label("MESSAGE".equals(kind) ? "Pesan dari " + actor : detail);
                        title.setWrapText(true);
                        title.getStyleClass().add("card-title");
                        Label summary = new Label("MESSAGE".equals(kind) ? orderTitle + " · " + detail : orderTitle);
                        summary.setWrapText(true);
                        summary.getStyleClass().add("body-secondary");
                        card.getChildren().addAll(top, title, summary);
                        FlowPane actions = new FlowPane(8, 4);
                        actions.getStyleClass().add("notification-actions");
                        card.getChildren().add(actions);
                        if (!read && !notificationId.isBlank()) {
                            Button markRead = outlineButton("Tandai dibaca",
                                    () -> markNotificationRead(notificationId));
                            markRead.getStyleClass().add("text-action");
                            markRead.setAccessibleText("Tandai notifikasi " + title.getText() + " sudah dibaca");
                            actions.getChildren().add(markRead);
                        }
                        if (!orderId.isBlank()) {
                            Button open = outlineButton("Lihat titipan", () -> {
                                try { openDetail(UUID.fromString(orderId), Screen.NOTIFICATIONS); }
                                catch (IllegalArgumentException ignored) { showNotice("Notifikasi tidak dapat dibuka.", true); }
                            });
                            open.getStyleClass().add("text-action");
                            actions.getChildren().add(open);
                        }
                        list.getChildren().add(card);
                    }
                }));
    }

    private void resetServerEventQueue(long generation) {
        serverEvents.activate(generation);
    }

    private void enqueueServerEvent(ProtocolEnvelope event, long expectedSession) {
        if (event.type() != id.nitipyuk.shared.protocol.MessageType.EVENT) return;
        int effect = switch (event.event()) {
            case "MESSAGE_CREATED" -> EVENT_MESSAGE;
            case "ORDER_CHANGED", "ATTACHMENT_AVAILABLE" -> EVENT_ORDER;
            case "MARKETPLACE_CHANGED" -> EVENT_MARKETPLACE;
            default -> 0;
        };
        serverEvents.submit(expectedSession, effect);
    }

    /** Coalesces push hints into one authoritative refresh for the currently visible surface. */
    private void handleServerEventEffects(int effects) {
        if ((effects & EVENT_ORDER) != 0 && selectedOrder != null) {
            invalidateBudgetInfo(selectedOrder.id());
        }
        if ((currentScreen == Screen.NOTIFICATIONS)
                && (effects & (EVENT_MESSAGE | EVENT_ORDER)) != 0) {
            renderNotifications();
            return;
        }
        if (currentScreen == Screen.MESSAGES) {
            if ((effects & EVENT_ORDER) != 0 && selectedMessageOrderId != null) {
                refreshConversationOrder(selectedMessageOrderId);
            } else if ((effects & (EVENT_MESSAGE | EVENT_ORDER)) != 0) {
                renderMessages();
            }
            return;
        }
        if (currentScreen == Screen.DETAIL && (effects & EVENT_ORDER) != 0) {
            refreshCurrentOrder();
            return;
        }
        if ((currentScreen == Screen.DASHBOARD || currentScreen == Screen.EXPLORE
                || currentScreen == Screen.MY_ORDERS)
                && (effects & (EVENT_MARKETPLACE | EVENT_ORDER)) != 0) {
            showScreen(currentScreen);
        }
    }

    private void refreshConversationOrder(UUID orderId) {
        if (orders == null) return;
        long session = sessionGeneration;
        orders.detail(orderId).whenComplete((summary, failure) -> Platform.runLater(() -> {
            if (session != sessionGeneration || currentScreen != Screen.MESSAGES || !orderId.equals(selectedMessageOrderId)) return;
            if (failure != null) {
                showNotice("Status titipan belum diperbarui. Muat ulang sebelum mengirim pesan.", true);
                return;
            }
            selectedMessageOrder = messageOrderItem(summary);
            renderMessages();
        }));
    }

    private static OrderListItem messageOrderItem(OrderSummary order) {
        return new OrderListItem(order.id(), order.publicCode(), order.requesterId(), order.requesterDisplayName(),
                order.runnerId(), order.runnerDisplayName(), order.title(), order.purchaseLocation(), order.budgetMinor(),
                order.feeMinor(), order.actualCostMinor(), order.status(), order.deadlineMs(), order.version(),
                order.createdAtMs(), order.updatedAtMs(), order.acceptedAtMs());
    }

    private static JsonObject pagingPayload(int page, int pageSize) {
        JsonObject payload = new JsonObject();
        payload.addProperty("page", page);
        payload.addProperty("pageSize", pageSize);
        return payload;
    }

    private static JsonObject pagingPayload(UUID orderId, int page, int pageSize) {
        JsonObject payload = pagingPayload(page, pageSize);
        payload.addProperty("orderId", orderId.toString());
        return payload;
    }

    private static JsonArray jsonArray(JsonElement value) {
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static String safeString(JsonObject json, String name, String fallback) {
        JsonElement value = json.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : fallback;
    }

    private static int safeInt(JsonObject json, String name, int fallback) {
        try { return json.has(name) ? json.get(name).getAsInt() : fallback; }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static long safeLong(JsonObject json, String name, long fallback) {
        try { return json.has(name) ? json.get(name).getAsLong() : fallback; }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static UUID parseUuid(String value) {
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static boolean orderTerminal(OrderStatus status) {
        return status == OrderStatus.COMPLETED || status == OrderStatus.CANCELLED || status == OrderStatus.EXPIRED;
    }

    private static String safeMessage(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof java.util.concurrent.ExecutionException)
                && cause.getCause() != null) cause = cause.getCause();
        String message = cause.getMessage();
        return message == null || message.isBlank() ? "periksa kembali berkas" : message;
    }

    private static String notificationKind(String kind) {
        return switch (kind) {
            case "MESSAGE" -> "Pesan";
            case "RECEIPT" -> "Bukti belanja";
            case "BUDGET" -> "Perubahan anggaran";
            default -> "Status titipan";
        };
    }

    private static String notificationStyle(String kind) {
        return switch (kind) {
            case "MESSAGE" -> "notification-message";
            case "RECEIPT" -> "notification-receipt";
            case "BUDGET" -> "notification-budget";
            default -> "notification-order";
        };
    }

    private static String notificationIcon(String kind) {
        return switch (kind) {
            case "MESSAGE" -> "chat";
            case "RECEIPT" -> "orders";
            case "BUDGET" -> "bag";
            default -> "bell";
        };
    }

    private static String notificationColor(String kind) {
        return switch (kind) {
            case "MESSAGE" -> "#3C5B65";
            case "RECEIPT" -> "#30634C";
            case "BUDGET" -> "#815015";
            default -> "#A63E2C";
        };
    }

    private void markNotificationRead(String notificationId) {
        if (!requireSession() || currentScreen != Screen.NOTIFICATIONS || notificationId == null
                || notificationId.isBlank()) return;
        long session = sessionGeneration;
        long request = ++requestGeneration;
        JsonObject payload = new JsonObject();
        payload.addProperty("notificationId", notificationId);
        setActivity("Memperbarui notifikasi…");
        connection.requestJson(P1Actions.NOTIFICATION_MARK_READ, payload).whenComplete((result, failure) ->
                Platform.runLater(() -> {
                    if (!accepts(session, request) || currentScreen != Screen.NOTIFICATIONS) return;
                    setActivity(null);
                    if (failure != null || result == null || !result.has("read")
                            || !result.get("read").isJsonPrimitive()
                            || !result.get("read").getAsJsonPrimitive().isBoolean()
                            || !result.get("read").getAsBoolean()) {
                        showNotice("Status notifikasi belum diperbarui. Muat ulang dan coba lagi.", true);
                        return;
                    }
                    renderNotifications();
                }));
    }

    private void loadHistory(int page) {
        pageIndex = page;
        showScreen(Screen.HISTORY);
    }

    private void loadHistory(int page, VBox entries) {
        if (!requireSession() || selectedOrder == null) {
            return;
        }
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat riwayat…");
        orders.history(selectedOrder.id(), page, PAGE_SIZE).whenComplete((result, failure) -> Platform.runLater(() -> {
            if (!accepts(session, request)) {
                return;
            }
            setActivity(null);
            if (failure != null) {
                showReadFailure(failure);
                return;
            }
            entries.getChildren().clear();
            for (OrderHistoryEntry entry : result.items()) {
                entries.getChildren().add(historyRow(entry));
            }
            if (result.items().isEmpty()) {
                entries.getChildren().add(emptyState("Belum ada perubahan status", "Riwayat akan tampil di sini."));
            }
            pageIndex = result.page();
            updatePageControls(result);
        }));
    }

    private void renderForm(boolean edit) {
        if (edit && (selectedOrder == null || !isRequester(selectedOrder)
                || selectedOrder.status() != OrderStatus.OPEN)) {
            screenBody.getChildren().setAll(emptyState("Titipan tidak dipilih", "Pilih titipan yang akan diubah."),
                    outlineButton("Kembali", this::goBack));
            return;
        }
        OrderSummary order = selectedOrder;
        if (draft == null || !draft.actorId.equals(profile.id()) || !draft.serverEndpoint.equals(endpoint)
                || draft.edit != edit || edit && !draft.orderId.equals(order.id())) {
            draft = edit ? FormDraft.from(order, profile.id(), endpoint) : FormDraft.empty(profile.id(), endpoint);
        } else if (edit && draft.sourceVersion != order.version()) {
            draft.stale = true;
        }
        FormDraft form = draft;
        screenBody.getChildren().clear();
        screenBody.getChildren().add(pageIntro(edit ? "Perbarui informasi sebelum titipan diambil runner."
                : "Lengkapi barang, pengantaran, biaya, dan batas waktunya."));
        if (!form.stale) {
            addNoticeAtTop();
        }
        VBox itemSection = formSection("Barang dan lokasi");
        VBox deliverySection = formSection("Pengantaran");
        VBox costSection = formSection("Perkiraan biaya");
        VBox deadlineSection = formSection("Batas waktu");
        form.titleField = field(itemSection, "Nama barang atau titipan", "title", form.title, "Contoh: Kopi dan roti");
        form.titleField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.title = newValue;
            form.touch();
        });
        form.detailsField = area(itemSection, "Rincian", "details", form.details, 3);
        form.detailsField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.details = newValue;
            form.touch();
        });
        form.locationField = field(itemSection, "Lokasi pembelian", "purchaseLocation", form.purchaseLocation,
                "Contoh: Kantin Fakultas Teknik");
        form.locationField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.purchaseLocation = newValue;
            form.touch();
        });
        form.addressField = field(deliverySection, "Alamat pengantaran pribadi", "privateDeliveryAddress",
                form.privateAddress, "Hanya terlihat oleh pihak yang bertransaksi");
        form.addressField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.privateAddress = newValue;
            form.touch();
        });
        Label privacy = new Label("Alamat ini tidak ditampilkan di penawaran umum.");
        privacy.getStyleClass().add("field-hint");
        deliverySection.getChildren().add(privacy);
        form.notesField = area(deliverySection, "Catatan untuk runner", "notes", form.notes, 2);
        form.notesField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.notes = newValue;
            form.touch();
        });
        form.budgetField = field(costSection, "Anggaran belanja (Rp)", "budgetMinor", form.budget, "Angka bulat, tanpa titik");
        form.budgetField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.budget = newValue;
            form.touch();
        });
        form.feeField = field(costSection, "Imbalan runner (Rp)", "feeMinor", form.fee, "Boleh 0");
        form.feeField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.fee = newValue;
            form.touch();
        });
        Label estimate = new Label("Perkiraan total: " + formatDraftEstimate(form));
        estimate.getStyleClass().add("market-estimate");
        form.budgetField.textProperty().addListener((observable, oldValue, newValue) -> {
            updateDraftEstimate(form, estimate);
        });
        form.feeField.textProperty().addListener((observable, oldValue, newValue) -> {
            updateDraftEstimate(form, estimate);
        });
        costSection.getChildren().add(estimate);
        HBox deadlineRow = new HBox(12);
        deadlineRow.setAlignment(Pos.CENTER_LEFT);
        VBox dateBox = new VBox(6);
        Label dateLabel = fieldLabel("Batas menerima titipan");
        form.deadlineDate = new DatePicker(form.date);
        var dateFormat = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.forLanguageTag("id-ID"))
                .withResolverStyle(java.time.format.ResolverStyle.STRICT);
        form.deadlineDate.setConverter(new javafx.util.converter.LocalDateStringConverter(dateFormat, dateFormat));
        form.deadlineDate.setPromptText("hh/bb/tttt");
        form.deadlineDate.setAccessibleText("Tanggal batas penerimaan");
        form.deadlineDate.valueProperty().addListener((observable, oldValue, newValue) -> {
            form.date = newValue;
            form.touch();
        });
        dateBox.getChildren().addAll(dateLabel, form.deadlineDate);
        VBox timeBox = new VBox(6);
        Label timeLabel = fieldLabel("Waktu");
        form.deadlineTime = new TextField(form.time);
        form.deadlineTime.setPromptText("17:00");
        form.deadlineTime.setAccessibleText("Waktu batas penerimaan");
        form.deadlineTime.textProperty().addListener((observable, oldValue, newValue) -> {
            form.time = newValue;
            form.touch();
        });
        timeBox.getChildren().addAll(timeLabel, form.deadlineTime);
        HBox.setHgrow(dateBox, Priority.ALWAYS);
        deadlineRow.getChildren().addAll(dateBox, timeBox);
        deadlineSection.getChildren().add(deadlineRow);
        VBox mainFields = new VBox(18, itemSection, deliverySection);
        VBox terms = new VBox(18, costSection, deadlineSection);
        GridPane formLayout = pairedSections(mainFields, terms, 830, 59);
        formLayout.setMaxWidth(1180);
        screenBody.getChildren().add(formLayout);
        FlowPane buttons = buttonRow(primaryButton(edit ? "Simpan perubahan" : "Publikasikan titipan",
                        () -> saveForm(form, edit)),
                outlineButton("Kembali", this::goBack));
        screenBody.getChildren().add(buttons);
        if (edit && form.stale) {
            addInlineNotice("Titipan berubah. Muat ulang versi terbaru sebelum menyimpan.", true);
            screenBody.getChildren().add(outlineButton(canonicalRefreshRequired
                    ? "Coba muat ulang dari server" : "Gunakan versi terbaru (ganti perubahan lokal)",
                    canonicalRefreshRequired ? this::refreshCurrentOrder : this::reloadEditDraft));
        }
    }

    private VBox formSection(String title) {
        VBox section = new VBox(8, sectionHeading(title));
        section.getStyleClass().add("editorial-form-section");
        return section;
    }

    private TextField field(VBox panel, String label, String id, String value, String prompt) {
        Label caption = fieldLabel(label);
        TextField field = new TextField(value);
        field.setId(id);
        field.setAccessibleText(label);
        field.setPromptText(prompt);
        field.getStyleClass().add("auth-input");
        panel.getChildren().addAll(caption, field);
        field.textProperty().addListener((observable, oldValue, newValue) -> {
            field.pseudoClassStateChanged(INVALID, false);
            field.setAccessibleHelp(null);
        });
        return field;
    }

    private TextArea area(VBox panel, String label, String id, String value, int rows) {
        Label caption = fieldLabel(label);
        TextArea field = new TextArea(value);
        field.setId(id);
        field.setAccessibleText(label);
        field.setWrapText(true);
        field.setPrefRowCount(rows);
        field.setPrefHeight(rows * 30.0);
        field.textProperty().addListener((observable, oldValue, newValue) -> {
            field.pseudoClassStateChanged(INVALID, false);
            field.setAccessibleHelp(null);
        });
        panel.getChildren().addAll(caption, field);
        return field;
    }

    private void saveForm(FormDraft form, boolean edit) {
        if (!requireSession()) {
            return;
        }
        if (!canStartMutation()) {
            return;
        }
        if (edit && (form.stale || selectedOrder == null || form.sourceVersion != selectedOrder.version())) {
            showNotice("Titipan berubah. Periksa versi terbaru sebelum menyimpan perubahan.", true);
            refreshCurrentOrder();
            return;
        }
        String title = validate(form.titleField, "Nama barang wajib diisi.", 120);
        String details = validate(form.detailsField, "", 2_000);
        String location = validate(form.locationField, "Lokasi pembelian wajib diisi.", 160);
        String address = validate(form.addressField, "Alamat pengantaran wajib diisi.", 500);
        String notes = validate(form.notesField, "", 1_000);
        Long budget = amount(form.budgetField, true);
        Long fee = amount(form.feeField, false);
        Long deadline = deadline(form);
        if (title == null || details == null || location == null || address == null || notes == null
                || budget == null || fee == null || deadline == null) {
            return;
        }
        try {
            Math.addExact(budget, fee);
        } catch (ArithmeticException failure) {
            invalid(form.feeField, "Anggaran dan imbalan melampaui batas angka yang didukung.");
            return;
        }
        JsonObject payload = new JsonObject();
        if (edit) {
            payload.addProperty("orderId", selectedOrder.id().toString());
            payload.addProperty("expectedVersion", form.sourceVersion);
        }
        payload.addProperty("title", title);
        payload.addProperty("details", details);
        payload.addProperty("purchaseLocation", location);
        payload.addProperty("privateDeliveryAddress", address);
        payload.addProperty("notes", notes);
        payload.addProperty("budgetMinor", budget);
        payload.addProperty("feeMinor", fee);
        payload.addProperty("deadlineMs", deadline);
        PendingOrderMutation operation = beginMutation(
                edit ? OrderActions.ORDER_UPDATE : OrderActions.ORDER_CREATE, payload, form);
        if (operation == null) {
            return;
        }
        submitMutation(operation, edit ? "Perubahan titipan tersimpan." : "Titipan berhasil dipublikasikan.",
                (receipt, text) -> {
                    openDetail(receipt.orderId(), edit ? listOrigin : Screen.MY_ORDERS, text);
                });
    }

    private void accept(OrderSummary order) {
        if (!canStartMutation()) {
            return;
        }
        long session = sessionGeneration;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        styleDialog(confirm);
        confirm.setTitle("Ambil titipan");
        confirm.setHeaderText("Kamu akan menjadi runner untuk titipan ini.");
        confirm.setContentText(order.title() + " · " + order.publicCode());
        confirm.getButtonTypes().setAll(javafx.scene.control.ButtonType.CANCEL,
                new javafx.scene.control.ButtonType("Ambil titipan", javafx.scene.control.ButtonBar.ButtonData.OK_DONE));
        if (confirm.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL).getButtonData()
                != javafx.scene.control.ButtonBar.ButtonData.OK_DONE) {
            return;
        }
        if (!mutationContextStillCurrent(order, session)) {
            return;
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order.id().toString());
        payload.addProperty("expectedVersion", order.version());
        PendingOrderMutation operation = beginMutation(OrderActions.ORDER_ACCEPT, payload);
        if (operation == null) {
            return;
        }
        submitMutation(operation, "Titipan berhasil diambil.",
                (receipt, text) -> openDetail(receipt.orderId(), listOrigin, text));
    }

    private void cancel(OrderSummary order) {
        if (!canStartMutation()) {
            return;
        }
        long session = sessionGeneration;
        boolean runnerCancellation = isAssignedRunner(order);
        TextInputDialog dialog = new TextInputDialog();
        styleDialog(dialog);
        dialog.setTitle("Batalkan titipan");
        dialog.setHeaderText(runnerCancellation ? "Konfirmasi pembatalan penugasan" : "Batalkan titipan yang kamu buat?");
        dialog.setContentText(runnerCancellation ? "Jelaskan alasan pembatalan (wajib):" : "Alasan (boleh dikosongkan):");
        var answer = dialog.showAndWait();
        if (answer.isEmpty()) {
            return;
        }
        if (!mutationContextStillCurrent(order, session)) {
            return;
        }
        String normalizedReason = cleanText(answer.orElse(""));
        if (normalizedReason == null || normalizedReason.codePointCount(0, normalizedReason.length()) > 512) {
            showNotice("Alasan mengandung karakter yang tidak didukung atau terlalu panjang.", true);
            return;
        }
        String reason = normalizedReason;
        if (runnerCancellation && reason.isBlank()) {
            showNotice("Alasan pembatalan wajib diisi.", true);
            return;
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order.id().toString());
        payload.addProperty("expectedVersion", order.version());
        if (!reason.isBlank()) {
            payload.addProperty("reason", reason);
        }
        if (order.status() == OrderStatus.PURCHASING) {
            if (!confirmNoSpending()) {
                return;
            }
            if (!mutationContextStillCurrent(order, session)) {
                return;
            }
            payload.addProperty("purchaseFailed", true);
        }
        PendingOrderMutation operation = beginMutation(OrderActions.ORDER_CANCEL, payload);
        if (operation == null) {
            return;
        }
        submitMutation(operation, "Titipan dibatalkan.",
                (receipt, text) -> openDetail(receipt.orderId(), listOrigin, text));
    }

    private boolean confirmNoSpending() {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        styleDialog(confirm);
        confirm.setTitle("Konfirmasi pembelian gagal");
        confirm.setHeaderText("Pastikan tidak ada uang yang sudah dibelanjakan.");
        confirm.setContentText("Pembatalan ini menyatakan pembelian gagal dan tidak ada pengeluaran.");
        return confirm.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL)
                .getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE;
    }

    private void styleDialog(Dialog<?> dialog) {
        dialog.initOwner(ownerWindow);
        DialogPane pane = dialog.getDialogPane();
        pane.setMinWidth(520);
        pane.setPrefWidth(520);
        pane.getStyleClass().add("market-dialog");
        pane.getStylesheets().add(MarketplaceController.class.getResource(
                "/id/nitipyuk/client/ui/design-preview.css").toExternalForm());
        pane.getStylesheets().add(MarketplaceController.class.getResource(
                "/id/nitipyuk/client/ui/auth/authentication.css").toExternalForm());
    }

    private void submitMutation(PendingOrderMutation operation, String successText,
            BiConsumer<MutationReceipt, String> after) {
        if (!requireSession()) {
            return;
        }
        if (!isRetryAllowed(operation)) {
            showNotice("Tindakan tertunda hanya dapat dilanjutkan pada akun dan server asal.", true);
            return;
        }
        long session = sessionGeneration;
        Screen submittedScreen = currentScreen;
        long navigation = navigationGeneration;
        if (!pendingMutations.isCurrent(operation)) {
            return;
        }
        operationRequestInFlight = true;
        setBusy(true, "Menyimpan titipan…");
        orders.submit(operation).whenComplete((receipt, failure) -> Platform.runLater(() -> {
            if (session != sessionGeneration) {
                return;
            }
            operationRequestInFlight = false;
            boolean stillOnSubmittedScreen = navigation == navigationGeneration && currentScreen == submittedScreen;
            setBusy(false, null);
            if (failure != null) {
                ProtocolErrorCode code = errorCode(failure);
                if (OrderClientService.isPersistedLogicalOutcome(code)) {
                    pendingMutations.resolve(operation);
                    if (stillOnSubmittedScreen) {
                        showNotice(messageFor(code), true);
                        refreshCurrentOrder();
                    } else {
                        renderRecoveryBanner();
                        showScreen(currentScreen);
                    }
                } else {
                    renderRecoveryBanner();
                    if (stillOnSubmittedScreen) {
                        showNotice("Belum dapat memastikan hasil tindakan. Periksa kembali setelah terhubung.", true);
                    }
                }
                return;
            }
            clearSubmittedDraft(operation);
            pendingMutations.resolve(operation);
            renderRecoveryBanner();
            if (stillOnSubmittedScreen) {
                after.accept(receipt, successText);
            } else {
                showScreen(currentScreen);
            }
        }));
    }

    private void retryPendingOperation() {
        PendingOrderMutation operation = currentPendingOperation();
        if (operation == null || !isRetryAllowed(operation) || orders == null || busy) {
            return;
        }
        submitMutation(operation, "Tindakan selesai tersimpan.",
                (receipt, text) -> openDetail(receipt.orderId(), listOrigin, text));
    }

    private void checkPendingOutcome() {
        PendingOrderMutation operation = currentPendingOperation();
        if (operation == null || !isRetryAllowed(operation) || orders == null || busy) {
            return;
        }
        long session = sessionGeneration;
        Screen submittedScreen = currentScreen;
        long navigation = navigationGeneration;
        operationRequestInFlight = true;
        setBusy(true, "Memeriksa hasil tindakan…");
        orders.operationStatus(operation).whenComplete((status, failure) -> Platform.runLater(() -> {
            if (session != sessionGeneration) {
                return;
            }
            operationRequestInFlight = false;
            boolean stillOnSubmittedScreen = navigation == navigationGeneration && currentScreen == submittedScreen;
            setBusy(false, null);
            if (failure != null) {
                renderRecoveryBanner();
                if (stillOnSubmittedScreen) {
                    showNotice("Belum dapat memastikan hasil tindakan. Periksa kembali setelah terhubung.", true);
                }
                return;
            }
            switch (status.state()) {
                case COMMITTED -> {
                    clearSubmittedDraft(operation);
                    pendingMutations.resolve(operation);
                    renderRecoveryBanner();
                    if (stillOnSubmittedScreen) {
                        openDetail(status.result().orderId(), listOrigin,
                                "Tindakan sebelumnya sudah tersimpan.");
                    } else {
                        showScreen(currentScreen);
                    }
                }
                case REJECTED -> {
                    pendingMutations.resolve(operation);
                    renderRecoveryBanner();
                    if (stillOnSubmittedScreen) {
                        showNotice(messageFor(status.errorCode()), true);
                        refreshCurrentOrder();
                    } else {
                        showScreen(currentScreen);
                    }
                }
                case NOT_FOUND -> {
                    renderRecoveryBanner();
                    if (stillOnSubmittedScreen) {
                        showNotice("Hasil belum tercatat. Ulangi tindakan tersimpan dengan ID yang sama untuk memastikan hasilnya.", true);
                    }
                }
            }
        }));
    }

    private boolean isRetryAllowed(PendingOrderMutation operation) {
        return profile != null && endpoint != null && profile.id().equals(operation.actorId())
                && endpoint.equals(operation.serverEndpoint());
    }

    private PendingOrderMutation currentPendingOperation() {
        return profile == null || endpoint == null ? null : pendingMutations.get(profile.id(), endpoint);
    }

    private boolean canStartMutation() {
        if (currentPendingOperation() != null) {
            renderRecoveryBanner();
            showNotice("Periksa atau ulangi tindakan tertunda sebelum memulai perubahan lain.", true);
            return false;
        }
        if (pendingMutations.size() >= PendingMutationRegistry.MAX_PENDING_SCOPES) {
            showNotice("Terlalu banyak tindakan yang belum dipastikan. Selesaikan salah satunya terlebih dahulu.", true);
            return false;
        }
        return true;
    }

    private PendingOrderMutation beginMutation(String action, JsonObject payload) {
        return beginMutation(action, payload, null);
    }

    private PendingOrderMutation beginMutation(String action, JsonObject payload, FormDraft submittedDraft) {
        if (!requireSession() || !canStartMutation()) {
            return null;
        }
        PendingOrderMutation operation = orders.newMutation(action, payload);
        if (submittedDraft != null) {
            operation = operation.withDraftSnapshot(submittedDraft.draftId, submittedDraft.revision);
        }
        if (!pendingMutations.remember(operation)) {
            showNotice("Terlalu banyak tindakan yang belum dipastikan. Selesaikan salah satunya terlebih dahulu.", true);
            return null;
        }
        renderRecoveryBanner();
        return operation;
    }

    private void clearSubmittedDraft(PendingOrderMutation operation) {
        if (operation.draftId() != null && draft != null && draft.draftId.equals(operation.draftId())
                && draft.revision == operation.draftRevision()) {
            draft = null;
        }
    }

    private boolean mutationContextStillCurrent(OrderSummary order, long expectedSession) {
        return expectedSession == sessionGeneration && orders != null && connection != null && profile != null
                && currentScreen == Screen.DETAIL && selectedOrder != null
                && selectedOrder.id().equals(order.id()) && selectedOrder.version() == order.version()
                && selectedOrder.status() == order.status();
    }

    private void renderRecoveryBanner() {
        PendingOrderMutation pendingOperation = currentPendingOperation();
        if (pendingOperation == null || busy || operationRequestInFlight) {
            manage(recoveryBanner, false);
            return;
        }
        boolean sameEndpoint = endpoint != null && endpoint.equals(pendingOperation.serverEndpoint());
        recoveryText.setText("Ada tindakan dengan hasil yang belum diketahui. Periksa status atau ulangi dengan ID yang sama.");
        manage(checkOutcomeButton, sameEndpoint && orders != null);
        manage(retryOperationButton, sameEndpoint && orders != null);
        checkOutcomeButton.setDisable(busy);
        retryOperationButton.setDisable(busy);
        manage(recoveryBanner, true);
    }

    private void renderCurrent() {
        switch (currentScreen) {
            case DASHBOARD -> renderDashboard();
            case EXPLORE -> renderExplore();
            case CREATE -> renderForm(false);
            case EDIT -> renderForm(true);
            case DETAIL -> renderDetail();
            case MY_ORDERS -> renderMyOrders();
            case HISTORY -> renderHistory();
        }
    }

    private void refreshCurrentOrder() {
        if ((currentScreen == Screen.DETAIL || currentScreen == Screen.EDIT)
                && selectedOrder != null && orders != null) {
            invalidateBudgetInfo(selectedOrder.id());
            long session = sessionGeneration;
            long request = ++requestGeneration;
            Screen refreshScreen = currentScreen;
            UUID refreshedOrderId = selectedOrder.id();
            canonicalRefreshRequired = true;
            if (refreshScreen == Screen.EDIT && draft != null && draft.edit) {
                draft.stale = true;
            }
            setActivity("Memuat versi terbaru…");
            orders.detail(refreshedOrderId).whenComplete((result, failure) -> Platform.runLater(() -> {
                if (!accepts(session, request)) {
                    return;
                }
                setActivity(null);
                if (failure == null) {
                    canonicalRefreshRequired = false;
                    if (refreshScreen == Screen.EDIT && draft != null && draft.edit
                            && draft.orderId.equals(result.id()) && draft.sourceVersion != result.version()) {
                        draft.stale = true;
                    }
                    selectedOrder = result;
                    if (refreshScreen == Screen.DETAIL) {
                        if (detailReadRetryPending) {
                            restoreDetailNoticeAfterRead();
                        } else {
                            markConflictNoticeRefreshed();
                        }
                    }
                    if (currentScreen == Screen.EDIT) {
                        renderForm(true);
                    } else {
                        renderDetail();
                    }
                } else {
                    ProtocolErrorCode code = errorCode(failure);
                    if (code == ProtocolErrorCode.NOT_FOUND || code == ProtocolErrorCode.FORBIDDEN) {
                        boolean conflictNoticeDiscarded = refreshScreen == Screen.DETAIL
                                && discardConflictNoticeForUnavailableDetail();
                        if (refreshScreen == Screen.DETAIL && !conflictNoticeDiscarded) {
                            beginDetailReadRecovery();
                        }
                        selectedOrder = null;
                        detailRequestId = null;
                        if (draft != null && draft.edit && draft.orderId.equals(refreshedOrderId)) {
                            draft = null;
                        }
                        canonicalRefreshRequired = false;
                        currentScreen = Screen.DETAIL;
                        notice = "Titipan tidak tersedia atau kamu tidak memiliki akses.";
                        noticeIsError = true;
                        if (refreshScreen == Screen.DETAIL && !conflictNoticeDiscarded) {
                            combineDetailReadFailureNotice();
                        }
                        presentationChanged.accept(new Presentation(
                                Screen.DETAIL.title, currentSection(), captureState()));
                        renderDetail();
                    } else {
                        if (currentScreen == Screen.EDIT) {
                            notice = messageFor(code);
                            noticeIsError = true;
                            renderForm(true);
                        } else {
                            showDetailReadFailure(failure);
                        }
                    }
                }
            }));
        }
    }

    private void reloadEditDraft() {
        if (currentScreen != Screen.EDIT || selectedOrder == null || profile == null || endpoint == null) {
            return;
        }
        if (canonicalRefreshRequired) {
            refreshCurrentOrder();
            return;
        }
        draft = FormDraft.from(selectedOrder, profile.id(), endpoint);
        showScreen(Screen.EDIT);
    }

    private void openDetail(UUID orderId, Screen from) {
        openDetail(orderId, from, null);
    }

    private void openDetail(UUID orderId, Screen from, String successNotice) {
        if (from == Screen.DASHBOARD || from == Screen.EXPLORE || from == Screen.MY_ORDERS) {
            listOrigin = from;
        }
        returnScreen = from == Screen.DETAIL ? listOrigin : from;
        selectedOrder = null;
        invalidateBudgetInfo(orderId);
        detailRequestId = orderId;
        detailNoticeToRestore = successNotice;
        detailNoticeToRestoreIsError = false;
        detailReadRetryPending = false;
        canonicalRefreshRequired = false;
        currentScreen = Screen.DETAIL;
        requestGeneration++;
        notice = null;
        presentationChanged.accept(new Presentation(Screen.DETAIL.title, currentSection(), captureState()));
        screenBody.getChildren().clear();
        screenBody.getChildren().setAll(pageIntro("Memuat detail titipan…"));
        loadDetail(orderId, sessionGeneration, requestGeneration, successNotice);
    }

    private void invalidateBudgetInfo(UUID orderId) {
        if (orderId == null) return;
        if (currentBudgetInfo != null && orderId.toString().equals(safeString(currentBudgetInfo, "orderId", ""))) {
            currentBudgetInfo = null;
            budgetLoadFailed = false;
        }
        if (orderId.equals(budgetLoadingOrderId)) {
            budgetRequestGeneration++;
            budgetLoadingOrderId = null;
        }
    }

    private void openHistory(OrderSummary order) {
        returnScreen = Screen.DETAIL;
        pageIndex = 0;
        selectedOrder = order;
        showScreen(Screen.HISTORY);
    }

    private void openForm(boolean edit) {
        if (!requireSession()) {
            return;
        }
        if (edit && (selectedOrder == null || !isRequester(selectedOrder)
                || selectedOrder.status() != OrderStatus.OPEN)) {
            return;
        }
        returnScreen = edit ? Screen.DETAIL : currentScreen;
        if (!edit && (draft == null || draft.edit || profile == null || endpoint == null
                || !draft.actorId.equals(profile.id()) || !draft.serverEndpoint.equals(endpoint))) {
            draft = FormDraft.empty(profile.id(), endpoint);
        }
        showScreen(edit ? Screen.EDIT : Screen.CREATE);
    }

    private void goBack() {
        if (currentScreen == Screen.HISTORY) {
            showScreen(Screen.DETAIL);
            return;
        }
        if (currentScreen == Screen.EDIT && selectedOrder != null) {
            showScreen(Screen.DETAIL);
            return;
        }
        Screen destination = returnScreen;
        if (destination == Screen.CREATE || destination == Screen.EDIT || destination == Screen.DETAIL
                || destination == Screen.HISTORY) {
            destination = Screen.MY_ORDERS;
        }
        showScreen(destination);
    }

    private boolean requireSession() {
        if (orders != null && profile != null && connection != null) {
            return true;
        }
        showNotice("Sesi berakhir. Hubungkan kembali, lalu masuk lagi.", true);
        return false;
    }

    private boolean accepts(long session, long request) {
        return session == sessionGeneration && request == requestGeneration && orders != null;
    }

    private void showReadFailure(Throwable failure) {
        ProtocolErrorCode code = errorCode(failure);
        if (code == ProtocolErrorCode.AUTH_REQUIRED) {
            showNotice("Sesi berakhir. Sambungkan kembali ke server, lalu masuk lagi.", true);
        } else if (code == ProtocolErrorCode.NOT_FOUND || code == ProtocolErrorCode.FORBIDDEN) {
            detailRequestId = null;
            showNotice("Titipan tidak tersedia atau kamu tidak memiliki akses.", true);
        } else if (code != null) {
            showNotice(messageFor(code), true);
        } else {
            showNotice("Data belum dapat dimuat. Periksa koneksi, lalu coba lagi.", true);
        }
    }

    private void showDetailReadFailure(Throwable failure) {
        beginDetailReadRecovery();
        showReadFailure(failure);
        combineDetailReadFailureNotice();
        renderDetail();
    }

    private void beginDetailReadRecovery() {
        if (!detailReadRetryPending && detailNoticeToRestore == null) {
            detailNoticeToRestore = notice;
            detailNoticeToRestoreIsError = noticeIsError;
        }
        detailReadRetryPending = true;
    }

    private boolean discardConflictNoticeForUnavailableDetail() {
        if (isConflictNotice(notice) || isConflictNotice(detailNoticeToRestore)) {
            clearDetailNoticeRestore();
            detailReadRetryPending = false;
            return true;
        }
        return false;
    }

    private static boolean isConflictNotice(String message) {
        return message != null && (message.startsWith(VERSION_CONFLICT_NOTICE)
                || message.startsWith(VERSION_CONFLICT_REFRESHED_NOTICE));
    }

    private void combineDetailReadFailureNotice() {
        if (detailNoticeToRestore != null && !detailNoticeToRestore.isBlank()
                && notice != null && !notice.isBlank()) {
            notice = detailNoticeToRestore + " " + notice;
            noticeIsError = true;
        }
    }

    private void restoreDetailNoticeAfterRead() {
        notice = detailNoticeToRestore;
        noticeIsError = detailNoticeToRestoreIsError;
        detailReadRetryPending = false;
        clearDetailNoticeRestore();
        markConflictNoticeRefreshed();
    }

    private void markConflictNoticeRefreshed() {
        if (VERSION_CONFLICT_NOTICE.equals(notice)) {
            notice = VERSION_CONFLICT_REFRESHED_NOTICE;
        }
    }

    private void clearDetailNoticeRestore() {
        detailNoticeToRestore = null;
        detailNoticeToRestoreIsError = false;
    }

    private void showNotice(String text, boolean error) {
        notice = text;
        noticeIsError = error;
        if (currentScreen == Screen.DETAIL) {
            renderDetail();
        } else {
            renderRecoveryBanner();
            addNoticeAtTop();
        }
    }

    private void addNoticeAtTop() {
        if (notice != null && !notice.isBlank()) {
            addInlineNotice(notice, noticeIsError);
        }
    }

    private void addInlineNotice(String text, boolean error) {
        Node inline = currentScreen == Screen.MESSAGES ? screenBody.lookup("#chatComposerArea") : null;
        VBox noticeHost = inline instanceof VBox area ? area : screenBody;
        noticeHost.getChildren().removeIf(node -> "marketNotice".equals(node.getId()));
        if (text == null || text.isBlank()) {
            return;
        }
        Label message = messageBox(text, error);
        message.setId("marketNotice");
        message.setAccessibleRole(javafx.scene.AccessibleRole.TEXT);
        if (inline != null) message.getStyleClass().add("chat-feedback");
        int position = inline != null ? 0 : Math.min(1, noticeHost.getChildren().size());
        noticeHost.getChildren().add(position, message);
    }

    private void retryCurrentRead() {
        switch (currentScreen) {
            case DASHBOARD -> showScreen(Screen.DASHBOARD);
            case EXPLORE -> loadExplore(pageIndex);
            case MY_ORDERS -> refreshMyOrders();
            case DETAIL -> {
                if (selectedOrder != null) {
                    refreshCurrentOrder();
                } else if (detailRequestId != null) {
                    openDetail(detailRequestId, listOrigin, detailNoticeToRestore);
                } else {
                    showMyOrders();
                }
            }
            case HISTORY -> showScreen(Screen.HISTORY);
            case MESSAGES -> showMessages();
            case NOTIFICATIONS -> showNotifications();
            case CREATE, EDIT -> { }
        }
    }

    private void setActivity(String text) {
        boolean active = text != null;
        loading.setVisible(active);
        loading.setManaged(active);
        activity.setText(active ? text : "");
        activity.setVisible(active);
        activity.setManaged(active);
        activityRow.setManaged(active);
        activityRow.setVisible(active);
        busy = active;
        screenBody.setDisable(active);
        checkOutcomeButton.setDisable(active);
        retryOperationButton.setDisable(active);
        renderRecoveryBanner();
    }

    private void setBusy(boolean value, String text) {
        busy = value;
        if (value) {
            setActivity(text);
        } else {
            setActivity(null);
        }
        renderRecoveryBanner();
    }

    private HBox pageHeader(String titleText, String subtitleText, Button action) {
        HBox header = new HBox(16);
        header.getStyleClass().add("market-page-header");
        header.setAlignment(Pos.TOP_LEFT);
        VBox title = pageIntro(titleText, subtitleText);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        header.getChildren().addAll(title, action);
        return header;
    }

    private VBox pageIntro(String subtitle) {
        VBox intro = new VBox(5);
        Label support = new Label(subtitle);
        support.setWrapText(true);
        support.getStyleClass().add("body-secondary");
        intro.getChildren().add(support);
        return intro;
    }

    private VBox metricCard(String label, Label value) {
        VBox card = new VBox(7);
        card.getStyleClass().add("metric-card");
        Label heading = new Label(label);
        heading.setWrapText(true);
        heading.getStyleClass().add("metric-title");
        card.getChildren().addAll(value, heading);
        return card;
    }

    private Label metricValue(String value) {
        Label label = new Label(value);
        label.getStyleClass().addAll("metric-value", "metric-value-primary");
        return label;
    }

    private VBox orderCard(OrderListItem order, Runnable open) {
        VBox card = new VBox(8);
        card.getStyleClass().add("order-card");
        card.setMaxWidth(460);
        HBox heading = new HBox(8);
        heading.setAlignment(Pos.TOP_LEFT);
        Label title = new Label(order.title());
        title.setWrapText(true);
        title.getStyleClass().add("card-title");
        HBox.setHgrow(title, Priority.ALWAYS);
        Label status = new Label(statusLabel(order.status()));
        status.getStyleClass().addAll("status-pill", statusClass(order.status()));
        heading.getChildren().setAll(title, status);
        Label place = new Label(order.purchaseLocation());
        place.setWrapText(true);
        place.getStyleClass().add("body-secondary");
        HBox location = new HBox(7, new IconGlyph("pin", "#615B54"), place);
        location.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(place, Priority.ALWAYS);
        Label deadline = new Label("Batas: " + formatDeadline(order.deadlineMs()));
        deadline.getStyleClass().add("deadline");
        HBox amounts = new HBox(14);
        amounts.getChildren().addAll(amountLabel("Belanja", order.budgetMinor()),
                amountLabel("Imbalan", order.feeMinor()));
        boolean own = profile != null && profile.id().equals(order.requesterId());
        Label requester = new Label(own ? "Titipanmu" : "Peminta: " + order.requesterDisplayName());
        if (own) requester.getStyleClass().add("editorial-kicker");
        requester.setWrapText(true);
        requester.getStyleClass().add("field-hint");
        Button detail = listingDetail(order, open);
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox footer = new HBox(8, amounts, space, detail);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("listing-footer");
        card.getChildren().setAll(heading, location, deadline, requester, footer);
        return card;
    }

    private Button listingDetail(OrderListItem order, Runnable open) {
        Button detail = outlineButton("Detail", open);
        detail.getStyleClass().add("text-action");
        detail.setGraphic(new IconGlyph("arrow-right", "#8D3021"));
        detail.setContentDisplay(javafx.scene.control.ContentDisplay.RIGHT);
        detail.setAccessibleText("Detail titipan " + order.title());
        return detail;
    }

    private Node myOrderRow(OrderListItem order, Runnable open) {
        Label title = new Label(order.title());
        title.setWrapText(true);
        title.getStyleClass().add("card-title");
        Label location = new Label(order.purchaseLocation() + " · " + formatDeadline(order.deadlineMs()));
        location.setWrapText(true);
        location.getStyleClass().add("body-secondary");
        VBox identity = new VBox(4, title, location);
        identity.setMinWidth(0);
        Label status = new Label(statusLabel(order.status()));
        status.getStyleClass().addAll("status-pill", statusClass(order.status()));
        Button detail = listingDetail(order, open);
        FlowPane controls = new FlowPane(12, 6, status, amountLabel("Belanja", order.budgetMinor()),
                amountLabel("Imbalan", order.feeMinor()), detail);
        controls.setPrefWrapLength(300);
        controls.setAlignment(Pos.CENTER_LEFT);
        GridPane row = pairedSections(identity, controls, 680, 50);
        row.getStyleClass().add("my-order-row");
        return row;
    }

    private static GridPane pairedSections(Node first, Node second, double breakpoint, double firstShare) {
        GridPane grid = new GridPane();
        grid.setHgap(24);
        grid.setVgap(12);
        grid.setMinWidth(0);
        grid.getChildren().addAll(first, second);
        grid.getColumnConstraints().add(percentColumn(100));
        GridPane.setRowIndex(second, 1);
        grid.widthProperty().addListener((observable, oldWidth, width) -> {
            boolean stacked = width.doubleValue() < breakpoint;
            if (stacked == (grid.getColumnConstraints().size() == 1)) return;
            if (stacked) {
                grid.getColumnConstraints().setAll(percentColumn(100));
            } else {
                grid.getColumnConstraints().setAll(percentColumn(firstShare), percentColumn(100 - firstShare));
            }
            GridPane.setColumnIndex(second, stacked ? 0 : 1);
            GridPane.setRowIndex(second, stacked ? 1 : 0);
        });
        return grid;
    }

    private static VBox editorialIntro(String headline, String description) {
        Label title = new Label(headline);
        title.setWrapText(true);
        title.getStyleClass().add("editorial-display");
        Label detail = new Label(description);
        detail.setWrapText(true);
        detail.getStyleClass().add("editorial-description");
        return new VBox(12, title, detail);
    }

    private VBox historyRow(OrderHistoryEntry entry) {
        VBox row = new VBox(4);
        row.getStyleClass().addAll("order-row-card", "market-history-entry");
        HBox top = new HBox(8);
        top.setAlignment(Pos.CENTER_LEFT);
        Label state = new Label(statusLabel(entry.toStatus()));
        state.getStyleClass().addAll("status-pill", statusClass(entry.toStatus()));
        Label actor = new Label(entry.actorDisplayName());
        actor.getStyleClass().add("body-secondary");
        top.getChildren().addAll(state, actor);
        Label date = new Label(LOCAL_DATE_TIME.format(Instant.ofEpochMilli(entry.occurredAtMs())
                .atZone(ZoneId.systemDefault())));
        date.getStyleClass().add("field-hint");
        Label reason = new Label(displayHistoryReason(entry));
        reason.setWrapText(true);
        row.getChildren().addAll(top, date, reason);
        row.setAccessibleText("Perubahan ke " + statusLabel(entry.toStatus()) + " oleh "
                + entry.actorDisplayName() + ", " + LOCAL_DATE_TIME.format(Instant.ofEpochMilli(entry.occurredAtMs())
                .atZone(ZoneId.systemDefault())) + ". " + displayHistoryReason(entry));
        return row;
    }

    private VBox labeledValue(String label, String value) {
        VBox group = new VBox(4);
        Label caption = new Label(label);
        caption.getStyleClass().add("field-hint");
        Label data = new Label(value);
        data.setWrapText(true);
        data.getStyleClass().add("body-primary");
        group.getChildren().addAll(caption, data);
        return group;
    }

    private HBox amountLabel(String label, long amount) {
        VBox value = new VBox(3);
        Label caption = new Label(label);
        caption.getStyleClass().add("amount-heading");
        Label number = new Label(money(amount));
        number.getStyleClass().add("amount-value");
        value.getChildren().addAll(caption, number);
        HBox holder = new HBox(value);
        holder.setAlignment(Pos.CENTER_LEFT);
        return holder;
    }

    private VBox emptyState(String title, String description) {
        VBox box = new VBox(7);
        box.getStyleClass().add("empty-state");
        Label heading = new Label(title);
        heading.getStyleClass().add("section-title");
        Label text = new Label(description);
        text.setWrapText(true);
        text.getStyleClass().add("body-secondary");
        box.getChildren().addAll(heading, text);
        return box;
    }

    private HBox pageControls(Runnable previous, Runnable next) {
        HBox controls = new HBox(10);
        controls.setAlignment(Pos.CENTER_RIGHT);
        Button back = outlineButton("Sebelumnya", previous);
        Button forward = outlineButton("Berikutnya", next);
        back.setId("previousPage");
        forward.setId("nextPage");
        controls.getChildren().addAll(back, forward);
        controls.setManaged(false);
        controls.setVisible(false);
        return controls;
    }

    private void updatePageControls(OrderPage<?> result) {
        Node controls = screenBody.getChildren().stream().filter(node -> node instanceof HBox row
                && row.getChildren().size() == 2 && row.getChildren().getFirst() instanceof Button button
                && "previousPage".equals(button.getId())).findFirst().orElse(null);
        if (controls instanceof HBox row) {
            row.setVisible(result.page() > 0 || result.hasMore());
            row.setManaged(row.isVisible());
            row.getChildren().get(0).setDisable(result.page() == 0 || busy);
            row.getChildren().get(1).setDisable(!result.hasMore() || busy);
        }
    }

    private GridPane responsiveGrid(double hgap, double vgap, double threeColumnThreshold, double twoColumnThreshold) {
        GridPane grid = new GridPane();
        grid.setHgap(hgap);
        grid.setVgap(vgap);
        grid.setMaxWidth(Double.MAX_VALUE);
        grid.widthProperty().addListener((observable, oldValue, width) -> reflow(grid, width.doubleValue(),
                threeColumnThreshold, twoColumnThreshold));
        return grid;
    }

    private void reflow(GridPane grid, double width, double threeColumnThreshold, double twoColumnThreshold) {
        if (width <= 0) {
            return;
        }
        int columns = width >= threeColumnThreshold ? 3 : width >= twoColumnThreshold ? 2 : 1;
        if (!grid.getChildren().isEmpty()
                && grid.getChildren().stream().allMatch(node -> node.getStyleClass().contains("order-card"))) {
            columns = Math.min(columns, grid.getChildren().size());
        }
        grid.getColumnConstraints().clear();
        for (int column = 0; column < columns; column++) {
            ColumnConstraints constraint = new ColumnConstraints();
            constraint.setPercentWidth(100.0 / columns);
            constraint.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(constraint);
        }
        List<Node> cards = List.copyOf(grid.getChildren());
        grid.getChildren().clear();
        for (int index = 0; index < cards.size(); index++) {
            grid.add(cards.get(index), index % columns, index / columns);
        }
    }

    private Button primaryButton(String text, Runnable action) {
        Button button = new Button(text);
        button.getStyleClass().add("button-primary");
        button.setAccessibleText(text);
        button.setOnAction(event -> action.run());
        return button;
    }

    private Button outlineButton(String text, Runnable action) {
        Button button = new Button(text);
        button.getStyleClass().add("button-outline");
        button.setAccessibleText(text);
        button.setOnAction(event -> action.run());
        return button;
    }

    private FlowPane buttonRow(Button... buttons) {
        FlowPane row = new FlowPane(10, 10, buttons);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private Label messageBox(String text, boolean error) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add("market-message");
        label.pseudoClassStateChanged(ERROR, error);
        return label;
    }

    private void updateDraftEstimate(FormDraft form, Label estimate) {
        estimate.setText("Perkiraan total: " + formatDraftEstimate(form));
    }

    private String formatDraftEstimate(FormDraft form) {
        try {
            long budget = Long.parseLong(form.budget.strip());
            long fee = Long.parseLong(form.fee.strip());
            return money(Math.addExact(budget, fee));
        } catch (RuntimeException ignored) {
            return "—";
        }
    }

    private String validate(TextField field, String requiredMessage, int maxCodePoints) {
        return validateText(field, field.getText(), requiredMessage, maxCodePoints);
    }

    private String validate(TextArea field, String requiredMessage, int maxCodePoints) {
        return validateText(field, field.getText(), requiredMessage, maxCodePoints);
    }

    private String validateText(Node field, String input, String requiredMessage, int maxCodePoints) {
        String value = cleanText(input);
        if (value == null) {
            invalid(field, "Isian mengandung karakter yang tidak didukung.");
            return null;
        }
        if (requiredMessage != null && !requiredMessage.isBlank() && value.isBlank()) {
            invalid(field, requiredMessage);
            return null;
        }
        if (value.codePointCount(0, value.length()) > maxCodePoints) {
            invalid(field, "Teks terlalu panjang.");
            return null;
        }
        return value;
    }

    private static String cleanText(String input) {
        if (input == null || input.indexOf('\0') >= 0) {
            return null;
        }
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= input.length() || !Character.isLowSurrogate(input.charAt(i + 1))) {
                    return null;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return null;
            }
        }
        return input.strip();
    }

    private Long amount(TextField field, boolean positive) {
        String value = field.getText().strip();
        if (!value.matches("[0-9]{1,19}")) {
            invalid(field, "Masukkan jumlah Rupiah sebagai angka bulat.");
            return null;
        }
        try {
            long amount = Long.parseLong(value);
            if (positive && amount == 0) {
                invalid(field, "Anggaran belanja harus lebih dari Rp 0.");
                return null;
            }
            return amount;
        } catch (NumberFormatException ignored) {
            invalid(field, "Jumlah melampaui batas angka yang didukung.");
            return null;
        }
    }

    private Long deadline(FormDraft form) {
        try {
            LocalDate date = form.deadlineDate.getValue();
            LocalTime time = LocalTime.parse(form.deadlineTime.getText().strip());
            long timestamp = LocalDateTime.of(date, time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            if (timestamp <= System.currentTimeMillis()) {
                invalid(form.deadlineTime, "Batas penerimaan harus berada di masa depan.");
                return null;
            }
            return timestamp;
        } catch (DateTimeParseException | NullPointerException failure) {
            invalid(form.deadlineTime, "Masukkan waktu dengan format HH:mm.");
            return null;
        }
    }

    private void invalid(TextField field, String detail) {
        field.pseudoClassStateChanged(INVALID, true);
        field.setAccessibleHelp(detail);
        showNotice(detail, true);
        field.requestFocus();
    }

    private void invalid(TextArea field, String detail) {
        field.pseudoClassStateChanged(INVALID, true);
        field.setAccessibleHelp(detail);
        showNotice(detail, true);
        field.requestFocus();
    }

    private void invalid(Node field, String detail) {
        if (field instanceof TextField textField) {
            invalid(textField, detail);
        } else if (field instanceof TextArea textArea) {
            invalid(textArea, detail);
        }
    }

    private static Label fieldLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("field-label");
        return label;
    }

    private static boolean isExpired(OrderSummary order) {
        return order.deadlineMs() <= System.currentTimeMillis();
    }

    private boolean isRequester(OrderSummary order) {
        return orders != null && orders.actorId().equals(order.requesterId());
    }

    private boolean isAssignedRunner(OrderSummary order) {
        return orders != null && order.runnerId() != null && orders.actorId().equals(order.runnerId());
    }

    private boolean isParticipant(OrderSummary order) {
        return isRequester(order) || isAssignedRunner(order);
    }

    private String scopeLabel(OrderClientService.Scope value) {
        return switch (value) {
            case ALL -> "Semua";
            case REQUESTED -> "Saya minta";
            case HELPED -> "Saya bantu";
        };
    }

    private String groupLabel(OrderClientService.StatusGroup value) {
        return switch (value) {
            case ALL -> "Semua status";
            case ACTIVE -> "Aktif";
            case HISTORY -> "Riwayat";
        };
    }

    private static String statusLabel(OrderStatus status) {
        return switch (status) {
            case OPEN -> "Tersedia";
            case ACCEPTED -> "Diterima runner";
            case PURCHASING -> "Sedang dibeli";
            case DELIVERING -> "Sedang diantar";
            case DELIVERED -> "Menunggu konfirmasi";
            case COMPLETED -> "Selesai";
            case CANCELLED -> "Dibatalkan";
            case EXPIRED -> "Kedaluwarsa";
        };
    }

    private static String statusClass(OrderStatus status) {
        return switch (status) {
            case OPEN -> "status-open";
            case ACCEPTED -> "status-progress";
            case PURCHASING, DELIVERED -> "status-warning";
            case DELIVERING -> "status-open";
            case COMPLETED -> "status-completed";
            case CANCELLED -> "status-cancelled";
            case EXPIRED -> "status-expired";
        };
    }

    private static String money(long amount) {
        return "Rp " + RUPIAH.format(amount);
    }

    private static long estimatedTotal(long budget, long fee) {
        return Math.addExact(budget, fee);
    }

    static long finalTotal(long actualCost, long fee) {
        if (actualCost < 0 || fee < 0) {
            throw new IllegalArgumentException("Order amounts cannot be negative");
        }
        return Math.addExact(actualCost, fee);
    }

    static String displayHistoryReason(OrderHistoryEntry entry) {
        String reason = entry.reason();
        if (entry.toStatus() == OrderStatus.CANCELLED) {
            return reason.isBlank() ? "Titipan dibatalkan." : reason;
        }
        if (entry.fromStatus() == null && entry.toStatus() == OrderStatus.OPEN) {
            return "Titipan dipublikasikan.";
        }
        if (entry.fromStatus() == OrderStatus.OPEN && entry.toStatus() == OrderStatus.ACCEPTED) {
            return "Runner menerima titipan.";
        }
        if (entry.fromStatus() == OrderStatus.OPEN && entry.toStatus() == OrderStatus.OPEN
                && "ORDER_UPDATED".equals(reason)) {
            return "Detail titipan diperbarui.";
        }
        if (entry.fromStatus() == OrderStatus.ACCEPTED && entry.toStatus() == OrderStatus.PURCHASING
                && "RUNNER_STARTED_PURCHASE".equals(reason)) {
            return "Runner memulai pembelian.";
        }
        if (entry.fromStatus() == OrderStatus.PURCHASING && entry.toStatus() == OrderStatus.DELIVERING
                && "RUNNER_RECORDED_PURCHASE_COST".equals(reason)) {
            return "Biaya pembelian aktual dicatat.";
        }
        if (entry.fromStatus() == OrderStatus.DELIVERING && entry.toStatus() == OrderStatus.DELIVERED
                && "RUNNER_REPORTED_DELIVERY".equals(reason)) {
            return "Runner menandai titipan sudah diserahkan.";
        }
        if (entry.fromStatus() == OrderStatus.DELIVERED && entry.toStatus() == OrderStatus.COMPLETED
                && "REQUESTER_CONFIRMED_DELIVERY".equals(reason)) {
            return "Peminta mengonfirmasi penerimaan titipan.";
        }
        return reason.isBlank() ? "Status diperbarui." : reason;
    }

    private static String formatDeadline(long time) {
        return LOCAL_DATE_TIME.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()));
    }

    private static VBox pageIntro(String headingText, String subtitle) {
        VBox intro = new VBox(5);
        Label heading = new Label(headingText);
        heading.setWrapText(true);
        heading.getStyleClass().add("market-page-heading");
        Label support = new Label(subtitle);
        support.setWrapText(true);
        support.getStyleClass().add("body-secondary");
        intro.getStyleClass().add("market-page-intro");
        intro.getChildren().add(heading);
        if (subtitle != null && !subtitle.isBlank()) {
            intro.getChildren().add(support);
        }
        return intro;
    }

    private static ProtocolErrorCode errorCode(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof java.util.concurrent.ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause instanceof AuthenticationService.Rejected rejected ? rejected.code() : null;
    }

    /** These codes are produced by transactionally stored M4 domain outcomes. Transport and precheck
     * rejections must keep the operation ID and payload pending because the mutation may have committed. */
    private static boolean isPersistedP1MutationRejection(ProtocolErrorCode code) {
        if (code == null) return false;
        return switch (code) {
            case FORBIDDEN, NOT_FOUND, ORDER_NOT_AVAILABLE, VERSION_CONFLICT,
                    INVALID_TRANSITION, BUDGET_EXCEEDED -> true;
            default -> false;
        };
    }

    private static String messageFor(ProtocolErrorCode code) {
        if (code == null) {
            return "Tidak dapat memuat data. Periksa koneksi lalu coba lagi.";
        }
        return switch (code) {
            case VERSION_CONFLICT -> VERSION_CONFLICT_NOTICE;
            case ORDER_NOT_AVAILABLE -> "Titipan sudah diambil atau tidak lagi tersedia.";
            case INVALID_TRANSITION -> "Tindakan ini tidak sesuai dengan tahap titipan.";
            case BUDGET_EXCEEDED -> "Biaya pembelian melebihi anggaran titipan.";
            case AUTH_REQUIRED -> "Sesi berakhir. Sambungkan kembali, lalu masuk lagi.";
            case NOT_FOUND, FORBIDDEN -> "Titipan tidak tersedia atau kamu tidak memiliki akses.";
            case SERVER_BUSY -> "Server sedang sibuk. Coba lagi sebentar.";
            default -> "Server menolak tindakan. Periksa kembali informasi titipan.";
        };
    }

    private void manage(Node node, boolean active) {
        node.setManaged(active);
        node.setVisible(active);
    }

    @Override
    public void close() {
        clearSession();
        fileWorker.shutdownNow();
    }

    public enum Section { DASHBOARD, EXPLORE, MY_ORDERS, MESSAGES, NOTIFICATIONS }

    public record Presentation(String title, Section selectedSection, String captureState) { }

    private enum Screen {
        DASHBOARD("Beranda"), EXPLORE("Jelajahi"), CREATE("Buat Titipan"), EDIT("Ubah Titipan"),
        DETAIL("Detail Titipan"), MY_ORDERS("Pesanan Saya"), HISTORY("Riwayat Titipan"),
        MESSAGES("Pesan"), NOTIFICATIONS("Notifikasi");

        private final String title;

        Screen(String title) {
            this.title = title;
        }
    }

    private static final class FormDraft {
        private final UUID draftId = UUID.randomUUID();
        private final UUID actorId;
        private final ServerEndpoint serverEndpoint;
        private final boolean edit;
        private final UUID orderId;
        private final long sourceVersion;
        private long revision;
        private boolean stale;
        private String title = "";
        private String details = "";
        private String purchaseLocation = "";
        private String privateAddress = "";
        private String notes = "";
        private String budget = "";
        private String fee = "";
        private LocalDate date = LocalDate.now().plusDays(1);
        private String time = "17:00";
        private TextField titleField;
        private TextArea detailsField;
        private TextField locationField;
        private TextField addressField;
        private TextArea notesField;
        private TextField budgetField;
        private TextField feeField;
        private DatePicker deadlineDate;
        private TextField deadlineTime;

        private FormDraft(UUID actorId, ServerEndpoint serverEndpoint, boolean edit, UUID orderId, long sourceVersion) {
            this.actorId = actorId;
            this.serverEndpoint = serverEndpoint;
            this.edit = edit;
            this.orderId = orderId;
            this.sourceVersion = sourceVersion;
        }

        private void touch() {
            revision++;
        }

        private static FormDraft empty(UUID actorId, ServerEndpoint serverEndpoint) {
            return new FormDraft(actorId, serverEndpoint, false, null, 0);
        }

        private static FormDraft from(OrderSummary order, UUID actorId, ServerEndpoint serverEndpoint) {
            FormDraft form = new FormDraft(actorId, serverEndpoint, true, order.id(), order.version());
            form.title = order.title();
            form.details = order.details();
            form.purchaseLocation = order.purchaseLocation();
            form.privateAddress = Objects.requireNonNullElse(order.privateDeliveryAddress(), "");
            form.notes = order.notes();
            form.budget = Long.toString(order.budgetMinor());
            form.fee = Long.toString(order.feeMinor());
            LocalDateTime local = Instant.ofEpochMilli(order.deadlineMs()).atZone(ZoneId.systemDefault()).toLocalDateTime();
            form.date = local.toLocalDate();
            form.time = local.toLocalTime().withSecond(0).withNano(0).toString();
            return form;
        }
    }

    private record PendingMessage(UUID actorId, ServerEndpoint endpoint, UUID orderId,
            UUID operationId, String text, boolean outcomeUnknown) {
        private PendingMessage(UUID actorId, ServerEndpoint endpoint, UUID orderId, UUID operationId, String text) {
            this(actorId, endpoint, orderId, operationId, text, true);
        }

        private PendingMessage knownRejected() {
            return new PendingMessage(actorId, endpoint, orderId, operationId, text, false);
        }
    }

    private record PendingReceiptUpload(UUID actorId, ServerEndpoint endpoint, UUID orderId,
            UUID operationId, JsonObject payload, byte[] bytes, String contentType) {
        private PendingReceiptUpload { payload = payload.deepCopy(); bytes = bytes.clone(); }
        @Override public JsonObject payload() { return payload.deepCopy(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    private record PendingBudgetMutation(UUID actorId, ServerEndpoint endpoint, UUID orderId,
            UUID operationId, String action, JsonObject payload) {
        private PendingBudgetMutation { payload = payload.deepCopy(); }
        @Override public JsonObject payload() { return payload.deepCopy(); }
    }

    private record ReceiptImage(String contentType) { }

    private static final class LabelNode extends Label {
        private LabelNode(Node content) {
            setGraphic(content);
            setGraphicTextGap(0);
            setMaxWidth(Double.MAX_VALUE);
            getStyleClass().add("market-intro-host");
        }
    }
}
