package io.nop.autotest.core;

import io.nop.commons.cache.GlobalCacheRegistry;
import io.nop.core.initialize.CoreInitialization;

import java.lang.annotation.Annotation;

/**
 * nop-ib 测试 worker 的 Nop 平台重置钩子（设计 06 的反射契约：可选静态方法
 * resetBefore/resetAfter，零编译依赖——本类不 import 任何 nop-ib 类型）。
 *
 * 契约语义：
 * - resetBefore：平台未初始化时（前一个测试类触发了 destroy 且未自恢复）重初始化，
 *   保证下一个测试类拿到可用的 VFS/IoC 容器；
 * - resetAfter：默认不动作——模块化测试普遍自管 init/destroy，重复 reinitialize
 *   是纯开销；nop-ib 的复用盈亏判据会按实测重置成本决定是否继续复用。
 */
public class NopIbTestEnvResetter {

    public static void resetBefore(String testClass) {
        // ISS-0001：fork 跨类复用 JVM 时，手工构建的 OrmSessionFactoryBean 等全局 cache
        // 注册方的 destroy 链可能从未执行，残留注册条目会使下一次 init 抛
        // duplicate-registration。reinitialize 只 clearAllCache（清内容）从不清条目，
        // 故此处显式清空注册表——仅测试重置路径使用，不影响产品语义。
        GlobalCacheRegistry.instance().unregisterAll();
        if (usesNopJunitExtension(testClass)) {
            // NopJunitExtension.beforeAll 会先重置配置再 initialize()。若这里按默认配置
            // 先初始化，beforeAll 的 initialize() 就变成 no-op，@NopTestConfig 的
            // testConfigFile / 条件 bean 开关（如 recorder E2E）不会重建容器。
            // 因此扩展管理的类必须把初始化权交还给 JUnit 扩展；若上一边界留下了
            // 已初始化状态，先销毁以恢复扩展原本依赖的「类前未初始化」前提。
            if (CoreInitialization.isInitialized())
                CoreInitialization.destroy();
        } else if (!CoreInitialization.isInitialized()) {
            CoreInitialization.reinitialize();
        }
    }

    private static boolean usesNopJunitExtension(String testClass) {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            if (loader == null)
                loader = NopIbTestEnvResetter.class.getClassLoader();
            Class<?> clazz = Class.forName(testClass, false, loader);
            for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
                for (Annotation annotation : c.getDeclaredAnnotations()) {
                    if (isNopJunitExtendWith(annotation))
                        return true;
                }
            }
        } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
            // 无法解析测试类时保持保守的旧行为，让非 Nop 测试仍能拿到可用的平台。
        }
        return false;
    }

    private static boolean isNopJunitExtendWith(Annotation annotation) {
        if (!"org.junit.jupiter.api.extension.ExtendWith".equals(annotation.annotationType().getName()))
            return false;
        try {
            Object value = annotation.annotationType().getMethod("value").invoke(annotation);
            if (value instanceof Class<?>[] extensions) {
                for (Class<?> extension : extensions) {
                    if ("io.nop.autotest.junit.NopJunitExtension".equals(extension.getName()))
                        return true;
                }
            }
        } catch (ReflectiveOperationException e) {
            // 不兼容的 @ExtendWith 形状不应误判为 Nop 扩展管理类。
        }
        return false;
    }

    public static void resetAfter(String testClass) {
        // no-op by default: tests manage init/destroy themselves (reuseForks-proven)
    }
}
