package top.maplex.incisiontest.fixture;

/**
 * TabooLib#740 原始复现形态：{@code @Surgeon} 在插件启动时对尚未加载的类声明同名重载的 {@code @Splice}，
 * 类首次加载时由 ClassFileLoadHook 织入（PENDING_LOAD 路径），与 transient DSL 的重转换路径互补。
 *
 * <p>只允许 {@code OverloadSurgeonCases} 引用，避免其他用例提前触发类加载而改走重转换路径。</p>
 */
@SuppressWarnings("unused")
public class OverloadSurgeonFixture {

    private final int base = 7;

    public int measure(String s) {
        return base + s.length();
    }

    public int measure(String s, int scale) {
        return (base + s.length()) * scale;
    }

    public int measure() {
        return base;
    }
}
