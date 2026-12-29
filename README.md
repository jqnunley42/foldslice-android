# FoldSlice

**FoldSlice** is an on-device Android 3D slicer and Bambu Lab LAN studio built in Kotlin, Jetpack Compose Material 3, and OpenGL ES 3.0 — designed specifically for foldables like the **Google Pixel 11 Pro Fold**.

---

## Features

- **Adaptive Pixel 11 Pro Fold Studio**
  - **Cover Screen (`Compact`)**: Top ~55% interactive 3D OpenGL ES 3.0 viewport with HUD badges, quick transform strip, and horizontal layer scrubber; bottom ~45% expandable Material 3 `BottomSheetScaffold` with `Simple | Advanced` settings and persistent sticky CTA bar.
  - **Unfolded 2-Pane Studio (`Medium` / `Expanded`)**: Left ~62% full-height 3D viewport with floating **Touch Transform Dock**, right-edge tactile **Vertical Layer Scrubber**, color-coded toolpath legend, and print summary HUD; right ~38% settings panel (`max 460 dp`) with `Simple | Advanced` switch and sticky action bar.
  - **Dynamic Color & AMOLED Pure Black (`#000000`)**: Follows Material You dynamic colors with `System`, `Light`, `Dark`, and true `#000000` `AMOLED Black` mode synced to the 3D viewport.
  - **Large Touch Targets**: All interactive controls meet `≥ 48 dp` minimum touch targets with full `safeDrawingPadding()` and edge-to-edge support.
- **On-Device Mesh Import & Pure-Kotlin Slicing (`:slicer-core`)**
  - Imports `.stl` (binary & ASCII), `.obj`, and `.3mf` via Android SAF with size, coordinate, triangle-count, and ZIP-bomb safety limits.
  - Built-in demo test meshes: **20mm Calibration Cube**, **Overhang Test Arch (30°–65°)**, and **Hollow Cylinder (30×20×30 mm)**.
  - Touch transforms: `Move` nudge (`1 mm` / `10 mm`), `Rotate 90°` (X/Y/Z), `Scale %` slider & presets, `Auto Lay Flat`, interactive **Tap-Face Lay Flat**, `Center on Plate`, `Auto-Arrange`, `Duplicate`, `Delete`, and per-object AMS slot / dual-nozzle hotend mapping.
  - Cancellable slicing on `Dispatchers.Default` with live progress, overhang heat-tint preview, layer-clipped toolpaths, and move-type legend (`Outer Wall`, `Inner Wall`, `Top/Bottom`, `Sparse Infill`, `Support`, toggleable `Travel`).
  - Shared `SlicerConfig` powering both **Simple Mode** (7 touch cards) and **Advanced Mode** (OrcaSlicer / Bambu Studio mental model with search, `Modified Only` filter, per-setting `Reset to Preset`, 7 collapsible accordions, and live `CustomGcodeValidator` checks).
- **Spec-Compliant `.gcode.3mf` Export & Profiles (`:bambu-3mf`)**
  - Exports complete 9-entry OPC `.gcode.3mf` archives with uppercase MD5 digest, XML-sanitized metadata, and pure-Kotlin rendered `Metadata/plate_1.png` thumbnail, plus raw `.gcode` and Android `FileProvider` Share Sheet.
  - Imports & exports **OrcaSlicer / Bambu Studio JSON** profiles with multi-level `"inherits"` resolution, cycle detection, thermal clamping, and a detailed import report (`resolvedInheritanceChain`, `appliedKeys`, `unsupportedKeys`, `warnings`).
- **Security-First Bambu Lab LAN & Cloud-Safe Default (`:bambu-lan`)**
  - Strict **TOFU (Trust-On-First-Use) SHA-256 TLS certificate pinning** with explicit approval dialog and MITM mismatch alert.
  - Credentials encrypted with **Google Tink `AES256_GCM`** backed by Android Keystore (`TinkCredentialVault`), with automatic Keystore-invalidation recovery notice.
  - TCP/TLS sockets bind directly to active Wi-Fi via `WifiNetworkSocketBinder` so local LAN printers remain reachable even when cellular data is default or the printer Wi-Fi has no internet route.
- **Glance Home Screen Widget**
  - Responsive Material 3 Jetpack Glance widget displaying recent sliced plates and on-demand read-only printer telemetry via `WorkManager` (no background foreground-service polling).

---

## Supported Bambu Lab Printers

Built-in presets clamp nozzle, bed, and chamber temperatures strictly to hardware limits:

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

Supported nozzle diameters: `0.2`, `0.4`, `0.6`, and `0.8 mm` (layer heights and line widths scale automatically).

