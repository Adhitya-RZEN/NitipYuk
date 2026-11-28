package id.nitipyuk.client.ui.preview;

import id.nitipyuk.client.ui.IconGlyph;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** Presentation-only screens for the isolated design preview entry point. */
public final class PreviewScreens {
    private static final double CARD_GAP = 16;
    private static final double MIN_ORDER_CARD_WIDTH = 300;
    private static final double MAX_ORDER_CARD_WIDTH = 520;

    private PreviewScreens() { }

    public static Node home(Runnable onBrowse, Consumer<String> openOrder, Runnable onCreate) {
        VBox page = new VBox(20);
        HBox metrics = new HBox(12);
        metrics.setId("metric-grid");
        metrics.setMaxWidth(Double.MAX_VALUE);
        metrics.getChildren().addAll(
                metric("Titipan aktif", "1", "Yang sedang kamu minta", "metric-value-accent"),
                metric("Sedang membantu", "1", "Titipan yang kamu ambil", "metric-value-blue"),
                metric("Tersedia di sekitar", Integer.toString(PreviewFixtures.availableOrders().size()),
                        "Bisa dibantu hari ini", "metric-value-primary"));
        page.getChildren().add(metrics);

        HBox section = sectionHeading("Titipan di sekitar", "Temukan kebutuhan yang bisa kamu bantu.", onBrowse);
        page.getChildren().add(section);

        FlowPane offers = adaptiveCardGrid("home-offer-grid");
        for (PreviewOrder order : PreviewFixtures.availableOrders()) {
            offers.getChildren().add(orderCard(order, () -> openOrder.accept(order.title())));
        }
        page.getChildren().add(offers);

        HBox start = new HBox(16);
        start.setAlignment(Pos.CENTER_LEFT);
        start.getStyleClass().add("start-card");
        VBox startText = new VBox(5, text("Punya kebutuhan yang ingin dititipkan?", "start-title"),
                text("Buat permintaan dengan daftar barang, anggaran, dan batas waktu yang jelas.", "body-secondary"));
        HBox.setHgrow(startText, Priority.ALWAYS);
        Button create = new Button("Buat titipan", new IconGlyph("plus", "#FFFFFF"));
        create.getStyleClass().add("button-primary");
        create.setOnAction(event -> onCreate.run());
        start.getChildren().addAll(startText, create);
        page.getChildren().add(start);
        return page;
    }

    public static Node explore(String query, Consumer<String> openOrder) {
        VBox page = new VBox(20);
        String normalized = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        List<PreviewOrder> orders = PreviewFixtures.availableOrders().stream()
                .filter(order -> normalized.isBlank()
                        || (order.title() + " " + order.category() + " " + order.location())
                                .toLowerCase(java.util.Locale.ROOT).contains(normalized))
                .collect(Collectors.toList());
        HBox resultRow = new HBox(8, text("Tersedia di sekitar kampus", "section-title"),
                text("·  " + orders.size() + " titipan", "body-secondary"));
        resultRow.setAlignment(Pos.CENTER_LEFT);
        page.getChildren().add(resultRow);
        if (orders.isEmpty()) {
            page.getChildren().add(emptyState("Titipan belum ditemukan", "Coba kata kunci lain."));
        } else {
            FlowPane tiles = adaptiveCardGrid("offer-grid");
            for (PreviewOrder order : orders) {
                tiles.getChildren().add(orderCard(order, () -> openOrder.accept(order.title())));
            }
            page.getChildren().add(tiles);
        }
        return page;
    }

    public static Node orders() {
        VBox page = new VBox(20);
        page.getChildren().add(new HBox(8,
                text("Titipan yang saya minta", "section-title"),
                text(PreviewFixtures.myRequests().size() + " aktif", "count-pill")));
        VBox list = new VBox(10);
        for (PreviewOrder order : PreviewFixtures.myRequests()) {
            list.getChildren().add(myOrderCard(order));
        }
        page.getChildren().add(list);
        page.getChildren().add(new HBox(8,
                text("Titipan yang saya bantu", "section-title"),
                text(PreviewFixtures.myRuns().size() + " aktif", "count-pill")));
        VBox runs = new VBox(10);
        for (PreviewOrder order : PreviewFixtures.myRuns()) {
            runs.getChildren().add(myOrderCard(order));
        }
        page.getChildren().add(runs);
        return page;
    }

