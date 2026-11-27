package id.nitipyuk.client.ui;

import id.nitipyuk.client.ui.brand.BrandSvgView;
import id.nitipyuk.client.ui.preview.PreviewScreens;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import javafx.fxml.FXML;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** Controller for a preview-only shell. It never imports the production network or persistence packages. */
public final class DesignPreviewController {
    @FXML private BorderPane root;
    @FXML private VBox sidebar;
    @FXML private StackPane brandHolder;
    @FXML private Label sectionLabel;
    @FXML private VBox navigation;
    @FXML private VBox helpCard;
    @FXML private HBox helpHeader;
    @FXML private HBox accountRow;
    @FXML private VBox accountText;
    @FXML private Label avatar;
    @FXML private Label pageEyebrow;
    @FXML private Label pageTitle;
    @FXML private TextField searchField;
    @FXML private Button createButton;
    @FXML private VBox pageContent;
    @FXML private HBox statusBar;

    private final Map<String, Button> navButtons = new LinkedHashMap<>();
    private final Map<String, IconGlyph> navIcons = new LinkedHashMap<>();
    private final Map<String, Tooltip> navTooltips = new LinkedHashMap<>();
    private BrandSvgView primaryWordmark;
    private BrandSvgView monochromeWordmark;
    private BrandSvgView appIcon;
    private String activeRoute = "Beranda";
    private boolean compactMode;
    private boolean compactPage;

    @FXML
    private void initialize() throws IOException {
        primaryWordmark = new BrandSvgView(BrandSvgView.PRIMARY_WORDMARK, 202, 60);
        monochromeWordmark = new BrandSvgView(BrandSvgView.MONOCHROME_WORDMARK, 68, 20);
        appIcon = new BrandSvgView(BrandSvgView.APP_ICON, 44, 44);
        brandHolder.getChildren().setAll(primaryWordmark, appIcon);
        appIcon.setVisible(false);
        appIcon.setManaged(false);

        BrandSvgView helpMark = new BrandSvgView(BrandSvgView.APP_ICON, 22, 22);
        Label helpTitle = new Label("TitipYuk untuk semua");
        helpTitle.getStyleClass().add("help-title");
        helpHeader.getChildren().setAll(helpMark, helpTitle);
        statusBar.getChildren().add(1, monochromeWordmark);

        createNavigation("Beranda", "home");
        createNavigation("Jelajahi", "search");
        createNavigation("Pesanan Saya", "orders");
        createButton.setGraphic(new IconGlyph("plus", "#FFFFFF"));
        createButton.setAccessibleText("Buat titipan (pratinjau)");
        createButton.setOnAction(event -> showRoute("Buat titipan"));

        searchField.textProperty().addListener((observable, previous, query) -> {
            if ("Jelajahi".equals(activeRoute)) {
                pageContent.getChildren().setAll(PreviewScreens.explore(query, this::showOrderPreview));
            }
        });
        root.widthProperty().addListener((observable, oldWidth, width) -> adaptToWidth(width.doubleValue()));
        adaptToWidth(1280);
        showRoute(activeRoute);
    }

    private void createNavigation(String title, String iconName) {
        Button button = new Button(title, new IconGlyph(iconName, "#586379"));
        button.getStyleClass().add("nav-item");
        button.setMaxWidth(Double.MAX_VALUE);
        button.setAccessibleText(title);
        button.setOnAction(event -> showRoute(title));
        navIcons.put(title, (IconGlyph) button.getGraphic());
        navTooltips.put(title, new Tooltip(title));
        navButtons.put(title, button);
        navigation.getChildren().add(button);
    }

    private void showRoute(String route) {
        activeRoute = route;
        navButtons.values().forEach(button -> button.getStyleClass().remove("active"));
        Button current = navButtons.get(route);
        if (current != null) {
            current.getStyleClass().add("active");
        }
        navIcons.forEach((name, icon) -> icon.setColor(name.equals(route) ? "#3C30BD" : "#586379"));
        pageEyebrow.setText("RUANG NITIPYUK");
        pageTitle.setText(route);
        boolean exploring = "Jelajahi".equals(route);
        boolean showSearch = exploring && root.getWidth() >= 980;
        searchField.setManaged(showSearch);
        searchField.setVisible(showSearch);
        createButton.setManaged(!"Buat titipan".equals(route));
        createButton.setVisible(!"Buat titipan".equals(route));

        if ("Beranda".equals(route)) {
            pageContent.getChildren().setAll(PreviewScreens.home(
                    () -> showRoute("Jelajahi"), () -> showRoute("Buat titipan")));
        } else if (exploring) {
            pageContent.getChildren().setAll(PreviewScreens.explore(searchField.getText(), this::showOrderPreview));
        } else if ("Pesanan Saya".equals(route)) {
            pageContent.getChildren().setAll(PreviewScreens.orders());
        } else if ("Buat titipan".equals(route)) {
            pageContent.getChildren().setAll(PreviewScreens.create(message -> showNotice(message)));
        }
        pageContent.requestLayout();
    }

    private void showOrderPreview(String title) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("Detail titipan");
        alert.setHeaderText(title);
        alert.setContentText("Ini hanya data contoh dalam pratinjau desain. Tidak ada titipan yang disimpan.");
        alert.showAndWait();
    }

    private void showNotice(String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("Pratinjau desain");
        alert.setHeaderText("Belum ada perubahan tersimpan");
        alert.setContentText(message);
        alert.showAndWait();
    }

    private void adaptToWidth(double width) {
        boolean compact = width < 1120;
        if (compact != compactMode) {
            compactMode = compact;
            double sidebarWidth = compact ? 72 : 240;
            sidebar.setPrefWidth(sidebarWidth);
            sidebar.setMinWidth(sidebarWidth);
            sidebar.setMaxWidth(sidebarWidth);
            if (compact) {
                sidebar.getStyleClass().add("compact");
            } else {
                sidebar.getStyleClass().remove("compact");
            }
            primaryWordmark.setVisible(!compact);
            primaryWordmark.setManaged(!compact);
            appIcon.setVisible(compact);
            appIcon.setManaged(compact);
            sectionLabel.setVisible(!compact);
            sectionLabel.setManaged(!compact);
            helpCard.setVisible(!compact);
            helpCard.setManaged(!compact);
            accountText.setVisible(!compact);
            accountText.setManaged(!compact);
            avatar.setAccessibleText(compact ? "Akun Nisa Adi" : "Foto profil Nisa Adi");
            for (Map.Entry<String, Button> entry : navButtons.entrySet()) {
                Button button = entry.getValue();
                button.setText(compact ? "" : entry.getKey());
                button.setAccessibleText(entry.getKey());
                button.setTooltip(compact ? navTooltips.get(entry.getKey()) : null);
                button.setAlignment(compact ? javafx.geometry.Pos.CENTER : javafx.geometry.Pos.CENTER_LEFT);
            }
        }
        boolean showSearch = width >= 980 && "Jelajahi".equals(activeRoute);
        if (showSearch != searchField.isVisible()) {
            searchField.setVisible(showSearch);
            searchField.setManaged(showSearch);
        }
        boolean compactPageNow = width < 900;
        if (compactPageNow != compactPage) {
            compactPage = compactPageNow;
            if (compactPage) {
                pageContent.getStyleClass().add("compact-page");
            } else {
                pageContent.getStyleClass().remove("compact-page");
            }
        }
    }
}
