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

### 同窗口无缓存对照（versionCode 12）

保留原 `probe`（从命中节点向下）。仅对首次指向根、长度不超过 8 且无其他截断的路径，在原快照预算内另给 80 ms 检查 `cold`。主线程同步执行；缓存开关是本无障碍服务级别，不是窗口级别。确认缓存原来开启后才临时停用缓存和预取，只取原虚拟屏、原应用窗口的新根，校验包、根身份和结构，按原槽位读取最多 8 个子节点。若走到末步且仍有预算，再以原命中节点为起点复查 `probe` 的相同路径（`paired`，最多 8 步），两次无缓存读取合计最多 16 个子节点，共用 80 ms。检查点不能中断已经开始的系统调用。`finally` 恢复并核对开关（不还原旧缓存条目）；原本关闭则不改动，恢复未确认时记录 `restore=failed`，本服务实例不再切换。样本只用于诊断，不返回原始内容，不参与操作或改变截断策略。

`cold_diff` 从 1 开始，`cold_id/shape/rect` 为逐步匹配掩码。到达末步才报告 `closes`（新末节点与新根按 Android 身份相等）和 `hit_shape`（与原命中节点结构相符）。末步结构不同时可同时出现 `cold=diverged` 和 `closes=true`。`na` 表示未走到末步。`probe` 与 `cold` 起点不同，且页面可能变化；单个差异不能直接归因于缓存，身份相等也不能证明存在真实循环。

### 从新命中节点继续只读检查（versionCode 13）

`live` 取代旧版 `paired`。仅当无缓存从根复查完整走到末步，且 Android 判定末节点与本次新根相等时，直接从未释放的新命中对象继续读取。以本次无缓存路径上的节点作为比较基准；不再从第一次采集的副本向下读。`probe` 仍是单独的原始对照。

- `path_repeated` 指原槽位序列上的身份与结构重复；`ancestor` 是转向别的已见祖先，`metadata_changed` 是同身份但结构或唯一标识有差异。`live_diff` 为首次差异位置，`live_id/shape/rect` 是匹配掩码。
- 若遇到与整条新路径身份都不同的节点，仅在同窗口同包内限量广度优先采样。从分叉处含首节点最多 4 层，每个新节点最多 3 个子槽；原槽位比较与分支采样总共最多 8 次子节点读取，与无缓存回放共用 80 ms 和主快照剩余预算。重复节点不再展开。`branch` 代表读完所见分支，`sample_limit` 为达到采样上限，`budget/scope_changed/missing_child` 等不代表读完整。
- `new_nodes/new_visible/new_controls/new_leaves/new_depth/rejoined` 分别记录未见身份数、可见数、可见且可点击/滚动/编辑的数量、叶子数、分支深度和重复次数。不记录文本、坐标或原始标识，也不把样本加入快照或操作缓存。新身份不是可安全操作的证明。原截断规则、缓存恢复与取消处理保持不变。

### 全屏接管（versionCode 14）

全屏查看运行中的虚拟屏时隐藏宿主系统栏，可从边缘滑出临时系统栏；主页与授权页仍显示状态栏。自动适配使用整个宿主视口，保留手动分辨率；已创建的虚拟屏不会被强制重建。实时镜像重新挂接成功后即使原本已经 live，也会重新开放新手势；旧按下事件、尚未就绪的镜像仍不可用。兼容预览按首帧开放，不因每次刷新抬高时间阈值。`DaiyuViewerTouch` 只记录限频的触摸阶段，不记录坐标、文字或标识。`settled` 仅说明触摸流结束，不代表目标应用完成操作。
