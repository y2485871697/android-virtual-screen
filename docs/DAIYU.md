# 代鱼联动版（非官方、非商业用途）

本分支基于 lejw0925/android-virtual-screen，遵守根目录 LICENSE 和 THIRD_PARTY_NOTICES.md。独立应用 ID `app.daiyu.virtualscreen`，不覆盖原版。使用前在原版关闭 MCP 以释放 8732 端口，启动联动版，开启本机 MCP 和画中画并在代鱼中重新配置本机连接。不需要开启局域网或公网访问。

`get_status.pip_handoff_v1` 宣告能力；`create_screen(pip_handoff=true)` 仅绑定本次创建者。全屏替换控制租约并使观察失效，用户返回画中画且所有本地手势结束后才向原会话分配新租约。`get_status(wait_phone_session=...)` 等待最长 3.5 秒，返回 `handoff_state`、`control_generation`。交还后客户端核对会话、创建者和代次，重新获取当前租约并观察，不重放动作。从 versionCode 9 起，代鱼任务结束只释放控制，联动小窗不随任务结束而消失。用户拖到关闭区或点击画中画关闭按钮时，仅结束匹配的显示会话，保留 MCP。`get_status.retain_pip_v1` 表示支持保留；同一对话的下一次显式启动可用新租约请求 `create_screen(pip_handoff=true,resume_session=原显示会话)`，仅绑定仍可见、未被接管的原小窗。屏幕已关闭或被替换时，续用请求不重建。

## 固定 Release 签名（从 versionCode 8 起）

- 包名 `app.daiyu.virtualscreen`，与上游和代鱼主应用各自独立。公钥证书 `DAIYU_RELEASE_CERT.pem`，SHA-256 `11c1eb616fa5b26cfcc76840e202d23b7b632d591071412ef175f6481e56f948`。
- 仅 `main` 的构建和手动运行允许进入独立的 `screen-release` 签名作业。Gradle 和测试不接触签名材料；缺少签名配置、证书不一致或可调试 APK 一律失败，不回退临时签名。
- 下载 `daiyu-screen-release` 产物中的通用 APK。测试签名版如已安装，首次切换需卸载同包名测试版并重新配置；后续更新保留相同签名并递增版本号。请保护签名环境，勿删除或覆盖密钥。公开证书不能替代私钥。

## 节点回边诊断（versionCode 10）

当同一路径的子节点被 Android 判定与祖先相等时，仍跳过这条边，继续遍历兄弟节点，仍返回 `truncated=true` 和 `cycle_detected`。不额外获取父节点或查询别的窗口。每份树仅在命中时写一条运行日志（`node_cycle`）及系统日志（`DaiyuScreenCycle`），最多采样 4 条回边。未命中时不写记录。

- `hits/sampled/collected/elapsed_ms`：命中次数、采样数、原始节点数、采集毫秒。`parent/slot/target`：本次遍历的父节点序号、子槽位、命中的祖先序号（从 0 开始，不是可点击节点 ID）。`depth/target_depth` 从 1 开始，`back` 为深度之差。
- `edge`：self 自环、parent 指回上一层、ancestor 更远的祖先。`ref` 为是否同一对象。`uid/win/class/res` 只记录两者比较结果（same/diff/na/partial），`rect` 仅为边界是否一致；`children/visible` 顺序为祖先/重复节点，`scroll` 为祖先/父节点/重复节点。
- 只对比、不输出原始标识、包名、控件类名、坐标、文本或截图。不同对象也可能代表同一控件，单项差异不等同于误判。诊断不授权对截断树发起操作。

### 第一次回边的只读路径对比（versionCode 11）

仅在主采集结束、只报告循环且还有预算时，比对第一条回边。按原祖先至命中节点之间的子槽位序列，在相同窗口从重复节点向下只读一遍；最多 8 次不预取的子节点读取。以 80 ms 和原快照剩余时间为上限检查是否继续，单次系统调用不能被强行中断。遇到身份或结构差异、窗口不匹配、节点缺失或预算耗尽即停。样本仅用于比较，不加入可操作节点、模型回执或动作缓存。

沿用 `DaiyuScreenCycle` 和 `node_cycle`，`anchor` 为原祖先的本次遍历序号，`len` 为回边长度，`reads/checked` 分别是尝试读取与完成对比的次数，`first_diff` 从 1 开始。`id_mask/shape_mask/rect_mask` 是 Android 相等性、结构特征和边界一致的位置掩码，最低位对应第一步；`uid_known/uid_same` 只记录双方都有唯一标识及标识相同的位置。6 步全匹配的掩码是 63。`path_repeated` 表示所选路径的身份和结构在本次视图中重复，不证明整棵子树相等；`diverged` 表示有差异，也可能是页面更新或缓存问题；`prefix_only` 等非完整结果不能用来放开节点操作。边界差异只作参考，原截断和防循环规则不变。
