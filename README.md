# FoldSlice

**FoldSlice** is an on-device Android 3D slicer, parametric CAD script studio, and Bambu Lab LAN studio built in Kotlin, Jetpack Compose Material 3, and OpenGL ES 3.0 — designed for foldables like the **Google Pixel 11 Pro Fold**.

---

## Features

- **Adaptive Pixel 11 Pro Fold Studio**
  - **Cover Screen (`Compact`)**: Top ~55% interactive 3D OpenGL ES 3.0 viewport with a compact non-truncating printer badge, `MoreVert` overflow menu (Overhang Heat-Tint, Reset Camera, CAD Script Studio, Calibration Generator, Project Save/Open `.3mf`, Theme/AMOLED selector), **Plate Switcher**, **HMS Alert Banner**, compact transform bar, and horizontal layer scrubber. The **`StickyActionBar`** (`Slice Plate` / `Preview Layers` / `Export` / `Send`) is hoisted outside the `BottomSheetScaffold` so the primary action is always one tap away regardless of sheet state.
  - **Unfolded 2-Pane Studio (`Medium` / `Expanded`)**: Left ~62% full-height 3D viewport with floating **Touch Transform Dock** (edge-fade scroll cues, tappable `0.1 mm` position/dimension, `0.1°` rotation, and `0.1%` scale decimal editors, drag-on-plate move, non-uniform XYZ scale, `±90°` X/Y/Z rotation, Undo/Redo), right-edge tactile **Vertical Layer Scrubber** (suppresses discrete tick rendering above 40 layers for smooth scrubbing on tall prints), `Feature` / `Speed` / `Flow` toolpath color modes, and print summary HUD; right ~38% settings panel (`max 460 dp`) with `Simple | Advanced` switch and sticky action bar.
  - **Dynamic Color & AMOLED Pure Black (`#000000`)**: Follows Material You dynamic colors with `System`, `Light`, `Dark`, and true `#000000` `AMOLED Black` mode synced to the 3D viewport. Swatch dots carry explicit outline borders so dark filaments (`PETG-CF`, `PA6-CF`) stay clearly visible on dark/AMOLED surfaces.
  - **Accessible Touch Targets**: All interactive controls meet `≥ 48 dp` minimum touch targets with full `safeDrawingPadding()` and edge-to-edge support.

- **Streaming Zero-OOM Slicing & Slicing Quality (`:slicer-core`, `:viewport-3d`)**
  - **Streaming Architecture**: Streams G-code straight to managed app-private cache files and stores preview geometry in compact primitive **`ToolpathBuffer`** arrays (zero boxed segment/layer heap blowups), sweeping stale `.gcode` and temp `.3mf` files automatically.
  - **Integer-Scaled Offsetting & Per-Island Gyroid**: Robust polygon offsetting and true per-island Gyroid infill clipped cleanly inside each shell contour.
  - **Bambu H2C / H2D Dual-Nozzle Fidelity**: Strict clamping to `printableWidthMm` (`325 mm` Left / `305 mm` Right on H2C, never rendering out of bounds), per-object `effectiveBoundsForHotendIndex` checks, and independent per-hotend nozzle temperature state tracking (`M104`/`M109` emitted on every newly activated cold hotend even when both nozzles share the same target temperature).
  - **Pro Print Controls**: **Scarf Joint Seam** (`scarfSeamLengthMm`), **Arachne Thin Walls**, **Gap Fill**, **Hardened Nozzle** check (`HARDENED_NOZZLE_REQUIRED` pre-slice warning for abrasive filaments), **Overhang Slowdown**, **Bridge Flow / Speed / Fan** controls, and per-AMS-slot **Pressure Advance (`K`)** overrides.
  - **On-Device Calibration Generators**: Watertight parametric **Pressure Advance Chevron Tower**, **Volumetric Flow Tower**, and **Temperature Tower** (`startTempC` / `endTempC`) generated directly onto a new plate with clamped per-layer overrides.
  - **Mesh Import & Touch Editing**: Imports `.stl`, `.obj`, and `.3mf` with ZIP-bomb/XXE/path-traversal/triangle-count guards; includes 3 built-in demo meshes, drag-on-plate move, decimal X/Y/Z positioning, exact `mm` dimension & `%` uniform/non-uniform XYZ scaling, `0.1°` decimal & `±90°` rotation, auto & tap-face **Lay Flat**, **Auto-Arrange**, and 50-step **Undo / Redo**.

- **Gemini Script-to-STL Studio (`:cad-script`)**
  - Share Markdown or code blocks directly into FoldSlice (`ACTION_SEND` **"Build in FoldSlice"**) or open `.scad`, `.py`, and `.fcmacro` / `.FCMacro` files (`ACTION_VIEW`).
  - **Offline OpenSCAD (`openscad-wasm`)**: Sandboxed local WebView compilation with `OpenScadSecurityValidator`, auto-parsed **OpenSCAD Customizer** controls (sliders, switches, option chips), inline `CadDiagnostic` line/column errors, and 1-tap **"Copy Error for Gemini"** repair prompts. `assets/openscad/openscad.js` is intentionally stored deflated in the APK (~4.5 MB compressed vs ~13.9 MB raw) and streamed via `AssetManager.open()` to save ~9.4 MB in download size.
  - **Optional Remote FreeCAD Python Companion**: Explicit per-run security approval modal with an inline scrollable monospace script source preview before sending scripts over **HTTPS-only** (`TLSv1.2+`, Bearer token encrypted in `TinkCredentialVault`) to your self-hosted Docker sandbox.

