package com.example.javafxdemo;

import javafx.scene.Node;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;

import java.util.Objects;
import java.util.function.Predicate;

final class DragDropSupport {
    enum DropResult {
        ACCEPTED,
        REJECTED,
        DISABLED,
        UNSUPPORTED
    }

    private static final DataFormat DATA_FORMAT = new DataFormat("application/x-javafx-demo-signal-module");
    private static final Object DRAG_PAYLOAD_KEY = new Object();
    private static final Object DROP_HANDLER_KEY = new Object();
    private static final String DRAG_OVER_STYLE_CLASS = "drag-over";

    private DragDropSupport() {
    }

    static void configureDragSource(Node source, String payload) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(payload);
        source.getProperties().put(DRAG_PAYLOAD_KEY, payload);
        source.setOnDragDetected(event -> {
            if (source.isDisabled()) {
                return;
            }
            Dragboard dragboard = source.startDragAndDrop(TransferMode.MOVE);
            ClipboardContent content = new ClipboardContent();
            content.put(DATA_FORMAT, payload);
            dragboard.setContent(content);
            event.consume();
        });
    }

    static void configureDropTarget(Node target, Predicate<String> dropHandler) {
        Objects.requireNonNull(target);
        Objects.requireNonNull(dropHandler);
        target.getProperties().put(DROP_HANDLER_KEY, dropHandler);
        target.setOnDragOver(event -> {
            if (canDrop(event.getGestureSource(), target, event.getDragboard())) {
                event.acceptTransferModes(TransferMode.MOVE);
            }
            event.consume();
        });
        target.setOnDragEntered(event -> {
            if (canDrop(event.getGestureSource(), target, event.getDragboard())) {
                if (!target.getStyleClass().contains(DRAG_OVER_STYLE_CLASS)) {
                    target.getStyleClass().add(DRAG_OVER_STYLE_CLASS);
                }
            }
            event.consume();
        });
        target.setOnDragExited(event -> {
            target.getStyleClass().remove(DRAG_OVER_STYLE_CLASS);
            event.consume();
        });
        target.setOnDragDropped(event -> {
            target.getStyleClass().remove(DRAG_OVER_STYLE_CLASS);
            Object payload = event.getDragboard().getContent(DATA_FORMAT);
            DropResult result = event.getGestureSource() instanceof Node source && payload instanceof String value
                    ? performDrop(source, target, value)
                    : DropResult.UNSUPPORTED;
            event.setDropCompleted(result == DropResult.ACCEPTED);
            event.consume();
        });
    }

    static boolean isDragSource(Node node) {
        return node.getProperties().get(DRAG_PAYLOAD_KEY) instanceof String;
    }

    static boolean isDropTarget(Node node) {
        return node.getProperties().get(DROP_HANDLER_KEY) instanceof Predicate<?>;
    }

    private static boolean canDrop(Object gestureSource, Node target, Dragboard dragboard) {
        if (!(gestureSource instanceof Node source) || !dragboard.hasContent(DATA_FORMAT)) {
            return false;
        }
        Object payload = dragboard.getContent(DATA_FORMAT);
        return payload instanceof String value
                && source.getProperties().get(DRAG_PAYLOAD_KEY) instanceof String configuredValue
                && configuredValue.equals(value)
                && !source.isDisabled()
                && !target.isDisabled()
                && isDropTarget(target);
    }

    @SuppressWarnings("unchecked")
    private static DropResult performDrop(Node source, Node target, String payload) {
        if (!isDragSource(source) || !isDropTarget(target)
                || !payload.equals(source.getProperties().get(DRAG_PAYLOAD_KEY))) {
            return DropResult.UNSUPPORTED;
        }
        if (source.isDisabled() || target.isDisabled()) {
            return DropResult.DISABLED;
        }
        Predicate<String> handler = (Predicate<String>) target.getProperties().get(DROP_HANDLER_KEY);
        return handler.test(payload) ? DropResult.ACCEPTED : DropResult.REJECTED;
    }
}
