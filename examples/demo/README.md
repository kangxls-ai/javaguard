# 完整 Demo：授权业务 JAR 的混淆与验证

这个 demo 模拟一个收费报价模块：单价 99.00 元，数量达到 10 时享受 95 折。调用报价功能需要产品 `javaguard-demo` 的 `pricing` 授权。我们将算法包与 license 验签包混淆，保持入口类名称和调用方式不变。

运行器使用 JDK 自带的 `javac`、`jar`、`java` 和 `javap`，不依赖 Bash、PowerShell 或第三方测试框架。所有应用运行命令都带 `-Xverify:all`。

## 1. 一条命令完成全流程

环境要求：完整 JDK 17+，Maven 3.9+，首次下载依赖需要网络。从仓库根目录运行：

```text
mvn clean verify
```

该命令会先执行 66 项混淆器集成检查，再打包工具，最后执行本 demo（包含 13 项 license 单独检查和端到端断言）。

注意：这个功能演示**显式启用了字符串加密**，用于展示全部已有能力。工具现在默认关闭字符串加密；若目标是普通方法库且优先保持性能，请使用 [性能优先配置和 JMH 对照](../performance/README.md)。

如果工具已构建，可单独运行：

```text
java examples/demo/DemoRunner.java --tool target/jar-guard.jar
```

Windows 没有安装 Maven 时：

```powershell
./build.ps1 -Test
java examples/demo/DemoRunner.java --tool jar-guard.jar
```

运行器不会修改源文件或删除上一次结果。每次在 `build/demo-随机数字/` 创建新目录，将成功完成的目录写入 `build/latest-demo.txt`。生成的私钥、license、日志、映射和 JAR 都被 Git 忽略，不会提交到仓库。

正常过程会显示：

```text
1/6 Compile separate client and issuer
2/6 Generate temporary demo keys and signed licenses
3/6 Obfuscate only algorithm and license packages
4/6 Compare successful quotes and reject invalid licenses before/after
5/6 Inspect bytecode, mapping and retained reflection name
6/6 Demonstrate why reflection keep rules matter
PASS ... end-to-end assertions, plus 13 license checks
```

## 2. 源码结构和职责

```text
examples/
  license/
    LicenseIssuer.java       # dev.jarguard.examples.license；发行端签发
    LicenseVerifier.java     # 同包；客户端验签与权益约束
    LicenseSelfTest.java     # 正常及异常授权检查，不打入客户端 JAR
  demo/
    DemoRunner.java          # 编译、签发、混淆、调用、检查的自动化运行器
    guard.properties        # 此 demo 使用的混淆规则
    issuer/src/demo/issuer/LicenseCli.java
    client/src/demo/app/BusinessApp.java
    client/src/demo/core/PricingEngine.java
    client/src/demo/core/QuoteFormatter.java
```

`DemoRunner` 将发行端和客户端编译到不同目录。客户端只编译验签器、业务入口、报价算法和格式化代码；发行端只编译签发器和签发 CLI。`LicenseSelfTest` 使用独立的第三个编译目录，避免混入客户软件。

`LicenseVerifier` 返回包含客户授权 ID、产品、时间和功能集合的 `Entitlement`。业务入口在调用算法前要求 `javaguard-demo` 和 `pricing`。增加新收费操作时，应在相应业务边界检查其功能授权；不要仅在启动时缓存一个可随意绕过的全局布尔开关。

## 3. 生成的文件

