package com.hippo.ehviewer.sync

/**
 * 「设置同步」三步向导的状态。
 *
 * 三步：填地址 → 测试连接 → 首次同步。每步只有明确成功才能往下走，失败就停在原地重试——
 * 不做「点完直接跳到下一步」，那会让用户在根本没通的情况下继续填，最后同步失败还不知道
 * 哪一步错了。
 *
 * 抽成数据类 + 纯函数是为了能单测「什么条件下能往下走」：这几条判据最容易在改 UI 时被
 * 顺手放宽（比如把「测试过了」改成「测试点了」）。
 */
data class SyncWizardState(
    val step: Step = Step.ADDRESS,
    val address: String = "",
    val user: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val testMessage: String? = null,
    val testOk: Boolean? = null,
    val syncMessage: String? = null,
    val syncOk: Boolean? = null,
) {
    enum class Step { ADDRESS, TEST, SYNC, DONE }

    /** 地址这一行的错误提示；null 表示可以往下走。 */
    val addressError: String? get() = DavAddress.validateForStep(address)

    /** 「测试连接」能不能点。 */
    val canTest: Boolean get() = addressError == null && !busy

    /** 「开始首次同步」能不能点：测试必须**成功过**，不是点过。 */
    val canSync: Boolean get() = testOk == true && !busy

    fun withInput(address: String = this.address, user: String = this.user, password: String = this.password) = copy(address = address, user = user, password = password)

    fun testing() = copy(busy = true, testMessage = null, testOk = null)

    fun tested(ok: Boolean, message: String) = copy(busy = false, testOk = ok, testMessage = message)

    fun syncing() = copy(busy = true, syncMessage = null, syncOk = null)

    fun synced(ok: Boolean, message: String) = copy(busy = false, syncOk = ok, syncMessage = message, step = if (ok) Step.DONE else Step.SYNC)

    /** 地址 → 测试。校验不过就原地不动。 */
    fun goTest(): SyncWizardState = if (canTest) copy(step = Step.TEST, testMessage = null, testOk = null) else this

    /** 测试 → 同步。只有测试成功过才行。 */
    fun goSync(): SyncWizardState = if (canSync) copy(step = Step.SYNC, syncMessage = null, syncOk = null) else this

    /** 回上一步，把下一步的结果清掉——回去改了输入，旧结果就不算数了。 */
    fun back(): SyncWizardState = when (step) {
        Step.TEST -> copy(step = Step.ADDRESS, testMessage = null, testOk = null)
        Step.SYNC -> copy(step = Step.TEST, syncMessage = null, syncOk = null)
        else -> this
    }
}
