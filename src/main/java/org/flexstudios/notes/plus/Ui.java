package org.flexstudios.notes.plus;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.Timeline;
import javafx.animation.TranslateTransition;
import javafx.beans.binding.BooleanExpression;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Text;
import javafx.scene.transform.Scale;
import javafx.util.Duration;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;

/**
 * The phone's Material pieces, rebuilt once so every screen looks and behaves the same:
 * icons, buttons and FABs, dialogs (lists, single choice, confirmations), text prompts with an
 * outlined field, the bottom sheet, popup menus, snackbars, toasts and the date picker.
 *
 * Everything that floats is drawn inside the window, on {@link #layer}, the way the phone
 * draws over its activity: the same dim, the same corners, no native popups. Escape cancels
 * the topmost one ({@link #dismissTop}).
 */
final class Ui {

    private Ui() {}

    /** The current window's floating layer, over its screens. Set by {@link NotesApp} as windows take focus. */
    static StackPane layer;

    // ==================================================================== icons

    /** One of the phone's vector icons, at a size, tinted with a palette colour. */
    static final class IconView extends Pane {
        private final SVGPath path = new SVGPath();
        private final Scale scale = new Scale(1, 1, 0, 0);
        private final double size;

        IconView(Icons.Icon icon, double size) {
            this.size = size;
            path.getTransforms().add(scale);
            getChildren().add(path);
            setMinSize(size, size);
            setPrefSize(size, size);
            setMaxSize(size, size);
            setMouseTransparent(true);
            setIcon(icon);
        }

        void setIcon(Icons.Icon icon) {
            path.setContent(icon.path());
            double s = size / icon.viewport();
            scale.setX(s);
            scale.setY(s);
        }

        IconView color(String name) {
            path.setStyle("-fx-fill: " + Theme.ref(name) + ";");
            return this;
        }
    }

    static IconView icon(Icons.Icon icon, double size, String color) {
        return new IconView(icon, size).color(color);
    }

    // ================================================================== buttons

    /** A round, borderless icon button: the toolbar's actions. */
    static Button iconButton(Icons.Icon icon, double box, double iconSize, String color, String tip, Runnable action) {
        Button b = new Button();
        b.setGraphic(icon(icon, iconSize, color));
        // Graphic only: an empty text slot beside the glyph pushes it off the circle's centre.
        b.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        b.setAlignment(Pos.CENTER);
        b.getStyleClass().setAll("icon-button");
        b.setMinSize(box, box);
        b.setPrefSize(box, box);
        b.setMaxSize(box, box);
        b.setFocusTraversable(false);
        if (tip != null) tooltip(b, tip);
        b.setOnAction(e -> action.run());
        return b;
    }

    static Button iconButton(Icons.Icon icon, String color, String tip, Runnable action) {
        return iconButton(icon, 48, 24, color, tip, action);
    }

    /** The yellow "New" / "Add idea" button. */
    static Button extendedFab(String text, Icons.Icon icon, Runnable action) {
        Button b = new Button(text, icon(icon, 24, "on_brand_yellow"));
        b.getStyleClass().setAll("ext-fab");
        b.setFocusTraversable(false);
        b.setOnAction(e -> action.run());
        return b;
    }

    /** A small floating button in the theme's primary container colour. */
    static Button miniFab(Icons.Icon icon, String tip, Runnable action) {
        Button b = new Button(null, icon(icon, 24, "m3_on_primary_container"));
        b.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        b.getStyleClass().setAll("mini-fab");
        b.setAlignment(Pos.CENTER);
        b.setFocusTraversable(false);
        tooltip(b, tip);
        b.setOnAction(e -> action.run());
        return b;
    }

    static Button textButton(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().setAll("text-button");
        b.setOnAction(e -> action.run());
        return b;
    }

    /**
     * A wheel of numbers, iOS style: the value in a band with its neighbours faint above and below.
     * The mouse wheel, a drag, the arrow keys or the little arrows turn it; it wraps round.
     */
    static final class Wheel extends VBox {
        private final int min, max;
        private int value;
        private final Label above = new Label(), current = new Label(), below = new Label();
        private final java.util.function.IntConsumer onChange;
        private double dragY;

        Wheel(int min, int max, int value, java.util.function.IntConsumer onChange) {
            this.min = min;
            this.max = max;
            this.onChange = onChange;
            getStyleClass().add("wheel");
            setAlignment(Pos.CENTER);
            setFocusTraversable(true);
            Button up = iconButton(Icons.CHEVRON_UP, 26, 18, "text_secondary", null, () -> turn(-1));
            Button down = iconButton(Icons.CHEVRON_DOWN, 26, 18, "text_secondary", null, () -> turn(1));
            above.getStyleClass().add("wheel-faint");
            below.getStyleClass().add("wheel-faint");
            current.getStyleClass().add("wheel-value");
            StackPane band = new StackPane(current);
            band.getStyleClass().add("wheel-band");
            getChildren().addAll(up, above, band, below, down);
            setOnScroll(e -> {
                if (e.getDeltaY() != 0) turn(e.getDeltaY() > 0 ? -1 : 1);
                e.consume();
            });
            setOnMousePressed(e -> {
                dragY = e.getY();
                requestFocus();
            });
            setOnMouseDragged(e -> {
                int steps = (int) ((dragY - e.getY()) / 18);
                if (steps != 0) {
                    turn(steps);
                    dragY -= steps * 18;
                }
            });
            setOnKeyPressed(e -> {
                if (e.getCode() == javafx.scene.input.KeyCode.UP) turn(-1);
                else if (e.getCode() == javafx.scene.input.KeyCode.DOWN) turn(1);
                else return;
                e.consume();
            });
            set(value);
        }

