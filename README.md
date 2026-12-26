# LiteBox 社区版

LiteBox 是一个面向 Android QQ 和 TIM 的免费 Xposed 模块。你可以在聊天中长按消息处理文字、图片和语音，点击头像管理群成员，也可以用本地 BeanShell 脚本和定时任务扩展功能。设置使用 Android 原生界面，无需注册 LiteBox 账号或自行部署后台。

[功能一览](#功能一览) · [安装与使用](#安装与使用) · [项目结构](#项目结构) · [从源码构建](#从源码构建) · [脚本开发文档](docs/脚本开发文档.md)

## 功能一览

| 分类 | 可以做什么 |
| --- | --- |
| 聊天消息 | 防撤回、折叠异常长文本、发送小表情、回复时移除自动 @、自定义输入框提示 |
| 长按消息 | 修改本机显示的文本、复制文字与卡片、回应表情、提取视频音轨、查看图片链接、转发给好友或群聊 |
| 简洁群管 | 点击头像或灰字打开菜单，复读、撤回、艾特、改群名片、禁言、踢出、设置管理员与头衔 |
| 界面 | 精简聊天底栏、恢复旧版设置和动态、过滤聊天动画、隐藏部分推荐、在 TIM 显示聊天头像 |
| 图片与文件 | 拦截频闪动图、加载和发送原图、自定义图片摘要、调整图片比例、上传安装包时自动命名、指定下载目录 |
| 通知与系统 | 过滤群通知、拦截 QQ 电话、使用系统浏览器、开启平板模式，另有小米录屏上岛适配 |
| 本地脚本 | 编辑和运行 BeanShell，订阅消息与会话事件，添加自定义菜单，按账号自动启动，导入导出 ZIP |
| 定时任务 | 按单次、每天或每周安排消息、群打卡、资料点赞和脚本执行，支持暂停、手动执行和 JSON 备份 |

[功能目录](engine/src/main/java/cn/lzlnb/litebox/engine/LocalSettings.kt) 共定义 37 个基础开关，QQ 和 TIM 分别展示适用的项目。群管理操作需要当前账号具备相应的群权限。

## 安装与使用

适用于 Android 9 及以上。适配目标为 QQ 9.0.65–9.3.85+ 和 TIM 4.0.97+，具体入口和功能随宿主版本而异。

> 社区版与完整版使用相同包名 `cn.lzlnb.litebox`，无法在同一 Android 用户下并存。签名不同时不能直接覆盖安装。切换前请先备份数据。

1. [从源码构建](#从源码构建)并安装调试版 APK，或使用自己签名的发行版。
2. 在 LSPosed 中启用 LiteBox，按需勾选 QQ 或 TIM，然后完整重启对应应用。
3. 在 QQ 或 TIM 设置页或首页加号菜单中打开 **LiteBox**。桌面图标可查看模块说明和功能清单。
4. 各项功能默认关闭。点按功能行切换开关，带有“编辑”的项目可以设置参数。平板模式需要完整重启宿主后生效。

使用小米录屏上岛时，还需在作用域中勾选小米屏幕录制。该功能要求 Android 13 及以上、设备原生支持并允许录屏应用发送通知。

QQ 和 TIM 的配置相互独立。同一宿主内的账号共用基础开关和脚本文件，分别保存撤回记录、脚本自动启动设置、脚本键值数据和定时任务。停用模块不会自动删除宿主中的本地文件。

## 头像菜单与长按消息

在宿主中打开 **LiteBox → 消息**，按需开启这两项。开关相互独立，默认关闭。模块不收取费用，群操作仍受宿主身份和群规则限制。

- **简洁群管**。点击消息头像，查看资料、复制号码或昵称、复读、拍拍、点赞、私聊、艾特、查看艾特对象、撤回或删除本机记录。长按复读或拍拍可设置次数。在该开关的“设置”中可分别选择单击头像、双击头像和点击灰字。开启图文后，选中的图片会先插入输入框，编辑好文字后再发送。
- **群管理**。群主和管理员可对有权限管理的成员禁言、解禁或踢出，可切换全体禁言。群主还可调整管理员、设置头衔。踢出时可选拒绝再次加入。身份或群状态变化后请重新打开菜单，已提交的操作请在群内核对。
- **长按消息工具**。长按一条消息，选择“消息工具”。提供修改文本、回应表情、在线美女、提取音频、视频主页、图片外显、图片链接、好友装扮、图片加解、上传头像、克隆头像、卡片代码、原始消息、声聊语音和消息转发。还可复制文字、卡片内容和查看时间。修改文本仅影响本机当前进程，清空后保存可恢复。
- **使用条件**。普通图片链接来自宿主，可能过期。好友装扮仅跳转到 QQ 自带页面。“在线美女”由用户点击后打开 [公开网页](https://lzlnb.cn/sp.html)。提取音频会按提示将缓存视频的音轨作为语音发送到原聊天。图片加解用于兼容旧版图片，不适合保护隐私。转发可跨好友和群聊多选，切换搜索词保留选择，提交前请核实完整名单。
- **宿主差异**。回应表情仅适用于 QQ 群聊。声聊语音需群语音消息。图片、语音、资料和管理操作依赖当前宿主适配和媒体缓存，TIM 和不同 QQ 版本支持范围可能不同。

## 本地脚本与定时任务

脚本在宿主进程内运行，请先审查正文和附带文件，只运行可信脚本。

登录后开启模块总开关，从宿主内的 **LiteBox → 工具** 打开“本地脚本”或“定时任务”。社区版使用自己的本地存储，不会读取完整版的脚本、账号配置和任务。

- 导入脚本包后先检查代码和附带文件。只需运行一次时用编辑器里的“运行当前代码”，持续监听事件时选择“加载脚本”。开启自动启动后，脚本会在下次登录相应账号时加载。
- 新建任务时可搜索并多选好友或群，或直接填写号码。选“执行脚本”时指定一份已保存的脚本。按北京时间设置执行时间，新任务默认暂停。保存后检查详情，再启用。暂停期间也可以点“立即执行一次”，会真正执行且保留原计划。
- 修改脚本正文或辅助脚本后，需要重新确认自动启动，并编辑、保存引用该脚本的任务。已执行或结果不明的任务不会自动重试。切换账号、暂停或删除任务无法撤回已经提交的操作。
- 执行依赖对应宿主主进程存活、当前账号在线和模块开启。设备休眠、后台限制和系统闹钟权限都可能导致延迟。重启后跳过错过的时间，运行中延迟超过两分钟也会跳过。请在任务详情核对实际结果。
- 每个账号最多 100 项任务。任务备份为 JSON，含接收对象和消息正文，请妥善保管。导入会追加为暂停状态，脚本请另行导出 ZIP。导入后请检查对象、时间和脚本内容，再手动启用。

## 项目结构

工程包含三个 Android 模块。`app` 依赖 `engine`，`engine` 通过 `api` 定义的接口访问宿主。

```text
LiteBox/
├── app/
│   ├── src/main/          Xposed 入口、原生设置、脚本运行环境与任务调度
│   └── src/androidTest/   Android 界面和运行流程测试
├── api/src/main/          宿主访问接口、运行时契约、共用界面组件
├── engine/
│   ├── src/main/          功能目录、宿主适配、消息处理和定时规则
│   └── src/test/          功能逻辑与边界条件单元测试
├── docs/                  脚本开发文档和示例
├── gradle/wrapper/        Gradle Wrapper
├── libs/                  仅编译时使用的 Xposed API
├── build.gradle           Android 构建插件版本
└── settings.gradle        模块注册与依赖仓库
```

| 想了解的部分 | 从这里开始 |
| --- | --- |
| 模块如何启动 | [Entry.java](app/src/main/java/cn/lzlnb/litebox/shell/Entry.java) 筛选宿主主进程，[CommunityBootstrap.kt](app/src/main/java/cn/lzlnb/litebox/shell/CommunityBootstrap.kt) 初始化引擎、菜单和本地工具 |
| 功能如何注册 | [LocalSettings.kt](engine/src/main/java/cn/lzlnb/litebox/engine/LocalSettings.kt) 定义开关和参数，[BusinessEngine.kt](engine/src/main/java/cn/lzlnb/litebox/engine/BusinessEngine.kt) 组织功能安装 |
| 宿主如何适配 | [HookAccess.java](api/src/main/java/cn/lzlnb/litebox/api/HookAccess.java) 定义访问接口，[Hook_utils.java](engine/src/main/java/cn/lzlnb/litebox/engine/Hook_utils.java) 封装查找和调用，[HostDiscovery.java](engine/src/main/java/cn/lzlnb/litebox/engine/HostDiscovery.java) 负责方法定位与缓存 |
| 长按消息和群管 | [MessageBindings.kt](engine/src/main/java/cn/lzlnb/litebox/engine/MessageBindings.kt) 与 [ChatTools.kt](engine/src/main/java/cn/lzlnb/litebox/engine/ChatTools.kt) 接入宿主，[MessagePanel.kt](engine/src/main/java/cn/lzlnb/litebox/engine/MessagePanel.kt) 检查操作对象与群身份，[MessagePage.kt](app/src/main/java/cn/lzlnb/litebox/shell/MessagePage.kt) 展示菜单 |
| 脚本与定时任务 | [LocalScripts.kt](app/src/main/java/cn/lzlnb/litebox/shell/LocalScripts.kt) 管理脚本会话，[TimerBook.kt](engine/src/main/java/cn/lzlnb/litebox/engine/TimerBook.kt) 计算计划时间并记录执行状态，[ScheduledTasks.kt](app/src/main/java/cn/lzlnb/litebox/shell/ScheduledTasks.kt) 调度任务 |

## 从源码构建

仓库提供源代码、测试、文档和构建所需的工具与接口。请在本地构建 APK，签名文件和本机配置请保留在仓库外。

使用 JDK 21、Android SDK Platform 36、Build Tools 36.0.0。设置 `ANDROID_HOME` 或在本地 `local.properties` 配置 `sdk.dir`。首次构建需要下载 Gradle 和 Maven 依赖。

Windows PowerShell

```powershell
.\gradlew.bat :app:assembleDebug :engine:testDebugUnitTest
.\gradlew.bat :app:lintDebug :engine:lintDebug :api:lintDebug
.\gradlew.bat :app:assembleRelease
```

macOS 或 Linux 使用 `./gradlew` 替换 `.\gradlew.bat`。

- 调试包在 `app/build/outputs/apk/debug/app-debug.apk`，使用构建机器的 Android 调试签名。
- 未签名发行包在 `app/build/outputs/apk/release/app-release-unsigned.apk`。分发时请使用自己的签名，保管好密钥并在升级时沿用。
- 设备测试位于 `app/src/androidTest`。仅在隔离环境中运行，避免影响已安装同包名应用的设备。

## 许可

本项目原创代码采用 [MIT 许可证](LICENSE)。第三方组件保留原许可，见[第三方说明](THIRD_PARTY_NOTICES.md)。
