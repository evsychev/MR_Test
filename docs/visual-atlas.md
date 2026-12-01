# Local QR banners and the visual atlas

[Русская версия](visual-atlas.ru.md)

Start the app with its usual OpenXR settings and omit `-Dmr.site`. Open **User profile**, enter optional content, choose **Add QR banner**, then aim outside the window and select. The app saves the banner for this profile in the `qr_banners` table in `~/.mr-test/state.db`. Restart with the same profile and play area.

The default mode uses OpenXR STAGE without a camera or atlas. Physical placement persists as long as the runtime restores the same play area origin and orientation. Use distinct `-Dmr.room=<room-id>` values for different rooms on one host. Select a new ID if you redefine the play area. Use the optional atlas below for visual relocalization or when STAGE is unavailable.

In **User profile**, choose **Delete one banner** to select a saved QR from the list. Its ID, coordinates and room help distinguish identical QR contents. **Delete all banners** applies to every room in the current profile. Both actions open a confirmation dialog.

## Optional atlas mode in IntelliJ

Use Java 25 Application run configurations with this module's classpath. Mapping tools run without OpenXR. The XR client uses the existing Vulkan and OpenXR configuration.

1. Capture overlapping frames with `org.example.vision.RealSenseCapture`. Set the VM option `--enable-native-access=ALL-UNNAMED`. Example program arguments for a survey are `/path/to/librealsense2.dylib /data/survey-a 60 400`. These record 60 frames about 400 ms apart, plus capture and processing time. Use a compatible D4xx stereo camera, passive IR texture (disable the emitter), a system/global frame clock and rectified, co-registered left IR and depth at 640 × 480. The loader accepts an absolute native library path on the host.
2. Build the atlas with `org.example.mapping.MapTool`. Example program arguments are shown below. Map one physically contiguous walk at a time. Move slowly enough that distinct features stay visible in adjacent captures. Scan the overlap again from a similar direction when starting the next area.
3. Distribute the completed atlas directory, including `atlas.json` and `tiles/`, to each client. Use a new directory for each release and restart the client to load it. Keep the same site ID, tile IDs and origin when extending a deployed map. Use a distinct site ID for a new coordinate system.
4. On each XR client host, rigidly mount the calibrated RGB-D camera on the headset. Start `RealSenseCapture` with `/path/to/librealsense2.dylib /data/live-frames 0 250`. Use a separate live directory from survey data. Live mode retains the latest 16 packets from this run.
5. Launch `org.example.Main` with the normal XR options plus `-Dmr.site=/data/plant-atlas -Dmr.frames=/data/live-frames -Dmr.cameraMount=/data/head-from-camera.json`. Look at a mapped view and pause briefly so two exposures can agree on the pose. Open **User profile**, optionally enter a link or text, then choose **Add QR banner**. Aim outside the panel and select to publish the preview 1.5 m along the ray. Empty input generates a unique UUID QR.
6. Restart with the same profile and look at the mapped area. Saved banners appear after relocalization.

The hardware adapter supplied here is for a desktop OpenXR process and an attached RGB-D camera. The existing Meta passthrough compositor layer does not provide this process with camera pixels. The standalone Quest cameras would require an Android capture adapter providing calibrated images and registered metric depth. Simulator room imagery alone cannot establish a physical site pose.

## Survey and merge separate walks

Each line below is an independent set of **program arguments** for MapTool.

```text
survey /data/plant-atlas plant north- /data/survey-a
survey /data/west-survey west-pass west- /data/survey-b
merge /data/plant-atlas north-EXPOSURE_A /data/west-survey west-EXPOSURE_B imported-
loop /data/plant-atlas north-EXPOSURE_C imported-west-EXPOSURE_D
```

Replace exposure placeholders with packet directory names. For the merge choose two tiles that show the same physical area. The importer estimates a rigid transform using matched 3-D landmarks. It transforms the entire incoming graph into the destination coordinate system, prefixes imported tile IDs and commits the combined manifest atomically. Previously published tile poses remain stable. Merge independently surveyed sections before publishing banners against their final IDs. Local banner records are independent of survey imports.

For individual keyframes use these commands:

```text
init /data/plant-atlas plant entrance /data/captures/FRAME_A
extend /data/plant-atlas entrance corridor /data/captures/FRAME_B
loop /data/plant-atlas entrance corridor
```

An unverified overlap stops import at the last accepted tile. Resume an unchanged sequence using the same prefix, or capture the missing overlap and merge independent sections. For hectare-scale sites, include crossing routes and verify an additional overlap away from each merge point. The loop check rejects discrepancies above 20 cm or 3 degrees. These thresholds are consistency checks, not field accuracy guarantees. This version detects conflicting loops and requires resurvey or a corrected join; it does not globally optimize a long drifting trajectory.

## Camera input and calibration

The mount file is a JSON object with numeric keys `x, y, z, qx, qy, qz, qw`. It expresses **camera to mid-eye/head** translation in meters and a unit quaternion in OpenXR axes (+X right, +Y up, −Z forward). Measure or independently calibrate this transform for each rigid mount. An identity quaternion is appropriate only for parallel axes. Moving the camera independently of the headset invalidates this calibration.

Another camera integration can atomically rename a completed packet directory into the live input directory. Use zero-padded chronological names or epoch milliseconds followed by a unique suffix. The directory contains:

- `color.png` — rectified grayscale or RGB.
- `depth.png` — a single-channel unsigned 16-bit PNG with matching dimensions and depth along the optical axis in millimeters. Zero means missing depth.
- `frame.json` — numeric `fx, fy, cx, cy` pinhole intrinsics in pixels and `capturedAtMillis`, the exposure time in Unix milliseconds on the XR host's clock.

The localizer indexes visual descriptors across the site and geometrically verifies a shortlist plus neighboring tiles. Only a bounded cache of full landmark clouds is held in memory. Near-equal matches in conflicting physical locations are rejected. Two consistent exposures with stationary head pose are required for registration. The XR runtime carries motion between fixes for up to ten seconds. After that, pause at another mapped viewpoint to reacquire. Banner geometry is rendered in OpenXR LOCAL space. The renderer limits the number of simultaneously submitted banners to the runtime layer budget and the six available QR texture cells.

## Verification

Run `mvn test`. Tests restore banner poses after reopening SQLite with a different OpenXR tracking origin and cover profile isolation, atlas merging and QR decoding.

For a field pilot, record position and orientation errors against surveyed checkpoints at both ends of each join, on return loops and in visually repetitive areas. Repeat with independently started headsets and different approach directions. Measure reacquisition time, pose error and false registrations before using the map operationally.
