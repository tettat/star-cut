# StarCut

StarCut is a mobile-first star-trail stacking studio for Android (Android 11+ / API 30+), built with Jetpack Compose and a streaming low-memory pixel pipeline designed for large astrophotography sequences (JPG, PNG, HEIF, and camera RAW via LibRaw).

StarCut 是一款面向移动端的专业星轨合成工具（Android 11+ / API 30+），针对百张以上大尺寸星空与相机 RAW 序列提供流式低内存堆栈、预处理调色、星轨生长延时视频与高清分享海报导出。

## Features / 核心能力

- **Fast Album Picker & Filtering / 高速相册批量导入与筛选**
  - MediaStore album browsing, select-all, range selection (start → end), automatic EXIF capture-time ordering, and format/size/date/hour/filename filters.
  - Native camera RAW decoding support (`ARW`, `DNG`, `CR2`, `CR3`, `NEF`, `RAF`, `ORF`, `RW2`) via `AndroidLibRaw`.
- **Anomaly Detection / 车灯与强光突变自动检出**
  - Median + MAD luminance outlier detection flags car headlights, flashlights, and bright passing clouds for one-tap exclusion or restoration.
- **Streaming Scaling & Darkroom Pre-Processing / 批量缩放与统一调色**
  - Scale presets (Original / 50% / 4K / 2K / Custom) with isolated temporary cache (`cacheDir/starcut_work/`) automatically cleaned on completion, cancellation, or crash recovery.
  - Unified multi-threaded sRGB-linear color engine (exposure, contrast, dehaze, highlights, shadows, whites, blacks, temperature, tint, vibrance, saturation) with instant sample preview and press-to-compare.
- **Star-Trail Stacking Engine / 专业星轨堆栈引擎**
  - **Lighten (经典变亮)**, **Comet (16-bit 彗星拖尾)** with adjustable length & direction, and **Average (均值降噪)**.
  - **Gap Filling (断轨智能填补)** via 4-way dual-neighbor interpolation.
  - **Dark Frame Subtraction (暗场主帧平均与热噪扣减)**.
  - **Foreground Protection (地景保护)**: mean-denoise ground or blend a clean foreground reference frame with visual horizon feathering.
- **Timelapse Video & Gallery Share Poster / 星轨生长延时视频与分享海报**
  - Simultaneous hardware `MediaCodec` + `MediaMuxer` H.264 MP4 star-trail growth video generation.
  - Built-in 1080×1440 (3:4) gallery poster renderer (Obsidian Dark & Gallery White themes) with EXIF metadata, stacking stats, and a zero-dependency pure-Kotlin ISO/IEC 18004 QR code generator.
- **Foreground Service Resilience / 前台服务防中断**
  - Runs stacking inside an Android Foreground Service with WakeLock and live progress notification so long sequences complete reliably.
- **Optional Self-Hosted Updates & Privacy-First Diagnostics / 可选更新检查与本地诊断**
  - Open-source builds run **100% offline with zero telemetry or remote uploads by default**.
  - Distributors can optionally inject their own HTTPS update manifest (with SHA-256 + signing certificate pinning), download URL, diagnostics endpoint, or telemetry endpoint at build time via Gradle properties.

## Build & Test / 本地构建与测试

Requirements: JDK 17 and Android SDK (API 35).

```bash
cd apps/android
./gradlew testDebugUnitTest assembleRelease
```

On Windows PowerShell:

```powershell
cd apps/android
.\gradlew.bat testDebugUnitTest assembleRelease
```

## Optional Build-Time Configuration / 可选构建注入参数

All endpoints and distribution URLs default to clean offline/open-source values so forks and local builds never send data to third-party servers. You can override any of them via `-P` Gradle properties when building your own signed release:

| Gradle Property | Default (OSS) | Purpose |
| --- | --- | --- |
| `STARCUT_DOWNLOAD_URL` | `https://github.com/tettat/star-cut/releases` | QR code & share link target |
| `STARCUT_DOWNLOAD_HOST_LABEL` | `github.com/` | Short host label on share poster |
| `STARCUT_DOWNLOAD_SLUG_LABEL` | `tettat/star-cut` | Short path label on share poster |
| `STARCUT_UPDATE_MANIFEST_URL` | `""` (disabled) | Optional HTTPS JSON manifest URL for in-app updates |
| `STARCUT_UPDATE_CERT_SHA256` | `""` (disabled) | Expected 64-hex SHA-256 signing cert fingerprint for APK verification |
| `STARCUT_DIAGNOSTICS_ENDPOINT` | `""` (local-only) | Optional HTTPS endpoint for opt-in sanitized crash uploads |
| `STARCUT_TELEMETRY_ENDPOINT` | `""` (disabled) | Optional HTTPS endpoint for anonymous performance telemetry |
| `STARCUT_CHANNEL` | `opensource` | Distribution channel tag |

## License / 开源协议

Licensed under the **MIT License** — see [LICENSE](LICENSE).
Third-party library licenses (including `AndroidLibRaw` / `LibRaw`) are documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