    public static Node create(Consumer<String> onSubmit) {
        VBox page = new VBox(20);
        VBox form = new VBox(18);
        form.getStyleClass().add("form-panel");
        form.getChildren().addAll(text("Detail kebutuhan", "section-title"),
                field("Nama titipan", "Contoh: bahan masak untuk akhir pekan"),
                field("Tempat belanja", "Contoh: Pasar Terong"));
        GridPane amountFields = new GridPane();
        amountFields.setHgap(16);
        amountFields.setVgap(0);
        amountFields.add(field("Anggaran belanja (Rp)", "125000"), 0, 0);
        amountFields.add(field("Batas waktu", "Hari ini, 16.30"), 1, 0);
        amountFields.getColumnConstraints().addAll(
                new javafx.scene.layout.ColumnConstraints(0, 280, Double.MAX_VALUE),
                new javafx.scene.layout.ColumnConstraints(0, 280, Double.MAX_VALUE));
        amountFields.getColumnConstraints().forEach(column -> column.setHgrow(Priority.ALWAYS));
        form.getChildren().add(amountFields);
        form.getChildren().add(field("Catatan untuk runner", "Merek, ukuran, atau preferensi lain (opsional)", true));
        Label estimate = text("Biaya jasa ditampilkan terpisah dari anggaran belanja.", "field-hint");
        Button submit = new Button("Lihat pratinjau", new IconGlyph("bag", "#FFFFFF"));
        submit.getStyleClass().add("button-primary");
        submit.setOnAction(event -> onSubmit.accept("Detail ini hanya untuk pratinjau dan tidak disimpan."));
        HBox formActions = new HBox(16, estimate, grow(), submit);
        formActions.setAlignment(Pos.CENTER_LEFT);
        form.getChildren().add(formActions);
        page.getChildren().add(form);
        return page;
    }

    private static VBox metric(String title, String value, String supporting, String valueStyle) {
        VBox card = new VBox(9);
        card.getStyleClass().add("metric-card");
        card.setMinWidth(180);
        card.setPrefWidth(260);
        card.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(card, Priority.ALWAYS);
        Label label = text(title, "metric-title");
        Label amount = text(value, "metric-value");
        amount.getStyleClass().add(valueStyle);
        card.getChildren().addAll(label, amount, text(supporting, "metric-supporting"));
        return card;
    }

    private static VBox orderCard(PreviewOrder order, Runnable onOpen) {
        VBox card = new VBox(12);
        card.getStyleClass().add("order-card");
        card.setMinWidth(MIN_ORDER_CARD_WIDTH);
        card.setPrefWidth(420);
        card.setMaxWidth(MAX_ORDER_CARD_WIDTH);
        HBox meta = new HBox(8, text(order.category(), "category-pill"), grow(), text(order.deadline(), "deadline"));
        meta.setAlignment(Pos.CENTER_LEFT);
        Label locationText = text(order.location() + "  ·  " + order.requester(), "body-secondary");
        locationText.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(locationText, Priority.ALWAYS);
        HBox location = new HBox(7, new IconGlyph("pin", "#586379"), locationText);
        location.getStyleClass().add("card-location");
        location.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().addAll(meta, text(order.title(), "card-title"), location);
        HBox divider = new HBox();
        divider.getStyleClass().add("card-divider");
        HBox priceLine = new HBox(12,
                amountColumn("Anggaran", order.budget()),
                amountColumn("Biaya jasa", order.fee()),
                grow(),
                new Button("Detail", new IconGlyph("arrow-right", "#4D46D4")));
        priceLine.getChildren().get(priceLine.getChildren().size() - 1).getStyleClass().add("button-outline");
        priceLine.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().addAll(divider, priceLine);
        Button open = (Button) priceLine.getChildren().get(priceLine.getChildren().size() - 1);
        open.setOnAction(event -> onOpen.run());
        open.setAccessibleText("Lihat detail titipan: " + order.title());
        return card;
    }

