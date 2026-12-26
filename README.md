# LiteBox

LiteBox 是一款面向 Android QQ 和 TIM 的免费 Xposed 模块，提供聊天增强、群管理和本地自动化功能。

**本仓库仅开源 Android 客户端。** 客户端自带原生设置页，后端服务和 Vue 模块界面需自行开发。

功能引擎内置于 APK，目前只能随 APK 更新。若要通过自己的服务器远程更新引擎，还需自行实现服务端的功能包分发和客户端的下载、校验与加载。

## 主要功能

- **消息工具**　防撤回、复读、长按复制、多选转发、提取视频音轨
- **简洁群管**　禁言、移出群成员、修改群名片、设置管理员和头衔
- **界面与通知**　精简聊天底栏、屏蔽动画、过滤群通知
- **图片与文件**　原图收发、拦截频闪动图、自定义图片摘要和下载目录
- **脚本与定时任务**　支持 BeanShell 脚本、自定义菜单、定时发消息和群打卡

## 项目结构

```mermaid
flowchart TB
    Root([LiteBox]) --> Client("已开源 · Android 客户端")
    Root -.-> Custom("按需自行开发")

    Client --> App("app<br/>模块入口与原生设置")
    Client --> Engine("engine<br/>功能实现与宿主适配")
    Client --> Api("api<br/>公共接口与界面组件")
    Custom -.-> Extra("后端服务<br/>Vue 模块界面<br/>客户端远程更新逻辑")

    classDef source fill:#e0f2fe,stroke:#0284c7,color:#0c4a6e
    classDef extra fill:#fff7ed,stroke:#ea580c,color:#7c2d12,stroke-dasharray:5 3
    class Client,App,Engine,Api source
    class Custom,Extra extra
```

客户端模块依赖　[app](app/src/main) → [engine](engine/src/main) → [api](api/src/main)

## 运行流程

```mermaid
flowchart TB
    Local(["当前客户端 · 随 APK 更新"]) --> Build("三个模块打包成一个 APK")
    Build --> Entry("QQ 或 TIM 启动时<br/>Xposed 加载 LiteBox")
    Entry --> Run("按本地配置启动内置引擎<br/>处理消息、脚本和定时任务")

    Remote(["远程更新示例 · 需自行实现"]) -.-> Publish("后端发布已签名的功能包")
    Publish -.-> Download("客户端检查版本<br/>有更新时下载功能包")
    Download -.-> Apply("校验签名和版本兼容性<br/>通过后加载新版引擎")

    classDef source fill:#e0f2fe,stroke:#0284c7,color:#0c4a6e
    classDef extra fill:#fff7ed,stroke:#ea580c,color:#7c2d12,stroke-dasharray:5 3
    class Local,Build,Entry,Run source
    class Remote,Publish,Download,Apply extra
```

## 免责声明

LiteBox 是独立开发的第三方 Xposed 模块，与腾讯官方无隶属关系。它会在 QQ 或 TIM 运行时改变部分功能的行为，可能导致应用异常或数据丢失。

[《QQ 软件许可及服务协议》](https://ti.qq.com/agreement/index.html) 第 8.2.2 条和第 8.3 条涉及第三方插件的制作、发布与使用。违规可能导致功能受限或封号。请遵守适用法律和平台协议，尊重他人隐私。

本项目按现状提供，不保证兼容性或稳定性。请自行评估风险并备份重要数据。

[MIT 许可证](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md)
