# 代鱼联动版（非官方、非商业用途）

本分支基于 lejw0925/android-virtual-screen，遵守根目录 LICENSE 和 THIRD_PARTY_NOTICES.md。独立应用 ID `app.daiyu.virtualscreen`，不覆盖原版。使用前在原版关闭 MCP 以释放 8732 端口，启动联动版，开启本机 MCP 和画中画并在代鱼中重新配置本机连接。不需要开启局域网或公网访问。

`get_status.pip_handoff_v1` 宣告能力；`create_screen(pip_handoff=true)` 仅绑定本次创建者。全屏替换控制租约并使观察失效，用户返回画中画且所有本地手势结束后才向原会话分配新租约。`get_status(wait_phone_session=...)` 等待最长 3.5 秒，返回 `handoff_state`、`control_generation`。交还后客户端核对会话、创建者和代次，重新获取当前租约并观察，不重放动作。`close_screen(finish_session=...)` 仅清理匹配任务，用户接管时保留显示，不在以后补关。断开及手动关闭不触发重建。

## 固定 Release 签名（从 versionCode 8 起）

- 包名 `app.daiyu.virtualscreen`，与上游和代鱼主应用各自独立。公钥证书 `DAIYU_RELEASE_CERT.pem`，SHA-256 `11c1eb616fa5b26cfcc76840e202d23b7b632d591071412ef175f6481e56f948`。
- 仅 `main` 的构建和手动运行允许进入独立的 `screen-release` 签名作业。Gradle 和测试不接触签名材料；缺少签名配置、证书不一致或可调试 APK 一律失败，不回退临时签名。
- 下载 `daiyu-screen-release` 产物中的通用 APK。测试签名版如已安装，首次切换需卸载同包名测试版并重新配置；后续更新保留相同签名并递增版本号。请保护签名环境，勿删除或覆盖密钥。公开证书不能替代私钥。
