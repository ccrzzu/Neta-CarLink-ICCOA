# ICCOA 1.7 本地实验

来源为 Carlink_2.0_v13.0515.apk，SHA-256 为 9f35825927fd36c0b29aa5b841a9d208ae67c9136ae5507fad7008ed72423dc8。SDK 自报 v1.6.4-202411291742-be8c2ff0，协议 1.6。该版本包含宿主扩展，不能套用于同版本其他文件。未确认再分发授权，不提交二进制。

本机 `.iccoa17` 提供 ICCOA 1.7 的 DEX 与 JNI，release.dex 补充 R8 移除的并发辅助类。jni/arm64-v8a 使用来源包的 libusbio、libovmsink 和原项目的其余库。实验版面向 Android 9 及以上 ARM64，USB 有线，默认经典。构建输出在 `app/build/iccoa17`。签名与版本号不变。切换 SDK 前保留上一版安装包。

所有模式统一声明 0x10D，选择手机镜像时优先选择 0x100，否则取双方支持的经典模式。宿主 supportWindowCast 强制覆盖选择的逻辑不启用。应用小窗单独协商 0x8。小窗和镜像使用 SDK 的 UCarGLSurfaceView，应用内承载显示窗口。小窗由 MiAuto 转发触摸，镜像仍使用 SDK 触摸。未移植来源应用的系统悬浮窗或热点服务。

在停车时先验证经典投屏和 USB 重连，再断开后切到镜像，查看原始能力、协商选择、首帧、横竖屏切换、四角触控。分别验证应用小窗、全屏、通知和导航混播、通话结束、倒车恢复。协商成功不能证明出画或反控。升级没有消除 SDK 暂停路径，两版均有 USB 读取失败后最多等待 300 ms 的分支。

## 镜像启动与恢复对照

- 原版 ConnectionMgr 选择 MIRROR_WINDOW。浮窗的 v1170IsMirror 判断当前应用 ID 是否为 10，v1170MirrorSize 按流比例计算窗口。sV1085MirrorAppId 保存应用详情查询时未命中缓存的 ID，不能当成固定镜像 ID。
- 原版从应用窗口切到镜像时调用 startApp(deviceId, 10, false)。v726ResumeApp 恢复当前应用。原版在窗口销毁时调用 pauseCast(false)，GL 输出恢复后用 SurfaceProvider 启动视频。没有确认原版每次首次协商镜像都调用 startApp。
- MiAuto 试用上述 ID，在镜像首次绑定成功和页面暂停后重新绑定时请求显示。自动视频重绑不重复启动应用。Mirror request 的 sent 只表示 SDK 调用结果。
- Mirror frame 中 lit 是 32×18 采样中任一颜色通道大于 16 的像素数，bounds 是这些像素的包围框。region 是 SDK 的有效区域，两者含义不同。亮点不能证明手机桌面已经显示。
- Window touch 记录按下、抬起、取消和发送结果。竖向窗口按本版 SDK 的裁剪公式补偿旋转边距，原始坐标及图像不写入诊断。实机需核对边缘点击、拖动及双指缩放。
