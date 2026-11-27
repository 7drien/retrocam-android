# RetroCam for Android

Authentic **2010–2012 retro smartphone camera** & **classic color-grading** Photo and Video Studio for Android — 100% open-source (`GPL-3.0`) and F-Droid ready.

## Features

- **Zero-Latency OpenGL ES 3.0 GPU Pipeline**:
  - Instant (< 1 ms) filter & parameter switching on both static photos and **live 60fps video playback** (`SurfaceTexture` + hardware `sampler3D` 3D LUTs).
- **3 Retro Sensor Eras (2010–2012)**:
  - `2010 Classic (5MP)`: Warm-greenish tint, softer optics, corner chromatic aberration, strong shadow noise.
  - `2011 Warm (8MP)`: Warm golden tones, subtle edge micro-sharpen, soft highlight bloom.
  - `2012 Crisp (8MP)`: Crisp neutral-punchy contrast, subtle purple highlight halation.
- **13 Curated Color Filters**:
  - `Natural`, `Rio Rose`, `Parisian Pastel`, `Tokyo Mono`, `Nordic Slate`, `Analog '77`, `Golden Fade`, `Cross-Process`, `Creamy Peach`, `Morning Sepia`, `Cyan Punch`, `Rich Contrast`, `Silver Halide`.
- **Share Target & Batch Support**:
  - Share photos or videos directly from Gallery / Photos / Files into **RetroCam** (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`).
  - Interactive **Hold-to-Compare Original** & **Before | After Wipe** slider.
  - Hardware-accelerated `MediaCodec` H.264/AAC video export and full-resolution photo export.

## Build from Source

```bash
./gradlew test assembleDebug
```