    private static FlowPane adaptiveCardGrid(String id) {
        FlowPane grid = new FlowPane(CARD_GAP, CARD_GAP);
        grid.setId(id);
        grid.setMaxWidth(Double.MAX_VALUE);
        grid.getStyleClass().add("offer-grid");
        grid.widthProperty().addListener((observable, previousWidth, currentWidth) -> resizeCards(grid));
        return grid;
    }

    private static void resizeCards(FlowPane grid) {
        Insets insets = grid.getInsets();
        double availableWidth = Math.max(0, grid.getWidth() - insets.getLeft() - insets.getRight());
        int columns = ResponsiveGridSizing.columnsFor(
                availableWidth, MIN_ORDER_CARD_WIDTH, CARD_GAP, 3);
        double cardWidth = ResponsiveGridSizing.cardWidth(
                availableWidth, columns, CARD_GAP, MAX_ORDER_CARD_WIDTH);
        double minimumWidth = Math.min(MIN_ORDER_CARD_WIDTH, cardWidth);
        for (Node child : grid.getChildren()) {
            if (child instanceof Region card) {
                card.setMinWidth(minimumWidth);
                card.setPrefWidth(cardWidth);
                card.setMaxWidth(cardWidth);
            }
        }
    }

    private static VBox myOrderCard(PreviewOrder order) {
        VBox card = new VBox(12);
        card.getStyleClass().add("order-row-card");
        HBox top = new HBox(12, text(order.title(), "card-title"), grow(), status(order.status()));
        top.setAlignment(Pos.CENTER_LEFT);
        HBox details = new HBox(20,
                amountColumn("Tempat belanja", order.location()),
                amountColumn("Anggaran", order.budget()),
                amountColumn("Biaya jasa", order.fee()),
                grow(),
                text(order.deadline(), "deadline"));
        details.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().addAll(top, details);
        return card;
    }

    private static VBox amountColumn(String heading, String value) {
        return new VBox(4, text(heading, "amount-heading"), text(value, "amount-value"));
    }

    private static Node field(String title, String prompt) {
        return field(title, prompt, false);
    }

    private static Node field(String title, String prompt, boolean multiline) {
        VBox box = new VBox(7);
        Label label = text(title, "field-label");
        if (multiline) {
            TextArea input = new TextArea();
            input.setPromptText(prompt);
            input.setAccessibleText(title);
            input.setWrapText(true);
            input.setPrefRowCount(3);
            label.setLabelFor(input);
            box.getChildren().addAll(label, input);
        } else {
            TextField input = new TextField();
            input.setPromptText(prompt);
            input.setAccessibleText(title);
            label.setLabelFor(input);
            box.getChildren().addAll(label, input);
        }
        return box;
    }

    private static Label status(String value) {
        Label label = text(value, "status-pill");
        if (value.equals("Sedang dibeli")) {
            label.getStyleClass().add("status-warning");
        } else if (value.equals("Diambil")) {
            label.getStyleClass().add("status-progress");
        } else {
            label.getStyleClass().add("status-open");
        }
        return label;
    }

    private static Node emptyState(String title, String message) {
        VBox empty = new VBox(8, text(title, "section-title"), text(message, "body-secondary"));
        empty.setAlignment(Pos.CENTER_LEFT);
        empty.setPadding(new Insets(26));
        empty.getStyleClass().add("empty-state");
        return empty;
    }

    private static HBox sectionHeading(String title, String subtitle, Runnable onViewAll) {
        VBox text = new VBox(4, PreviewScreens.text(title, "section-title"), PreviewScreens.text(subtitle, "body-secondary"));
        HBox heading = new HBox(text, grow());
        heading.setAlignment(Pos.CENTER_LEFT);
        Button viewAll = new Button("Jelajahi", new IconGlyph("arrow-right", "#4D46D4"));
        viewAll.getStyleClass().add("button-quiet");
        viewAll.setOnAction(event -> onViewAll.run());
        heading.getChildren().add(viewAll);
        return heading;
    }

    private static Label text(String value, String style) {
        Label label = new Label(value);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    private static Region grow() {
        Region region = new Region();
        HBox.setHgrow(region, Priority.ALWAYS);
        return region;
    }
}
