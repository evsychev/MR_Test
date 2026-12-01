package org.example.ui;

import org.example.state.UserAppState;

import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.lwjgl.openxr.XrView;

public final class AnchoredWindow {
    static final float DEFAULT_WIDTH_METERS = UserAppState.DEFAULT_WIDTH_METERS;
    static final float EXPANDED_HEIGHT_METERS = UserAppState.DEFAULT_HEIGHT_METERS;
    static final float MINIMIZED_HEIGHT_METERS = 0.08f;
    private static final float MIN_WIDTH_METERS = 0.48f;
    private static final float MAX_WIDTH_METERS = 1.50f;
    private static final float MIN_HEIGHT_METERS = 0.72f;
    private static final float MAX_HEIGHT_METERS = 2.40f;

    private static final float ANCHOR_DISTANCE_METERS = 1.55f;
    private static final float ANCHOR_LEFT_OFFSET_METERS = -0.85f;
    private static final float ANCHOR_TOP_OFFSET_METERS = 0.92f;
    private static final float RAY_LENGTH_METERS = 4.0f;

    private final Vector3f viewPosition = new Vector3f();
    private final Vector3f anchorPosition = new Vector3f();
    private final Quaternionf anchorOrientation = new Quaternionf();
    private final Vector3f userOffset = new Vector3f();
    private boolean initialized;
    private boolean minimized;
    private boolean closed;
    private float widthMeters = DEFAULT_WIDTH_METERS;
    private float expandedHeightMeters = EXPANDED_HEIGHT_METERS;
    private Gesture gesture = Gesture.NONE;
    private final Vector2f gestureStartHit = new Vector2f();
    private final Vector2f gestureHit = new Vector2f();
    private final Vector2f gestureStartOffset = new Vector2f();
    private float gestureStartWidth;
    private float gestureStartHeight;
    private int resizeHorizontalSign;
    private int resizeVerticalSign;

    private final Quaternionf inverseAnchor = new Quaternionf();
    private final Vector2f pointerHit = new Vector2f();
    private final Vector3f localOrigin = new Vector3f();
    private final Vector3f localDirection = new Vector3f();

    private enum Gesture { NONE, MOVE, RESIZE }

    public void updateFromViews(XrView.Buffer views) {
        if (views.remaining() == 0) {
            return;
        }

        var firstPose = views.get(0).pose();
        var firstPosition = firstPose.position$();
        var firstOrientation = firstPose.orientation();
        viewPosition.set(firstPosition.x(), firstPosition.y(), firstPosition.z());
        anchorOrientation.set(firstOrientation.x(), firstOrientation.y(), firstOrientation.z(), firstOrientation.w())
                .normalize();

        if (views.remaining() > 1) {
            var secondPosition = views.get(1).pose().position$();
            viewPosition.add(secondPosition.x(), secondPosition.y(), secondPosition.z()).mul(0.5f);
        }

        inverseAnchor.set(anchorOrientation).conjugate();
        updateAnchorPosition();
        initialized = true;
    }

    private void updateAnchorPosition() {
        anchorPosition.set(ANCHOR_LEFT_OFFSET_METERS, ANCHOR_TOP_OFFSET_METERS, -ANCHOR_DISTANCE_METERS)
                .add(userOffset).rotate(anchorOrientation).add(viewPosition);
    }

    void restore(UserAppState state) {
        widthMeters = clamp(state.widthMeters(), MIN_WIDTH_METERS, MAX_WIDTH_METERS);
        expandedHeightMeters = clamp(state.heightMeters(), MIN_HEIGHT_METERS, MAX_HEIGHT_METERS);
        userOffset.set(state.offsetX(), state.offsetY(), state.offsetZ());
        minimized = state.minimized();
    }

    UserAppState snapshot(String selectedId, java.util.Set<String> expandedIds, int scrollOffset) {
        return new UserAppState(widthMeters, expandedHeightMeters, userOffset.x, userOffset.y, userOffset.z,
                minimized, selectedId, java.util.Set.copyOf(expandedIds), scrollOffset);
    }

    public boolean coversPointer(Vector3f origin, Quaternionf orientation) {
        return intersectRay(origin, orientation, pointerHit);
    }

    boolean intersectRay(Vector3f rayOrigin, Quaternionf rayOrientation, Vector2f panelPoint) {
        return intersectRayPlane(rayOrigin, rayOrientation, panelPoint)
                && panelPoint.x >= 0 && panelPoint.x <= widthMeters()
                && panelPoint.y >= 0 && panelPoint.y <= heightMeters();
    }