```text
build/demo-.../
  issuer-data/
    private.der              # PKCS#8 测试私钥，只属于发行端
    public.der               # X.509 公钥，复制进客户端资源
    other-private.der        # 用于错误密钥测试
    other-public.der
  client-classes/             # 含 license/trusted-public.der
  issuer-classes/
  test-classes/
  licenses/
    valid.license
    expired.license
    wrong-product.license
    no-feature.license
    wrong-key.license
    tampered.license
    malformed.license
    oversized.license
  business.jar               # 原始客户端 JAR
  business-protected.jar     # 应交付的混淆客户端 JAR
  business.mapping.txt       # 内部保留，不交付给客户
  guard.properties
  before-javap.txt
  after-javap.txt
  successful-output.txt
  summary.txt                # 每项断言与输入/输出 SHA-256
  command-*.log              # 各个子进程的输出
  business-without-keep.jar  # 故意删除保留规则的失败示例，不应交付
```

没有 `missing.license` 文件：运行器故意使用不存在的路径检查失败处理。`business-protected.jar` 的内容会自动检查，保证没有签发器、测试类、license token 和私钥，且包含受信任公钥资源。

以上测试私钥没有加密，只用于本地演示。生产环境应使用受控签发服务及密钥存储，不应直接部署这个 CLI 作为完整授权平台。

## 4. 手工调用混淆前后的客户端

PowerShell：

```powershell
$demoPath = Get-Content build/latest-demo.txt
java -Xverify:all -jar "$demoPath/business.jar" "$demoPath/licenses/valid.license" 12
java -Xverify:all -jar "$demoPath/business-protected.jar" "$demoPath/licenses/valid.license" 12
```

Linux/macOS：

```bash
demoPath="$(cat build/latest-demo.txt)"
java -Xverify:all -jar "$demoPath/business.jar" "$demoPath/licenses/valid.license" 12
java -Xverify:all -jar "$demoPath/business-protected.jar" "$demoPath/licenses/valid.license" 12
```

两个版本都应返回退出码 0，输出完全相同：

```text
LICENSE=demo-customer-001
TOTAL=CNY 1128.60
ENGINE=PRICING_ENGINE_READY
```

虽然 `PRICING_ENGINE_READY` 在运行输出中恢复，但运行器会检查它已从混淆后的 `PricingEngine.class` 常量池中移除。字符串保护增加静态分析成本，不保证运行时字符串保密。

自动对照覆盖数量 1、9、10、12、10000，其中 9/10 检查折扣分界，12 的预期金额明确为 1128.60。数量 0 应在混淆前后都得到 `BUSINESS_ERROR` 和退出码 3。

## 5. 手工签发一份新授权

先完成自动 demo，然后使用它生成的**测试私钥**签发新文件。CLI 使用 `CREATE_NEW`，不会覆盖已有密钥或 license，请使用新文件名。

```powershell
$demoPath = Get-Content build/latest-demo.txt
$issued = [DateTimeOffset]::UtcNow.AddSeconds(-10).ToString("yyyy-MM-dd'T'HH:mm:ss'Z'")
$expires = [DateTimeOffset]::UtcNow.AddDays(30).ToString("yyyy-MM-dd'T'HH:mm:ss'Z'")
java -cp "$demoPath/issuer-classes" demo.issuer.LicenseCli issue `
  "$demoPath/issuer-data/private.der" "$demoPath/licenses/new-customer.license" `
  customer-002 javaguard-demo $issued $expires "pricing,export"
java -Xverify:all -jar "$demoPath/business-protected.jar" "$demoPath/licenses/new-customer.license" 12
```

Shell 如将 `pricing,export` 分割为多个参数，请加引号 `"pricing,export"`。CLI 的完整参数为：

```text
keygen <private.der> <public.der>
issue <private.der> <out.license> <id> <product> <issued-ISO> <expires-ISO> <feature1,feature2>
```

token 格式为 `Base64URL(payload).Base64URL(Ed25519签名)`。payload 含固定格式标识、授权 ID、产品、签发时间、到期时间、功能集合；验签器使用客户端预置的受信任公钥，不接受 token 自带公钥或算法。当前示例只使用一个受信任公钥，生产系统需要另行设计轮换机制。

## 6. 拒绝非法授权

