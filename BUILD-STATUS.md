# 0.6.0 验证记录

2026-12-16（北京时间），基于 GitHub main 的 f5eee19，versionCode 11。

- 本地通过 166 项 JVM / Robolectric 测试、13 项 Python 发布测试。检查了 1280×720 的浅色与深色界面、两排卡片、单卡操作反馈、亮度预览及分档模式。
- 测试覆盖短网格和长网格顶部的竖滑翻页、长列表滚动、横滑松手提交和取消、长按多路关闭、同一批次的乱序回执与不完整回执、单卡待确认时操作另一台设备。
- 验证默认 30 秒回到时钟、按住时暂停、松手重计、设置 0 禁用和输入范围。控制请求仅用模拟接口。ADB 未发现已连接设备，未测实机帧率、真实家电响应或云端延迟。
- [正式版本与校验文件](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.6.0)

---

# 0.5.3 验证记录

2026-12-13（北京时间），基于 GitHub main 的 a32de33，包名 com.doublesail.scheduleboard，versionCode 10。

- 本地 152 项 JVM / Robolectric 测试、13 项 Python 发布测试通过。已检查横屏 1280×720 洗衣机远程控制提示。
- 模拟跨服务读取远程权限，验证未授权、读取失败和恢复授权。未授权或无法读取已声明的权限时，禁用洗衣机电源、设置和洗涤动作，模拟接口未收到写操作。
- 上一版在 XZ1 Compact 上只读核对洗衣机、空调伴侣及可用控件。未验证真实电器执行操作，不在仓库记录个人设备与家庭数据。
- [正式版本与校验文件](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.5.3) · [构建与签名工作流](https://github.com/Doublesail-A/ScheduleBoard/actions/workflows/android.yml)

---

# 0.5.2 验证记录

2026-12-13（北京时间），基于 GitHub main 的 928ddf7，包名 com.doublesail.scheduleboard，versionCode 9。

- 本地通过 150 项 JVM / Robolectric 测试和 13 项 Python 发布测试。已构建 assembleDebug、assembleDebugAndroidTest 和固定签名 assembleRelease，lintDebug 和 lintRelease 均为 0 错误。
- 模拟米家跨页拆分记录、同名独立设备、找不到主设备的分路、主电源与附属灯、延迟回读和字符串开关状态，校验分路写入使用主设备与目标通道，回读不会重复发送控制指令。
- 原生 Compose 测试覆盖双路快捷控制、单路状态缺失、隐藏及恢复、跨家庭常用、同一设备去重、账号偏好隔离、横向与纵向拖动和翻页。已检查 1280×720 深浅主题、常用页和排序页渲染，均使用模拟数据。
- 匿名读取公开洗衣机、空调伴侣和灯具的 MIoT 规格并验证解析，测试登录二维码解码。另用模拟接口验证洗衣动作白名单、二次确认、空调温度步进与服务编号、普通插座提示。未用真实账号发送设备控制请求。
- XZ1 Compact 通过 ADB 覆盖安装本地同签名版本。已在解锁后复现系统密钥库通信异常，检查重试入口和登录页。测试覆盖临时会话提示、加密重试、取消和防止恢复旧账号。实机仅做只读检查，未操作任何真实设备或场景。
- [正式版本与校验文件](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.5.2) · [构建与签名工作流](https://github.com/Doublesail-A/ScheduleBoard/actions/workflows/android.yml)

---

# 0.5.1 验证记录

2026-12-13（北京时间），基于 GitHub main 的 5c4ccba，包名 com.doublesail.scheduleboard，versionCode 8。

- 本地 assembleDebug、assembleDebugAndroidTest、固定签名 assembleRelease、lintDebug 与 lintRelease 成功。128 项 Android 主机测试及 13 项 Python 发布测试通过，包括匿名二维码与公开规格联网测试。未禁用 Lint 检查。
- 自动化覆盖受限、解除拦截、网络切换、忽略旧网络事件、停止监听，以及各阶段报错信息脱敏。已检查 1280×720 原生渲染的断网页面及受限面板，验证受限时控制按钮不可用。
- XZ1 Compact（Android 12）实机复现旧版登录失败，确认系统限制联网模式开启，关闭后观察到系统将日程牌解除拦截，原版随即能获取二维码。由用户在手机端完成扫码。使用同签名本地新版覆盖安装后，已验证冷启动、上滑、会话恢复、设备列表与定时刷新，无须重复登录。未对真实设备执行开关或场景。
- 实机未人为重复切断全机网络。网络拦截与恢复的回调顺序由主机测试模拟。应用不会自行改写系统联网限制。
- [正式版本与校验文件](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.5.1) · [构建与签名工作流](https://github.com/Doublesail-A/ScheduleBoard/actions/workflows/android.yml)

---

# 0.5.0 验证记录

2026-12-12（北京时间），基于 GitHub main 的 7f818aa，包名 com.doublesail.scheduleboard，versionCode 7，最低 API 24，目标 API 36。

- 本地通过 assembleDebug、assembleDebugAndroidTest、固定签名 assembleRelease（R8）、lintDebug 与 lintRelease。123 项 Android 主机测试和 13 项 Python 发布测试通过。
- 本地开启 MIJIA_PUBLIC_SMOKE=1，验证小米匿名登录二维码获取与解码，以及公开 MIoT 灯具规格解析。测试到二维码解码即结束。常规 CI 跳过此联网用例。
- 使用模拟响应验证扫码回调、会话隔离、加密请求、设备分页、分路属性匹配、数值步进、拒绝写入与手动场景。原生 Compose 测试覆盖主页三页切换、待办独立滚动、筛选房间、设备开关、过期状态禁用及场景确认。
- 检查 Android 12 横屏 1280×720 米家连接页与浅色、深色面板，预览数据仅用于测试。ADB 未检测到可用设备，未使用个人账号扫码，也未对真实家庭执行设备控制或场景。
- 正式安装包见 [v0.5.0 Release](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.5.0)，构建与签名检查见 [GitHub Actions](https://github.com/Doublesail-A/ScheduleBoard/actions/workflows/android.yml)。

---

# 0.4.0 验证记录

日期：2026-11-10（北京时间）。包名 com.doublesail.scheduleboard；versionCode 6；最低 API 24，目标 API 36。基于 GitHub main 的 4e3925e 开发。

- 本地 assembleDebug、assembleDebugAndroidTest、固定签名 assembleRelease（R8）、lintDebug 与 lintRelease 成功。
- 108 项 Android 主机测试通过，0 失败、0 错误；13 项 Python 发布脚本测试通过。
- 新增 12 项纯逻辑课表休屏测试：10/5 分钟边界、20 分钟合并边界（含秒数）、整上午课间、午间分段、重复/重叠/乱序课程、凌晨优先级、当地时区、全天/非课程排除、短课、空课表和跨午夜课程。
- 原生窗口测试验证课时和夜间为最低亮度、正常模式恢复系统亮度、常亮开关不被亮度规则篡改。
- 官方 Compose Pager 交互测试验证下拉打开/上推返回、待办列表上下滚动隔离、手指尚未松开时页面连续移动、短慢拖动松手回弹。原生截图确认半途拖动时两页均可见；休屏纯黑且可点击临时查看。
- 已检查原生 1280×720 浅/深色主页、浅/深色番茄钟、半途拖动及纯黑休屏渲染。仅使用测试数据。
- Debug 与 Release Lint 均为 0 错误、31 警告、1 提示；未禁用检查。
- 本地 Release APK 的 v2 签名和固定证书检查通过，版本信息为 0.4.0 / 6。分发使用 GitHub Actions 生成的 APK；[工作流](https://github.com/Doublesail-A/ScheduleBoard/actions/workflows/android.yml)与 [v0.4.0 Release](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.4.0)为正式发布状态入口。

本轮 ADB 没有检测到设备，未进行实机安装、环境光传感器测试或跨真实课时/凌晨长时间运行测试。XZ1 Compact 为 LCD：纯黑界面不等于物理关闭背光，窗口亮度 0 请求的是设备允许的最低背光。本方案维持应用前台和默认常亮，不依赖锁屏后的后台唤醒；手动关闭常亮/电源键关屏、离开应用后由系统控制。系统自动亮度须已开启；设置页提供一次性特殊访问授权入口，授权后启用系统自动模式，课时和夜间仅覆盖应用窗口亮度。规则按缓存课表和本机当地时间计算，分钟/日期/时间/时区变化及课表更新后重新判断。

---

# 0.3.0 历史验证记录

日期：2026-10-23（北京时间）。包名 com.doublesail.scheduleboard；versionCode 5；最低 API 24，目标 API 36。

## 本地验证

- assembleDebug、assembleDebugAndroidTest、assembleRelease（R8）成功。
- 已审查并整合 GitHub PR #1（9bc5b6a）的 ICS 折行性能、后台缓存解码和教务续登会话及时保存，保留其 7 项新增回归测试与历史分析记录。
- Android 主机测试 92 项通过，0 失败、0 错误。包括 Google Tasks 分页、局部 PATCH、拒绝携带令牌跳转、离线队列持久化、丢失新增应答去重、同步中继续编辑、401 续取令牌、撤销授权后保留修改、账号隔离、云端删除优先等。
- 番茄钟测试覆盖暂停/恢复、同次开机调整墙钟、整机重启后重新绑定单调时钟、完成只计数一次、第四次专注后长休息、自定义时长。
- 实际原生 Compose / View / Canvas 渲染：主页浅色与深色、番茄钟浅色与深色，均为 1280×720。已人工检查。下滑打开、待办区域滚动隔离及暂停/继续操作通过 Compose 测试。
- Python 发布规则及发布器测试 13 项通过：版本递增、更新说明、拒绝覆盖正式 Release、拒绝别的提交草稿、草稿上传后验证大小/摘要才发布、同提交草稿恢复，以及 GitHub 新草稿读取短暂延迟时的有界重试。
- lintDebug 与 lintRelease：0 错误，分别 31 / 31 警告（另有提示项），没有为了通过检查禁用规则。
- Release APK v2 签名验证通过；证书 SHA-256 与旧安装使用的固定证书一致。发布包 debuggable 关闭，可作为同签名旧版本的覆盖更新。

## GitHub 正式发布

- [v0.3.0](https://github.com/Doublesail-A/ScheduleBoard/releases/tag/v0.3.0) 已于 2026-10-23 由 GitHub Actions 构建和发布，来源提交 357ad93113773afacb44e5bb81ebed099c00c758；[对应工作流](https://github.com/Doublesail-A/ScheduleBoard/actions/runs/39826445396)的验证与签名发布任务均成功。
- 仓库固定签名 Secret 已由用户配置。正式 Release 附有 ScheduleBoard-0.3.0.apk、RELEASE-NOTES-0.3.0.md、SIGNATURE.txt 和 SHA256SUMS.txt。
- 已重新下载 GitHub 发布的 APK，核对 SHA-256 为 efd053c174efb742e45edc82af4a5f9c69f2811f9b4cab35fc1b839e43f58a17，与 Release 附件校验一致；APK v2 签名及固定证书验证通过。
- 首次签名运行在新建草稿后立即查询列表，遭遇读取延迟而安全停止，未发布空附件 Release。同提交草稿恢复后正式发布成功；发布器补充有界读取重试及回归用例，防止后续版本再次因该时序问题中断。

## 外部配置和未验证范围

- 本轮 ADB 未检测到设备，未安装到手机、未执行本轮实机集成测试。旧版本教务真实登录/续登记录见 0.2.2 历史；不能把历史结果当作本轮验证。
- 用户自己的 Google Cloud 项目已启用 Tasks API、创建匹配包名/固定签名的 Android OAuth 客户端，并加入当前账号为测试用户、保存 Tasks 读写范围。当前为外部测试模式，尚未发布 OAuth 生产应用。自动测试使用测试数据和本地模拟 HTTP 服务；真实手机 Google 账号授权和双向同步结果仍待用户验证。手机需 Google Play 服务和可达 Google 的网络，详见 docs/GOOGLE-TASKS.md。
- 番茄钟真实设备的后台结束提醒、整机重启恢复及通知声音尚待实测；前台原生交互与计时状态逻辑已测。未允许精确闹钟时后台提醒可能延迟，通知关闭/强行停止会限制系统提醒。
- GitHub Actions 已实际完成“验证 → 固定签名构建 → 校验证书与附件 → 发布 Release”。后续应用更新递增版本后自动发布；仅修改文档或发布脚本且应用内容不变时跳过重复发布，保留已发布 APK。
- 所有后续应用更新递增 versionCode/versionName 并通过 GitHub 构建发布的要求已写入 AGENTS.md。签名密钥、OAuth 令牌、用户账号密码及真实任务数据均不提交。

构建：JDK 21 / Gradle 8.13 / AGP 8.13.2 / Kotlin 2.2.21 / Compose BOM 2025.12.00 / Material 3 1.4.0 / Google Play services Auth 22.0.0。
