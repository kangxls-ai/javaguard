package demo.perf.core;

public final class StringKernel {
    private StringKernel() { }
    public static String label(int value) { return select(value & 3); }
    private static String select(int index) {
        return switch (index) {
            case 0 -> "pricing-authorized";
            case 1 -> "export-authorized";
            case 2 -> "algorithm-authorized";
            default -> "license-rejected";
        };
    }
}
