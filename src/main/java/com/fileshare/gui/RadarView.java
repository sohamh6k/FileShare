package com.fileshare.gui;

import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.ParallelTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Arc;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.transform.Rotate;
import javafx.util.Duration;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A simple decorative radar: rings, a rotating sweep, a pulse and one dot per device.
 * Dot positions are derived from the device ID. They are illustrative, NOT physical distances.
 */
public final class RadarView extends StackPane {

    private static final double SIZE = 320;
    private static final double CENTER = SIZE / 2;
    private static final double MAX_DOT_DISTANCE = CENTER - 24;

    private final Pane layer = new Pane();
    private final Map<UUID, Group> dots = new HashMap<>();
    private final Consumer<DeviceItem> onSelect;
    private final Timeline sweepAnimation;
    private final Timeline pulseAnimation;

    public RadarView(Consumer<DeviceItem> onSelect) {
        this.onSelect = onSelect;
        setMinSize(SIZE, SIZE);
        setPrefSize(SIZE, SIZE);
        setMaxSize(SIZE, SIZE);
        layer.setPrefSize(SIZE, SIZE);
        getChildren().add(layer);

        for (int ring = 1; ring <= 3; ring++) {
            Circle circle = new Circle(CENTER, CENTER, (CENTER - 2) * ring / 3);
            circle.getStyleClass().add("radar-ring");
            circle.setMouseTransparent(true);
            layer.getChildren().add(circle);
        }
        Line horizontal = new Line(2, CENTER, SIZE - 2, CENTER);
        Line vertical = new Line(CENTER, 2, CENTER, SIZE - 2);
        for (Line axis : new Line[]{horizontal, vertical}) {
            axis.getStyleClass().add("radar-axis");
            axis.setMouseTransparent(true);
            layer.getChildren().add(axis);
        }

        Circle pulse = new Circle(CENTER, CENTER, 6);
        pulse.getStyleClass().add("radar-pulse");
        pulse.setMouseTransparent(true);
        pulseAnimation = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(pulse.radiusProperty(), 6), new KeyValue(pulse.opacityProperty(), 0.7)),
                new KeyFrame(Duration.seconds(2.5),
                        new KeyValue(pulse.radiusProperty(), CENTER - 4), new KeyValue(pulse.opacityProperty(), 0)));
        pulseAnimation.setCycleCount(Animation.INDEFINITE);

        Arc sweep = new Arc(CENTER, CENTER, CENTER - 2, CENTER - 2, 0, 40);
        sweep.setType(ArcType.ROUND);
        sweep.getStyleClass().add("radar-sweep");
        sweep.setMouseTransparent(true);
        Rotate rotation = new Rotate(0, CENTER, CENTER);
        sweep.getTransforms().add(rotation);
        sweepAnimation = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(rotation.angleProperty(), 0)),
                new KeyFrame(Duration.seconds(4), new KeyValue(rotation.angleProperty(), 360, Interpolator.LINEAR)));
        sweepAnimation.setCycleCount(Animation.INDEFINITE);

        Circle me = new Circle(CENTER, CENTER, 5);
        me.getStyleClass().add("radar-me");
        me.setMouseTransparent(true);
        layer.getChildren().addAll(pulse, sweep, me);
    }

    public void play() {
        sweepAnimation.play();
        pulseAnimation.play();
    }

    public void pause() {
        sweepAnimation.pause();
        pulseAnimation.pause();
    }

    public void add(DeviceItem item) {
        if (dots.containsKey(item.id())) {
            return;
        }
        double angle = Math.toRadians(Math.floorMod(item.id().hashCode(), 360));
        double distance = (0.3 + Math.floorMod(item.id().getLeastSignificantBits(), 55L) / 100.0) * MAX_DOT_DISTANCE;

        Circle dot = new Circle(0, 0, 9);
        dot.getStyleClass().add("radar-device");
        Label label = new Label(item.name());
        label.getStyleClass().add("radar-label");
        label.setPrefWidth(76);
        label.setMaxWidth(76);
        label.setLayoutX(-38);
        label.setLayoutY(12);
        label.setAlignment(Pos.CENTER);
        label.setTextOverrun(OverrunStyle.ELLIPSIS);

        Group group = new Group(dot, label);
        group.setLayoutX(CENTER + distance * Math.cos(angle));
        group.setLayoutY(CENTER + distance * Math.sin(angle));
        group.setCursor(Cursor.HAND);
        group.setOnMouseClicked(event -> {
            onSelect.accept(item);
            event.consume();
        });
        Tooltip.install(group, new Tooltip(item.name() + "\n" + item.address()));
        dots.put(item.id(), group);
        layer.getChildren().add(group);

        group.setOpacity(0); // appear: fade and grow
        FadeTransition fade = new FadeTransition(Duration.millis(300), group);
        fade.setToValue(1);
        ScaleTransition grow = new ScaleTransition(Duration.millis(300), group);
        grow.setFromX(0.3);
        grow.setFromY(0.3);
        grow.setToX(1);
        grow.setToY(1);
        new ParallelTransition(fade, grow).play();
    }

    public void remove(DeviceItem item) {
        Group group = dots.remove(item.id());
        if (group != null) {
            FadeTransition fade = new FadeTransition(Duration.millis(250), group);
            fade.setToValue(0);
            fade.setOnFinished(event -> layer.getChildren().remove(group));
            fade.play();
        }
    }

    public void setSelected(DeviceItem selected) {
        dots.forEach((id, group) -> {
            Circle dot = (Circle) group.getChildren().get(0);
            dot.getStyleClass().remove("selected");
            if (selected != null && selected.id().equals(id)) {
                dot.getStyleClass().add("selected");
            }
        });
    }
}