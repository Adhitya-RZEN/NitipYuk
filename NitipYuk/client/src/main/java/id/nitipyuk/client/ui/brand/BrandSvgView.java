package id.nitipyuk.client.ui.brand;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javafx.scene.Group;
import javafx.scene.AccessibleRole;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Paint;
import javafx.scene.paint.Stop;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Affine;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Renders the supplied NitipYuk SVG brand files using JavaFX's SVGPath support. */
public final class BrandSvgView extends Region {
    public static final String PRIMARY_WORDMARK = "/image/brand/nitipyuk-primary.svg";
    public static final String MONOCHROME_WORDMARK = "/image/brand/nitipyuk-monochrome.svg";
    public static final String APP_ICON = "/image/brand/nitipyuk-app-icon.svg";

    private static final Pattern TRANSFORM = Pattern.compile("(translate|scale)\\s*\\(([^)]*)\\)");

    private final Group artwork;
    private final double viewX;
    private final double viewY;
    private final double viewWidth;
    private final double viewHeight;

    public BrandSvgView(String resourcePath, double preferredWidth, double preferredHeight) throws IOException {
        Objects.requireNonNull(resourcePath, "resourcePath");
        if (preferredWidth <= 0 || preferredHeight <= 0) {
            throw new IllegalArgumentException("Preferred logo dimensions must be positive");
        }
        URL resource = BrandSvgView.class.getResource(resourcePath);
        if (resource == null) {
            throw new IOException("Missing brand SVG resource: " + resourcePath);
        }

        ParsedSvg parsed = parse(resource);
        artwork = parsed.artwork();
        viewX = parsed.x();
        viewY = parsed.y();
        viewWidth = parsed.width();
        viewHeight = parsed.height();
        getChildren().add(artwork);
        setMinSize(24, 24);
        setPrefSize(preferredWidth, preferredHeight);
        setAccessibleRole(AccessibleRole.IMAGE_VIEW);
        setAccessibleText(parsed.title());
        setFocusTraversable(false);
    }

    @Override
    protected void layoutChildren() {
        double width = getWidth();
        double height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        double scale = Math.min(width / viewWidth, height / viewHeight);
        double offsetX = (width - (viewWidth * scale)) / 2;
        double offsetY = (height - (viewHeight * scale)) / 2;
        artwork.getTransforms().setAll(new Affine(scale, 0, offsetX - (viewX * scale),
                0, scale, offsetY - (viewY * scale)));
    }

