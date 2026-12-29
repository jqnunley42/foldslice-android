# FoldSlice (`com.foldslice.app`) — Project Milestone State

Primary hardware targets:
- **Foldable Android host**: Google Pixel 11 Pro Fold / large-screen Android 12+ (`minSdk = 31`, `compileSdk = 36`, `targetSdk = 36`, 64-bit `arm64-v8a` & `x86_64`, 16KB memory page aligned)
- **3D Printer target**: **Bambu Lab H2C** (`O1C`, dual-nozzle + active heated chamber + AMS 2 Pro / AMS HT + Vortek) plus H2D, H2S, X1C, P1S, P1P, A1, and A1 mini

## Milestone Tracker

| Milestone | Scope & Module Ownership | Owner | Status | Verification Evidence |
| :--- | :--- | :--- | :--- | :--- |
| **M0** | Multi-Module Skeleton (`:slicer-core`, `:bambu-3mf`, `:bambu-lan`, `:viewport-3d`, `:app`), Shared Core Domain Contracts (`model/`), Spotless/Detekt/Lint Gates, 16KB ELF64/ZIP Page Alignment Gate & SHA-Pinned CI | `@m0-scaffold` / `@release-gate` | `VERIFIED` | `./gradlew spotlessCheck detekt lintDebug testDebugUnitTest assembleRelease verify16KbPageAlignment --no-daemon --stacktrace` — 100% green (Spotless/ktlint 0 violations, Detekt 0 findings, Lint 0 errors, 12/12 unit tests passing across `:slicer-core` & `:app`, R8 minified release APK assembled, 4/4 ELF64 `.so` entries 16KB-aligned across `arm64-v8a` & `x86_64`, SHA-pinned CI & zero-shortcut audit passed) |
| **M1** | `:slicer-core` — Hardened Pure-Kotlin STL/OBJ/3MF Mesh Parsers (ZIP-bomb/XXE/Path-Traversal/500k triangle guards), 3D Transforms & Lay Flat / Auto-Arrange, Planar Slicer & Miter-Limited Polygon Offsetting, Rectilinear/Grid/Cubic/Gyroid Infill, Normal & Tree Supports, and Bambu-Dialect G-Code Engine with Thermal/Bounds Clamping | `@slicer-author-2` / `@release-gate-2` | `VERIFIED` | Canonical root gate green — Spotless 0 violations, Detekt 0 findings, 23/23 unit tests passing (0 failures, 0 skipped), zero-shortcut scan clean |
| **M2** | `:bambu-3mf` — Spec-Compliant Bambu `.gcode.3mf` OPC Packager (exact uppercase MD5, 1-based `slice_info.config`, 0-based `project_settings.config`, `model_settings.config`), Pure-Kotlin Orthographic PNG Plate Thumbnail Renderer & OrcaSlicer/Bambu Studio JSON Profile Importer/Exporter (`inherits` resolution, cycle/depth guards & round-trip fidelity) | `@bambu3mf-author-2` / `@release-gate-2` | `VERIFIED` | Canonical root gate green — Spotless 0 violations, Detekt 0 findings, 15/15 unit tests passing (0 failures, 0 skipped), zero `java.awt`/`javax.imageio`/`android.graphics`, zero-shortcut scan clean |
| **M3** | `:bambu-lan` — Implicit FTPS (Port 990) Upload (`EPSV`/`PASV` host override & strict filename sanitization), Pure-Kotlin MQTTS 3.1.1 (Port 8883) Telemetry & Control, Strict Constant-Time TOFU X.509 SHA-256 Certificate Pinning & Cloud-Safe Mode Default vs Opt-In LAN+Developer Mode (`project_file` guard) | `@bambulan-author-2` / `@release-gate-2` | `VERIFIED` | Canonical root gate green — Spotless 0 violations, Detekt 0 findings, 7/7 BouncyCastle local TLS mock server tests passing (0 failures, 0 skipped), zero Android/Paho deps, zero-shortcut scan clean |
| **M4** | `:viewport-3d` — OpenGL ES 3.0 Interactive Build Plate (`LIGHT`/`DARK`/`AMOLED_BLACK`), H2C/H2D Dual-Nozzle Overlap Zone, Phong-Lit Meshes + Overhang Angle Heat-Tint, Layer-Clipped VBO Color-Coded Toolpath Renderer & Foldable Touch Orbit/Pan/Zoom/Raycast + Lay Flat Face-Picking Controller | `@viewport-author-2` / `@release-gate-2` | `VERIFIED` | Canonical root gate green — Spotless 0 violations, Detekt 0 findings, Lint 0 errors (2 minor warnings), 18/18 unit tests passing (0 failures, 0 skipped), zero-shortcut scan clean |
| **M5** | `:app` — Google Pixel 11 Pro Fold Adaptive Compose Studio UI (Tabletop/Book/Compact/Expanded), Google Tink AEAD Keystore Printer Credential Vault, WorkManager Background Slicing/Upload & Jetpack Glance Status AppWidget | Wave 3 (`:app`) | `PENDING` | — |
| **M6 (Phase 2 Independent Staff-Engineer Audit)** | Independent Staff-Engineer Security, Correctness, Performance, Foldable UX (Google Pixel 11 Pro Fold), 16KB Alignment & CI/CD End-to-End Audit and Final Sign-Off | Wave 4 Audit | `PENDING` | — |

## Current Checkpoint & Next Step

- **Last Verified Milestone**: `M4` (`M0–M4 VERIFIED` — canonical root gate passed: 69/69 unit tests across `:slicer-core` 23, `:bambu-3mf` 15, `:bambu-lan` 7, `:viewport-3d` 18, `:app` 6; Spotless 0 violations, Detekt 0 findings, Lint 0 errors, R8 release APK assembled, 4/4 ELF64 `.so` entries 16KB-aligned)
- **Next Step**: `M5 Wave 3 (:app)`

## Canonical Verification Gate

```bash
./gradlew spotlessCheck detekt lintDebug testDebugUnitTest assembleRelease verify16KbPageAlignment --no-daemon --stacktrace
```
