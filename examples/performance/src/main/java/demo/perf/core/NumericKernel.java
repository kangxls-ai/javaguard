package demo.perf.core;

/** Pure ordinary methods: no framework, reflection, I/O or allocation. */
public final class NumericKernel {
    private NumericKernel() { }
    public static long score(int seed) {
        long value = seed;
        for (int i = 0; i < 16; i++) value = mix(value + i);
        return value;
    }
    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }
}
