# 第三方组件

社区版的 MIT 许可仅覆盖项目原创部分。以下项目由各自的作者维护，其原始声明继续适用。

- **BeanShell 3.0.0RC2** 位于 `app/src/main/java/bsh`，包括针对 Android 的类定义、解释器和兼容性调整。保留 [Apache 2.0 许可](app/src/main/resources/META-INF/BeanShell-LICENSE.txt)、[版权声明](app/src/main/resources/META-INF/BeanShell-NOTICE.txt) 和源文件头。项目主页为 [BeanShell](https://github.com/beanshell/beanshell)。
- **ASM** 随 BeanShell 提供，位于 `bsh/org/objectweb/asm`。保留[原许可及版权声明](app/src/main/resources/META-INF/ASM-LICENSE.txt)。
- **Xposed API 82** 为 `libs/XposedBridgeApi-82.jar`，仅作为编译接口，不会打入模块 APK。接口说明见 [Xposed API](https://api.xposed.info/)。文件 SHA-256 为 `f48c635f1c7469fdec0e00ad2ea0b7a6b2f5b55065784a35b7ca3a84615e8e25`。
- **Gradle Wrapper** 的许可文件位于 `gradle/wrapper/gradle-wrapper.jar` 内的 `META-INF/LICENSE`。

构建时由 Gradle 解析的运行依赖包括 Kotlin 标准库、AndroidX Annotation、[DexKit](https://github.com/LuckyPray/DexKit) 和 [dalvik-dx](https://github.com/JakeWharton/dalvik-dx)。测试依赖包括 AndroidX Test、JUnit 与 JSON-java。版本和依赖范围见各模块的 `build.gradle`。仓库不附带宿主应用。