    private static ParsedSvg parse(URL resource) throws IOException {
        try (InputStream input = resource.openStream()) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

            Document document = factory.newDocumentBuilder().parse(input);
            Element root = document.getDocumentElement();
            if (!"svg".equals(root.getLocalName())) {
                throw new IOException("Brand resource is not an SVG document");
            }
            double[] viewBox = numbers(root.getAttribute("viewBox"), 4, "viewBox");
            if (viewBox[2] <= 0 || viewBox[3] <= 0) {
                throw new IOException("Brand SVG viewBox must have positive dimensions");
            }

            Map<String, Paint> gradients = readGradients(root);
            Group artwork = new Group();
            addElements(root, artwork, gradients);
            if (artwork.getChildren().isEmpty()) {
                throw new IOException("Brand SVG contains no supported artwork");
            }
            String title = firstText(root, "title");
            return new ParsedSvg(artwork, viewBox[0], viewBox[1], viewBox[2], viewBox[3], title);
        } catch (IOException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IOException("Unable to render supplied brand SVG", exception);
        }
    }

    private static Map<String, Paint> readGradients(Element root) throws IOException {
        Map<String, Paint> gradients = new HashMap<>();
        NodeList nodes = root.getElementsByTagNameNS("*", "linearGradient");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element gradient = (Element) nodes.item(i);
            double x1 = coordinate(gradient, "x1");
            double y1 = coordinate(gradient, "y1");
            double x2 = coordinate(gradient, "x2");
            double y2 = coordinate(gradient, "y2");
            List<Stop> stops = new ArrayList<>();
            NodeList stopNodes = gradient.getElementsByTagNameNS("*", "stop");
            for (int j = 0; j < stopNodes.getLength(); j++) {
                Element stop = (Element) stopNodes.item(j);
                double offset = offset(stop.getAttribute("offset"));
                String color = stop.getAttribute("stop-color");
                stops.add(new Stop(offset, Color.web(color)));
            }
            if (stops.isEmpty()) {
                throw new IOException("Brand SVG gradient has no color stops");
            }
            String units = gradient.getAttribute("gradientUnits");
            boolean proportional = "objectBoundingBox".equals(units);
            Paint paint = new LinearGradient(x1, y1, x2, y2, proportional, CycleMethod.NO_CYCLE, stops);
            gradients.put(gradient.getAttribute("id"), paint);
        }
        return gradients;
    }

    private static void addElements(Element parent, Group artwork, Map<String, Paint> gradients) throws IOException {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element child)) {
                continue;
            }
            String name = child.getLocalName();
            switch (name) {
                case "defs", "title", "desc" -> { }
                case "path" -> artwork.getChildren().add(path(child, gradients));
                case "rect" -> artwork.getChildren().add(rectangle(child, gradients));
                default -> throw new IOException("Unsupported SVG element in approved brand file: " + name);
            }
        }
    }

    private static SVGPath path(Element element, Map<String, Paint> gradients) throws IOException {
        SVGPath path = new SVGPath();
        path.setContent(element.getAttribute("d"));
        if (path.getContent().isBlank()) {
            throw new IOException("Brand SVG path has no geometry");
        }
        path.setFillRule("evenodd".equals(element.getAttribute("fill-rule"))
                ? FillRule.EVEN_ODD : FillRule.NON_ZERO);
        path.setFill(fill(element.getAttribute("fill"), gradients));
        String transform = element.getAttribute("transform");
        if (!transform.isBlank()) {
            path.getTransforms().add(transform(transform));
        }
        return path;
    }

    private static Rectangle rectangle(Element element, Map<String, Paint> gradients) throws IOException {
        Rectangle rectangle = new Rectangle(number(element, "x"), number(element, "y"),
                number(element, "width"), number(element, "height"));
        double radius = element.hasAttribute("rx") ? number(element, "rx") : 0;
        rectangle.setArcWidth(radius * 2);
        rectangle.setArcHeight(radius * 2);
        rectangle.setFill(fill(element.getAttribute("fill"), gradients));
        return rectangle;
    }

    private static Paint fill(String specification, Map<String, Paint> gradients) throws IOException {
        if (specification.startsWith("url(#") && specification.endsWith(")")) {
            String id = specification.substring(5, specification.length() - 1);
            Paint paint = gradients.get(id);
            if (paint == null) {
                throw new IOException("Brand SVG references an unknown gradient: " + id);
            }
            return paint;
        }
        try {
            return Color.web(specification);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Unsupported brand SVG fill: " + specification, exception);
        }
    }

    private static Affine transform(String value) throws IOException {
        Affine affine = new Affine();
        Matcher matcher = TRANSFORM.matcher(value);
        int end = 0;
        while (matcher.find()) {
            if (!value.substring(end, matcher.start()).replaceAll("[\\s,]", "").isEmpty()) {
                throw new IOException("Unsupported brand SVG transform: " + value);
            }
            double[] args = numbers(matcher.group(2), 1, 2, "transform");
            if ("translate".equals(matcher.group(1))) {
                affine.appendTranslation(args[0], args.length > 1 ? args[1] : 0);
            } else {
                affine.appendScale(args[0], args.length > 1 ? args[1] : args[0]);
            }
            end = matcher.end();
        }
        if (end == 0 || !value.substring(end).replaceAll("[\\s,]", "").isEmpty()) {
            throw new IOException("Unsupported brand SVG transform: " + value);
        }
        return affine;
    }

    private static double coordinate(Element element, String name) throws IOException {
        String value = element.getAttribute(name);
        if (value.endsWith("%")) {
            throw new IOException("Percentage gradient coordinates are unsupported in approved brand SVGs");
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid gradient coordinate " + name, exception);
        }
    }

    private static double offset(String value) throws IOException {
        try {
            double result = value.endsWith("%")
                    ? Double.parseDouble(value.substring(0, value.length() - 1)) / 100
                    : Double.parseDouble(value);
            return Math.max(0, Math.min(1, result));
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid gradient stop offset", exception);
        }
    }

    private static double number(Element element, String name) throws IOException {
        try {
            return Double.parseDouble(element.getAttribute(name));
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid SVG geometry value " + name, exception);
        }
    }

    private static double[] numbers(String value, int required, String name) throws IOException {
        return numbers(value, required, required, name);
    }

    private static double[] numbers(String value, int minimum, int maximum, String name) throws IOException {
        String[] parts = value.trim().split("[\\s,]+");
        if (parts.length < minimum || parts.length > maximum) {
            throw new IOException("Invalid SVG " + name + " values");
        }
        double[] result = new double[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                result[i] = Double.parseDouble(parts[i]);
            }
            return result;
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid numeric SVG " + name, exception);
        }
    }

    private static String firstText(Element parent, String elementName) {
        NodeList nodes = parent.getElementsByTagNameNS("*", elementName);
        return nodes.getLength() == 0 ? "NitipYuk brand" : nodes.item(0).getTextContent();
    }

    private record ParsedSvg(Group artwork, double x, double y, double width, double height, String title) { }
}
