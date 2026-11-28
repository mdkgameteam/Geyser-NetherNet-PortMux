# MDKPortMux for Velocity

[English](README.md) · [下载 Velocity 插件](releases/MDKPortMux-Velocity-2.0.1.jar)

MDKPortMux 让 Velocity 原有 TCP 监听端口同时承载 Java Minecraft 和 Geyser 内置 NetherNet HTTP 信令。插件在 Minecraft 帧解码前识别明文 HTTP，并将 TCP 字节流转发给 Geyser。Java 流量进入 Velocity 原生 Pipeline，WebRTC UDP 直达 Geyser。无需 Warden、NXS 或外部信令、转发服务。

## 部署

1. 使用 Java 25 运行 Velocity，并安装 Geyser-Velocity。
2. 将 `MDKPortMux-Velocity-2.0.1.jar` 放入 Velocity 的 `plugins/` 目录。
3. 保留 Velocity 现有的 TCP 监听端口。下表使用 Velocity 的标准端口 25565 和 Geyser 的标准端口 19132。客户端直连或经过普通 NAT 时，在 `velocity.toml` 中设置 `haproxy-protocol = false`。
4. 将 YAML 示例合并到 `plugins/Geyser-Velocity/config.yml`，把 `play.example.com` 替换成实际公网域名或 IP，然后重启 Velocity。

| 流量 | 公网端口 | 服务目标 |
| --- | --- | --- |
| Java 与 NetherNet HTTP 信令 | 25565/TCP | Velocity 的 25565/TCP |
| NetherNet WebRTC | 25565/UDP | Geyser 的 19132/UDP |
| 本地信令转发 | 仅内部使用 | Geyser 的 127.0.0.1:19132/TCP |

Geyser 的信令 TCP 端口仅供内部转发。在此示例中，Java 和基岩版玩家均连接 `play.example.com:25565`。若使用其他端口，将公网 TCP 流量转发到 Velocity 现有监听端口，将公网 UDP 流量转发到 Geyser 的 WebRTC 端口。

```yaml
bedrock:
  address: 0.0.0.0
  port: 19132
  webrtc-port: 19132
  transport: nethernet
  clone-remote-port: false
  signaling:
    mode: builtin
    advertise-addresses: ["play.example.com:25565"]
    stun-discovery: false
advanced:
  bedrock:
    haproxy-protocol-whitelisted-ips: ["127.0.0.1"]
    signaling-trusted-proxies: []
    webrtc-proxy-protocol-relays: []
    prefer-signaling-proxy-address: true
```

在 `advertise-addresses` 中填写玩家可访问的公网 **UDP** 地址及端口。若更改 Geyser 的本地信令 TCP 端口，也要在插件配置中更新 `signaling-port`。此部署使用明文 HTTP，请保持 Geyser 内置信令的 HTTPS 设置为空。域名须解析到玩家可访问的地址。

## 转发客户端 IP

MDKPortMux 在原始 HTTP 数据前发送 PROXY v1 头。Geyser 只接受来自受信转发地址的头部。若 Geyser 移到其他本地地址或容器，修改插件目标地址，并把 Geyser 实际看到的转发源地址加入白名单。插件使用 Velocity 收到的 TCP 源地址。若前置转发器会重写来源，需由受信转发器发送 PROXY 头，并且仅在 Velocity 监听端口只允许该受信转发器访问时启用其 `haproxy-protocol`。`prefer-signaling-proxy-address` 让 Geyser 在随后的基岩版会话中优先采用信令保留的 IP。

## 插件配置

首次启动会生成 `plugins/mdkportmux/config.properties`。

```properties
signaling-host=127.0.0.1
signaling-port=19132
connect-timeout-ms=5000
detect-timeout-ms=10000
idle-timeout-ms=60000
```

识别超时从 TCP 连接建立时起算，信令空闲超时在分流后生效。修改配置后重启。

## 卸载

卸载时正常停止 Velocity，删除插件 JAR，再启动。关闭时插件会在仍持有注入位置的情况下恢复原有初始化器，关闭待识别连接和信令转发连接。已识别的 Java 连接由 Velocity 管理。插件使用 Velocity 内部初始化器，升级 Velocity 后请重跑冒烟测试。

## 构建与验证

用 JDK 25 运行 `./gradlew clean build`，产物位于 `build/libs/`。自动化测试覆盖 TCP 分片、Java 数据原样交还、ByteBuf 引用计数、双向转发与 TCP 半关闭、后端拒绝连接和空闲超时、PROXY 地址转发及关闭清理。

在宿主机或容器内运行 `python3 tests/smoke.py 127.0.0.1 25565 --check-rejected-offer`，验证原生 Java 状态查询、同一连接上的两次 NetherNet 状态查询，以及 Geyser 对未签名 SDP 请求的拒绝。在 Linux 上可加 `--source 127.0.0.2`，并临时在 Velocity 的 `-jar` 前加入 `-DgeyserNetherNetLogLevel=TRACE`。Geyser 请求日志应显示客户端地址为 `127.0.0.2`，并记录本地转发地址。公网 UDP 与完整入服须用容器外的基岩版客户端验证。

### 已验证的版本与范围

已核对源码并实测 [Velocity 4.3.2-SNAPSHOT build 51](https://github.com/PaperMC/Velocity/commit/183c59d78e6ba8b736c5a8f467761f744555b95d) 和 [Geyser 2.12.1 build 1313](https://github.com/GeyserMC/Geyser/commit/1db6e739cbd958285ab96d0f35782de767c2612e)。IPv4 和 IPv6 客户端均已通过 IPv4 本地转发，验证了 Geyser 所用的 [Cloudburst PROXY 解码器](https://github.com/CloudburstMC/Network/blob/9fa29ab411571fd0b0b75ab74c7fe76ac40a8e80/transport-nethernet/src/main/java/org/cloudburstmc/netty/channel/nethernet/signaling/OptionalProxyProtocol.java)。

## 许可证

保留 MDK Team 的 [MIT 许可证](LICENSE)。Velocity 的注入设计参考 [andylizi/haproxy-detector](https://github.com/andylizi/haproxy-detector/blob/0b1b26735f81bde6dcc6b8bbac585b69aa40ee48/src/main/java/net/andylizi/haproxydetector/velocity/VelocityMain.java)。`releases/` 中的 `1.0.0` 是历史 Bukkit 版本。
