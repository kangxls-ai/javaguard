# JarGuard 0.1：选择性 Java JAR 混淆工具

这是一个可运行、带源码和集成测试的第一版，参考 Allatori 公开功能方向自行实现，未使用 Allatori 的专有代码。基于 ASM 9.11.1 修改字节码，不需要业务源码。

**适合场景**：将 license 校验和核心算法放在独立普通 JAR 中，在打包 Spring Boot 应用之前处理该 JAR。它还不是经过大量真实项目验证的商业混淆器，不能承诺防破解。

**性能优先的默认行为**：`encryptStrings=false`，不注入解密辅助类或解密调用。对普通方法库，推荐保留公开门面、显式设置 `renamePrivate=true`，并移除调试信息；算法仍按原有指令执行。只有确认可接受额外开销的冷路径才显式启用字符串加密。详见 [性能说明与 JMH 对照](examples/performance/README.md)。

## 已实现的保护

| 能力 | 行为和边界 |
|---|---|
| 包/类选择 | `include`、`exclude` 支持 `*` 和 `**`，未命中类不做字符串和调试信息处理 |
| 字符串保护 | 可选，默认关闭；对方法中的非空 `LDC String` 使用 AES-128-GCM，运行时还原会增加计算与分配 |
| 私有成员重命名 | 可选，默认关闭；重写同一输入 JAR 内所有引用，包括 Lambda 方法句柄和内部类引用 |
| 调试信息处理 | 去除选中类的 SourceFile、SourceDebugExtension、行号、局部变量名和方法参数名 |
| 兼容性优先 | 保留类名、公开/受保护/包可见成员名称；资源和 SPI 文件保留；不改变类继承关系和分支结构 |
| 保留规则 | `keepMembers` 支持类内所有成员或指定名称的所有重载；不阻止该类字符串/调试处理 |
| 映射输出 | 输出私有成员映射和处理计数，不含原始字符串；应作为内部构建资产保存 |
| 签名保护 | 默认拒绝签名 JAR；显式选择移除签名后必须重新签名 |
| 文件保护 | 不覆盖输入；默认也不覆盖已有输出/映射；转换失败不发布半成品 JAR |

**AES 密钥随密文一起分发，运行时可恢复。这里是字符串混淆，不是保密存储。** `intern()` 用于保持常量字符串引用相等语义，因此解密结果会进入字符串池。当前实现不缓存解密结果，热点路径每次执行会有密码运算和分配开销，应对真实业务压测并收窄 include 范围。

## 快速开始

工具运行需要 JDK 17+。从 GitHub 克隆后先执行 `mvn clean verify`，生成的 `target/jar-guard.jar` 包含 ASM 依赖。该命令也会运行全部集成检查和完整 demo。

```text
git clone https://github.com/kangxls-ai/javaguard.git
cd javaguard
mvn clean verify
```

**[完整 Demo 教程](examples/demo/README.md)** 包含发行端密钥生成、license 签发、客户端业务调用、选择性混淆、授权拒绝用例、反射保留规则、字节码对照及 Spring Boot 集成参考。

Windows 没有 Maven 时可执行 `./build.ps1 -Test`，然后 `java examples/demo/DemoRunner.java --tool jar-guard.jar`。以下命令中的 `jar-guard.jar` 使用根目录 PowerShell 构建产物；Maven 构建请替换为 `target/jar-guard.jar`。

1. 复制 `guard.properties.example` 为 `guard.properties`。
2. 将 `input`、`output` 和包规则改为自己的路径和类名。
3. 执行：

```powershell
java -jar jar-guard.jar --config guard.properties
```

例如：

```properties
input=business.jar
output=business-protected.jar
mapping=business.mapping.txt
include=com.acme.license.**,com.acme.algorithm.**
exclude=com.acme.license.dto.**,com.acme.license.config.**
encryptStrings=false
stripDebug=true
renamePrivate=false
keepMembers=com.acme.license.ReflectionModel#*,com.acme.license.Verifier#loadFromConfig
stripSignatures=false
overwrite=false
```

配置文件使用 UTF-8。相对路径基于**配置文件所在目录**。Windows 路径请使用 `/`（properties 将反斜杠视为转义符）。`**` 可跨包路径，`*` 不跨包路径，例如 `com.acme.license.**` 包含该包和子包。内部类匹配名称含 `$`，如 `com.acme.Verifier$*`。没有匹配类时直接失败，避免误以为已保护。

先保持 `renamePrivate=false` 验证业务，再对已审计的普通业务类开启它。不要把整个第三方依赖目录一并送入混淆器。

## 构建与验证

Windows PowerShell：

```powershell
./build.ps1 -Test
```

脚本从 Maven Central 下载 ASM 并校验仓库提供的 SHA-256，然后生成可独立运行的 JAR。构建需要 JDK 17+ 的 `java`、`javac`、`jar` 在 PATH 中。下载需要网络。

也提供 Maven 配置：

```text
mvn clean package
java -jar target/jar-guard.jar --config guard.properties
```

集成测试动态编译 Java 8、Java 17 目标字节码，比较处理前后行为，并通过 `java -Xverify:all` 运行。覆盖内部类跨类私有访问、Lambda 方法引用、中文/空字符/孤立代理字符、字符串引用相等、异常处理、Serializable、反射保留规则、运行时注解、SPI、资源保留、签名移除和不支持输入的拒绝处理。测试不代表已覆盖所有框架或全部 JDK。

辅助运行时类编译为 Java 8 字节码；不会改变原业务类目标版本。目前实际执行验证的 JVM 为 JDK 21，尚未在真实 JDK 8 和 JDK 17 上运行。支持输入至少需要目标 JVM 能读取原类版本并支持 AES/GCM。

