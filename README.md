# KDSP Media3 Demo

A minimal Android app that plays the KDSP private-protocol stream with
**AndroidX Media3 1.11.1** (stable 2026-11-25).

KDSP is a fictional private streaming protocol (TCP + custom frame header +
raw H.264, `kdsp://`) from the [KDSP demo
repo](https://github.com/kpld/private-protocol-player-demo), where it is
implemented at the FFmpeg/ijkplayer protocol layer. This repo proves the
same protocol on the Western stack instead.

## What this proves / 证明什么

| KDSP on ijkplayer/FFmpeg | KDSP on Media3 (this repo) |
|---|---|
| `kdsp.c`: custom FFmpeg protocol, reads the TCP stream | `KdspDataSource`: custom `DataSource` (+ `Factory`), only moves bytes |
| Custom frame-header parsing, raw H.264 framing | `KdspExtractor`: custom `Extractor` (via `ExtractorsFactory`), cuts the byte stream into H.264 access units |
| H.264 decode via FFmpeg soft decode | H.264 decode via the **stock MediaCodec renderer** — no codec code here |
| A/V sync owned by the ffplay master clock | Sync model owned by the framework; only parameters are tunable |

One line: **a private protocol + standard H.264 is a custom Media3
DataSource + Extractor; decoding, DRM, DASH/HLS and Cast stay on Google's
maintained stack.** A private/non-standard codec would still need a custom
Renderer + FFmpeg soft decode — that is the layer where ijkplayer stays
deeper.

一句话：**私有协议 + 标准 H.264，在 Media3 里就是自定义 DataSource +
Extractor；解码、DRM、DASH/HLS、Cast 都留在 Google 维护的栈上。** 换成私有编码，
才需要自己写 Renderer + FFmpeg 软解——那一层是 ijkplayer 更深的地方。

## How to run / 怎么跑

1. On a PC on the same LAN as the phone, start the test-stream server
   from the KDSP demo repo:
   ```
   cd <kdsp-demo-repo>/server
   python3 kdsp_server.py --file sample.h264 --port 19350
   ```
   在和手机同一局域网的电脑上启动测试流服务器（KDSP demo 仓库里的
   `server/kdsp_server.py`，默认端口 19350）。
2. Install `app/build/outputs/apk/debug/app-debug.apk` on the phone.
   在手机上安装 APK。
3. In the app, set the URL to `kdsp://<server-ip>:19350` (the field is
   prefilled with the last known address of the dev PC — change it to
   your machine: `ipconfig` on Windows) and tap **Play**.
   把 URL 改成 `kdsp://<服务器IP>:19350`，点 **Play**。

## Build / 构建

Same toolchain as the KDSP demo: Corretto JDK 17
(`~/opt/jdk-17`), Android SDK (`~/opt/android-sdk`), Gradle 8.7
(`~/opt/gradle-8.7`). Java networking cannot traverse this VM's egress
proxy, so all Maven artifacts are pre-fetched with curl into the
file:// repo `~/opt/maven-local` and Gradle runs offline:

```bash
export JAVA_HOME=~/opt/jdk-17 GRADLE_OPTS=-Xmx768m
~/opt/gradle-8.7/bin/gradle assembleDebug --offline \
    -I ~/opt/gradle-local-init.gradle --no-daemon
```

Config: `compileSdk 36`, `minSdk 23`, `targetSdk 34`, AGP 8.5.2.
Two deviations from the KDSP demo's config, both forced by Media3 1.11.1
and verified, not chosen:

- **`minSdk 23`, not 21.** Media3 1.11.1's AARs declare
  `minSdkVersion 23`; AGP refuses to merge a library that needs a higher
  minSdk than the app. Android 6.0+ covers effectively every device that
  matters for a demo.
- **`compileSdk 36`, not 34.** Media3 1.11.1's AAR metadata requires
  compiling against API 36. `targetSdk` stays 34 (compile only controls
  which APIs code may call; target controls runtime behaviour). Platform
  `android-36` (rev 2) was installed into `~/opt/android-sdk` for this.

Signing: the debug build uses the pinned throwaway keystore
`demo-debug.keystore` committed in this project (same pattern as the
KDSP demo's `player/demo-debug.keystore`), so every build signs
identically — certificate SHA-256
`1A:67:70:D2:FC:E0:6E:24:A1:51:3E:3E:57:E7:03:C7:62:08:AE:9D:C2:06:93:EE:AB:7D:E9:EE:CD:F5:C0:F8`.
Never use it for anything but this demo.

## Tests / 测试

`./run-tests.sh` — 11 JVM unit tests, all passing on this VM:

- `KdspFrameParserTest` (4): walks all 51 frames of a real capture from
  `kdsp_server.py` (sequence 0–50, monotonic timestamps, keyframe flag
  matches IDR presence, capture ends on a frame boundary); SPS/PPS
  present in the first frame and parse to 1280x720; Annex B start codes
  are normalised to 4-byte `00 00 00 01` with NAL bytes unchanged;
  resync finds the magic after 100 garbage bytes.
- `KdspExtractorTest` (3): `sniff()` accepts a KDSP stream; all 51
  captured frames become 51 samples with the format declared as
  `video/avc` 1280x720 + SPS/PPS csd, `maxInputSize` 65536, first
  timestamp 0, strictly increasing timestamps, first sample flagged
  keyframe, every sample starting with `00 00 00 01` and first-sample
  NAL types [9,7,8,6,5,5,5,5]; all 51 frames survive a resync after
  garbage.
- `KdspDataSourceTest` (2): `read()` delivers all 1,035,575 recorded
  bytes, which re-parse as the same 51 frames; `read()` after
  `close()` throws.
- `KdspRealInputTest` (2): the real extractor driven through
  `DefaultExtractorInput` with TCP-like partial reads (1 byte – 8 KB)
  emits all 51 frames from the small capture and all 299 frames from
  the 299-frame capture.

## Verified playback / 真机验证

Playback on a real phone is verified (v5, 2026-12-01, OnePlus PJA110 /
OnePlus Ace 2 Pro, Android 15):

- Hardware decode (`c2.qti.avc.decoder`) and software decode
  (`c2.android.avc.decoder`) **both play**: player state READY,
  1280x720, decoder output counters climbing (`out` 165/151/128 across
  three runs), `drop=0`.
- **Debugging lesson worth remembering:** the decoder wants Annex B,
  not AVCC. The extractor first converted the on-wire Annex B stream
  to length-prefixed (AVCC) samples; the software decoder scans for
  start codes only, found zero NAL units in a 32,951-byte sample, and
  died with a fatal error after ~33 frames, while the hardware decoder
  silently rejected every frame. The fix was to feed Annex B (every NAL
  preceded by a 4-byte start code `00 00 00 01`); the same bytes then
  decode fully in ffmpeg (51/51 frames) and play on the phone.
  解码器要的是 Annex B 起始码，不是 AVCC 长度前缀——解析器一度把线上
  Annex B 转成了 AVCC，软解一个 NAL 都找不到、33 帧后致命错误，硬解
  静默拒收；改回 Annex B 后同一份字节在 ffmpeg 里 51 帧全解出、手机上
  正常播放。

![Playback on OnePlus Ace 2 Pro (cleaned build, 2026-12-01)](screenshot-playback.jpg)

## What is NOT verified here / 这里没验证的东西

- **Live TCP connect from a JVM on this VM is blocked by the runtime.**
  A plain `java.net.Socket` to the running server receives this instead
  of stream bytes: "muse: Other TCP connections is turned off for this
  assistant. … switch other_tcp from Deny to Ask." (verified 2026-12-01
  with a minimal Java socket program; the same server answers a Python
  client with real KDSP frames). The `KdspDataSource` socket code is a
  thin wrapper around `Socket.connect` + `getInputStream` + `read`, and
  everything downstream of the socket is verified above. The live
  connect is covered by the phone test.
  本机 JVM 里连不上测试服务器是运行时的网络权限限制（other_tcp: Deny），
  不是代码问题；真机上没有这层限制，手机实测会覆盖这一段。

## Files / 文件

- `app/src/main/java/demo/kdsp/media3/KdspDataSource.java` — TCP transport.
- `app/src/main/java/demo/kdsp/media3/KdspExtractor.java` — KDSP frame
  parsing → H.264 samples (resync, timestamps, dropped-frame counting).
- `app/src/main/java/demo/kdsp/media3/KdspFrameParser.java` — pure-Java
  wire-format parsing (no Android/Media3 dependency, unit-testable).
- `app/src/main/java/demo/kdsp/media3/KdspExtractorsFactory.java` — registers the extractor.
- `app/src/main/java/demo/kdsp/media3/MainActivity.java` — one
  `PlayerView`, URL field, Play button, single-line player state.
- `app/src/test/resources/kdsp_sample.bin` — 1,035,575 bytes captured
  from a real `kdsp_server.py` run (51 frames).
- `app/src/test/resources/kdsp_capture.bin` — 5,998,462 bytes captured
  from a real `kdsp_server.py` run (299 frames), used by
  `KdspRealInputTest` to drive the extractor through the real
  `DefaultExtractorInput` with TCP-like partial reads (1 byte – 8 KB).
