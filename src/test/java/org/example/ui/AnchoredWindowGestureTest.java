package org.example.ui;

import java.util.Set;
import org.example.state.UserAppState;
import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.openxr.XrView;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;

class AnchoredWindowGestureTest {
    private static final float EPSILON = 0.00001f;
    private final AnchoredWindow window = new AnchoredWindow();

    private void updateView(XrView.Buffer views, Vector3f head, Quaternionf rotation) {
        for (int i = 0; i < 2; i++) {
            var eye = new Vector3f(i == 0 ? -.032f : .032f, 0, 0).rotate(rotation).add(head);
            var pose = views.get(i).pose();
            pose.position$().set(eye.x, eye.y, eye.z);
            pose.orientation().set(rotation.x, rotation.y, rotation.z, rotation.w);
        }
        window.updateFromViews(views);
    }

    @Test void walkingAndTurningWhileDraggingPreserveTheGrabbedPointAndReleasePosition() {
        try (var stack = MemoryStack.stackPush()) {
            var views = XrView.calloc(2, stack);
            for (boolean minimized : new boolean[]{false, true}) {
                window.restore(new UserAppState(.9f, 1.3f, .15f, -.06f, .22f,
                        minimized, "", Set.of(), 0));
                var identity = new Quaternionf();
                updateView(views, new Vector3f(), identity);
                var grip = new Vector2f(.3f, .04f);
                var localAim = new Quaternionf().rotateY(.18f);
                var origin = new Vector3f(window.anchorPosition()).add(grip.x, -grip.y, 0)
                        .add(new Vector3f(0, 0, 1).rotate(localAim));
                window.beginMove(grip.x, grip.y);

                var head = new Vector3f(1.2f, .3f, -.8f);
                var rotation = new Quaternionf().rotateY(.7f).rotateX(.24f);
                updateView(views, head, rotation);
                var aim = new Quaternionf(rotation).mul(localAim);
                var ray = new Vector3f(origin).rotate(rotation).add(head);
                window.updateGestureFromRay(ray, aim);
                var state = window.snapshot("", Set.of(), 0);
                assertEquals(.15f, state.offsetX(), EPSILON);
                assertEquals(-.06f, state.offsetY(), EPSILON);

                ray.set(origin).add(.21f, -.13f, 0).rotate(rotation).add(head);
                window.updateGestureFromRay(ray, aim);
                window.updateGestureFromRay(ray, aim);
                var hit = new Vector2f();
                assertTrue(window.intersectRay(ray, aim, hit));
                assertEquals(grip.x, hit.x, EPSILON);
                assertEquals(grip.y, hit.y, EPSILON);
                window.endGesture();
                updateView(views, new Vector3f(), identity);
                state = window.snapshot("", Set.of(), 0);
                assertEquals(.36f, state.offsetX(), EPSILON);
                assertEquals(-.19f, state.offsetY(), EPSILON);
                assertEquals(.22f, state.offsetZ(), EPSILON);
            }
        }
    }

    @Test void resizingWhileWalkingKeepsTheOppositeCornerFixedInView() {
        try (var stack = MemoryStack.stackPush()) {
            var views = XrView.calloc(2, stack);
            updateView(views, new Vector3f(), new Quaternionf());
            float width = window.widthMeters(), height = window.heightMeters();
            var origin = new Vector3f(window.anchorPosition()).add(.01f, -.01f, 1);
            window.beginResize(.01f, .01f, -1, -1);
            var head = new Vector3f(-1, .2f, 1);
            var rotation = new Quaternionf().rotateY(-.6f);
            updateView(views, head, rotation);
            window.updateGestureFromRay(new Vector3f(origin).rotate(rotation).add(head), rotation);
            assertEquals(width, window.widthMeters(), EPSILON);
            assertEquals(height, window.heightMeters(), EPSILON);
            window.updateGestureFromRay(origin.add(-.15f, .1f, 0).rotate(rotation).add(head), rotation);
            var state = window.snapshot("", Set.of(), 0);
            assertEquals(width + .15f, state.widthMeters(), EPSILON);
            assertEquals(height + .1f, state.heightMeters(), EPSILON);
            assertEquals(width, state.offsetX() + state.widthMeters(), EPSILON);
            assertEquals(-height, state.offsetY() - state.heightMeters(), EPSILON);
        }
    }
}
