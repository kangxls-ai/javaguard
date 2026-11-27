# 一次快速探索的原始结果

环境：Windows、JDK 21.0.12.1、Intel Xeon Platinum 8160，JMH 1.37，单线程，两个独立 JVM fork，固定堆 256 MiB。每个 fork 预热 2×500ms，测量 3×500ms。profile 按 original、fast、encrypted 顺序运行，后台负载和 CPU 频率没有被隔离控制。

| 方法 | 原始版本，ns/op | 仅私有成员重命名/调试移除，ns/op | 再开启字符串加密，ns/op |
|---|---:|---:|---:|
| numeric | 53.647 ± 7.420 | 54.275 ± 8.727 | 52.694 ± 4.299 |
| strings | 2.110 ± 0.220 | 1.887 ± 0.303 | 4709.108 ± 1010.549 |

表中 ± 是 JMH 在这些样本上的 scoreError（99.9% 置信区间半宽），不是“允许降速范围”。numeric 原始与 fast 均值相差约 1.17%，但区间明显重叠，**本次短测试没有分辨出稳定差异**；不能据此承诺恰好 1.17% 开销、证明绝对等速，或认定加密后的 numeric 变快。

strings 基准仅按变化输入返回四种字符串之一，计算量极小。当前每次命中的字符串解码会做 Base64、AES-GCM、构造字符串并 intern；加密组的 GC profiler 记录约 **4724 B/op** 分配，而原始/fast 组接近 0 B/op。这一极小路径约数千倍的时间差不能换算为整个应用的降速倍数。

原始 JSON 位于 [quick-windows-jdk21](quick-windows-jdk21/)，保留各 fork/iteration 原始分数、计时置信区间和 GC 数据。运行命令：

```text
mvn clean verify
mvn -f examples/performance/pom.xml clean package
java examples/performance/Compare.java --tool target/jar-guard.jar --quick
```

这些数据用于解释为什么性能优先配置默认关闭字符串加密；不是生产 SLA，也不是跨 JDK 或跨硬件的性能保证。正式评估应延长预热和测量、交换 profile 顺序并多次重跑，随后对实际业务 JAR 验证吞吐、尾延迟和分配。
