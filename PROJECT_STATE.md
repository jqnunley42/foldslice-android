# FoldSlice (`com.foldslice.app`) — Project Milestone State

Primary hardware targets:
- **Foldable Android host**: Samsung Galaxy Z Fold / large-screen Android 12+ (`minSdk = 31`, `compileSdk = 36`, `targetSdk = 36`, 64-bit `arm64-v8a` & `x86_64`, 16KB memory page aligned)
- **3D Printer target**: **Bambu Lab H2C** (`O1C`, dual-nozzle + active heated chamber + AMS 2 Pro / AMS HT + Vortek) plus H2D, H2S, X1C, P1S, P1P, A1, and A1 mini

## Milestone Tracker

| Milestone | Scope & Module Ownership | Owner | Status | Verification Evidence |
| :--- | :--- | :--- | :--- | :--- |
| **M0** | Multi-Module Skeleton (`:slicer-core`, `:bambu-3mf`, `:bambu-lan`, `:viewport-3d`, `:app`), Shared Core Domain Contracts (`model/`), Spotless/Detekt/Lint Gates, 16KB ELF64/ZIP Page Alignment Gate & SHA-Pinned CI | `@m0-scaffold` / `@release-gate` | `VERIFIED` | `./gradlew spotlessCheck detekt lintDebug testDebugUnitTest assembleRelease verify16KbPageAlignment --no-daemon --stacktrace` — 100% green (Spotless/ktlint 0 violations, Detekt 0 findings, Lint 0 errors, 12/12 unit tests passing across `:slicer-core` & `:app`, R8 minified release APK assembled, 4/4 ELF64 `.so` entries 16KB-aligned across `arm64-v8a` & `x86_64`, SHA-pinned CI & zero-shortcut audit passed) |
| **M1** | `:slicer-core` — Pure-Kotlin 3D Mesh Slicing, Contour Offsetting, Infill/Support/Adhesion/Prime-Tower Toolpaths & Bambu Flavor G-code Engine | Wave 2 (`:slicer-core`) | `PENDING` | — |
| **M2** | `:bambu-3mf` — Hardened Binary/ASCII STL, OBJ & 3MF Readers (ZIP-bomb/XXE/Path-Traversal protected) + Bambu `.gcode.3mf` Package Writer | Wave 2 (`:bambu-3mf`) | `PENDING` | — |
| **M3** | `:bambu-lan` — Bambu Lab LAN SSDP Discovery, Implicit FTPS (Port 990, TLS Session Reuse) `.gcode.3mf` Upload & MQTTS (Port 8883, TOFU Fingerprint Pinning) Print Control/Telemetry | Wave 2 (`:bambu-lan`) | `PENDING` | — |
| **M4** | `:viewport-3d` — Interactive Orbit/Pan/Zoom 3D Build Plate Renderer, Dual-Nozzle Bounds Visualization & Color-Coded G-code Layer Toolpath Previewer | Wave 2 (`:viewport-3d`) | `PENDING` | — |
| **M5** | `:app` — Foldable-Adaptive Compose Studio UI (Tabletop/Book/Compact/Expanded), Tink AEAD Printer Credential Vault, WorkManager Background Slicing/Upload & Glance Status AppWidget | Wave 3 (`:app`) | `PENDING` | — |
| **M6 (Phase 2 Independent Staff-Engineer Audit)** | Independent Staff-Engineer Security, Correctness, Performance, Foldable UX, 16KB Alignment & CI/CD End-to-End Audit and Final Sign-Off | Wave 4 Audit | `PENDING` | — |

## Current Checkpoint & Next Step

- **Last Verified Milestone**: `M0` (`VERIFIED`)
- **Next Step**: `M1-M4 Wave 2` (parallel implementation of `:slicer-core`, `:bambu-3mf`, `:bambu-lan`, and `:viewport-3d` against frozen M0 `model/` contracts)

## Canonical Verification Gate

```bash
./gradlew spotlessCheck detekt lintDebug testDebugUnitTest assembleRelease verify16KbPageAlignment --no-daemon --stacktrace
```