    boolean intersectRayPlane(Vector3f rayOrigin, Quaternionf rayOrientation, Vector2f panelPoint) {
        if (!intersectViewPlane(rayOrigin, rayOrientation, panelPoint)) return false;
        panelPoint.set(panelPoint.x - (ANCHOR_LEFT_OFFSET_METERS + userOffset.x),
                ANCHOR_TOP_OFFSET_METERS + userOffset.y - panelPoint.y);
        return true;
    }

    /** Intersects the current view plane in headset coordinates (+X right, +Y up). */
    private boolean intersectViewPlane(Vector3f rayOrigin, Quaternionf rayOrientation, Vector2f point) {
        if (!initialized || closed) return false;
        localOrigin.set(rayOrigin).sub(viewPosition).rotate(inverseAnchor);
        localDirection.set(0, 0, -1).rotate(rayOrientation).rotate(inverseAnchor);
        if (Math.abs(localDirection.z) < 0.0001f) return false;
        float planeZ = -ANCHOR_DISTANCE_METERS + userOffset.z;
        float distance = (planeZ - localOrigin.z) / localDirection.z;
        if (distance < 0.0f || distance > RAY_LENGTH_METERS) return false;
        point.set(localOrigin.x + localDirection.x * distance, localOrigin.y + localDirection.y * distance);
        return true;
    }

    void beginMove(float panelX, float panelY) {
        beginGesture(Gesture.MOVE, panelX, panelY);
    }

    void beginResize(float panelX, float panelY, int horizontalSign, int verticalSign) {
        beginGesture(Gesture.RESIZE, panelX, panelY);
        resizeHorizontalSign = horizontalSign;
        resizeVerticalSign = verticalSign;
    }

    private void beginGesture(Gesture type, float panelX, float panelY) {
        gesture = type;
        gestureStartWidth = widthMeters;
        gestureStartHeight = expandedHeightMeters;
        gestureStartOffset.set(userOffset.x, userOffset.y);
        gestureStartHit.set(ANCHOR_LEFT_OFFSET_METERS + userOffset.x + panelX,
                ANCHOR_TOP_OFFSET_METERS + userOffset.y - panelY);
    }

    void updateGestureFromRay(Vector3f rayOrigin, Quaternionf rayOrientation) {
        if (gesture == Gesture.NONE || !intersectViewPlane(rayOrigin, rayOrientation, gestureHit)) return;
        float dx = gestureHit.x - gestureStartHit.x;
        float dy = gestureHit.y - gestureStartHit.y;
        if (gesture == Gesture.MOVE) {
            userOffset.x = gestureStartOffset.x + dx;
            userOffset.y = gestureStartOffset.y + dy;
        } else {
            widthMeters = clamp(gestureStartWidth + resizeHorizontalSign * dx,
                    MIN_WIDTH_METERS, MAX_WIDTH_METERS);
            if (resizeHorizontalSign < 0) userOffset.x = gestureStartOffset.x + gestureStartWidth - widthMeters;
            if (!minimized) {
                expandedHeightMeters = clamp(gestureStartHeight - resizeVerticalSign * dy,
                        MIN_HEIGHT_METERS, MAX_HEIGHT_METERS);
                if (resizeVerticalSign < 0) userOffset.y = gestureStartOffset.y + expandedHeightMeters - gestureStartHeight;
            }
        }
        updateAnchorPosition();
    }

    void endGesture() {
        gesture = Gesture.NONE;
    }

    public Vector3f quadCenterPosition() {
        return new Vector3f(anchorPosition)
                .add(new Vector3f(widthMeters() * 0.5f, -heightMeters() * 0.5f, 0.0f)
                        .rotate(anchorOrientation));
    }

    public Vector3f anchorPosition() {
        return anchorPosition;
    }

    public Quaternionf anchorOrientation() {
        return anchorOrientation;
    }

    public float heightMeters() {
        return minimized ? MINIMIZED_HEIGHT_METERS : expandedHeightMeters;
    }

    public float widthMeters() {
        return widthMeters;
    }

    public boolean minimized() {
        return minimized;
    }

    void toggleMinimized() {
        minimized = !minimized;
    }

    public boolean closed() {
        return closed;
    }

    void closeWindow() {
        closed = true;
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
