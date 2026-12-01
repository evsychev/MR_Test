package org.example.xr;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import org.example.banner.BannerScene;
import org.example.render.QrAtlas;
import org.example.render.QrAtlasReader;
import org.example.render.BannerReadout;
import org.example.ui.AnchoredWindow;
import org.example.render.BannerOcclusion;
import org.joml.Matrix4f;
import org.example.render.VulkanPanelRenderer;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.openxr.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import static org.example.xr.OpenXrSupport.check;
import static org.lwjgl.openxr.XR10.*;

/** Composes QR quads in LOCAL space from a shared texture uploaded only when its contents change. */
final class WorldBannerLayers implements AutoCloseable {
    private final SessionResources resources = new SessionResources();
    private final XrSession session;
    private final XrVulkanDevice graphics;
    private final long format;
    private final BannerScene scene;
    private final int limit;
    private final XrSpace stage;
    private final org.joml.Matrix4d stageFromLocal = new org.joml.Matrix4d();
    private final Vector3f viewer = new Vector3f();
    private final Quaternionf orientation = new Quaternionf();
    private final Quaternionf otherEye = new Quaternionf();
    private final ArrayList<BannerScene.Quad> quads = new ArrayList<>();
    private List<String> payloads = List.of();
    private PanelSwapchain chain;
    private VulkanPanelRenderer renderer;
    private ByteBuffer pixels, unmasked;
    private final SpatialMeshService meshService;
    private final BannerOcclusion[] masks;
    private final Matrix4f bannerFromApp = new Matrix4f(), bannerFromMesh = new Matrix4f();
    private final Vector3f leftEye = new Vector3f(), rightEye = new Vector3f(), eyeInBanner = new Vector3f();

    private final BannerPointer pointer = new BannerPointer();
    private final QrAtlasReader qrReader = new QrAtlasReader();
    private final BannerReadout readout = new BannerReadout();
    private final BannerOcclusion readoutMask = new BannerOcclusion();
    private final Vector3f center = new Vector3f();
    private int uploadedReadout = -1;

    private long pendingSpaceChange = Long.MAX_VALUE;
    private boolean tracking;

    WorldBannerLayers(XrSession session, XrVulkanDevice graphics, long format, BannerScene scene, int limit, XrSpace stage, SpatialMeshService meshService) {
        this.meshService = meshService;
        this.stage = stage;
        this.session = session;
        this.graphics = graphics;
        this.format = format;
        this.scene = scene;
        this.limit = Math.clamp(limit, 0, QrAtlas.ROWS * QrAtlas.COLUMNS);
        masks = new BannerOcclusion[this.limit];
    }

    void spaceChanging(long time) {
        pendingSpaceChange = pendingSpaceChange == Long.MAX_VALUE ? time : Math.max(time, pendingSpaceChange);
        invalidate();
    }

    void invalidate() {
        tracking = false;
        scene.resetTracking();
    }

    boolean observe(XrView.Buffer views, long flags, long displayTime, XrSpace local, MemoryStack stack) {
        if (pendingSpaceChange != Long.MAX_VALUE && displayTime < pendingSpaceChange) return false;
        if (displayTime >= pendingSpaceChange) {
            invalidate();
            pendingSpaceChange = Long.MAX_VALUE;
        }
        long required = XR_VIEW_STATE_ORIENTATION_VALID_BIT | XR_VIEW_STATE_POSITION_VALID_BIT
                | XR_VIEW_STATE_ORIENTATION_TRACKED_BIT | XR_VIEW_STATE_POSITION_TRACKED_BIT;
        if ((flags & required) != required || !views.hasRemaining()) {
            if (tracking) invalidate();
            return false;
        }
        if (stage != null) {
            var location = XrSpaceLocation.calloc(stack).type$Default();
            check(xrLocateSpace(local, stage, displayTime, location), "locate LOCAL relative to STAGE");
            long valid = XR_SPACE_LOCATION_POSITION_VALID_BIT | XR_SPACE_LOCATION_ORIENTATION_VALID_BIT;
            if ((location.locationFlags() & valid) != valid) {
                if (tracking) invalidate();
                return false;
            }
            var p = location.pose().position$();
            var q = location.pose().orientation();
            scene.observeStage(stageFromLocal.translationRotate(p.x(), p.y(), p.z(), q.x(), q.y(), q.z(), q.w()));
        }
        tracking = true;
        viewer.zero();
        for (int i = 0; i < views.remaining(); i++) {
            var pose = views.get(i).pose();
            var p = pose.position$();
            viewer.add(p.x(), p.y(), p.z());
            if (i == 0) leftEye.set(p.x(), p.y(), p.z());
            rightEye.set(p.x(), p.y(), p.z());
            var q = pose.orientation();
            otherEye.set(q.x(), q.y(), q.z(), q.w());
            if (i == 0) orientation.set(otherEye);
            else orientation.slerp(otherEye, 1.0f / (i + 1));
        }
        viewer.div(views.remaining());
        scene.observeViewer(viewer, orientation);
        return true;
    }