        private int wrap(int v) {
            int span = max - min + 1;
            return ((v - min) % span + span) % span + min;
        }

        private void turn(int by) {
            set(wrap(value + by));
            onChange.accept(value);
        }

        int value() {
            return value;
        }

        /** Shows {@code v} without telling anyone. */
        void set(int v) {
            value = wrap(v);
            above.setText(String.format(java.util.Locale.ROOT, "%02d", wrap(value - 1)));
            current.setText(String.format(java.util.Locale.ROOT, "%02d", value));
            below.setText(String.format(java.util.Locale.ROOT, "%02d", wrap(value + 1)));
        }
    }

    static void tooltip(Node node, String text) {
        Tooltip t = new Tooltip(text);
        t.setShowDelay(Duration.millis(500));
        Tooltip.install(node, t);
    }

    static Label label(String text, double size, String... styleClasses) {
        Label l = new Label(text);
        l.setStyle("-fx-font-size: " + size + "px;");
        l.getStyleClass().addAll(styleClasses);
        return l;
    }

    static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        VBox.setVgrow(r, Priority.ALWAYS);
        return r;
    }

    // ================================================================== overlays

    /** Something floating over the screen: a dialog, a sheet or a menu. */
    static final class Modal {
        final StackPane root = new StackPane();
        private final Region scrim = new Region();
        private Runnable onCancel;
        private Node returnFocus;
        private boolean closed;

        /** Closes it without running the cancel action. */
        void dismiss() {
            if (closed) return;
            closed = true;
            modals.remove(this);
            FadeTransition out = new FadeTransition(Duration.millis(110), root);
            out.setToValue(0);
            out.setOnFinished(e -> unparent(root));
            out.play();
            root.setMouseTransparent(true);
            if (returnFocus != null && returnFocus.getScene() != null) returnFocus.requestFocus();
        }

        /** Escape, or a click outside: closes and runs the cancel action. */
        void cancel() {
            if (closed) return;
            dismiss();
            if (onCancel != null) onCancel.run();
        }
    }

    private static final Deque<Modal> modals = new ArrayDeque<>();

    /** Something floats over the current window. */
    static boolean hasModal() {
        return topModal() != null;
    }

    /** Cancels the current window's topmost floating thing, if any. */
    static boolean dismissTop() {
        Modal top = topModal();
        if (top == null) return false;
        top.cancel();
        return true;
    }

    private static Modal topModal() {
        for (java.util.Iterator<Modal> it = modals.descendingIterator(); it.hasNext(); ) {
            Modal m = it.next();
            if (m.root.getParent() == layer) return m;
        }
        return null;
    }

    /** Takes a floating node off whichever window's layer it is on. */
    private static void unparent(Node n) {
        if (n.getParent() instanceof javafx.scene.layout.Pane p) p.getChildren().remove(n);
    }

    /** Shows {@code content} over everything; Escape or a click outside cancels it. */
    static Modal present(Node content, Pos pos, boolean dim, Runnable onCancel) {
        Modal m = new Modal();
        m.onCancel = onCancel;
        m.scrim.getStyleClass().add(dim ? "scrim" : "scrim-clear");
        m.scrim.setOnMouseClicked(e -> m.cancel());
        m.root.getChildren().addAll(m.scrim, content);
        StackPane.setAlignment(content, pos);
        Scene scene = layer.getScene();
        m.returnFocus = scene == null ? null : scene.getFocusOwner();
        m.root.setFocusTraversable(true);
        layer.getChildren().add(m.root);
        modals.addLast(m);
        m.root.requestFocus();
        return m;
    }

    private static void popIn(Modal m, Node card) {
        m.scrim.setOpacity(0);
        FadeTransition dim = new FadeTransition(Duration.millis(150), m.scrim);
        dim.setToValue(1);
        card.setOpacity(0);
        card.setScaleX(0.92);
        card.setScaleY(0.92);
        FadeTransition fade = new FadeTransition(Duration.millis(150), card);
        fade.setToValue(1);
        ScaleTransition grow = new ScaleTransition(Duration.millis(170), card);
        grow.setToX(1);
        grow.setToY(1);
        grow.setInterpolator(Interpolator.EASE_OUT);
        new ParallelTransition(dim, fade, grow).play();
    }

    // ================================================================== dialogs

    static DialogBuilder dialog() {
        return new DialogBuilder();
    }

    /** MaterialAlertDialogBuilder, as the phone uses it. */
    static final class DialogBuilder {
        private String title, message;
        private Node content;
        private List<String> items;
        private List<Runnable> itemActions;
        private String[] choices;
        private int checked = -1;
        private IntConsumer onChoice;
        private String positive, negative, neutral;
        private Runnable onPositive, onNegative, onNeutral;
        private BooleanExpression positiveDisabled;
        private Runnable keepOpen, onDismiss;
        private double width = 340;

        DialogBuilder title(String t) { title = t; return this; }
        DialogBuilder message(String m) { message = m; return this; }
        DialogBuilder content(Node c) { content = c; return this; }
        DialogBuilder width(double w) { width = w; return this; }

        DialogBuilder items(List<String> labels, List<Runnable> actions) {
            items = labels;
            itemActions = actions;
            return this;
        }

        DialogBuilder singleChoice(String[] options, int selected, IntConsumer onPick) {
            choices = options;
            checked = selected;
            onChoice = onPick;
            return this;
        }

        DialogBuilder positive(String label, Runnable action) { positive = label; onPositive = action; return this; }
        DialogBuilder negative(String label, Runnable action) { negative = label; onNegative = action; return this; }
        DialogBuilder neutral(String label, Runnable action) { neutral = label; onNeutral = action; return this; }
        DialogBuilder positiveDisabled(BooleanExpression when) { positiveDisabled = when; return this; }
        /** The positive button runs this and leaves the dialog up: it dismisses itself once done (a lookup, say). */
        DialogBuilder keepOpen(Runnable action) { keepOpen = action; return this; }

        /** Escape or a click outside runs this instead of the negative button's action. */
        DialogBuilder onDismiss(Runnable action) { onDismiss = action; return this; }

        Modal show() {
            VBox card = new VBox();
            card.getStyleClass().add("dialog");
            int textLen = (neutral != null ? neutral.length() : 0)
                    + (negative != null ? negative.length() : 0)
                    + (positive != null ? positive.length() : 0);
            boolean stackButtons = textLen > 36 || (neutral != null && (neutral.length() > 14 || (positive != null && positive.length() > 14)));
            double targetWidth = stackButtons ? Math.max(width, 420) : width;
            card.setMinWidth(280);
            card.setPrefWidth(targetWidth);
            card.setMaxWidth(Region.USE_PREF_SIZE);
            card.setMaxHeight(Region.USE_PREF_SIZE);
            boolean list = items != null || choices != null;
            boolean buttons = positive != null || negative != null || neutral != null;

            if (title != null) {
                Label t = new Label(title);
                t.getStyleClass().add("dialog-title");
                t.setWrapText(true);
                t.setPadding(new Insets(24, 24, list ? 12 : 16, 24));
                card.getChildren().add(t);
            } else {
                card.getChildren().add(gap(list ? 8 : 24));
            }
            if (message != null) {
                Label m = new Label(message);
                m.getStyleClass().add("dialog-message");
                m.setWrapText(true);
                m.setPadding(new Insets(0, 24, content != null || list ? 16 : 0, 24));
                card.getChildren().add(m);
            }
            if (content != null) {
                StackPane box = new StackPane(content);
                box.setPadding(new Insets(4, 24, 0, 24));
                card.getChildren().add(box);
            }

            Modal[] self = new Modal[1];
            if (items != null) {
                VBox rows = new VBox();
                for (int i = 0; i < items.size(); i++) {
                    int index = i;
                    HBox row = new HBox(new Label(items.get(i)));
                    row.getStyleClass().add("dialog-item");
                    row.setOnMouseClicked(e -> {
                        self[0].dismiss();
                        itemActions.get(index).run();
                    });
                    rows.getChildren().add(row);
                }
                card.getChildren().add(scrollIfLong(rows));
            }
            if (choices != null) {
                VBox rows = new VBox();
                for (int i = 0; i < choices.length; i++) {
                    int index = i;
                    Region ring = new Region();
                    ring.getStyleClass().add("radio-ring");
                    if (i == checked) ring.getStyleClass().add("on");
                    ring.setMinSize(20, 20);
                    ring.setMaxSize(20, 20);
                    HBox row = new HBox(16, ring, new Label(choices[i]));
                    row.getStyleClass().add("dialog-item");
                    row.setOnMouseClicked(e -> {
                        self[0].dismiss();
                        onChoice.accept(index);
                    });
                    rows.getChildren().add(row);
                }
                card.getChildren().add(scrollIfLong(rows));
            }

            if (buttons) {
                Button btnNeutral = neutral != null ? textButton(neutral, () -> {
                    self[0].dismiss();
                    if (onNeutral != null) onNeutral.run();
                }) : null;
                if (btnNeutral != null) btnNeutral.setMinWidth(Region.USE_PREF_SIZE);

                Button btnNegative = negative != null ? textButton(negative, () -> {
                    self[0].dismiss();
                    if (onNegative != null) onNegative.run();
                }) : null;
                if (btnNegative != null) btnNegative.setMinWidth(Region.USE_PREF_SIZE);

                Button btnPositive = null;
                if (positive != null) {
                    btnPositive = textButton(positive, () -> {
                        if (keepOpen != null) {
                            keepOpen.run();
                            return;
                        }
                        self[0].dismiss();
                        if (onPositive != null) onPositive.run();
                    });
                    btnPositive.setMinWidth(Region.USE_PREF_SIZE);
                    if (positiveDisabled != null) btnPositive.disableProperty().bind(positiveDisabled);
                    btnPositive.setDefaultButton(content == null);
                }

                if (stackButtons) {
                    // Material Design 3 stacked buttons: confirming on top, dismissive next, neutral at bottom.
                    VBox bar = new VBox(6);
                    bar.setAlignment(Pos.CENTER_RIGHT);
                    bar.setPadding(new Insets(list ? 8 : 16, 18, 18, 18));
                    if (btnPositive != null) bar.getChildren().add(btnPositive);
                    if (btnNegative != null) bar.getChildren().add(btnNegative);
                    if (btnNeutral != null) bar.getChildren().add(btnNeutral);
                    card.getChildren().add(bar);
                } else {
                    HBox bar = new HBox(8);
                    bar.setAlignment(Pos.CENTER_RIGHT);
                    bar.setPadding(new Insets(list ? 8 : 24, 18, 18, 18));
                    if (btnNeutral != null) {
                        bar.getChildren().addAll(btnNeutral, spacer());
                    }
                    if (btnNegative != null) bar.getChildren().add(btnNegative);
                    if (btnPositive != null) bar.getChildren().add(btnPositive);
                    card.getChildren().add(bar);
                }
            } else {
                card.getChildren().add(gap(list ? 12 : 24));
            }

            Modal m = present(card, Pos.CENTER, true, onDismiss != null ? onDismiss : onNegative);
            self[0] = m;
            popIn(m, card);
            return m;
        }

        private static Node scrollIfLong(VBox rows) {
            ScrollPane scroll = new ScrollPane(rows);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setMaxHeight(48 * 9.5);
            scroll.setPrefViewportHeight(Math.min(48 * 9.5, rows.getChildren().size() * 48));
            return scroll;
        }
    }

    private static Region gap(double height) {
        Region r = new Region();
        r.setMinHeight(height);
        r.setPrefHeight(height);
        return r;
    }

    /** "Delete this note?" with a destructive-free pair of buttons, as the phone asks. */
    static void confirm(String title, String yes, Runnable onYes) {
        dialog().title(title).positive(yes, onYes).negative("Cancel", null).show();
    }

    // =================================================================== prompts

    /** An outlined, rounded text field with a floating label: the phone's TextInputLayout. */
    static final class Field extends StackPane {
        final TextField input;
        private final Label label = new Label();

        Field(String hint, String initial) {
            this(hint, initial, false);
        }

        Field(String hint, String initial, boolean password) {
            input = password ? new javafx.scene.control.PasswordField() : new TextField();
            getStyleClass().add("outlined-field");
            input.getStyleClass().setAll("text-input", "text-field", "field-input");
            input.setText(initial == null ? "" : initial);
            input.setMaxHeight(Double.MAX_VALUE);
            label.setText(hint);
            label.getStyleClass().add("field-label");
            label.setMouseTransparent(true);
            StackPane.setAlignment(label, Pos.CENTER_LEFT);
            StackPane.setMargin(label, new Insets(0, 0, 0, 12));
            getChildren().addAll(input, label);
            setMinHeight(56);
            setPrefHeight(56);
            input.focusedProperty().addListener((o, a, b) -> float_(true));
            input.textProperty().addListener((o, a, b) -> float_(true));
            float_(false);
        }

        private void float_(boolean animate) {
            boolean up = input.isFocused() || !input.getText().isEmpty();
            pseudoFocus(input.isFocused());
            label.setStyle("-fx-font-size: " + (up ? 12 : 16) + "px;");
            double y = up ? -28 : 0;
            if (!animate) {
                label.setTranslateY(y);
                return;
            }
            new Timeline(new KeyFrame(Duration.millis(120),
                    new KeyValue(label.translateYProperty(), y, Interpolator.EASE_OUT))).play();
        }

        private void pseudoFocus(boolean focused) {
            if (focused && !getStyleClass().contains("focused")) getStyleClass().add("focused");
            if (!focused) getStyleClass().remove("focused");
        }

        String text() {
            return input.getText() == null ? "" : input.getText().trim();
        }
    }

    /**
     * Asks for one line of text: the current text selected, Enter confirms, OK disabled while
     * the field is empty. With {@code neutral}, a third button also receives the text (e.g.
     * "Next idea").
     */
    static void prompt(String title, String message, String hint, String initial, String okLabel,
                       Consumer<String> onOk, Runnable onCancel, String neutral, Consumer<String> onNeutral) {
        Field field = new Field(hint, initial);
        DialogBuilder b = dialog().title(title).content(field).width(400)
                .positive(okLabel, () -> onOk.accept(field.text()))
                .negative("Cancel", onCancel)
                .positiveDisabled(javafx.beans.binding.Bindings.createBooleanBinding(
                        () -> field.text().isEmpty(), field.input.textProperty()));
        if (message != null) b.message(message);
        if (neutral != null && onNeutral != null) b.neutral(neutral, () -> onNeutral.accept(field.text()));
        Modal m = b.show();
        field.input.setOnAction(e -> {
            if (field.text().isEmpty()) return;
            m.dismiss();
            onOk.accept(field.text());
        });
        javafx.application.Platform.runLater(() -> {
            field.input.requestFocus();
            field.input.selectAll();
        });
    }

    static void prompt(String title, String hint, String initial, String okLabel, Consumer<String> onOk) {
        prompt(title, null, hint, initial, okLabel, onOk, null, null, null);
    }

    // ====================================================================== menu

    /** Things that can't be taken back: shown in red, under a line. */
    private static boolean destructive(String label) {
        String l = label.toLowerCase(java.util.Locale.ROOT);
        return l.startsWith("delete") || l.startsWith("remove") || l.startsWith("leave");
    }

    /** An icon for a menu's item, from what it says; null when none fits. */
    static Icons.Icon menuIcon(String label) {
        String l = label.toLowerCase(java.util.Locale.ROOT);
        if (destructive(label)) return Icons.DELETE;
        if (l.startsWith("send") || l.startsWith("sent to")) return Icons.SEND;
        if (l.contains("link")) return l.startsWith("stop") ? Icons.CLOSE : Icons.LINK;
        if (l.contains("people") || l.startsWith("members")) return Icons.PERSON;
        if (l.contains("wrap")) return Icons.NOTE_LIST;
        if (l.startsWith("export")) return Icons.SAVE;
        if (l.startsWith("change lock")) return Icons.LOCK;
        if (l.startsWith("decrypt")) return Icons.LOCK_OPEN;
        if (l.startsWith("show its file")) return Icons.FOLDER_OPEN;
        if (l.startsWith("save a copy") || l.startsWith("duplicate")) return Icons.FILE_NEW;
        if (l.startsWith("rename") || l.startsWith("nickname")) return Icons.EDIT;
        if (l.startsWith("background") || l.startsWith("photo")) return Icons.PHOTO;
        if (l.startsWith("move")) return Icons.FOLDER;
        if (l.startsWith("open in")) return Icons.OPEN_IN_NEW;
        if (l.startsWith("pin") || l.startsWith("unpin")) return Icons.PIN;
        if (l.contains("colour")) return Icons.PALETTE;
        if (l.startsWith("connect")) return Icons.LINK;
        if (l.contains("archive")) return Icons.ARCHIVE;
        if (l.contains("template")) return Icons.TEMPLATE;
        if (l.startsWith("hide") || l.startsWith("unhide")) return Icons.LOCK;
        return null;
    }

    /** The toolbar's overflow menu, dropping from {@code anchor}'s top-right corner. */
    static void menu(Node anchor, List<String> labels, List<Runnable> actions) {
        Modal[] self = new Modal[1];
        VBox box = menuBox(null, labels, actions, self);
        Bounds b = layer.sceneToLocal(anchor.localToScene(anchor.getBoundsInLocal()));
        StackPane.setMargin(box, new Insets(b.getMinY() + 4, Math.max(8, layer.getWidth() - b.getMaxX() + 4), 0, 0));
        self[0] = present(box, Pos.TOP_RIGHT, false, null);
        box.setOpacity(0);
        box.setScaleY(0.8);
        box.setTranslateY(-12);
        FadeTransition fade = new FadeTransition(Duration.millis(120), box);
        fade.setToValue(1);
        ScaleTransition grow = new ScaleTransition(Duration.millis(150), box);
        grow.setToY(1);
        TranslateTransition drop = new TranslateTransition(Duration.millis(150), box);
        drop.setToY(0);
        new ParallelTransition(fade, grow, drop).play();
    }

    /**
     * A right-click menu at the pointer ({@code sceneX}, {@code sceneY}), kept inside the window,
     * styled like the overflow menu; {@code heading} (optional) says what it acts on.
     */
    static void menuAt(double sceneX, double sceneY, String heading, List<String> labels, List<Runnable> actions) {
        Modal[] self = new Modal[1];
        VBox box = menuBox(heading, labels, actions, self);
        self[0] = present(box, Pos.TOP_LEFT, false, null);
        box.applyCss();
        double w = box.prefWidth(-1), h = box.prefHeight(w);
        javafx.geometry.Point2D at = layer.sceneToLocal(sceneX, sceneY);
        double left = Math.max(8, Math.min(at.getX() + 2, layer.getWidth() - w - 8));
        double top = at.getY() + 2 + h <= layer.getHeight() - 8 ? at.getY() + 2 : Math.max(8, at.getY() - h - 2);
        StackPane.setMargin(box, new Insets(top, 0, 0, left));
        box.setOpacity(0);
        box.setScaleX(0.94);
        box.setScaleY(0.94);
        FadeTransition fade = new FadeTransition(Duration.millis(110), box);
        fade.setToValue(1);
        ScaleTransition grow = new ScaleTransition(Duration.millis(140), box);
        grow.setToX(1);
        grow.setToY(1);
        grow.setInterpolator(Interpolator.EASE_OUT);
        new ParallelTransition(fade, grow).play();
    }

    /** A menu's card: an optional heading, then a row per item (icons, the red ones under a line). */
    private static VBox menuBox(String heading, List<String> labels, List<Runnable> actions, Modal[] self) {
        VBox box = new VBox();
        box.getStyleClass().add("menu-popup");
        box.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        if (heading != null) {
            Label head = new Label(heading);
            head.getStyleClass().add("menu-heading");
            box.getChildren().add(head);
        }
        boolean icons = false;
        for (String l : labels) icons |= menuIcon(l) != null;
        boolean divided = false;
        for (int i = 0; i < labels.size(); i++) {
            int index = i;
            String text = labels.get(i);
            boolean danger = destructive(text);
            // What can't be undone stands apart, under a line, in red.
            if (danger && i > 0 && !divided) {
                Region line = new Region();
                line.getStyleClass().add("menu-divider");
                VBox.setMargin(line, new Insets(5, 8, 5, 8));
                box.getChildren().add(line);
                divided = true;
            }
            Label label = new Label(text);
            HBox row = new HBox(12);
            if (icons) {
                Icons.Icon ic = menuIcon(text);
                Node mark = ic != null ? icon(ic, 18, danger ? "destructive" : "text_secondary") : new Region();
                if (ic == null) ((Region) mark).setMinWidth(18);
                row.getChildren().add(mark);
            }
            row.getChildren().add(label);
            row.getStyleClass().add("menu-row");
            if (danger) row.getStyleClass().add("danger");
            if (actions.get(index) == null) {
                row.setOpacity(0.4); // No action: shown greyed, does nothing.
            } else {
                row.setOnMouseClicked(e -> {
                    self[0].dismiss();
                    actions.get(index).run();
                });
            }
            box.getChildren().add(row);
        }
        return box;
    }

    /**
     * A card dropping from {@code anchor}: under it, right edges lined up (over it when there's no
     * room below). A click outside or Escape closes it.
     */
    static Modal popover(Node anchor, Region box) {
        box.getStyleClass().add("popover");
        box.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        Modal m = present(box, Pos.TOP_LEFT, false, null);
        box.applyCss();
        double w = box.prefWidth(-1), h = box.prefHeight(w);
        Bounds b = layer.sceneToLocal(anchor.localToScene(anchor.getBoundsInLocal()));
        double left = Math.max(8, Math.min(b.getMaxX() - w, layer.getWidth() - w - 8));
        double top = b.getMaxY() + 4 + h <= layer.getHeight() - 8 ? b.getMaxY() + 4 : Math.max(8, b.getMinY() - h - 4);
        StackPane.setMargin(box, new Insets(top, 0, 0, left));
        box.setOpacity(0);
        box.setScaleX(0.92);
        box.setScaleY(0.92);
        FadeTransition fade = new FadeTransition(Duration.millis(120), box);
        fade.setToValue(1);
        ScaleTransition grow = new ScaleTransition(Duration.millis(160), box);
        grow.setToX(1);
        grow.setToY(1);
        grow.setInterpolator(Interpolator.EASE_OUT);
        new ParallelTransition(fade, grow).play();
        return m;
    }

    // ===================================================================== sheet

    /** A bottom sheet, sliding up, at most 640 wide like the phone's on a tablet. */
    static Modal sheet(Node content) {
        VBox sheet = new VBox(content);
        sheet.getStyleClass().add("sheet");
        sheet.setMaxWidth(640);
        sheet.setMaxHeight(Region.USE_PREF_SIZE);
        Modal m = present(sheet, Pos.BOTTOM_CENTER, true, null);
        m.scrim.setOpacity(0);
        FadeTransition dim = new FadeTransition(Duration.millis(200), m.scrim);
        dim.setToValue(1);
        sheet.setTranslateY(600);
        TranslateTransition up = new TranslateTransition(Duration.millis(260), sheet);
        up.setToY(0);
        up.setInterpolator(Interpolator.SPLINE(0.05, 0.7, 0.1, 1));
        new ParallelTransition(dim, up).play();
        return m;
    }

    // ================================================================= snackbar

    private static HBox snack;
    private static Consumer<Boolean> snackDismissed;
    private static PauseTransition snackTimer;

    static final Duration SHORT = Duration.millis(1500), LONG = Duration.millis(2750);

    /**
     * A snackbar at the bottom. {@code onDismissed} receives true when it went because its
     * action was clicked, false when it timed out or another took its place.
     */
    static void snackbar(String text, Duration length, String action, Runnable onAction, Consumer<Boolean> onDismissed) {
        closeSnack(false);
        HBox bar = new HBox();
        bar.getStyleClass().add("snackbar");
        bar.setMaxWidth(560);
        bar.setMaxHeight(Region.USE_PREF_SIZE);
        Label l = new Label(text);
        l.setWrapText(true);
        bar.getChildren().addAll(l, spacer());
        if (action != null) {
            Button b = new Button(action);
            b.getStyleClass().setAll("snackbar-action");
            b.setOnAction(e -> {
                closeSnack(true);
                if (onAction != null) onAction.run();
            });
            bar.getChildren().add(b);
        }
        bar.setPickOnBounds(true);
        StackPane.setAlignment(bar, Pos.BOTTOM_CENTER);
        StackPane.setMargin(bar, new Insets(0, 16, 16, 16));
        layer.getChildren().add(bar);
        snack = bar;
        snackDismissed = onDismissed;
        bar.setOpacity(0);
        bar.setTranslateY(20);
        FadeTransition fade = new FadeTransition(Duration.millis(150), bar);
        fade.setToValue(1);
        TranslateTransition rise = new TranslateTransition(Duration.millis(200), bar);
        rise.setToY(0);
        new ParallelTransition(fade, rise).play();
        snackTimer = new PauseTransition(length);
        snackTimer.setOnFinished(e -> closeSnack(false));
        snackTimer.play();
    }

    static void snackbar(String text, Duration length) {
        snackbar(text, length, null, null, null);
    }

    /** Closes the snackbar now (e.g. leaving the screen), reporting it as timed out. */
    static void closeSnack(boolean byAction) {
        if (snack == null) return;
        HBox bar = snack;
        Consumer<Boolean> done = snackDismissed;
        snack = null;
        snackDismissed = null;
        if (snackTimer != null) snackTimer.stop();
        FadeTransition out = new FadeTransition(Duration.millis(150), bar);
        out.setToValue(0);
        out.setOnFinished(e -> unparent(bar));
        out.play();
        if (done != null) done.accept(byAction);
    }

    /** Puts {@code node} in the bottom right corner of the current window, above the round buttons there. */
    static void corner(Node node) {
        if (node.getParent() == layer) return;
        unparent(node);
        StackPane.setAlignment(node, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(node, new Insets(0, 24, 96, 24));
        layer.getChildren().add(0, node); // Under any dialog.
    }

    static void uncorner(Node node) {
        unparent(node);
    }

    /** A short message that comes and goes by itself. */
    static void toast(String text) {
        Label t = new Label(text);
        t.getStyleClass().add("toast");
        t.setMouseTransparent(true);
        StackPane.setAlignment(t, Pos.BOTTOM_CENTER);
        StackPane.setMargin(t, new Insets(0, 0, 72, 0));
        layer.getChildren().add(t);
        t.setOpacity(0);
        FadeTransition in = new FadeTransition(Duration.millis(150), t);
        in.setToValue(1);
        PauseTransition hold = new PauseTransition(Duration.millis(2000));
        FadeTransition out = new FadeTransition(Duration.millis(250), t);
        out.setToValue(0);
        out.setOnFinished(e -> unparent(t));
        new javafx.animation.SequentialTransition(in, hold, out).play();
    }

    // =============================================================== date picker

    /** The phone's date picker dialog: a calendar, Cancel and OK. Midnight of the chosen day. */
    static void pickDate(long millis, LongConsumer onPick) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate[] chosen = {Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()};
        YearMonth[] shown = {YearMonth.from(chosen[0])};
        Label headline = label("", 32);
        Label month = label("", 14, "medium");
        GridPane grid = new GridPane();
        grid.setHgap(2);
        grid.setVgap(2);
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            headline.setText(chosen[0].format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())));
            month.setText(shown[0].format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())));
            grid.getChildren().clear();
            DayOfWeek first = java.time.temporal.WeekFields.of(Locale.getDefault()).getFirstDayOfWeek();
            for (int c = 0; c < 7; c++) {
                Label w = new Label(first.plus(c).getDisplayName(TextStyle.NARROW, Locale.getDefault()));
                w.getStyleClass().add("cal-weekday");
                grid.add(w, c, 0);
            }
            LocalDate day = shown[0].atDay(1);
            int offset = (day.getDayOfWeek().getValue() - first.getValue() + 7) % 7;
            LocalDate today = LocalDate.now(zone);
            for (int d = 1; d <= shown[0].lengthOfMonth(); d++) {
                LocalDate date = shown[0].atDay(d);
                Button b = new Button(String.valueOf(d));
                b.getStyleClass().setAll("cal-day");
                if (date.equals(today)) b.getStyleClass().add("today");
                if (date.equals(chosen[0])) b.getStyleClass().add("chosen");
                b.setOnAction(e -> {
                    chosen[0] = date;
                    render[0].run();
                });
                int cell = offset + d - 1;
                grid.add(b, cell % 7, 1 + cell / 7);
            }
        };
        Button prev = iconButton(Icons.ARROW_BACK, 40, 20, "text_secondary", "Previous month", () -> {
            shown[0] = shown[0].minusMonths(1);
            render[0].run();
        });
        Button next = iconButton(Icons.ARROW_BACK, 40, 20, "text_secondary", "Next month", () -> {
            shown[0] = shown[0].plusMonths(1);
            render[0].run();
        });
        next.getGraphic().setRotate(180);
        render[0].run();
        HBox nav = new HBox(month, spacer(), prev, next);
        nav.setAlignment(Pos.CENTER_LEFT);
        nav.setPadding(new Insets(12, 0, 4, 0));
        VBox box = new VBox(label("Select date", 12, "secondary"), headline, nav, grid);
        box.setPadding(new Insets(0, 0, 0, 0));
        dialog().content(box).width(360)
                .positive("OK", () -> onPick.accept(chosen[0].atStartOfDay(zone).toInstant().toEpochMilli()))
                .negative("Cancel", null)
                .show();
    }

    // ================================================================ text helpers

    /**
     * Makes a bare TextArea as tall as its text (never below {@code minHeight}), so it reads
     * like the phone's growing EditText inside a scrolling page.
     */
    static void autoGrow(TextArea area, double minHeight, double lineSpacing) {
        Text measure = new Text();
        Runnable fit = () -> {
            // Not laid out yet: measured at no width, every letter would be a line of its own and
            // the row would open hundreds of pixels tall. Its width arriving runs this again.
            if (area.getWidth() < 40) return;
            measure.setFont(area.getFont());
            measure.setLineSpacing(lineSpacing);
            measure.setWrappingWidth(Math.max(1, area.getWidth() - 6));
            String t = area.getText() == null || area.getText().isEmpty() ? "X" : area.getText();
            measure.setText(t.endsWith("\n") ? t + "X" : t);
            double h = Math.max(minHeight, Math.ceil(measure.getLayoutBounds().getHeight()) + 6);
            // The area's own text can wrap a little narrower than the measure: never cut it off.
            // Unless that text is still wrapped at an older, narrower width (it catches up a pulse
            // later and its own listener fits again): then its height is stale, and far too tall.
            Text inner = innerText(area, null);
            if (inner != null && inner.getWrappingWidth() >= area.getWidth() * 0.7)
                h = Math.max(h, Math.ceil(inner.getLayoutBounds().getHeight()) + 12);
            if (Math.abs(h - area.getPrefHeight()) < 0.5) return;
            area.setMinHeight(h);
            area.setPrefHeight(h);
            area.setMaxHeight(h);
        };
        area.textProperty().addListener((o, a, b) -> fit.run());
        area.widthProperty().addListener((o, a, b) -> fit.run());
        area.fontProperty().addListener((o, a, b) -> fit.run());
        area.skinProperty().addListener((o, a, b) -> javafx.application.Platform.runLater(() -> innerText(area, fit)));
        area.setWrapText(true);
        fit.run();
    }

    /**
     * The text node a TextArea draws its words with (not its prompt). With {@code onResize}, it
     * is also told whenever that node's size changes (once per node).
     */
    static Text innerText(TextArea area, Runnable onResize) {
        for (Node n : area.lookupAll(".text")) {
            if (!(n instanceof Text t) || !java.util.Objects.equals(t.getText(), area.getText())) continue;
            if (onResize != null && t.getProperties().putIfAbsent("np-grow", Boolean.TRUE) == null) {
                t.layoutBoundsProperty().addListener((o, a, b) -> onResize.run());
                onResize.run();
            }
            return t;
        }
        return null;
    }

    /**
     * Left and Right move one character back or forward in the text, as Notepad does. JavaFX
     * moves the caret by what's on screen instead, and with right-to-left letters or direction
     * marks in a text it gets stuck or jumps between line ends. Ctrl (word) moves stay its own.
     */
    static void logicalArrows(javafx.scene.control.TextInputControl area) {
        area.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.isShortcutDown() || e.isAltDown() || e.isMetaDown()) return;
            boolean left = e.getCode() == javafx.scene.input.KeyCode.LEFT, right = e.getCode() == javafx.scene.input.KeyCode.RIGHT;
            if (!left && !right) return;
            e.consume();
            if (e.isShiftDown()) {
                if (left) area.selectBackward();
                else area.selectForward();
            } else if (area.getSelection().getLength() > 0) {
                int to = left ? area.getSelection().getStart() : area.getSelection().getEnd();
                area.deselect();
                area.positionCaret(to);
            } else if (left) {
                area.backward();
            } else {
                area.forward();
            }
        });
    }

    /** Keeps the caret of a growing TextArea inside the page's scroll viewport while typing. */
    static void followCaret(TextArea area, ScrollPane scroll) {
        area.caretPositionProperty().addListener((o, a, b) -> javafx.application.Platform.runLater(() -> {
            if (!(area.getSkin() instanceof javafx.scene.control.skin.TextAreaSkin skin)) return;
            javafx.geometry.Rectangle2D c = skin.getCharacterBounds(Math.max(0, Math.min(area.getLength(), b.intValue()) - (b.intValue() > 0 ? 1 : 0)));
            if (c == null) return;
            Node content = scroll.getContent();
            Bounds inContent = content.sceneToLocal(area.localToScene(
                    new javafx.geometry.BoundingBox(c.getMinX(), c.getMinY(), 1, c.getHeight() + 24)));
            if (inContent == null) return;
            double viewH = scroll.getViewportBounds().getHeight();
            double total = content.getLayoutBounds().getHeight();
            if (total <= viewH) return;
            double top = scroll.getVvalue() * (total - viewH);
            if (inContent.getMaxY() > top + viewH) scroll.setVvalue((inContent.getMaxY() - viewH) / (total - viewH));
            else if (inContent.getMinY() < top) scroll.setVvalue(inContent.getMinY() / (total - viewH));
        }));
    }

    /** Wraps a label at most {@code lines} lines, ending with an ellipsis: maxLines. */
    static void clampLines(Label label, int lines, double lineSpacing) {
        label.setWrapText(true);
        label.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        Runnable fit = () -> {
            Text t = new Text("Ag");
            t.setFont(label.getFont());
            double line = t.getLayoutBounds().getHeight() + lineSpacing;
            label.setMaxHeight(Math.ceil(line * lines + 1));
        };
        label.fontProperty().addListener((o, a, b) -> fit.run());
        fit.run();
    }

    /** True for the keys that mean "go back": Escape, and Alt+Left like a browser. */
    static boolean isBack(KeyEvent e) {
        return e.getCode() == KeyCode.ESCAPE || (e.isAltDown() && e.getCode() == KeyCode.LEFT);
    }

    /** Material tabs: equal labels with an indicator under the chosen one. */
    static final class Tabs extends HBox {
        final javafx.beans.property.IntegerProperty selected = new javafx.beans.property.SimpleIntegerProperty(0);

        Tabs(String color, String... labels) {
            getStyleClass().add("tabs");
            for (int i = 0; i < labels.length; i++) {
                int index = i;
                Label text = new Label(labels[i]);
                text.getStyleClass().add("tab-label");
                Region bar = new Region();
                bar.getStyleClass().add("tab-indicator");
                bar.setStyle("-fx-background-color: " + Theme.ref(color) + ";");
                StackPane tab = new StackPane(text, bar);
                StackPane.setAlignment(bar, Pos.BOTTOM_CENTER);
                tab.getStyleClass().add("tab-cell");
                tab.setMaxWidth(Double.MAX_VALUE);
                HBox.setHgrow(tab, Priority.ALWAYS);
                tab.setOnMouseClicked(e -> selected.set(index));
                getChildren().add(tab);
            }
            Runnable show = () -> {
                for (int i = 0; i < getChildren().size(); i++) {
                    StackPane tab = (StackPane) getChildren().get(i);
                    boolean on = i == selected.get();
                    tab.getChildren().get(1).setVisible(on);
                    tab.getChildren().get(0).setStyle("-fx-text-fill: " + Theme.ref(on ? color : "text_secondary") + ";");
                }
            };
            selected.addListener((o, a, b) -> show.run());
            show.run();
        }
    }

    /** Runs {@code step} with 0..1 over {@code ms}: the phone's ValueAnimator. */
    static javafx.animation.Transition animate(double ms, Interpolator interpolator, java.util.function.DoubleConsumer step) {
        javafx.animation.Transition t = new javafx.animation.Transition() {
            {
                setCycleDuration(Duration.millis(ms));
                setInterpolator(interpolator);
            }

            @Override
            protected void interpolate(double frac) {
                step.accept(frac);
            }
        };
        t.play();
        return t;
    }
}
