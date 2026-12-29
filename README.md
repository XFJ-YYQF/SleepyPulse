# SleepyPulse

LSPosed 模块。从小米运动健康读取实时心率，按 Sleepy 的 `/api/device/set` 上报。

作用域只勾选 `com.mi.health`。在应用里填写服务器、密钥、设备 ID 和显示名称后保存。运动模式的心率比日常心率更实时。

```bash
./gradlew :app:assembleDebug
```

产物在 `app/build/outputs/apk/debug/`。GitHub Actions 也会上传同一份 APK。
