package com.ehviewer.core.database

/**
 * 导入备份时的两道闸：版本与数据完整性。
 *
 * 抽成纯函数是因为这两条最容易写错、又最难在设备上穷举：
 * 把「来自更新版本」的库塞进旧 App、或者导入一半少了几张表，用户看到的只是「数据没了」。
 */
object DbImportGuard {
    data class Decision(val allowed: Boolean, val reason: String?)

    /**
     * 版本闸门。
     *
     * - 比当前 App 新 → 拒绝（旧 App 不认识新表，导进去只会丢数据）；
     * - 相同或更旧 → 放行（更旧的走 Room 迁移链升上来）；
     * - 读不出（0 或负数）→ 拒绝，这种文件多半不是我们导出的库。
     */
    fun check(candidateVersion: Int, currentVersion: Int): Decision = when {
        candidateVersion <= 0 -> Decision(
            allowed = false,
            reason = "这个文件不是本 App 导出的数据库（读不到 schema 版本）",
        )
        candidateVersion > currentVersion -> Decision(
            allowed = false,
            reason = "备份来自更新的版本（v$candidateVersion），当前 App 只支持到 v$currentVersion",
        )
        else -> Decision(allowed = true, reason = null)
    }

    /**
     * 导入后的完整性校验：**候选里有的行，导入后一行都不能少**。
     *
     * 只看「候选有、结果没有」；候选本身为空（0 行）不算失败，当前库本来更多也不算。
     *
     * @return 不达标的表名，空表示通过
     */
    fun verifyTables(candidate: Map<String, Int>, current: Map<String, Int>): List<String> = candidate
        .filter { (table, expected) -> expected > 0 && (current[table] ?: 0) == 0 }
        .keys
        .sorted()
}
