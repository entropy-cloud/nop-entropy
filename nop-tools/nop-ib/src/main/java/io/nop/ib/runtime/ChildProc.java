package io.nop.ib.runtime;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 子进程 stdin 供给纪律（IB-FIX-11，2026-12-07）：nop-ib 的 serve 守护派生的一切子进程
 * （maven / junit fork / task runner / git / model refresh）**必须以 EOF 作为 stdin**。
 *
 * <p>缺陷机理：{@link ProcessBuilder} 缺省给子进程一根管道作为 stdin，管道的写端由父进程持有。
 * nop-ib 守护从不写它也不关它 —— 于是任何读 stdin 的子进程（maven 某些 mojo、surefire 交互、
 * 以及被测 COBOL 程序的 {@code ACCEPT FROM SYSIN}）都会在 {@code System.in.read()} 上**永久阻塞**：
 * 管道无 EOF，read 永不返回。实证：{@code ib check}（wt-acgc-wi20）派生的测试 JVM 挂在
 * {@code FileInputStream.readBytes} 上 4.5 小时（仅 3s CPU），与 cobol-simulator DEF-RT-2
 * 「ACCEPT 输入流 EOF 不终止」同族——但那是引擎面对 EOF 的处理缺陷，这里是**父进程根本没给 EOF**。
 *
 * <p>修法：{@code start()} 后立即关闭父进程持有的 stdin 写句柄 —— 子进程读到 EOF（read 返回 -1），
 * 既有交互语义不变（本来就没有人要写子进程 stdin），又消灭整族「stdin 永久阻塞」。
 * 用关闭句柄而非 {@code Redirect} 读 /dev/null（POSIX）/NUL（Windows），零平台分支。
 */
public final class ChildProc {
    private ChildProc() {
    }

    /**
     * 启动子进程并立即关闭其 stdin（子进程侧 read 得到 EOF）。所有 nop-ib 派生的子进程一律走本入口。
     */
    public static Process startWithEofStdin(ProcessBuilder pb) throws IOException {
        Process process = pb.start();
        try (OutputStream stdin = process.getOutputStream()) {
            // 关闭父端写句柄：子进程 System.in 立即 EOF。nop-ib 从不向子进程写 stdin。
        }
        return process;
    }

    /**
     * 供需要把 stdin 预填为「空文件重定向」的调用方使用（等价 EOF，备选形态）。
     */
    public static ProcessBuilder redirectEmptyInput(ProcessBuilder pb) throws IOException {
        Path empty = Files.createTempFile("nop-ib-empty-stdin", ".tmp");
        Files.delete(empty); // 只想借路径形态；/dev/null 语义由空文件承载
        pb.redirectInput(empty.toFile());
        return pb;
    }
}