license 示例单独验证：

```powershell
javac --release 17 -encoding UTF-8 -d build/license examples/license/LicenseVerifier.java examples/license/LicenseIssuer.java examples/license/LicenseSelfTest.java
java -Xverify:all -cp build/license dev.jarguard.examples.license.LicenseSelfTest
```

## 兼容性限制：接入前必须了解

- **只接受普通 thin JAR**。Spring Boot 嵌套 JAR、WAR 布局、multi-release JAR 和 module-info.class 会被拒绝。先保护业务模块，再由原工程重新打包；不要直接改最终 boot JAR。
- 不支持类名/包名/非私有方法重命名、复杂控制流混淆、虚拟机保护、增量映射、异常堆栈反混淆、资源加密、动态自校验。映射文件不是完整堆栈还原工具。
- 方法内普通字符串之外的**字段 ConstantValue、注解值、注解默认值、invokedynamic 字符串拼接模板、ConstantDynamic 内部常量、资源文本**不加密；空字符串和超过 24000 个 UTF-16 代码单元的字符串跳过。后者会写入映射报告。不要宣称所有字符串已隐藏。
- 运行时注解类、含 native 方法的类、枚举、接口和 record 不参与私有成员重命名；有普通运行时注解的成员也保留名称。这只是保守启发式，无法穷尽所有框架、class-retention 注解或类型注解规则。
- 序列化字段、`serialVersionUID`、`serialPersistentFields` 及常见序列化回调保留；对未知外部父类/接口，保守保留字段。动态代理、Kotlin 元数据、JNI、Jackson、Hibernate、Spring 私有方法、脚本及反射仍需配置保留规则或不启用重命名。
- `stripDebug=true` 也会移除方法参数名，**可能影响依赖参数名称的 Spring 注入/MVC 绑定**。可用显式注解名称、排除框架入口类或设置 `stripDebug=false`。
- 私有成员映射只更新输入 JAR 内字节码引用，不改其他 JAR 或资源里的成员名。若其他模块通过反射调用，需要保留对应名称。
- 不重新计算控制流帧，因为字符串替换前后对原有帧的栈效果一致；不注入分支。方法接近 JVM 64 KiB 上限时仍可能因增加调用指令而超过限制，转换会失败，不输出不完整 JAR。
- 输出使用随机密钥和辅助类名，不是可重复构建。重新发布应保存当前版本映射和输入/输出校验值。
- 输出不保持原 JAR 的 ZIP 元数据、压缩布局和签名。`META-INF/INDEX.LIST` 会移除。非签名资源内容保留，但 manifest 可能重新序列化。
- 对象解码、缓存行为、授权失败路径和算法性能需要你自己的回归测试。本工具不自动执行客户业务 JAR，因为无法猜测其安全启动方式和所需环境。

## License 防护如何落地

`examples/license` 提供一个独立的 Ed25519 签发/验签示例（Java 17+）：

- **发行端**：`LicenseIssuer` 用私钥签署固定二进制格式，绑定 license ID、产品、签发时间、到期时间、功能集合。签名覆盖完整 payload。
- **客户端**：`LicenseVerifier` 接受来自受信任配置的公钥，先验签，再解析有长度限制的 payload，检查格式、产品、功能和时间。它返回授权权益对象；业务必须使用其中的功能约束。
- **测试**：`LicenseSelfTest` 在内存中临时生成测试密钥，验证合法授权，以及内容篡改、签名篡改、错误产品、越权功能、到期边界、未来签发时间、错误密钥、非法格式、超长输入和尾随数据的拒绝行为。示例不保存生产密钥。

签发器、生产私钥、密钥库口令不能放进交付给客户的程序，也不要把它们塞进待混淆 JAR。公钥本来就可以公开；重点是不能让客户端伪造授权签名，及增加客户端绕过业务约束的成本。算法名称固定，不能从不可信 license 中选择算法、公钥或“跳过校验”开关。

使用真实授权系统时，应把 issuer 放在独立受控服务中，用 KMS/HSM 或等效受控密钥存储管理私钥；规划密钥轮换、授权撤销及审计。当前示例不含存储、客户门户、租户模型、设备绑定、续期、联网撤销或容灾逻辑。

**离线客户端无法可靠阻止本机时钟回拨，也无法阻止拥有运行环境控制权的人修改验签或业务调用路径。** 文件自校验、公钥验签代码和本地 native 库本身都可能被修改。需要更强约束时，把关键权益判定或不可替代的运算放到服务端，使用绑定产品、客户/设备和有效期的短期授权租约；考虑断网宽限期与可用性。不能把“启动时一个 boolean 校验通过”当作完整授权架构。

推荐接入顺序：整理独立 license/算法模块 → 完整公钥验签和权益检查 → 选择性字符串/调试处理 → 真实应用回归与性能测试 → 逐步开启私有成员重命名 → 重新签名 → Spring Boot/安装包打包 → 归档映射与校验值。

## 参考资料与依赖

- [Allatori 公开功能](https://allatori.com/features.html) 与 [配置文档](https://allatori.com/doc.html)：仅参考功能设计，不声称达到其保护能力。
- [ASM 官方网站](https://asm.ow2.io/)：字节码框架，BSD 许可；第三方许可见 `THIRD-PARTY-NOTICES.txt`。
- [Java 17 Signature API](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/security/Signature.html) 与 [标准算法名称](https://docs.oracle.com/en/java/javase/17/docs/specs/security/standard-names.html)：license 示例使用 JDK 自带 Ed25519 实现。
