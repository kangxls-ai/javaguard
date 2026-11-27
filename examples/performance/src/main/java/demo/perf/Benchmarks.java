package demo.perf;

import demo.perf.core.NumericKernel;
import demo.perf.core.StringKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {"-Xms256m", "-Xmx256m"})
@Threads(1)
public class Benchmarks {
    private int sequence;
    @Benchmark public long numeric() { return NumericKernel.score(++sequence); }
    @Benchmark public String strings() { return StringKernel.label(++sequence); }
}
