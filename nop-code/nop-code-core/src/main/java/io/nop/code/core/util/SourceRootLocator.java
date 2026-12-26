package io.nop.code.core.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 在项目目录下定位 Java 源码根（{@code **&#47;src/main/java} 与 {@code **&#47;src/test/java}）。
 *
 * <p>用途：Java 符号求解器只能看到 JVM 与进程内类型；跨类方法调用的
 * calleeQualifiedName 依赖把被索引项目自身的源码根注册进
 * {@code CombinedTypeSolver}（见 nop-code-lang-java JavaFileAnalyzer#addSourceRoot）。
 * 多模块项目（如 nop-app-erp 的 {@code module-*&#47;*-service/src/main/java}）每个模块一个根。
 *
 * <p>纪律：只读遍历；深度受限（防符号链接环与深树）；被修剪目录
 * （target/build/.git/node_modules/_dump/_tmp 等，与 nop-code 索引扫描的排除口径一致）
 * 整棵子树不入遍历。结果按路径排序，同一棵树两次执行得到同一顺序（确定性）。
 */
public final class SourceRootLocator {

    /** 目录相对 projectDir 的遍历深度上限：module-a/src/main/java 为 3，8 覆盖嵌套聚合仓。 */
    public static final int MAX_DEPTH = 8;

    static final Set<String> PRUNED_DIRS = Set.of(
            ".git", ".svn", ".idea", ".settings", ".codegraph", ".nop-ib",
            "target", "build", "out", "node_modules", "_dump", "_tmp", "_derby");

    private SourceRootLocator() {
    }

    /**
     * 返回 projectDir 下的全部 Java 源码根（绝对路径字符串，排序）。
     * projectDir 不存在或不可遍历时返回空表（调用方按“无源码根”处理，不抛错：
     * 索引照常，只是跨类调用的限定名解析缺失）。
     */
    public static List<String> findJavaSourceRoots(Path projectDir) {
        if (projectDir == null || !Files.isDirectory(projectDir)) {
            return List.of();
        }
        List<String> roots = new ArrayList<>();
        collect(projectDir, 0, roots);
        roots.sort(Comparator.naturalOrder());
        return List.copyOf(roots);
    }

    static boolean isJavaSourceRoot(Path dir) {
        Path parent = dir.getParent();
        if (parent == null || !dir.getFileName().toString().equals("java")) {
            return false;
        }
        String phase = parent.getFileName() == null ? "" : parent.getFileName().toString();
        if (!phase.equals("main") && !phase.equals("test")) {
            return false;
        }
        Path grand = parent.getParent();
        return grand != null && grand.getFileName() != null
                && grand.getFileName().toString().equals("src");
    }

    /** 供调用方与测试复用的剪枝判定（target/build 等目录整棵子树不入遍历）。 */
    public static boolean isPrunedDirName(String name) {
        return PRUNED_DIRS.contains(name);
    }

    private static void collect(Path dir, int depth, List<String> roots) {
        if (isJavaSourceRoot(dir)) {
            roots.add(dir.toAbsolutePath().normalize().toString());
            return; // 源码根内部不再下探
        }
        if (depth >= MAX_DEPTH) {
            return;
        }
        try (var children = Files.newDirectoryStream(dir)) {
            for (Path child : children) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                String name = child.getFileName() == null ? "" : child.getFileName().toString();
                if (PRUNED_DIRS.contains(name)) {
                    continue;
                }
                collect(child, depth + 1, roots);
            }
        } catch (IOException e) {
            // 目录不可读（权限/竞态删除）：跳过该子树，其余照常
        }
    }
}
