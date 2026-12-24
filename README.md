# AutoClicker for Android

没有广告和会员的安卓连点器。用系统的无障碍服务模拟点击，不需要 root，没有联网权限，不读取屏幕内容。

电脑版见 [AutoClicker](https://github.com/shengpeiyap/AutoClicker)。

## 功能（0.2.0）

- 悬浮控制条：开始、停止、添加点击、添加滑动、删除、关闭，可拖动。
- 点击、长按和直线滑动可以混合使用，每个动作单独设置间隔（0.1 秒到 24 小时）。
- 长按时间和滑动用时可设置（0.01 到 60 秒）。
- 滑动可以先按住起点再拖到终点（长按拖拽，需要 Android 8.0 以上）。
- 两种执行模式：独立计时（每个动作按自己的间隔重复），或顺序执行（按 1→2→3 一圈一圈做，每个动作做完后按设定的秒数等待）。
- 动作和控制条位置自动保存。
- 熄屏或旋转屏幕时自动停止。

## 使用

1. 从 [Releases](https://github.com/shengpeiyap/AutoClicker-Android/releases) 下载并安装 APK，打开应用，开启无障碍权限。开关是灰色时：设置 → 应用 → 自动点击 → 右上角 ⋮ → 允许受限制的设置。
2. 按“显示悬浮控制条”，切到目标应用。
3. 按 ＋ 添加点击，或按 ⇢ 添加滑动（从数字圆点滑向“终”圆点），拖到位置上；点一下圆点设置间隔和时间，按 ▶ 开始。

## 限制

- 只能点屏幕上正在显示的画面，不能后台点击。
- 动作一次执行一个，长按或滑动进行中，其他动作要等它结束。
- 你在点击进行中触摸屏幕，可能打断当次点击。
- 部分游戏禁止连点器，请自行确认规则。

## 构建

需要 Android Studio（或 JDK 17 以上和 Android SDK 36）。

```powershell
.\gradlew assembleDebug
```

APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

发布用的签名版本运行 `.\build-release.ps1`，APK 生成在 `dist/`。签名密钥保存在用户目录的 `AndroidKeys/`，不进仓库。

## 授权

本项目采用 MIT License，详见 [LICENSE](LICENSE)。