Built-in filaments: **PLA Basic**, **PETG HF**, **PETG-CF**, **ASA**, **ABS**, **PA6-CF**, **PC**, and **TPU for AMS**, assignable across **AMS 2 Pro** (4-slot) and **AMS HT** (1-slot) units.

---

## Printer Transfer Modes

1. **Offline `.gcode.3mf` Export (No Network Required)**
   - Save `.gcode.3mf` or raw `.gcode` via Android SAF or share directly through the Android Share Sheet to a microSD card, Bambu Studio, or another device.
2. **Cloud-Safe Mode — *Default* (`CLOUD_SAFE`)**
   - Uploads `.gcode.3mf` over Implicit FTPS (port `990`) and reads status over MQTTS (port `8883`) `device/{serial}/report`.
   - **Never** sends MQTT `project_file` auto-start commands, keeping your printer connected to **Bambu Handy** cloud features simultaneously.
   - After upload completes, FoldSlice displays an **Open Bambu Handy** button (`bbl.intl.bambulab.com`) and prompts you to start the file from the printer touchscreen's USB/SD menu.
3. **LAN Only + Developer Mode (`LAN_DEVELOPER`)**
   - Optional opt-in toggle inside the Printer LAN dialog.
   - Uploads `.gcode.3mf` via Implicit FTPS and publishes MQTT `project_file` to `device/{serial}/request` to automatically begin printing. Requires **LAN Only Mode + Developer Mode** enabled on the printer.

---

## OrcaSlicer / Bambu Studio JSON Profiles

- Open **Advanced → Profiles & Custom G-code** to **Import JSON** or **Export JSON**.
- Imported profiles resolve `"inherits"` parent chains against both your saved custom profile library and built-in Bambu/Orca base profiles (with cycle detection and depth capping).
- Unsupported keys are safely ignored and explicitly listed alongside `resolvedInheritanceChain`, `appliedKeys`, and any `warnings` (such as thermal clamping to the active printer).
- Exported JSON profiles round-trip cleanly back through `OrcaProfileManager`.

---

## Local Build & Verification

Requires **JDK 21** and the **Android SDK** (`compileSdk 36`, `minSdk 31`, `targetSdk 36`).

```bash
# Run formatting checks, Detekt static analysis, Android Lint, and all unit tests
./gradlew spotlessCheck detekt lintDebug testDebugUnitTest

# Build release APK and run the 16KB ELF64 page-alignment & 64-bit ABI gate
./gradlew assembleRelease verify16KbPageAlignment
```

`verify16KbPageAlignment` enforces that release APKs contain only 64-bit ABIs (`arm64-v8a`, `x86_64`), store native `.so` libraries uncompressed and 16 KB ZIP-aligned, and have `PT_LOAD` `p_align >= 0x4000` (required for Android 15/16+ 16 KB page-size devices).

To auto-format Kotlin files with ktlint via Spotless:

```bash
./gradlew spotlessApply
```

---

## Persistent GitHub Actions Release Signing

The workflow in `.github/workflows/build-apk.yml` verifies every push/PR with an ephemeral PKCS12 keystore, scrubs it immediately after building, and optionally re-signs `dist/FoldSlice-1.0.0.apk` on pushes to `main` when persistent signing secrets are configured.

To publish upgrades signed with a single stable release key:

1. **Generate a persistent release keystore locally** (keep this file backed up safely and never commit it):
   ```bash
   keytool -genkeypair \
     -keystore foldslice-release.jks \
     -storetype PKCS12 \
     -alias foldslice-release \
     -keyalg RSA \
     -keysize 4096 \
     -validity 10000
   ```
2. **Base64-encode the keystore**:
   ```bash
   base64 -w 0 foldslice-release.jks > foldslice-release.jks.b64
   # (On macOS: base64 -i foldslice-release.jks | tr -d '\n' > foldslice-release.jks.b64)
   ```
3. **Add repository secrets** in GitHub → **Settings → Secrets and variables → Actions**:
   - `SIGNING_KEYSTORE_BASE64`: Contents of `foldslice-release.jks.b64`
   - `SIGNING_KEYSTORE_PASSWORD`: Keystore password
   - `SIGNING_KEY_ALIAS`: Key alias (e.g. `foldslice-release`)
   - `SIGNING_KEY_PASSWORD`: Key password
4. Delete the temporary `.b64` file after adding the secret. Future pushes to `main` will automatically re-sign the APK using `apksigner` (V2 + V3 signing), update `SHA256SUMS.txt`, and publish the commit-tagged and rolling `latest` GitHub Releases.
