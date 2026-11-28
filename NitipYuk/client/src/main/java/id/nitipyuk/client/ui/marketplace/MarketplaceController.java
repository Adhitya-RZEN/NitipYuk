package id.nitipyuk.client.ui.marketplace;

import com.google.gson.JsonObject;
import id.nitipyuk.client.auth.AuthenticationService;
import id.nitipyuk.client.auth.ServerEndpoint;
import id.nitipyuk.client.order.MutationReceipt;
import id.nitipyuk.client.order.OperationStatus;
import id.nitipyuk.client.order.OrderClientService;
import id.nitipyuk.client.order.OrderPage;
import id.nitipyuk.client.order.PendingMutationRegistry;
import id.nitipyuk.client.order.PendingOrderMutation;
import id.nitipyuk.client.ui.IconGlyph;
import id.nitipyuk.shared.auth.UserProfile;
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.order.OrderHistoryEntry;
import id.nitipyuk.shared.order.OrderListItem;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.order.OrderSummary;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.io.IOException;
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
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** Production order workspace. It sends only server-backed actions; preview fixtures are not imported. */
public final class MarketplaceController implements AutoCloseable {
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("invalid");
    private static final PseudoClass ERROR = PseudoClass.getPseudoClass("error");
    private static final int PAGE_SIZE = 10;
    private static final DateTimeFormatter LOCAL_DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.forLanguageTag("id-ID"));
    private static final NumberFormat RUPIAH = NumberFormat.getIntegerInstance(Locale.forLanguageTag("id-ID"));

    private final VBox view = new VBox(16);
    private final HBox recoveryBanner = new HBox(12);
    private final Label recoveryText = new Label();
    private final Button checkOutcomeButton = new Button("Periksa hasil");
    private final Button retryOperationButton = new Button("Ulangi tindakan tersimpan");
    private final HBox activityRow = new HBox(9);
    private final ProgressIndicator loading = new ProgressIndicator();
    private final Label activity = new Label();
    private final VBox screenBody = new VBox(16);
    private final Consumer<Presentation> presentationChanged;
    private AuthenticationService.Connection connection;
    private ServerEndpoint endpoint;
    private UserProfile profile;
    private OrderClientService orders;
    private final PendingMutationRegistry pendingMutations = new PendingMutationRegistry();
    private OrderSummary selectedOrder;
    private Screen currentScreen = Screen.DASHBOARD;
    private Screen returnScreen = Screen.EXPLORE;
    private Screen listOrigin = Screen.EXPLORE;
    private OrderClientService.Scope orderScope = OrderClientService.Scope.ALL;
    private OrderClientService.StatusGroup statusGroup = OrderClientService.StatusGroup.ACTIVE;
    private Section navigationSection = Section.DASHBOARD;
    private int pageIndex;
    private long sessionGeneration;
    private long requestGeneration;
    private boolean busy;
    private boolean operationRequestInFlight;
    private boolean canonicalRefreshRequired;
    private String notice;
    private boolean noticeIsError;
    private FormDraft draft;
    private Window ownerWindow;

    public MarketplaceController(Consumer<Presentation> presentationChanged) {
        this.presentationChanged = Objects.requireNonNull(presentationChanged, "presentationChanged");
        RUPIAH.setGroupingUsed(true);
        buildWorkspace();
        showScreen(Screen.DASHBOARD);
    }

    public Node view() {
        return view;
    }

    public void setOwnerWindow(Window window) {
        ownerWindow = window;
    }

    public void setSession(AuthenticationService.Connection connection, UserProfile profile, ServerEndpoint endpoint) {
        sessionGeneration++;
        requestGeneration++;
        this.connection = Objects.requireNonNull(connection, "connection");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        orders = new OrderClientService(connection, profile.id(), endpoint);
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
        requestGeneration++;
        connection = null;
        profile = null;
        endpoint = null;
        orders = null;
        selectedOrder = null;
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

    public String captureState() {
        return switch (currentScreen) {
            case DASHBOARD -> "dashboard";
            case EXPLORE -> "explore";
            case CREATE -> "order-create";
            case EDIT -> "order-edit";
            case DETAIL -> "order-detail";
            case MY_ORDERS -> "my-orders";
            case HISTORY -> "order-history";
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
        };
    }

    private void buildWorkspace() {
        view.getStyleClass().add("market-workspace");
        view.setFillWidth(true);
        recoveryBanner.getStyleClass().add("market-recovery-banner");
        recoveryBanner.setAlignment(Pos.CENTER_LEFT);
        recoveryText.setWrapText(true);
        recoveryText.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(recoveryText, Priority.ALWAYS);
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
        currentScreen = screen;
        if (screen == Screen.DASHBOARD) {
            navigationSection = Section.DASHBOARD;
        } else if (screen == Screen.EXPLORE) {
            navigationSection = Section.EXPLORE;
        } else if (screen == Screen.MY_ORDERS) {
            navigationSection = Section.MY_ORDERS;
        }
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
        }
    }

    private void renderDashboard() {
        screenBody.getChildren().setAll(pageIntro("Titipan terbaru dari komunitas kampus."),
                buttonRow(primaryButton("Buat titipan", () -> openForm(false)),
                        outlineButton("Jelajahi semua", this::showExplore)));
        GridPane metricGrid = responsiveGrid(16, 16, 720, 480);
        Label requested = metricValue("—");
        Label helped = metricValue("—");
        Label available = metricValue("—");
        metricGrid.add(metricCard("Titipan yang saya minta", requested), 0, 0);
        metricGrid.add(metricCard("Titipan yang saya bantu", helped), 1, 0);
        metricGrid.add(metricCard("Titipan tersedia", available), 2, 0);
        screenBody.getChildren().add(metricGrid);

        Label latestHeading = new Label("Penawaran terbaru");
        latestHeading.getStyleClass().add("section-title");
        screenBody.getChildren().add(latestHeading);
        GridPane cards = responsiveGrid(16, 16, 920, 560);
        screenBody.getChildren().add(cards);
        if (!requireSession()) {
            return;
        }
        long session = sessionGeneration;
        long request = ++requestGeneration;
        setActivity("Memuat ringkasan dan penawaran…");
        CompletableFuture<OrderPage<OrderListItem>> availableRequest = orders.browse(0, 6);
        CompletableFuture<OrderPage<OrderListItem>> requestedRequest = orders.myOrders(0, 1,
                OrderClientService.Scope.REQUESTED, OrderClientService.StatusGroup.ACTIVE);
        CompletableFuture<OrderPage<OrderListItem>> helpedRequest = orders.myOrders(0, 1,
                OrderClientService.Scope.HELPED, OrderClientService.StatusGroup.ACTIVE);
        CompletableFuture.allOf(availableRequest, requestedRequest, helpedRequest).whenComplete((ignored, failure) ->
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
                    requested.setText(Integer.toString(requestedRequest.join().totalItems()));
                    helped.setText(Integer.toString(helpedRequest.join().totalItems()));
                    available.setText(Integer.toString(offerPage.totalItems()));
                    cards.getChildren().clear();
                    for (OrderListItem item : offerPage.items()) {
                        cards.getChildren().add(orderCard(item, () -> openDetail(item.id(), Screen.DASHBOARD)));
                    }
                    if (offerPage.items().isEmpty()) {
                        screenBody.getChildren().add(emptyState("Belum ada titipan tersedia",
                                "Coba muat ulang nanti, atau buat titipanmu sendiri."));
                    }
                    reflow(cards, cards.getWidth(), 920, 560);
                }));
        reflow(metricGrid, 1000, 720, 480);
    }

    private void renderExplore() {
        screenBody.getChildren().setAll(pageIntro("Temukan titipan yang bisa kamu bantu."),
                buttonRow(primaryButton("Buat titipan", () -> openForm(false)),
                        outlineButton("Muat ulang", () -> loadExplore(pageIndex))));
        GridPane cards = responsiveGrid(16, 16, 920, 560);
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
        orders.browse(page, PAGE_SIZE).whenComplete((result, failure) -> Platform.runLater(() -> {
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
                screenBody.getChildren().add(emptyState("Belum ada titipan tersedia",
                        "Penawaran baru akan muncul di sini setelah dipublikasikan."));
            }
            pageIndex = result.page();
            updatePageControls(result);
            reflow(cards, cards.getWidth(), 920, 560);
        }));
    }

    private void renderMyOrders() {
        screenBody.getChildren().setAll(pageIntro("Pantau titipan yang kamu minta dan yang kamu bantu."));
        HBox filters = new HBox(12);
        filters.setAlignment(Pos.CENTER_LEFT);
        ComboBox<OrderClientService.Scope> scope = new ComboBox<>();
        scope.getItems().setAll(OrderClientService.Scope.ALL, OrderClientService.Scope.REQUESTED,
                OrderClientService.Scope.HELPED);
        scope.setValue(orderScope);
        scope.setAccessibleText("Jenis hubungan dengan titipan");
        scope.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(OrderClientService.Scope item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : scopeLabel(item));
            }
        });
        scope.setButtonCell(new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(OrderClientService.Scope item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : scopeLabel(item));
            }
        });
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
        scope.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null && newValue != orderScope) {
                orderScope = newValue;
                pageIndex = 0;
                refreshMyOrders();
            }
        });
        group.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null && newValue != statusGroup) {
                statusGroup = newValue;
                pageIndex = 0;
                refreshMyOrders();
            }
        });
        filters.getChildren().setAll(scope, group, outlineButton("Muat ulang", this::refreshMyOrders));
        screenBody.getChildren().add(filters);
        GridPane cards = responsiveGrid(16, 16, 920, 560);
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

    private void loadMyOrders(int page, GridPane cards) {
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
                        cards.getChildren().add(orderCard(item, () -> openDetail(item.id(), Screen.MY_ORDERS)));
                    }
                    if (result.items().isEmpty()) {
                        screenBody.getChildren().add(emptyState(statusGroup == OrderClientService.StatusGroup.HISTORY
                                        ? "Belum ada riwayat titipan" : "Belum ada titipan aktif",
                                "Titipan yang sesuai akan muncul di sini setelah tersimpan di server."));
                    }
                    pageIndex = result.page();
                    updatePageControls(result);
                    reflow(cards, cards.getWidth(), 920, 560);
                }));
    }

    private void renderDetail() {
        if (selectedOrder == null) {
            screenBody.getChildren().setAll(emptyState("Titipan tidak dipilih", "Pilih titipan dari daftar."),
                    outlineButton("Kembali", this::goBack));
            if (notice != null) {
                screenBody.getChildren().add(messageBox(notice, noticeIsError));
            }
            return;
        }
        OrderSummary order = selectedOrder;
        screenBody.getChildren().setAll(pageIntro(order.title(), "Titipan " + order.publicCode()),
                outlineButton("Kembali", this::goBack));
        Label status = new Label(statusLabel(order.status()));
        status.getStyleClass().addAll("status-pill", statusClass(order.status()));
        VBox card = new VBox(14);
        card.getStyleClass().add("market-detail-card");
        card.getChildren().addAll(status,
                labeledValue("Kode titipan", order.publicCode()),
                labeledValue("Lokasi pembelian", order.purchaseLocation()),
                labeledValue("Batas penerimaan", formatDeadline(order.deadlineMs())),
                labeledValue("Anggaran belanja", money(order.budgetMinor())),
                labeledValue("Imbalan", money(order.feeMinor())),
                labeledValue("Perkiraan total", money(estimatedTotal(order.budgetMinor(), order.feeMinor()))));
        if (!order.details().isBlank()) {
            card.getChildren().add(labeledValue("Rincian", order.details()));
        }
        if (!order.notes().isBlank()) {
            card.getChildren().add(labeledValue("Catatan", order.notes()));
        }
        if (order.privateDeliveryAddress() != null) {
            card.getChildren().add(labeledValue("Alamat pengantaran", order.privateDeliveryAddress()));
        }
        if (order.runnerDisplayName() != null) {
            card.getChildren().add(labeledValue("Runner", order.runnerDisplayName()));
        }
        if (order.actualCostMinor() != null) {
            card.getChildren().add(labeledValue("Biaya pembelian aktual", money(order.actualCostMinor())));
            card.getChildren().add(labeledValue("Total akhir",
                    money(finalTotal(order.actualCostMinor(), order.feeMinor()))));
        }
        screenBody.getChildren().add(card);
        if (order.runnerId() != null) {
            screenBody.getChildren().add(fulfillmentProgress(order.status()));
        }

        FlowPane actions = new FlowPane(10, 10);
        actions.setAlignment(Pos.CENTER_LEFT);
        if (canonicalRefreshRequired) {
            actions.getChildren().add(outlineButton("Muat ulang data dari server", this::refreshCurrentOrder));
            screenBody.getChildren().add(messageBox("Status belum diperbarui. Periksa kembali sebelum bertindak.", true));
        } else {
            if (isRequester(order) && order.status() == OrderStatus.OPEN && !isExpired(order)) {
                actions.getChildren().add(outlineButton("Ubah titipan", () -> openForm(true)));
                actions.getChildren().add(outlineButton("Batalkan titipan", () -> cancel(order)));
            } else if (orders != null && !orders.actorId().equals(order.requesterId())
                    && order.status() == OrderStatus.OPEN && !isExpired(order)) {
                actions.getChildren().add(primaryButton("Ambil titipan", () -> accept(order)));
            } else if (isAssignedRunner(order) && order.status() == OrderStatus.ACCEPTED) {
                actions.getChildren().add(outlineButton("Batalkan penugasan", () -> cancel(order)));
            } else if (isAssignedRunner(order) && order.status() == OrderStatus.PURCHASING) {
                actions.getChildren().add(outlineButton("Batalkan jika pembelian gagal", () -> cancel(order)));
            }
            if (isAssignedRunner(order)) {
                switch (order.status()) {
                    case ACCEPTED -> actions.getChildren().add(primaryButton(
                            "Mulai pembelian", () -> transition(order, OrderStatus.PURCHASING, null)));
                    case PURCHASING -> actions.getChildren().add(primaryButton(
                            "Catat pembelian & mulai antar", () -> recordPurchase(order)));
                    case DELIVERING -> actions.getChildren().add(primaryButton(
                            "Tandai sudah diserahkan", () -> transition(order, OrderStatus.DELIVERED, null)));
                    default -> { }
                }
            }
            if (isRequester(order) && order.status() == OrderStatus.DELIVERED) {
                actions.getChildren().add(primaryButton("Konfirmasi sudah diterima", () -> confirmReceived(order)));
            }
            if (isParticipant(order)) {
                actions.getChildren().add(outlineButton("Lihat riwayat", () -> openHistory(order)));
            }
        }
        if (!actions.getChildren().isEmpty()) {
            screenBody.getChildren().add(actions);
        }
        if (notice != null) {
            screenBody.getChildren().add(messageBox(notice, noticeIsError));
        }
    }

    private Node fulfillmentProgress(OrderStatus status) {
        VBox section = new VBox(8);
        section.getStyleClass().add("market-fulfillment-section");
        Label heading = new Label("Perjalanan titipan");
        heading.getStyleClass().add("section-title");
        section.getChildren().add(heading);
        if (status == OrderStatus.CANCELLED || status == OrderStatus.EXPIRED) {
            Label terminal = new Label(status == OrderStatus.CANCELLED
                    ? "Pemenuhan dibatalkan" : "Batas waktu terlewati");
            terminal.getStyleClass().add("market-fulfillment-terminal");
            section.getChildren().add(terminal);
            return section;
        }
        FlowPane progress = new FlowPane(8, 8);
        progress.getStyleClass().add("market-fulfillment-progress");
        progress.setAccessibleText("Tahap pemenuhan titipan: " + statusLabel(status));
        OrderStatus[] steps = {OrderStatus.ACCEPTED, OrderStatus.PURCHASING, OrderStatus.DELIVERING,
                OrderStatus.DELIVERED, OrderStatus.COMPLETED};
        String[] labels = {"Diambil", "Pembelian", "Pengantaran", "Diserahkan", "Selesai"};
        int current = java.util.Arrays.asList(steps).indexOf(status);
        for (int index = 0; index < steps.length; index++) {
            String stage = labels[index] + (index < current ? " · Selesai" : index == current ? " · Saat ini" : "");
            Label step = new Label(stage);
            step.getStyleClass().add("market-fulfillment-step");
            if (index < current) {
                step.getStyleClass().add("complete");
            } else if (index == current) {
                step.getStyleClass().add("current");
            }
            step.setAccessibleText(labels[index] + (index < current ? ", selesai"
                    : index == current ? ", tahap sekarang" : ", berikutnya"));
            progress.getChildren().add(step);
        }
        section.getChildren().add(progress);
        return section;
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
                receipt -> openDetail(receipt.orderId(), Screen.MY_ORDERS));
    }

    private void recordPurchase(OrderSummary order) {
        if (!canStartMutation() || !mutationContextStillCurrent(order, sessionGeneration)) {
            return;
        }
        long session = sessionGeneration;
        TextInputDialog dialog = new TextInputDialog(order.actualCostMinor() == null
                ? "" : Long.toString(order.actualCostMinor()));
        dialog.initOwner(ownerWindow);
        dialog.setTitle("Catat biaya pembelian");
        dialog.setHeaderText("Biaya aktual harus sesuai pembelian dan tidak melebihi anggaran.");
        dialog.setContentText("Biaya aktual (Rupiah):");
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
        confirm.initOwner(ownerWindow);
        confirm.setTitle("Konfirmasi penerimaan");
        confirm.setHeaderText("Apakah titipan sudah kamu terima?");
        confirm.setContentText("Konfirmasi ini menandai titipan selesai. Tidak ada pembayaran yang dilakukan di aplikasi.");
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
                receipt -> openDetail(receipt.orderId(), Screen.MY_ORDERS));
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
                showReadFailure(failure);
                return;
            }
            selectedOrder = result;
            if (successNotice != null) {
                notice = successNotice;
                noticeIsError = false;
            }
            renderDetail();
        }));
    }

    private void renderHistory() {
        if (selectedOrder == null) {
            screenBody.getChildren().setAll(emptyState("Titipan tidak dipilih", "Pilih titipan untuk melihat riwayat."),
                    outlineButton("Kembali", this::goBack));
            return;
        }
        OrderSummary order = selectedOrder;
        screenBody.getChildren().setAll(pageIntro("Riwayat · " + order.publicCode(), "Urutan perubahan status tersimpan di server."),
                outlineButton("Kembali ke detail", () -> showScreen(Screen.DETAIL)));
        VBox entries = new VBox(8);
        screenBody.getChildren().add(entries);
        screenBody.getChildren().add(pageControls(() -> loadHistory(Math.max(0, pageIndex - 1)),
                () -> loadHistory(pageIndex + 1)));
        loadHistory(pageIndex, entries);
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
        screenBody.getChildren().add(pageIntro("Isi lokasi pembelian, tujuan, dan perkiraan biaya."));
        VBox panel = new VBox(15);
        panel.getStyleClass().add("form-panel");
        panel.setMaxWidth(760);
        form.titleField = field(panel, "Nama barang atau titipan", "title", form.title, "Contoh: Kopi dan roti");
        form.titleField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.title = newValue;
            form.touch();
        });
        form.detailsField = area(panel, "Rincian", "details", form.details, 3);
        form.detailsField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.details = newValue;
            form.touch();
        });
        form.locationField = field(panel, "Lokasi pembelian", "purchaseLocation", form.purchaseLocation,
                "Contoh: Kantin Fakultas Teknik");
        form.locationField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.purchaseLocation = newValue;
            form.touch();
        });
        form.addressField = field(panel, "Alamat pengantaran pribadi", "privateDeliveryAddress",
                form.privateAddress, "Hanya terlihat oleh pihak yang bertransaksi");
        form.addressField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.privateAddress = newValue;
            form.touch();
        });
        Label privacy = new Label("Alamat ini tidak ditampilkan di penawaran umum.");
        privacy.getStyleClass().add("field-hint");
        panel.getChildren().add(privacy);
        form.notesField = area(panel, "Catatan untuk runner", "notes", form.notes, 2);
        form.notesField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.notes = newValue;
            form.touch();
        });
        form.budgetField = field(panel, "Anggaran belanja (Rp)", "budgetMinor", form.budget, "Angka bulat, tanpa titik");
        form.budgetField.textProperty().addListener((observable, oldValue, newValue) -> {
            form.budget = newValue;
            form.touch();
        });
        form.feeField = field(panel, "Imbalan runner (Rp)", "feeMinor", form.fee, "Boleh 0");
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
        panel.getChildren().add(estimate);
        HBox deadlineRow = new HBox(12);
        deadlineRow.setAlignment(Pos.CENTER_LEFT);
        VBox dateBox = new VBox(6);
        Label dateLabel = fieldLabel("Batas menerima titipan");
        form.deadlineDate = new DatePicker(form.date);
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
        panel.getChildren().add(deadlineRow);
        screenBody.getChildren().add(panel);
        HBox buttons = buttonRow(primaryButton(edit ? "Simpan perubahan" : "Publikasikan titipan",
                        () -> saveForm(form, edit)),
                outlineButton("Kembali", this::goBack));
        screenBody.getChildren().add(buttons);
        if (edit && form.stale) {
            screenBody.getChildren().add(messageBox(
                    "Titipan berubah sejak formulir ini dibuka. Muat ulang versi terbaru sebelum menyimpan.", true));
            screenBody.getChildren().add(outlineButton(canonicalRefreshRequired
                    ? "Coba muat ulang dari server" : "Gunakan versi terbaru (ganti perubahan lokal)",
                    canonicalRefreshRequired ? this::refreshCurrentOrder : this::reloadEditDraft));
        }
        if (notice != null) {
            screenBody.getChildren().add(messageBox(notice, noticeIsError));
        }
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
                receipt -> {
                    openDetail(receipt.orderId(), edit ? listOrigin : Screen.MY_ORDERS);
                });
    }

    private void accept(OrderSummary order) {
        if (!canStartMutation()) {
            return;
        }
        long session = sessionGeneration;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerWindow);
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
        submitMutation(operation, "Titipan berhasil diambil.", receipt -> openDetail(receipt.orderId(), listOrigin));
    }

    private void cancel(OrderSummary order) {
        if (!canStartMutation()) {
            return;
        }
        long session = sessionGeneration;
        boolean runnerCancellation = isAssignedRunner(order);
        TextInputDialog dialog = new TextInputDialog();
        dialog.initOwner(ownerWindow);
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
        submitMutation(operation, "Titipan dibatalkan.", receipt -> openDetail(receipt.orderId(), listOrigin));
    }

    private boolean confirmNoSpending() {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(ownerWindow);
        confirm.setTitle("Konfirmasi pembelian gagal");
        confirm.setHeaderText("Pastikan tidak ada uang yang sudah dibelanjakan.");
        confirm.setContentText("Pembatalan ini menyatakan pembelian gagal dan tidak ada pengeluaran.");
        return confirm.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL)
                .getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE;
    }

    private void submitMutation(PendingOrderMutation operation, String successText, Consumer<MutationReceipt> after) {
        if (!requireSession()) {
            return;
        }
        if (!isRetryAllowed(operation)) {
            showNotice("Tindakan tertunda hanya dapat dilanjutkan pada akun dan server asal.", true);
            return;
        }
        long session = sessionGeneration;
        Screen submittedScreen = currentScreen;
        long request = ++requestGeneration;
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
            boolean stillOnSubmittedScreen = request == requestGeneration && currentScreen == submittedScreen;
            if (stillOnSubmittedScreen) {
                setBusy(false, null);
            }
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
                after.accept(receipt);
                showNotice(successText, false);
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
        submitMutation(operation, "Tindakan selesai tersimpan.", receipt -> openDetail(receipt.orderId(), listOrigin));
    }

    private void checkPendingOutcome() {
        PendingOrderMutation operation = currentPendingOperation();
        if (operation == null || !isRetryAllowed(operation) || orders == null || busy) {
            return;
        }
        long session = sessionGeneration;
        Screen submittedScreen = currentScreen;
        long request = ++requestGeneration;
        operationRequestInFlight = true;
        setBusy(true, "Memeriksa hasil tindakan…");
        orders.operationStatus(operation).whenComplete((status, failure) -> Platform.runLater(() -> {
            if (session != sessionGeneration) {
                return;
            }
            operationRequestInFlight = false;
            boolean stillOnSubmittedScreen = request == requestGeneration && currentScreen == submittedScreen;
            if (stillOnSubmittedScreen) {
                setBusy(false, null);
            }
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
                    if (currentScreen == Screen.EDIT) {
                        renderForm(true);
                    } else {
                        renderDetail();
                    }
                } else {
                    ProtocolErrorCode code = errorCode(failure);
                    if (code == ProtocolErrorCode.NOT_FOUND || code == ProtocolErrorCode.FORBIDDEN) {
                        selectedOrder = null;
                        if (draft != null && draft.edit && draft.orderId.equals(refreshedOrderId)) {
                            draft = null;
                        }
                        canonicalRefreshRequired = false;
                        currentScreen = Screen.DETAIL;
                        notice = "Titipan tidak tersedia atau kamu tidak memiliki akses.";
                        noticeIsError = true;
                        presentationChanged.accept(new Presentation(
                                Screen.DETAIL.title, currentSection(), captureState()));
                        renderDetail();
                    } else {
                        if (currentScreen == Screen.EDIT) {
                            notice = messageFor(code);
                            noticeIsError = true;
                            renderForm(true);
                        } else {
                            showNotice(messageFor(code), true);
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
        canonicalRefreshRequired = false;
        currentScreen = Screen.DETAIL;
        requestGeneration++;
        notice = null;
        presentationChanged.accept(new Presentation(Screen.DETAIL.title, currentSection(), captureState()));
        screenBody.getChildren().clear();
        screenBody.getChildren().setAll(pageIntro("Memuat detail titipan…"));
        loadDetail(orderId, sessionGeneration, requestGeneration, successNotice);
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
            showNotice("Sesi berakhir. Hubungkan kembali, lalu masuk lagi.", true);
        } else if (code == ProtocolErrorCode.NOT_FOUND || code == ProtocolErrorCode.FORBIDDEN) {
            showNotice("Titipan tidak tersedia atau kamu tidak memiliki akses.", true);
        } else if (code != null) {
            showNotice(messageFor(code), true);
        } else {
            showNotice("Tidak dapat memuat data. Periksa koneksi lalu coba lagi.", true);
        }
        screenBody.getChildren().add(messageBox(notice, true));
    }

    private void showNotice(String text, boolean error) {
        notice = text;
        noticeIsError = error;
        if (currentScreen == Screen.CREATE || currentScreen == Screen.EDIT) {
            screenBody.getChildren().removeIf(node -> "marketNotice".equals(node.getId()));
            Label message = messageBox(text, error);
            message.setId("marketNotice");
            screenBody.getChildren().add(message);
        } else if (currentScreen == Screen.DETAIL && selectedOrder != null) {
            renderDetail();
        } else {
            renderRecoveryBanner();
            if (text != null) {
                screenBody.getChildren().add(messageBox(text, error));
            }
        }
    }

    private void setActivity(String text) {
        boolean active = text != null;
        loading.setVisible(active);
        loading.setManaged(active);
        activity.setText(active ? text : "");
        activity.setVisible(active);
        activity.setManaged(active);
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
        heading.getStyleClass().add("metric-title");
        card.getChildren().addAll(heading, value);
        return card;
    }

    private Label metricValue(String value) {
        Label label = new Label(value);
        label.getStyleClass().addAll("metric-value", "metric-value-primary");
        return label;
    }

    private VBox orderCard(OrderListItem order, Runnable open) {
        VBox card = new VBox(10);
        card.getStyleClass().add("order-card");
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
        HBox location = new HBox(7, new IconGlyph("pin", "#586379"), place);
        location.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(place, Priority.ALWAYS);
        Label deadline = new Label("Batas: " + formatDeadline(order.deadlineMs()));
        deadline.getStyleClass().add("deadline");
        HBox amounts = new HBox(14);
        amounts.getChildren().addAll(amountLabel("Belanja", order.budgetMinor()),
                amountLabel("Imbalan", order.feeMinor()));
        Label requester = new Label("Peminta: " + order.requesterDisplayName());
        requester.setWrapText(true);
        requester.getStyleClass().add("field-hint");
        Button detail = outlineButton("Detail", open);
        detail.setAccessibleText("Detail titipan " + order.title());
        card.getChildren().setAll(heading, location, deadline, amounts, requester, detail);
        return card;
    }

    private VBox historyRow(OrderHistoryEntry entry) {
        VBox row = new VBox(4);
        row.getStyleClass().add("order-row-card");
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
        row.setAccessibleText("Versi " + entry.resultingVersion() + ", " + statusLabel(entry.toStatus()));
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
        return controls;
    }

    private void updatePageControls(OrderPage<?> result) {
        Node controls = screenBody.getChildren().stream().filter(node -> node instanceof HBox row
                && row.getChildren().size() == 2 && row.getChildren().getFirst() instanceof Button button
                && "previousPage".equals(button.getId())).findFirst().orElse(null);
        if (controls instanceof HBox row) {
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

    private HBox buttonRow(Button... buttons) {
        HBox row = new HBox(10, buttons);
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
            case ALL -> "Semua hubungan";
            case REQUESTED -> "Titipan yang saya minta";
            case HELPED -> "Titipan yang saya bantu";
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
            return "Pemesan mengonfirmasi penerimaan titipan.";
        }
        return reason.isBlank() ? "Status diperbarui." : reason;
    }

    private static String formatDeadline(long time) {
        return LOCAL_DATE_TIME.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()));
    }

    private static VBox pageIntro(String headingText, String subtitle) {
        VBox intro = new VBox(5);
        Label heading = new Label(headingText);
        heading.getStyleClass().add("section-title");
        Label support = new Label(subtitle);
        support.setWrapText(true);
        support.getStyleClass().add("body-secondary");
        intro.getChildren().addAll(heading, support);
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

    private static String messageFor(ProtocolErrorCode code) {
        if (code == null) {
            return "Tidak dapat memuat data. Periksa koneksi lalu coba lagi.";
        }
        return switch (code) {
            case VERSION_CONFLICT -> "Informasi titipan telah berubah. Periksa kembali sebelum melanjutkan.";
            case ORDER_NOT_AVAILABLE -> "Titipan ini sudah diambil pengguna lain atau tidak lagi tersedia.";
            case INVALID_TRANSITION -> "Tindakan ini tidak sesuai dengan status titipan.";
            case BUDGET_EXCEEDED -> "Biaya pembelian melebihi anggaran titipan.";
            case AUTH_REQUIRED -> "Sesi berakhir. Hubungkan kembali, lalu masuk lagi.";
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
    }

    public enum Section { DASHBOARD, EXPLORE, MY_ORDERS }

    public record Presentation(String title, Section selectedSection, String captureState) { }

    private enum Screen {
        DASHBOARD("Beranda"), EXPLORE("Jelajahi"), CREATE("Buat Titipan"), EDIT("Ubah Titipan"),
        DETAIL("Detail Titipan"), MY_ORDERS("Pesanan Saya"), HISTORY("Riwayat Titipan");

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

    private static final class LabelNode extends Label {
        private LabelNode(Node content) {
            setGraphic(content);
            setGraphicTextGap(0);
            setMaxWidth(Double.MAX_VALUE);
            getStyleClass().add("market-intro-host");
        }
    }
}
