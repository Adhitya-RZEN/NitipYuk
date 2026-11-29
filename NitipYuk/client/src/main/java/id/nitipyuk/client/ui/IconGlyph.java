package id.nitipyuk.client.ui;

import javafx.scene.Group;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

public final class IconGlyph extends Group {
    private static final String HOME = "M3 10.5 12 3l9 7.5h-2.2V20h-5.1v-5.8h-3.4V20H5.2v-9.5z";
    private static final String SEARCH = "M10.8 3.5a7.3 7.3 0 1 0 0 14.6 7.3 7.3 0 0 0 0-14.6z M16.2 16.2 21 21";
    private static final String ORDERS = "M5 4h14v17H5z M8 8h8 M8 12h8 M8 16h5";
    private static final String PIN = "M12 21s7-5.1 7-11a7 7 0 1 0-14 0c0 5.9 7 11 7 11z M12 7a3 3 0 1 0 0 6 3 3 0 0 0 0-6z";
    private static final String ARROW_RIGHT = "M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20z M7 12h10 M13 8l4 4-4 4";
    private static final String SETTINGS = "M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z M19.4 15a1.6 1.6 0 0 0 .3 1.8l.1.1-1.5 2.6-.2-.1a1.6 1.6 0 0 0-1.8.1l-.2.1h-3l-.1-.2a1.6 1.6 0 0 0-1.5-.9 1.6 1.6 0 0 0-1.5.9l-.1.2H7l-.1-.2a1.6 1.6 0 0 0-1.5-.9 1.6 1.6 0 0 0-.8.2l-.2.1-1.5-2.6.2-.2a1.6 1.6 0 0 0 .3-1.8l-.1-.2v-3l.2-.1a1.6 1.6 0 0 0 .9-1.5 1.6 1.6 0 0 0-.9-1.5l-.2-.1 1.5-2.6.2.1a1.6 1.6 0 0 0 1.8-.1l.2-.1h3l.1.2a1.6 1.6 0 0 0 1.5.9 1.6 1.6 0 0 0 1.5-.9l.1-.2h3l.1.2a1.6 1.6 0 0 0 1.5.9c.3 0 .6-.1.8-.2l.2-.1 1.5 2.6-.2.2a1.6 1.6 0 0 0-.3 1.8l.1.2v3l-.2.1a1.6 1.6 0 0 0-.9 1.5c0 .3.1.6.2.8z";
    private static final String PLUS = "M12 5v14 M5 12h14";
    private static final String BAG = "M5 8h14l1 13H4z M8 8a4 4 0 0 1 8 0";
    private static final String CHAT = "M4 5h16v11H8l-4 4z M7 9h10 M7 12h7";
    private static final String BELL = "M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9 M10 21h4";
    private static final String REFRESH = "M20 4v5h-5 M20 9a8 8 0 1 0 .1 6";
    private static final String USER = "M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z M4 21a8 8 0 0 1 16 0";

    public IconGlyph(String name, String color) {
        SVGPath path = new SVGPath();
        path.setContent(switch (name) {
            case "home" -> HOME;
            case "search" -> SEARCH;
            case "orders" -> ORDERS;
            case "pin" -> PIN;
            case "arrow-right" -> ARROW_RIGHT;
            case "settings" -> SETTINGS;
            case "plus" -> PLUS;
            case "bag" -> BAG;
            case "chat" -> CHAT;
            case "bell" -> BELL;
            case "user" -> USER;
            case "refresh" -> REFRESH;
            default -> throw new IllegalArgumentException("Unknown icon: " + name);
        });
        path.setFill(Color.TRANSPARENT);
        path.setStroke(Color.web(color));
        path.setStrokeWidth(1.7);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        path.setScaleX(1.04);
        path.setScaleY(1.04);
        path.setAccessibleRoleDescription("decorative icon");
        path.setMouseTransparent(true);
        getChildren().add(path);
        setMouseTransparent(true);
        setAccessibleText(null);
        setFocusTraversable(false);
        setPickOnBounds(false);
        setScaleX(0.85);
        setScaleY(0.85);
    }

    public void setColor(String color) {
        ((SVGPath) getChildren().getFirst()).setStroke(Color.web(color));
    }
}
