package io.nop.devtools.recorder.replay;

/**
 * 回放期数值主键序列推进接口（plan 2598 Phase 4）：防止预置主键与回放新建行冲突。
 */
public interface IReplaySequenceManager {
    /** H2 IDENTITY / 自增列：RESTART WITH maxPk + 1。 */
    void advanceIdentityTo(String table, String column, long maxPk);

    /**
     * 平台序列表游标推进（nop_sys_sequence.nextValue），并在返回前触发
     * SysSequenceGenerator 内存号段缓存失效回调（由宿主注入，防止缓存取号撞预置主键）。
     */
    void advanceSequenceTo(String seqName, long nextValue);
}
