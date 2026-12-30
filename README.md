# 截图待办（snap-todo）

自动从手机截图里找出取件码、账单、票券、到期日和日程，生成待办并提醒。处理完可把原截图移到系统回收站。

**完全本地**：文字识别模型打包在安装包里，数据只存手机。`AndroidManifest.xml` 主动去掉了依赖库带来的联网权限，不要加回来。

- 支持 Android 11 以上，Kotlin + Compose
- 包名 `app.snaptodo`，上架前如需更换请尽早，上架后不能改

## 构建

用 Android Studio 打开本目录，或在命令行（需要 JDK 17 以上）：

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\corretto-17.0.21.1"
.\gradlew.bat testDebugUnitTest assembleDebug
```

安装包在 `app\build\outputs\apk\debug\app-debug.apk`。

## 代码（`app/src/main/java/app/snaptodo/`）

| 文件 | 作用 |
|---|---|
| `Parser.kt` | 识别规则和默认提醒时间；改规则要同步加 `ParserTest` |
| `Repo.kt` | 扫描截图、文字识别、去重、保存 |
| `Store.kt` | SQLite；改表结构要升版本号并写迁移 |
| `ScanWorker.kt` | 相册变化时在后台识别新截图 |
| `Reminders.kt` | 闹钟、通知、重启后恢复 |
| `MainActivity.kt`、`Ui.kt` | 入口与界面 |

## 已知限制

- 首次只扫描最近 7 天的截图。
- 部分国产系统会限制后台运行，此时打开应用才会补扫，提醒也可能延迟；需在系统里允许自启动。
- 提醒用不精确闹钟，可能晚几分钟。
- 识别规则只针对中文截图。
