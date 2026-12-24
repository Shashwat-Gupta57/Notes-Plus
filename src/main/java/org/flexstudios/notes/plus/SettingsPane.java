package org.flexstudios.notes.plus;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.Supplier;

/**
 * A settings screen: its categories in a sidebar, the chosen one's settings beside it. In a narrow
 * window the sidebar keeps only its icons.
 */
final class SettingsPane extends BorderPane {

    /** {@code page} is built each time the category is shown. */
    record Category(String name, Icons.Icon icon, String color, Supplier<List<Node>> page) {}

    private static final double NARROW = 720;

    private final VBox nav = new VBox(4);
    private final VBox column = new VBox();
    private final ScrollPane scroll;
    private List<Category> categories = List.of();
    private String selected;

    /** {@code first}: the category to open on, or null for the first one. */
    SettingsPane(String first) {
        selected = first;
        setStyle("-fx-background-color: " + Theme.ref("gallery_background") + ";");
        HBox toolbar = new HBox(8, Ui.iconButton(Icons.ARROW_BACK, "text_primary", "Back (Esc)", NotesApp::back),
                Ui.label("Settings", 22));
        toolbar.getStyleClass().add("toolbar");
        setTop(toolbar);
        nav.getStyleClass().add("settings-nav");
        setLeft(nav);
        column.setMaxWidth(620);
        column.setPadding(new Insets(0, 0, 32, 0));
        StackPane page = new StackPane(column);
        StackPane.setAlignment(column, Pos.TOP_CENTER);
        scroll = new ScrollPane(page);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        setCenter(scroll);
        widthProperty().addListener((o, a, b) -> {
            if (a.doubleValue() < NARROW != b.doubleValue() < NARROW) showNav();
        });
    }

    /** Shows these categories, staying on the one that is open. */
    void show(List<Category> all) {
        categories = all;
        if (all.stream().noneMatch(c -> c.name.equals(selected))) selected = all.get(0).name;
        showNav();
        showPage();
    }

    private void showNav() {
        boolean narrow = getWidth() > 0 && getWidth() < NARROW;
        nav.setMinWidth(narrow ? 68 : 232);
        nav.setMaxWidth(narrow ? 68 : 232);
        nav.getChildren().clear();
        for (Category c : categories) {
            StackPane tile = new StackPane(Ui.icon(c.icon, 18, "white"));
            tile.setStyle("-fx-background-color: " + Theme.ref(c.color) + "; -fx-background-radius: 8;");
            tile.setMinSize(28, 28);
            tile.setMaxSize(28, 28);
            Button b = new Button(c.name, tile);
            b.getStyleClass().setAll("settings-nav-item");
            if (c.name.equals(selected)) b.getStyleClass().add("on");
            b.setMaxWidth(Double.MAX_VALUE);
            if (narrow) {
                b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
                b.setTooltip(new Tooltip(c.name));
            }
            b.setOnAction(e -> {
                selected = c.name;
                for (Node n : nav.getChildren()) n.getStyleClass().remove("on");
                b.getStyleClass().add("on");
                showPage();
                scroll.setVvalue(0);
            });
            nav.getChildren().add(b);
        }
    }

    private void showPage() {
        for (Category c : categories) {
            if (!c.name.equals(selected)) continue;
            Label title = Ui.label(c.name, 24);
            title.getStyleClass().add("settings-title");
            title.setMaxWidth(Double.MAX_VALUE);
            column.getChildren().setAll(title);
            column.getChildren().addAll(c.page.get());
        }
    }
}
