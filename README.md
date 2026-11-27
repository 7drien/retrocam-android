# RetroCam for Android

Authentic **iPhone 4 / 4S / 5** & **Classic Instagram** Photo and Video Studio for Android — 100% open-source (`GPL-3.0`) and F-Droid ready.

## Features

- **Zero-Latency OpenGL ES 3.0 GPU Pipeline**:
  - Instant (< 1 ms) filter & parameter switching on both static photos and **live 60fps video playback** (`SurfaceTexture` + hardware `sampler3D` 3D LUTs).
- **3 Authentic iPhone Camera Eras**:
  - `iPhone 4 (5MP · 2010)`: Warm-greenish tint, softer optics, corner chromatic aberration, strong shadow noise.
  - `iPhone 4S (8MP · 2011)`: Warm golden tones, early Apple ISP edge halo, soft highlight bloom.
  - `iPhone 5 (8MP · 2012)`: Crisp neutral-punchy contrast, subtle purple highlight halation.
- **13 Classic Instagram Filters**:
  - `None`, `Rio de Janeiro`, `Paris`, `Tokyo`, `Oslo`, `1977`, `Valencia`, `X-Pro II`, `Nashville`, `Earlybird`, `Clarendon`, `Lo-Fi`, `Inkwell`.
- **Share Target & Batch Support**:
  - Share photos or videos directly from Gallery / Google Photos / Files into **RetroCam** (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`).
  - Interactive **Hold-to-Compare Original** & **Before | After Wipe** slider.
  - Hardware-accelerated `MediaCodec` H.264/AAC video export and full-resolution photo export with optional **Apple iPhone EXIF** tags.

## Build from Source

```bash
./gradlew test assembleDebug
```
