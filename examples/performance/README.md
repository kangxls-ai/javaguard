# 性能优先：普通方法库与 JMH 对照

目标是保留调用速度，同时隐藏部分业务语义线索。适合 `公开门面 → 私有业务方法` 的普通 JAR；框架通过公开 API 调用，不混淆框架自身或依赖反射的复杂对象模型。

## 不同操作的成本

| 操作 | 是否新增运行时计算 | 本项目的选择 |
|---|---|---|
| 私有成员重命名 | 不新增指令或解码步骤 | 普通方法库显式开启；公开 API 保留 |
| 移除调试信息 | 不新增业务计算 | 默认开启；会失去行号、参数名等诊断信息 |
| 字符串加密 | 每次命中字符串执行 Base64、AES-GCM、字符串构造和 intern | 默认关闭；只有显式配置 true 才启用 |
| 控制流扰动/虚拟机保护 | 通常涉及额外指令或间接调用 | 当前工具未实现，也不纳入性能优先方案 |

关闭字符串加密时，输出没有 JarGuard 解密辅助类。原有方法调用仍是普通 JVM 调用，没有代理、Java Agent、自定义类加载器或 JNI 跳转。

名称和调试信息处理通常不会造成可观测的稳态吞吐下降，但不能保证任何机器、负载与 JVM 上的计时数值绝对相等。JIT 编译、代码布局、GC、CPU 频率和并行系统任务都会产生差异。混淆器当前每次都重写类文件，加载阶段的微小差异也不应被表述为数学意义的零开销。

## 推荐配置

复制此目录的 `guard.properties.example`，修改输入文件和包名：

```properties
input=business.jar
output=business-protected.jar
mapping=business.mapping.txt
include=com.acme.core.**,com.acme.license.**
encryptStrings=false
stripDebug=true
renamePrivate=true
keepMembers=
```

工具层面的 `renamePrivate` 仍默认 false，避免误伤未经审计的反射使用；这里对普通方法库明确开启。如果某个私有方法通过字符串名称查找，加入 keepMembers，或将它排除。公开门面和类名保持不变，方便被 Spring、其他框架或普通 Java 工程直接调用。

名称混淆和调试信息移除会降低语义可读性，但仍可反编译算法结构。这正是该配置在保护效果与运行成本之间的取舍；它不引入额外密码运算。

## 使用 OpenJDK JMH 测量

独立 benchmark 工程使用 [OpenJDK JMH](https://github.com/openjdk/jmh)，启用注解处理器以生成测试入口。默认独立 JVM fork=2、预热 3×1 秒、测量 5×1 秒、单线程、固定 256 MiB 堆，同时使用 GC profiler 记录分配量。

从仓库根目录执行：

```text
mvn clean verify
mvn -f examples/performance/pom.xml clean package
java examples/performance/Compare.java --tool target/jar-guard.jar
```

快速探索（缩短为预热 2×500ms、测量 3×500ms，仍使用两个 JVM fork）：

```text
java examples/performance/Compare.java --tool target/jar-guard.jar --quick
```

结果保存在 `build/performance-随机数字/`，目录路径写入 `build/latest-performance.txt`。benchmark 不纳入日常 `mvn verify`，避免在共享构建机上测量不稳定的性能数据，也避免把计时差异当成测试失败。

三份 JAR 依次使用同一组 JMH benchmark：

- `original.jar`：原始代码。
- `fast.jar`：仅指定核心包的私有成员重命名、调试信息移除。
- `encrypted.jar`：在 fast 基础上启用字符串加密。

benchmark 入口及 JMH 自身不在 include 范围内。`numeric` 测量变化输入的纯数值方法及其私有子方法；`strings` 测量根据输入返回四种不同字符串的普通方法。JMH 消费返回值，变化输入避免直接将整个算法当成常量折叠。调用开销也计入结果，不能直接视作所有实际算法的成本。

运行器还检查 fast JAR 没有解密辅助类、encrypted JAR 包含辅助类。每个 profile 保存 JMH 日志和 JSON，JSON 包含分数、单位、置信区间、原始各 fork/iteration 数据和 `gc.alloc.rate.norm`（B/op）。

PowerShell 提取平均值和分配量：

```powershell
$perfPath = Get-Content build/latest-performance.txt
foreach ($profile in @('original', 'fast', 'encrypted')) {
  $rows = Get-Content "$perfPath/$profile.json" -Raw | ConvertFrom-Json
  foreach ($row in $rows) {
    [pscustomobject]@{
      Profile = $profile
      Benchmark = $row.benchmark
      NsPerOp = $row.primaryMetric.score
      Error = $row.primaryMetric.scoreError
      BytesPerOp = $row.secondaryMetrics.'gc.alloc.rate.norm'.score
    }
  }
}
```

不同 profile 按顺序运行，系统温度和后台负载可能影响对比。应交换顺序、多次运行，在目标部署环境做完整预热并测试真实业务。快速结果只能解释这一环境下的趋势；特别是只有几纳秒的原始字符串访问，倍数可能很大，但不能据此宣称整个系统会慢相同倍数。置信区间重叠也不能证明两种实现绝对等速。

已记录一次 Windows/JDK 21 的快速探索，包含表格和原始 JSON，见 [结果与解释](results/README.md)。

## License 检查与算法热路径

Ed25519 验签属于授权业务本身的成本，与名称混淆成本不同。普通方法库可以在加载、安装或更新 license 时验签，保存验证过的不可变权益对象；业务入口继续检查功能和到期状态。不要为每条数值计算都重新解码并验签整个 token。缓存方案仍须处理到期、更新和撤销策略，不能因缓存而无限延长授权。

若需要额外隐藏少量 license 错误信息，可以把冷路径拆成独立类，只给该类启用字符串加密。当前工具一个配置内的字符串开关作用于所有选中类；要混用两种策略，可用两个不重叠的 include 范围依次处理两个不同输出 JAR。默认只保留最终产物，映射分别归档；不要把整个算法包都打开字符串加密。
