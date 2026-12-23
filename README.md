# 澎湃充电上限

修改小米澎湃 OS（HyperOS）手机管家「电池健康保护」充电上限的 Xposed 模块。

系统的上限固定为 80%，本模块可以把它改为 50%、55%、60%、65%、70% 或 75%。

## 要求

- Android 13 及以上的 HyperOS
- 手机管家的「电池保护」页面中有「电池健康保护」选项
- 支持 LibXposed API 101 及以上的 Xposed 框架

## 使用

1. 安装模块，在 Xposed 框架中启用，作用域为手机管家（`com.miui.securitycenter`）。
2. 重启手机。
3. 打开手机管家的「电池保护」页面，选择「电池健康保护」。
4. 在页面底部的「充电上限」中选择上限。选择「默认」则恢复为 80%。

上限只对「电池健康保护」生效，不影响其他充电保护模式。

## 构建

需要 JDK 17 及以上和 Android SDK。

```sh
./gradlew :app:assembleRelease
```

APK 输出到 `app/build/outputs/apk/release/`，使用本机的 debug 密钥签名。
