# LiteBox

LiteBox 是一款面向 Android QQ 和 TIM 的免费开源 Xposed 模块，提供聊天增强、群管理和本地自动化功能。

## 主要功能

- **消息工具**　防撤回、复读、长按复制、多选转发、提取视频音轨
- **简洁群管**　禁言、移出群成员、修改群名片、设置管理员和头衔
- **界面与通知**　精简聊天底栏、屏蔽动画、过滤群通知
- **图片与文件**　原图收发、拦截频闪动图、自定义图片摘要和下载目录
- **脚本与定时任务**　支持 BeanShell 脚本、自定义菜单、定时发消息和群打卡

## 项目结构

```mermaid
flowchart LR
    App("app<br/>Xposed 入口 · 原生界面<br/>脚本运行 · 任务调度")
    Engine("engine<br/>QQ 与 TIM 适配<br/>消息处理 · 群管理")
    Api("api<br/>宿主访问 · 事件回调<br/>共用界面组件")

    App -->|依赖| Engine
    Engine -->|依赖| Api

    style App fill:#e0f2fe,stroke:#0284c7,color:#0c4a6e
    style Engine fill:#ede9fe,stroke:#8b5cf6,color:#4c1d95
    style Api fill:#ccfbf1,stroke:#0d9488,color:#134e4a
```

[app 源码](app/src/main) · [engine 源码](engine/src/main) · [api 源码](api/src/main)

## 运行流程

```mermaid
flowchart TB
    Host(["QQ 或 TIM 主进程启动"]) --> Entry("Xposed 加载 LiteBox")
    Entry --> Config("读取本地设置")

    Config --> Hooks("适配宿主版本并注册 Hook")
    Config --> Scripts("加载当前账号的自启脚本")
    Config --> Timers("读取当前账号的定时任务")

    Hooks -->|消息或界面事件| Feature("执行已开启的功能")
    Scripts -->|触发脚本事件| Callback("调用脚本回调")
    Timers -->|计划时间到达| Task("执行已启用的任务")

    classDef boot fill:#e0f2fe,stroke:#0284c7,color:#0c4a6e
    classDef setup fill:#ede9fe,stroke:#8b5cf6,color:#4c1d95
    classDef action fill:#ccfbf1,stroke:#0d9488,color:#134e4a
    class Host,Entry,Config boot
    class Hooks,Scripts,Timers setup
    class Feature,Callback,Task action
```

[MIT 许可证](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md)