- **Multi-Plate `.3mf` Project Save/Reopen & Profiles (`:bambu-3mf`)**
  - Streams `.gcode.3mf` exports straight from disk (`packageGcode3mfToFile`) with verified uppercase MD5 digests and pure-Kotlin thumbnails rendered directly from `ToolpathBuffer`.
  - **Multi-Plate Project `.3mf`**: Save and reopen full multi-plate projects (`packageProjectToFile` / `Bambu3mfProjectReader`) with XXE/DTD-disabled SAX parsing, 150 MB uncompressed & 50:1 ratio limits, lossless `foldslice_config_json` restore, and OrcaSlicer fallback.
  - **OrcaSlicer / Bambu Studio JSON Profiles**: Import/export round-trip support including scarf seam, Arachne wall generator, gap fill, bridge flow/speed, overhang slowdown, nozzle type, and per-slot pressure advance.

- **Bambu Lab LAN Discovery, HMS Alerts & Controls (`:bambu-lan`)**
  - **SSDP "Discover on Wi-Fi"** (`BambuSsdpDiscoverer`) to populate host IP, serial, and name in one tap.
  - **1-Tap AMS Sync**: Maps live printer `amsTrays` material and color directly into FoldSlice AMS slots, surfacing unmatched filament notices.
  - **Plain-English HMS Alert Decoding**: Surfaces decoded Health Management System alerts (`INFO` / `WARNING` / `SERIOUS` / `FATAL`) with action hints inside the Studio HUD, Printer dialog, and Expanded **Glance Home Screen Widget**.
  - **Security-First Modes**: Strict constant-time **TOFU SHA-256 TLS pinning**, **Google Tink `AES256_GCM`** vault (`SavedPrinterProfile` & `SavedCompanionConfig`), direct Wi-Fi socket binding (`WifiNetworkSocketBinder`), and **`LAN_DEVELOPER`-gated** remote controls (`Pause`, `Resume`, `Stop`, `Chamber Light`) blocked safely in `CLOUD_SAFE` mode.

---

## Supported Bambu Lab Printers

| Printer | Model ID | Build Volume (X × Y × Z mm) | Dual Nozzle / Overlap | Hotend / Bed / Chamber Max | Notes |
| --- | --- | --- | --- | --- | --- |
| **Bambu Lab H2C** *(default)* | `O1C` | `325 × 320 × 325` (Right: `305 mm`) | Yes (`300 mm` overlap, `X +25 mm`) | `350 °C` / `120 °C` / `65 °C` active | Vortek nozzle changer, AMS 2 Pro & AMS HT |
| **Bambu Lab H2D** | `O1D` | `325 × 320 × 325` | Yes (`300 mm` overlap, `X +25 mm`) | `350 °C` / `120 °C` / `65 °C` active | Dual-nozzle high-temp |
| **Bambu Lab H2S** | `O1S` | `340 × 320 × 340` | Single | `350 °C` / `120 °C` / `65 °C` active | Large active-chamber single nozzle |
| **Bambu Lab X1 Carbon** | `BL-P001` | `256 × 256 × 256` | Single | `300 °C` / `110 °C` / Passive (`0 °C`) | Chamber heater disabled |
| **Bambu Lab P1S** | `C12` | `256 × 256 × 256` | Single | `300 °C` / `100 °C` / Passive (`0 °C`) | Enclosed passive chamber |
| **Bambu Lab P1P** | `C11` | `256 × 256 × 256` | Single | `300 °C` / `100 °C` / Passive (`0 °C`) | Open frame |
| **Bambu Lab A1** | `N2S` | `256 × 256 × 256` | Single | `300 °C` / `100 °C` / Passive (`0 °C`) | Bed-slinger |
| **Bambu Lab A1 mini** | `N1` | `180 × 180 × 180` | Single | `300 °C` / `80 °C` / Passive (`0 °C`) | Compact bed-slinger |

Supported nozzle diameters: `0.2`, `0.4`, `0.6`, and `0.8 mm` (with `Hardened Steel` / `Stainless` nozzle toggle).

Built-in filaments: **PLA Basic**, **PETG HF**, **PETG-CF**, **ASA**, **ABS**, **PA6-CF**, **PC**, and **TPU for AMS**.

---

## Optional FreeCAD Python Companion Server (Hardened Docker)

OpenSCAD compiles completely offline on-device via `openscad-wasm`. If you want to execute **FreeCAD Python** scripts remotely from FoldSlice, run your self-hosted companion container behind HTTPS (e.g., Tailscale HTTPS or a reverse proxy with valid TLS) and launch each worker sandbox with strict isolation:

