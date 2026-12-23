# AutoClicker for Android

没有广告和会员的安卓连点器。用系统的无障碍服务模拟点击，不需要 root，没有联网权限，不读取屏幕内容。

电脑版见 [AutoClicker](https://github.com/shengpeiyap/AutoClicker)。

## 功能（0.1.0）

- 悬浮控制条：开始、停止、添加点、删除点、关闭，可拖动。
- 多点连点：把圆点拖到目标上，每个点单独设置间隔（0.1 秒到 24 小时）。
- 点位、间隔和控制条位置自动保存。
- 熄屏或旋转屏幕时自动停止。

## 使用

1. 从 [Releases](https://github.com/shengpeiyap/AutoClicker-Android/releases) 下载并安装 APK，打开应用，开启无障碍权限。开关是灰色时：设置 → 应用 → 自动点击 → 右上角 ⋮ → 允许受限制的设置。
2. 按“显示悬浮控制条”，切到目标应用。
3. 按 ＋ 添加点并拖到位置上，点一下圆点设置间隔，按 ▶ 开始。

## 限制

- 只能点屏幕上正在显示的画面，不能后台点击。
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