将下面的文件逐一传给 `business.jar` 和 `business-protected.jar`，结果都应为 `LICENSE_REJECTED`，退出码 2。

| 文件 | 拒绝原因 |
|---|---|
| `expired.license` | 已到期 |
| `wrong-product.license` | 签名合法，但产品不匹配 |
| `no-feature.license` | 签名合法，但没有 pricing 功能 |
| `wrong-key.license` | 用另一份私钥签发，不能由受信任公钥验证 |
| `tampered.license` | 修改 payload 一个字节但保留原签名 |
| `malformed.license` | token 结构错误 |
| `oversized.license` | 超过客户端允许的文件大小 |
| `missing.license` | 文件不存在 |

```powershell
java -Xverify:all -jar "$demoPath/business-protected.jar" "$demoPath/licenses/tampered.license" 12
$LASTEXITCODE # 2
```

“篡改仍被拒绝”和“本地校验无法被修改”是不同的目标。此 demo 验证前者；拥有客户端执行环境控制权的人仍可修改验签代码、替换公钥或移除业务约束。离线程序还不能可靠解决系统时钟回拨、实时撤销和授权复制问题。

## 7. 混淆规则和效果检查

本 demo 的关键规则：

```properties
include=demo.core.**,dev.jarguard.examples.license.**
encryptStrings=true
stripDebug=true
renamePrivate=true
keepMembers=demo.core.QuoteFormatter#render
```

- `demo.app.BusinessApp` 不在选中包内，保持便于集成的入口。
- `PricingEngine` 的私有字段和 `applyTierDiscount`、`marker` 方法会重命名。公开 `quote`、`description` 名称保留。
- `QuoteFormatter.render` 虽然是私有方法，但通过 `getDeclaredMethod("render", ...)` 调用，需要保留名称。加密字符串不会自动修正反射指向。
- `LicenseVerifier` 的方法内字符串、调试信息及可重命名私有方法一起处理；嵌套权益 record 的名称和成员名称保留。
- 类名不变，因此 `javap` 使用原类名。映射文件只记录实际改名的私有成员。

```powershell
javap -p -c -l -classpath "$demoPath/business.jar" demo.core.PricingEngine
javap -p -c -l -classpath "$demoPath/business-protected.jar" demo.core.PricingEngine
Get-Content "$demoPath/business.mapping.txt"
```

无需安装反编译器即可对比私有方法名、行号表和字符串解密调用；自动运行器也保存了两份 `javap` 输出。当前没有进行第三方反编译器对抗评估，不应把名称和字符串变化当成无法逆向的证明。

最后一步故意移除 `keepMembers`，生成 `business-without-keep.jar`。这个 JAR 使用合法 license 也会得到 `BUSINESS_ERROR: NoSuchMethodException`，退出码 3。**这是预期失败用例，用来说明保留规则为什么必要**；它不影响正常 `business-protected.jar` 的成功测试。

## 8. 接入自己的工程

1. 将 license 验签和算法收敛到普通业务模块，签发器保持独立。
2. 使用自己的产品 ID、功能点和受信任公钥；不要复用 demo 私钥。
3. 先用 `renamePrivate=false` 检查真实系统的功能与性能，再按反射、序列化、JNI 和框架规则逐步开启。
4. 对照处理前后的正常授权、拒绝路径、异常处理和热点性能。
5. 保存映射和构建哈希；完成混淆后重新签名并打包发布。

Spring Boot 的模块顺序和 Maven 配置参考见 [Spring Boot 接入说明](../../docs/spring-boot.md)。完整能力边界见 [项目 README](../../README.md)。

常见问题：`No classes matched` 表示包规则不匹配；`NoSuchMethodException` 优先检查反射保留规则；`LICENSE_REJECTED` 检查产品、功能、公钥和有效期；`Signed JAR` 表示需要显式处理原签名；最终 boot JAR 被拒绝时，应改为处理其中打包前的业务 thin JAR。