```bash
docker run --rm \
  --network=none \
  --read-only \
  --tmpfs /tmp:rw,noexec,nosuid,size=256m \
  --cpus="2.0" \
  --memory="2g" \
  --pids-limit=128 \
  --cap-drop=ALL \
  --security-opt=no-new-privileges:true \
  --user 65534:65534 \
  -v "${PWD}/work:/work:rw" \
  your-registry/foldslice-freecad-worker:latest \
  freecadcmd /work/script.py
```

The companion API endpoint contract used by `CompanionCadClient` is `POST /compile` with `Authorization: Bearer <token>` and JSON body `{"language":"freecad_python","source":"..."}` returning `{"stlBase64":"...","warnings":[],"diagnostics":[]}`. Cleartext `http://` URLs are rejected on Android.

---

## Printer Transfer Modes

1. **Offline `.gcode.3mf` / Project `.3mf` Export (No Network Required)**
   - Save or share `.gcode.3mf`, raw `.gcode`, or multi-plate project `.3mf` via Android SAF or `FileProvider`.
2. **Cloud-Safe Mode — *Default* (`CLOUD_SAFE`)**
   - Uploads `.gcode.3mf` via Implicit FTPS (`990`) and reads status/HMS/AMS telemetry over MQTTS (`8883`).
   - Blocks `project_file` auto-start, `Pause`/`Resume`/`Stop`, and `Chamber Light` MQTT commands so Bambu Handy cloud stays connected.
3. **LAN Only + Developer Mode (`LAN_DEVELOPER`)**
   - Opt-in mode inside the Printer LAN dialog. Enables FTPS upload + MQTT `project_file` auto-start plus remote `Pause`, `Resume`, `Stop`, and `Chamber Light` controls.

---

## Local Build & Verification

Requires **JDK 21** and the **Android SDK** (`compileSdk 36`, `minSdk 31`, `targetSdk 36`). Android Lint runs with `warningsAsErrors = true` across `:app`, `:viewport-3d`, and `:cad-script`.

```bash
# Auto-format Kotlin files with ktlint via Spotless
./gradlew spotlessApply

# Run Spotless, Detekt, Debug & Release Lint (warningsAsErrors = true), and all unit tests
./gradlew spotlessCheck detekt lintDebug :app:lintRelease :viewport-3d:lintRelease :cad-script:lintRelease testDebugUnitTest

# Assemble release APK and verify 16KB ELF64/ZIP page alignment & 64-bit-only ABIs
./gradlew assembleRelease verify16KbPageAlignment
```

---

## Persistent GitHub Actions Release Signing & `v*` Tag Releases

`.github/workflows/build-apk.yml` verifies every push/PR with an ephemeral PKCS12 keystore (scrubbed after build), runs all Lint/Spotless/Detekt/test/16KB gates, and publishes releases signed with the persistent RSA-4096 `CN=FoldSlice Release, O=FoldSlice, C=US` key on pushes to `main` and `v*` tags:

- **Fail-Closed `v*` Tag Releases**: Tagged releases (`refs/tags/v*`) **fail closed** if any of the four `SIGNING_*` secrets are missing or incomplete. Partial secret configurations also fail on `main` so upgrades are never silently signed with the wrong key.
- **APK Signature Scheme v3 on `minSdk = 31`**: Because FoldSlice targets `minSdk = 31` (Android 12+, well above API 28 where APK Signature Scheme v3 was introduced), `apksigner` outputs an APK Signature Scheme **v3** block (`v1=false, v2=false, v3=true`), verified cleanly by `apksigner verify --verbose` on all supported devices including Pixel 11 Pro Fold.
- **Persistent Secret Setup**:
  1. Generate a persistent release keystore locally (back it up securely; never commit it):
     ```bash
     keytool -genkeypair \
       -keystore foldslice-release.jks \
       -storetype PKCS12 \
       -alias foldslice-release \
       -keyalg RSA \
       -keysize 4096 \
       -validity 10000
     ```
  2. Base64-encode the keystore:
     ```bash
     base64 -w 0 foldslice-release.jks > foldslice-release.jks.b64
     # (macOS: base64 -i foldslice-release.jks | tr -d '\n' > foldslice-release.jks.b64)
     ```
  3. Add all four repository secrets in GitHub → **Settings → Secrets and variables → Actions** (already configured in production for `CN=FoldSlice Release`):
     - `SIGNING_KEYSTORE_BASE64`
     - `SIGNING_KEYSTORE_PASSWORD`
     - `SIGNING_KEY_ALIAS`
     - `SIGNING_KEY_PASSWORD`
  4. Delete the temporary `.b64` file. Releases are re-signed with `apksigner` (APK Signature Scheme v3, `v1=false`), checked with `zipalign -c -P 16 4`, checksummed into `SHA256SUMS.txt`, and published to commit-tagged, version-tagged (`v*`), and rolling `latest` (via idempotent `gh release upload --clobber`) GitHub Releases.
