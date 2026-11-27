# 验证记录

环境：Windows、JDK 21.0.12.1。工具和 license 示例以 `--release 17` 编译，注入的字符串辅助类以 `--release 8` 编译。

- 初始版本的 `build.ps1 -Test`：通过，56 项 JAR 集成检查、13 项 license 检查。
- 当前 Maven 3.9.11 `clean verify`：通过；新增性能优先默认值检查后共 66 项集成检查，由 exec 插件执行，Surefire 的 `Tests run: 0` 不代表未执行集成检查。Maven Shade 有 manifest 资源重叠提示，最终主类由 manifest transformer 设置。
- 新增的详细 demo 已集成到 Maven verify：37 项端到端断言及 13 项 license 检查通过。发行端、客户端和测试分别编译；使用真实签发 token 对普通业务 JAR 进行混淆前后对照。数量 1、9、10、12、10000 的业务输出一致；过期、错误产品、缺少功能、错误密钥、篡改、格式错误、超长及不存在的 license 均被两个版本拒绝。
- Demo 使用 `javap` 检查名称、常量池和调试信息，自动检查客户端 JAR 不含签发器、测试代码或私钥；删除反射保留规则时的预期失败也被断言。
- 独立 JMH 工程构建及 Compare --quick：通过。原始、性能优先及字符串加密三个版本在两个独立 JVM fork 中完成数值方法和字符串方法测量；数据和限制见 `examples/performance/results/README.md`，性能计时不作为功能测试的通过阈值。
- Java 8 和 Java 17 两组目标字节码测试均在当前 JDK 21 上执行；没有在真实 JDK 8/17 上运行。

license 端到端测试的签发器和私钥只用于本地测试。工具 JAR 不包含 license 示例、签发器或私钥。仓库不包含生成的测试密钥、license、映射、业务 JAR 或日志。Spring Boot 文档是配置参考，尚未验证真实 Spring Boot 应用。用户的真实业务 JAR 尚未提供，因此没有验证具体系统的框架兼容性、启动流程或性能，也没有做反编译器对抗评估。
