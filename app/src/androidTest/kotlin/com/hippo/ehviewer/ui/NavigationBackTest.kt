package com.hippo.ehviewer.ui

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.ehviewer.core.i18n.R
import com.ehviewer.core.preferences.edit
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 返回键的回归网。1.0.41 在真机上翻过车：
 * 从抽屉进「设置」后，顶部返回箭头和系统返回都失效，检查更新页按返回直接退到桌面。
 *
 * 根因见 [isContentNav]：设置被写进 `lastNavIndex`，参与 NavHost 的 start 计算，
 * 整张图以「设置」为起点重建，返回栈只剩一层。
 *
 * 单测钉规则（NavStartIndexTest），这里钉「真的能按回去」——缺一条都可能是假绿。
 */
@RunWith(AndroidJUnit4::class)
class NavigationBackTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
    private val packageName = context.packageName

    private fun text(resId: Int) = context.getString(resId)

    private fun waitForText(resId: Int, timeout: Long = 10_000) = device.wait(Until.findObject(By.text(text(resId))), timeout)

    private fun appIsOnTop() = device.currentPackageName == packageName

    /** 测试环境不登录也能用：跳过登录页，关掉自动检查更新，避免弹窗打断手势。 */
    private fun prepareApp() {
        kotlinx.coroutines.runBlocking {
            Settings.edit(blocking = true) {
                it[Settings.needSignIn] = false
                it[Settings.updateIntervalDays] = 0
            }
        }
    }

    private fun launchFresh(): ActivityScenario<MainActivity> {
        prepareApp()
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return ActivityScenario.launch(intent)
    }

    /** 首次启动可能弹「应用链接未验证」；有就关掉，别让它挡着抽屉手势。 */
    private fun dismissAppLinkDialogIfPresent() {
        val cancel = device.wait(Until.findObject(By.text(context.getString(android.R.string.cancel))), 2_000)
        if (cancel != null) {
            cancel.click()
            device.waitForIdle()
        }
    }

    /** 拉抽屉；drag 比 swipe 慢，swipe 一甩抽屉会被惯性弹回去。 */
    private fun tryOpenDrawer(): Boolean {
        dismissAppLinkDialogIfPresent()
        val label = text(R.string.settings)
        fun drawerVisible(): Boolean {
            if (device.wait(Until.hasObject(By.text(label)), 3_000) == null) return false
            Thread.sleep(400)
            // 再确认一次，别把「动画中途看见」当成打开了
            return device.hasObject(By.text(label))
        }
        // 先点顶部搜索栏左边的抽屉按钮：比手势稳，UiAutomator 的滑动有时进不了抽屉
        device.click(device.displayWidth / 9, device.displayHeight / 16)
        device.waitForIdle()
        if (drawerVisible()) return true
        // 退路：从屏幕中部往右拖，起点避开左缘的系统返回手势区
        device.drag(200, device.displayHeight / 2, device.displayWidth * 3 / 4, device.displayHeight / 2, 60)
        device.waitForIdle()
        return drawerVisible()
    }

    /** 前一个用例可能把应用留在别的页面，先退回主界面再拉抽屉。 */
    private fun openDrawerFromAnywhere() {
        repeat(4) {
            if (tryOpenDrawer()) return
            device.pressBack()
            device.waitForIdle()
        }
        val texts = device.findObjects(By.pkg(packageName)).mapNotNull { it.text }.distinct()
        android.util.Log.e("NAV-BACK-TEST", "抽屉没开，当前文字=" + texts.joinToString(" | "))
        assertTrue("抽屉拉不开", false)
    }

    @Test
    fun settingsScreenCanGoBack() {
        launchFresh().use {
            assertTrue("主界面没起来", device.wait(Until.hasObject(By.pkg(packageName).depth(0)), 15_000))
            openDrawerFromAnywhere()

            val settings = waitForText(R.string.settings, 10_000)
            assertNotNull("抽屉里没找到设置", settings)
            settings!!.click()
            assertNotNull("设置页没打开", waitForText(R.string.settings_accounts, 10_000))

            device.pressBack()
            device.waitForIdle()

            assertTrue("按返回把应用退了——设置页必须能被返回键弹掉", appIsOnTop())
            // 用 gone：刚按完返回时设置页还在退场动画里，直接 findObject 会误判
            assertTrue(
                "返回后还停在设置页",
                device.wait(Until.gone(By.text(text(R.string.settings_accounts))), 5_000),
            )
        }
    }

    @Test
    fun updateScreenCanGoBackToSettings() {
        launchFresh().use {
            assertTrue("主界面没起来", device.wait(Until.hasObject(By.pkg(packageName).depth(0)), 15_000))
            openDrawerFromAnywhere()

            val settings = waitForText(R.string.settings, 10_000)
            assertNotNull("抽屉里没找到设置", settings)
            settings!!.click()
            assertNotNull("设置页没打开", waitForText(R.string.settings_accounts, 10_000))

            val update = waitForText(R.string.settings_about_check_for_updates, 10_000)
            assertNotNull("设置里没找到检查更新", update)
            update!!.click()
            // 列表项的标题和页面标题同名，所以用「设置列表里的账号行消失」判断已经进到更新页
            assertTrue("检查更新页没打开", device.wait(Until.gone(By.text(text(R.string.settings_accounts))), 10_000))

            device.pressBack()
            device.waitForIdle()

            assertTrue("从检查更新按返回把应用退了——必须退回设置页", appIsOnTop())
            assertNotNull("返回后没有回到设置列表", waitForText(R.string.settings_accounts, 5_000))
        }
    }
}