    private void addVisible(BannerScene.Quad item, List<SpatialMeshService.MeshSnapshot> meshes) {
        int slot = quads.size();
        if (masks[slot] == null) masks[slot] = new BannerOcclusion();
        var mask = masks[slot];
        projectOcclusion(mask, item.position(), item.orientation(), item.width(), item.width(), meshes);
        if (!mask.full()) quads.add(item);
    }

    private void projectOcclusion(BannerOcclusion mask, Vector3f position, Quaternionf rotation,
                                  float width, float height, List<SpatialMeshService.MeshSnapshot> meshes) {
        mask.clear();
        if (meshes.isEmpty()) return;
        bannerFromApp.translationRotate(position, rotation).invert();
        for (var mesh : meshes) {
            bannerFromApp.mul(mesh.appFromMesh(), bannerFromMesh);
            bannerFromApp.transformPosition(leftEye, eyeInBanner);
            mask.add(mesh.positions(), mesh.indices(), bannerFromMesh, eyeInBanner, width, height);
            if (mask.full()) return;
            if (!leftEye.equals(rightEye)) {
                bannerFromApp.transformPosition(rightEye, eyeInBanner);
                mask.add(mesh.positions(), mesh.indices(), bannerFromMesh, eyeInBanner, width, height);
                if (mask.full()) return;
            }
        }
    }

    private int hoveredBanner(SpatialInputHandler input, AnchoredWindow window) {
        if (input.rightPoseValid() && !window.coversPointer(input.rightPosition(), input.rightOrientation())) {
            int hit = pointer.pick(quads, masks, input.rightPosition(), input.rightOrientation());
            if (hit >= 0) return hit;
        }
        if (input.leftPoseValid() && !window.coversPointer(input.leftPosition(), input.leftOrientation())) {
            return pointer.pick(quads, masks, input.leftPosition(), input.leftOrientation());
        }
        return -1;
    }

