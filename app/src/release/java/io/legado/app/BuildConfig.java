package io.legado.app;

/**
 * release 变体的编译期常量，替代 AGP 生成的 BuildConfig（关闭 buildConfig 后版本号变化不再改 Java 源）。
 * 只用 DEBUG 与 APPLICATION_ID，其余字段项目源码未引用。
 */
public final class BuildConfig {
    public static final boolean DEBUG = false;
    public static final String APPLICATION_ID = "com.legado.app.release";

    private BuildConfig() {
    }
}
