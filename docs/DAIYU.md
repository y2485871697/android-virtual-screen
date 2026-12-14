# 代鱼联动版（非官方、非商业用途）

本分支基于 lejw0925/android-virtual-screen，遵守根目录 LICENSE 和 THIRD_PARTY_NOTICES.md。独立应用 ID `app.daiyu.virtualscreen`，不覆盖原版。使用前在原版关闭 MCP 以释放 8732 端口，启动联动版，开启本机 MCP 和画中画并在代鱼中重新配置本机连接。不需要开启局域网或公网访问。

`get_status.pip_handoff_v1` 宣告能力；`create_screen(pip_handoff=true)` 仅绑定本次创建者。全屏替换控制租约并使观察失效，用户返回画中画且所有本地手势结束后才向原会话分配新租约。`get_status(wait_phone_session=...)` 等待最长 3.5 秒，返回 `handoff_state`、`control_generation`。交还后客户端核对会话、创建者和代次，重新获取当前租约并观察，不重放动作。`close_screen(finish_session=...)` 仅清理匹配任务，用户接管时保留显示，不在以后补关。断开及手动关闭不触发重建。