    void append(XrSpace space, long displayTime, PointerBuffer layers, MemoryStack stack, BannerScene.Quad preview,
                SpatialInputHandler input, AnchoredWindow window) {
        if (!tracking || !scene.localized() || limit == 0) return;
        var candidates = scene.visible(viewer, Integer.MAX_VALUE);
        if (candidates.isEmpty() && preview == null) return;
        List<SpatialMeshService.MeshSnapshot> meshes = meshService == null ? List.of()
                : meshService.locateMeshes(space, displayTime, stack);
        if (meshService != null && !meshService.occlusionReady()) return;
        quads.clear();
        if (preview != null) addVisible(preview, meshes);
        for (var candidate : candidates) {
            if (quads.size() == limit) break;
            addVisible(candidate, meshes);
        }
        if (quads.isEmpty()) return;
        if (chain == null) initialize(stack);
        boolean contentsChanged = quads.size() != payloads.size();
        boolean maskChanged = false;
        for (int i = 0; i < quads.size(); i++) {
            boolean symbolChanged = i >= payloads.size() || !payloads.get(i).equals(quads.get(i).payload());
            boolean coverageChanged = masks[i].changed();
            if (symbolChanged || coverageChanged) qrReader.invalidate(i);
            contentsChanged |= symbolChanged;
            maskChanged |= coverageChanged;
        }
        if (contentsChanged) {
            payloads = quads.stream().map(BannerScene.Quad::payload).toList();
            QrAtlas.encode(payloads, unmasked);
        }
        boolean atlasChanged = contentsChanged || maskChanged;
        if (atlasChanged) {
            pixels.clear().put(0, unmasked, 0, unmasked.capacity());
            for (int i = 0; i < quads.size(); i++) masks[i].apply(pixels, i);
        }

        int hovered = preview == null ? hoveredBanner(input, window) : -1;
        String decoded = hovered >= 0 ? qrReader.read(pixels, hovered) : null;
        if (decoded != null) {
            var item = quads.get(hovered);
            center.set(0, item.width(), 0).rotate(item.orientation()).add(item.position());
            projectOcclusion(readoutMask, center, item.orientation(), 2 * item.width(), item.width(), meshes);
            if (atlasChanged || hovered != uploadedReadout || readoutMask.changed()) {
                readout.compose(pixels, hovered, decoded, readoutMask);
                uploadedReadout = hovered;
                atlasChanged = true;
            }
        } else if (atlasChanged) {
            uploadedReadout = -1;
        }
        if (atlasChanged) {
            var image = stack.ints(0);
            check(xrAcquireSwapchainImage(chain.handle(), XrSwapchainImageAcquireInfo.calloc(stack).type$Default(),
                    image), "acquire QR atlas");
            check(xrWaitSwapchainImage(chain.handle(), XrSwapchainImageWaitInfo.calloc(stack).type$Default()
                    .timeout(XR_INFINITE_DURATION)), "wait for QR atlas");
            try {
                pixels.rewind();
                renderer.render(image.get(0), pixels);
            } finally {
                check(xrReleaseSwapchainImage(chain.handle(), XrSwapchainImageReleaseInfo.calloc(stack).type$Default()),
                        "release QR atlas");
            }
        }
        // Farthest first; draw the interactive preview last.
        for (int i = quads.size() - 1; i >= 0; i--) {
            var item = quads.get(i);
            var quad = XrCompositionLayerQuad.calloc(stack).type$Default().space(space)
                    .layerFlags(XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT)
                    .eyeVisibility(XR_EYE_VISIBILITY_BOTH);
            quad.size().set(item.width(), item.width());
            var q = item.orientation();
            var p = item.position();
            quad.pose().orientation().set(q.x, q.y, q.z, q.w);
            quad.pose().position$().set(p.x, p.y, p.z);
            quad.subImage().swapchain(chain.handle()).imageArrayIndex(0);
            quad.subImage().imageRect().offset().set(i % QrAtlas.COLUMNS * QrAtlas.TILE, i / QrAtlas.COLUMNS * QrAtlas.TILE);
            quad.subImage().imageRect().extent().set(QrAtlas.TILE, QrAtlas.TILE);
            if (i == hovered && decoded != null) {
                center.set(0, item.width() / 2, 0).rotate(q).add(p);
                quad.pose().position$().set(center.x, center.y, center.z);
                quad.size().set(2 * item.width(), 2 * item.width());
                quad.subImage().imageRect().offset().set(0, BannerReadout.ATLAS_Y);
                quad.subImage().imageRect().extent().set(BannerReadout.SIDE, BannerReadout.SIDE);
            }
            layers.put(quad.address());
        }
    }

    private void initialize(MemoryStack stack) {
        int width = QrAtlas.COLUMNS * QrAtlas.TILE;
        int height = BannerReadout.ATLAS_Y + BannerReadout.SIDE;
        chain = PanelSwapchain.create(session, format, width, height, 1, stack, resources);
        renderer = new VulkanPanelRenderer(graphics.physicalDevice(), graphics.device(), graphics.queue(),
                graphics.commandPool(), chain.images(), 1, width, height, format);
        resources.defer(renderer::close);
        pixels = MemoryUtil.memCalloc(width * height * 4);
        resources.defer(() -> MemoryUtil.memFree(pixels));
        unmasked = MemoryUtil.memCalloc(width * BannerReadout.ATLAS_Y * 4);
        resources.defer(() -> MemoryUtil.memFree(unmasked));
    }

    @Override public void close() {
        resources.close();
    }
}
