# KDSP Media3 Demo

[English](README.md)

一个极简的 Android 应用，用 **AndroidX Media3 1.11.1**（2026-11-25 发布稳定版）
播放 KDSP 私有协议流。

KDSP 是一个虚构的私有流媒体协议（TCP + 自定义帧头 + 原始 H.264，`kdsp://`），
出自 [KDSP demo 仓库](https://github.com/kpld/private-protocol-player-demo)，
在那里它是在 FFmpeg/ijkplayer 协议层实现的。这个仓库证明同一协议在西方
技术栈上的实现。

## 证明什么

| ijkplayer/FFmpeg 上的 KDSP | Media3 上的 KDSP（本仓库） |
|---|---|
| `kdsp.c`：自定义 FFmpeg 协议，读取 TCP 流 | `KdspDataSource`：自定义 `DataSource`（+ `Factory`），只搬运字节 |
| 自定义帧头解析、原始 H.264 分帧 | `KdspExtractor`：自定义 `Extractor`（通过 `ExtractorsFactory`），把字节流切成 H.264 访问单元 |
| H.264 解码用 FFmpeg 软解 | H.264 解码用**系统 MediaCodec 渲染器**——这里没有编解码代码 |
| A/V 同步由 ffplay 主时钟掌控 | 同步模型由框架掌控，只可调参数 |

一句话：**私有协议 + 标准 H.264，在 Media3 里就是自定义 DataSource +
Extractor；解码、DRM、DASH/HLS、Cast 都留在 Google 维护的栈上。** 换成私有编码，
才需要自己写 Renderer + FFmpeg 软解——那一层是 ijkplayer 更深的地方。

## 怎么跑

1. 在和手机同一局域网的电脑上启动测试流服务器（KDSP demo 仓库里的
   `server/kdsp_server.py`，默认端口 19350）：
   ```
   cd <kdsp-demo-repo>/server
   python3 kdsp_server.py --file sample.h264 --port 19350
   ```
2. 在手机上安装 `app/build/outputs/apk/debug/app-debug.apk`。
3. 在应用里把 URL 改成 `kdsp://<服务器IP>:19350`（输入框预填的是开发电脑
   上次的地址，改成你自己的机器：Windows 上用 `ipconfig` 查），点 **Play**。

## 构建

与 KDSP demo 同一套工具链：Corretto JDK 17（`~/opt/jdk-17`）、Android SDK
（`~/opt/android-sdk`）、Gradle 8.7（`~/opt/gradle-8.7`）。Java 的网络走不通
这台 VM 的出口代理，所以所有 Maven 产物都用 curl 预先取到 file:// 仓库
`~/opt/maven-local`，Gradle 离线运行：

```bash
export JAVA_HOME=~/opt/jdk-17 GRADLE_OPTS=-Xmx768m
~/opt/gradle-8.7/bin/gradle assembleDebug --offline \
    -I ~/opt/gradle-local-init.gradle --no-daemon
```

配置：`compileSdk 36`、`minSdk 23`、`targetSdk 34`，AGP 8.5.2。
与 KDSP demo 配置的两处不同，都是 Media3 1.11.1 强制的、经过验证的，
不是自选的：

- **`minSdk 23，不是 21。`** Media3 1.11.1 的 AAR 声明 `minSdkVersion 23`；
  AGP 拒绝合并一个 minSdk 比应用更高的库。Android 6.0+ 基本覆盖所有
  值得演示的设备。
- **`compileSdk 36，不是 34。`** Media3 1.11.1 的 AAR 元数据要求按 API 36
  编译。`targetSdk` 保持 34（compile 只控制代码能调用哪些 API；target
  控制运行时行为）。平台 `android-36`（rev 2）已装进 `~/opt/android-sdk`。

签名：debug 构建用本项目里提交的固定测试 keystore `demo-debug.keystore`
（和 KDSP demo 的 `player/demo-debug.keystore` 同一做法），所以每次构建
签名都一样——证书 SHA-256
`1A:67:70:D2:FC:E0:6E:24:A1:51:3E:3E:57:E7:03:C7:62:08:AE:9D:C2:06:93:EE:AB:7D:E9:EE:CD:F5:C0:F8`。
除这个 demo 外不要用于任何其他用途。

## 测试

`./run-tests.sh`——11 个 JVM 单测，在这台 VM 上全过：

- `KdspFrameParserTest`（4）：遍历 `kdsp_server.py` 一次真实抓包的全部 51 帧
  （序号 0–50、时间戳单调递增、关键帧标志与 IDR 出现一致、抓包在帧边界结束）；
  首帧含 SPS/PPS 并解析出 1280x720；Annex B 起始码规范化为 4 字节
  `00 00 00 01`、NAL 字节不变；100 个垃圾字节后能重新同步找到 magic。
- `KdspExtractorTest`（3）：`sniff()` 接受 KDSP 流；抓包的 51 帧全部变成
  51 个 sample，格式声明为 `video/avc` 1280x720 + SPS/PPS csd、`maxInputSize`
  65536、首个时间戳为 0、时间戳严格递增、首个 sample 标为关键帧、每个 sample
  都以 `00 00 00 01` 开头、首个 sample 的 NAL 类型为 [9,7,8,6,5,5,5,5]；
  垃圾数据后重新同步，51 帧全部存活。
- `KdspDataSourceTest`（2）：`read()` 交付全部 1,035,575 个记录字节，
  重新解析后仍是同样的 51 帧；`close()` 后再 `read()` 会抛异常。
- `KdspRealInputTest`（2）：真实 extractor 经 `DefaultExtractorInput`、
  以类似 TCP 的分片读取（1 字节到 8 KB）驱动，小抓包 51 帧全出、
  大抓包 299 帧全出。

## 真机验证

真机播放已验证（v5，2026-12-01，OnePlus PJA110 / OnePlus Ace 2 Pro，
Android 15）：

- 硬解（`c2.qti.avc.decoder`）和软解（`c2.android.avc.decoder`）**都能播**：
  播放器状态 READY，1280x720，解码器输出计数在涨（三次运行 `out` 分别为
  165/151/128），`drop=0`。
- **值得记住的调试教训：** 解码器要的是 Annex B 起始码，不是 AVCC 长度前缀——
  解析器一度把线上 Annex B 转成了 AVCC，软解一个 NAL 都找不到、33 帧后
  致命错误，硬解静默拒收；改回 Annex B 后同一份字节在 ffmpeg 里 51 帧全解出、
  手机上正常播放。

![在一加 Ace 2 Pro 上的播放画面（清理后构建，2026-12-01）](screenshot-playback.jpg)

## 这里没验证的东西

- **这台 VM 上的 JVM 直连实时 TCP 被运行时拦住了。** 一个普通的
  `java.net.Socket` 连测试服务器时收到的不是流数据，而是："muse: Other TCP
  connections is turned off for this assistant. … switch other_tcp from Deny
  to Ask."（2026-12-01 用最小 Java socket 程序验证过；同一服务器对 Python
  客户端返回真实的 KDSP 帧）。`KdspDataSource` 的 socket 代码只是
  `Socket.connect` + `getInputStream` + `read` 的薄封装，socket 下游的一切
  都在上面验证过了。实时连接由手机实测覆盖——这是运行时的网络权限限制
  （other_tcp: Deny），不是代码问题。

## 文件

- `app/src/main/java/demo/kdsp/media3/KdspDataSource.java`——TCP 传输。
- `app/src/main/java/demo/kdsp/media3/KdspExtractor.java`——KDSP 帧解析 →
  H.264 sample（重新同步、时间戳、丢帧计数）。
- `app/src/main/java/demo/kdsp/media3/KdspFrameParser.java`——纯 Java 的
  线格式解析（不依赖 Android/Media3，可单测）。
- `app/src/main/java/demo/kdsp/media3/KdspExtractorsFactory.java`——注册
  extractor。
- `app/src/main/java/demo/kdsp/media3/MainActivity.java`——一个
  `PlayerView`、地址栏、Play 按钮、单行播放器状态。
- `app/src/test/resources/kdsp_sample.bin`——1,035,575 字节，
  `kdsp_server.py` 一次真实运行的抓包（51 帧）。
- `app/src/test/resources/kdsp_capture.bin`——5,998,462 字节，
  `kdsp_server.py` 一次真实运行的抓包（299 帧），供 `KdspRealInputTest`
  经真实 `DefaultExtractorInput`、以类似 TCP 的分片读取（1 字节到 8 KB）
  驱动 extractor。
