package top.maplex.incisiontest.fixture;

/**
 * TabooLib#740 回归夹具：同名 {@code measure} 的多组重载。
 *
 * <p>刻意使用 Java 编写，保证每个重载的 JVM 描述符与源码一一对应（Kotlin 默认参数 / 装箱会改写签名）。
 * 方法体全部读写 private 字段并调用 private 方法，迫使 Incision 生成的伴生方法体必须正确处理私有访问；
 * 每个重载的返回值公式不同，任何「proceed 落到了别的重载」或「proceed 返回 null」都会被数值断言识破。</p>
 */
@SuppressWarnings("unused")
public class OverloadFixture {

    private int base = 100;
    private int calls;

    private int bump() {
        return ++calls;
    }

    public int calls() {
        return calls;
    }

    public int measure() {
        bump();
        return base;
    }

    public int measure(String s) {
        bump();
        return base + s.length();
    }

    public int measure(String s, int scale) {
        bump();
        return (base + s.length()) * scale;
    }

    public int measure(int n) {
        bump();
        return base + n * 2;
    }

    public int measure(String... parts) {
        bump();
        int total = base;
        for (String p : parts) total += p.length();
        return total;
    }

    /** 唯一返回 String 的重载，用于验证返回段通配 {@code (*)int} 不会误命中。 */
    public String measure(long id) {
        bump();
        return "id-" + (id + base);
    }

    /** 异常出口重载：proceed 必须把原方法异常原样抛给 advice。 */
    public int measure(boolean fail) {
        bump();
        if (fail) throw new IllegalStateException("boom-" + base);
        return -base;
    }

    public static int measureStatic(int x) {
        return x + 1;
    }

    public static int measureStatic(int x, int y) {
        return x * y;
    }

    public static long measureStatic(long x) {
        return x * 3;
    }
}
