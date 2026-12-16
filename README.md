<h1 align="center">日程牌 · ScheduleBoard</h1>

<p align="center">把旧安卓手机横放在书桌上，抬头就能看到下一节课和今天的待办。</p>

<p align="center">
  <a href="https://github.com/Doublesail-A/ScheduleBoard/releases/latest"><strong>下载最新版 APK</strong></a>　·　
  <a href="docs/GUIDE.md">使用指南</a>　·　
  <a href="CHANGELOG.md">更新记录</a>
</p>

![日程首页，左侧显示时间、接下来的两节课和倒计时，右侧是可勾选的待办清单](docs/images/board-light.png)

## 从时钟出发

| ↓ 下滑打开番茄钟 | ↑ 上滑控制米家 |
| :--- | :--- |
| ![深色番茄钟，环形倒计时和专注、休息切换](docs/images/pomodoro-dark.png) | ![米家设备面板，双键开关可分别操作](docs/images/mijia-light.png) |
| 选择专注或休息时长，回到课表后继续计时。 | 点卡片看详情，横滑调亮度、温度或模式，长按关机或全关。 |

两个页面默认在无操作 **30 秒** 后返回时钟。点大时钟可调整秒数，设为 0 关闭。

<details>
<summary>把不同家庭的设备放在一屏，按自己的习惯排序</summary>

| ① 管理设备 → 点 ☆ → 保存 | ② 排序 → 拖动卡片 → 保存 |
| :--- | :--- |
| ![常用页同时显示两个家庭的设备](docs/images/mijia-favorites.png) | ![排序时只显示可拖动的卡片，隐藏电源按钮](docs/images/mijia-arranged.png) |

</details>

## 第一次使用

1. **导入课表**　点击大时钟打开设置，登录福建农林大学教务自动同步，或导入 [iFAFU](https://github.com/Doublesail-A/iFAFU) 导出的 ICS。学校教务使用 HTTP，请在可信网络下登录。
2. **添加待办**　点右侧「＋」即可在本机使用。需要跨设备同步时，连接 [Google Tasks](docs/GOOGLE-TASKS.md) 并选择清单。
3. **放到桌上**　开启屏幕常亮，设为默认桌面后，开机解锁即可看到日程。上课 10 分钟后自动调暗，下课前 5 分钟恢复。间隔不超过 20 分钟的连堂课中途不亮屏。

> 宿舍共用时，能接触屏幕的人也能控制已连接的米家设备。建议只授权需要共享的设备。

---

Android 7.0+ · Jetpack Compose · Material 3 · Android 12+ 壁纸动态取色

演示图使用 1280 × 720 测试数据渲染。 [构建与验证](docs/GUIDE.md#构建与验证) · [发布流程](docs/RELEASES.md) · [第三方致谢](THIRD-PARTY-NOTICES.md)
