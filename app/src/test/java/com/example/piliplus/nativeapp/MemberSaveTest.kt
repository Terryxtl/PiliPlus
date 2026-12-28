package com.example.piliplus.nativeapp

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.FormBody
import okhttp3.MultipartBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

class MemberSaveFixture : MemberFixture() {
    @Volatile var deny = false
    init {
        portal.vault.stored = Session(42, "synthetic", "mock-csrf", accessKey = "synthetic-key", expires = Long.MAX_VALUE)
        val standard = portal.onCall
        portal.onCall = { request ->
            when {
                request.url.encodedPath.startsWith("/x/member/") && request.method == "POST" ->
                    if (deny) """{"code":-403}""" else """{"code":0}"""
                request.url.encodedPath == "/x/relation" ->
                    """{"code":0,"data":{"mid":7,"attribute":6,"mtime":1700000000}}"""
                request.url.encodedPath == "/x/relation/modify" -> """{"code":0}"""
                else -> standard(request)
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MemberSaveFixture::class, qualifiers = "w411dp-h900dp")
class MemberSaveTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())
    private val app get() = rule.activity.application as MemberSaveFixture
    private val writes get() = app.portal.calls.filter { it.method == "POST" }

    private fun see(text: String): SemanticsNodeInteraction {
        try {
            rule.waitUntil(UI_WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Missing $text " + rule.onRoot().printToString(), e)
        }
        return rule.onNodeWithText(text)
    }
    private fun tap(text: String) {
        val node = see(text)
        if (hasAnyAncestor(hasScrollAction()).matches(node.fetchSemanticsNode())) node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }
    private fun cancelDialog() {
        rule.onNode(hasText("取消") and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
        rule.waitUntil(UI_WAIT) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    private fun enter(mid: Int = 42) {
        rule.waitUntil(UI_WAIT) { app.accounts.state.value is Identity.Signed }
        rule.runOnIdle {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity,
                Intent(Intent.ACTION_VIEW, Uri.parse("https://space.bilibili.com/$mid")))
        }
        see("测试空间")
        if (mid == 42) tap("编辑资料")
    }

    @Test fun editAllFieldsFromOwnSpaceOnlyAfterConfirmation() {
        enter()
        tap("昵称")
        rule.onNode(hasSetTextAction()).performTextReplacement("新 昵称")
        tap("保存")
        see("保存昵称？")
        cancelDialog()
        assertTrue(writes.isEmpty())
        tap("保存")
        tap("确认保存")
        see("新 昵称")
        tap("性别")
        tap("保密")
        tap("保存")
        tap("确认保存")
        see("账号资料")
        see("保密")
        tap("出生年月")
        rule.onNode(hasSetTextAction()).performTextReplacement("2004-02-29")
        tap("保存")
        tap("确认保存")
        see("账号资料")
        see("2004-02-29")
        assertEquals(3, writes.size)
        listOf("uname" to "新 昵称", "sex" to "0", "birthday" to "2004-02-29").forEachIndexed { i, (key, value) ->
            val request = writes[i]
            assertEquals("https://api.bilibili.com/x/member/app/$key/update", request.url.toString())
            assertNull(request.header("Cookie"))
            val form = request.body as FormBody
            val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
            assertEquals(value, fields[key])
            assertEquals("synthetic-key", fields["access_key"])
            assertEquals("android_hd", fields["mobi_app"])
            assertFalse(fields.containsKey("csrf"))
            assertEquals(32, fields.getValue("sign").length)
        }
    }

    @Test fun deniedFieldStaysUnchangedAndNeverRetriesOrSwitchesAccount() {
        enter()
        app.deny = true
        tap("性别")
        tap("男")
        tap("保存")
        tap("确认保存")
        see("服务要求额外验证，请在官方客户端处理后重试，请刷新确认结果")
        see("确认保存").assertIsNotEnabled()
        cancelDialog()
        tap("取消")
        see("女")
        assertEquals(1, writes.size)
        val active = (app.accounts.state.value as Identity.Signed).account
        val account = MyAccount(42, "before", coins = 3.0)
        assertThrows(AccountFailure::class.java) {
            app.accounts.scoped(active) { updateProfileField(it, account, SpaceField.NAME, "new") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            app.accounts.scoped(active) { updateProfileField(it, account.copy(mid = 43), SpaceField.SEX, "女") }
        }
        assertThrows(AccountFailure::class.java) {
            app.accounts.api.updateProfileField(Session(42, "fixture", "fake"), account, SpaceField.SEX, "男")
        }
        assertEquals(1, writes.size)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun pickerReturnsToSquareCropBeforeAvatarUpload() {
        enter()
        tap("头像")
        tap("选择图片")
        val uri = Uri.parse("content://fixture/only-selected")
        val source = Bitmap.createBitmap(90, 60, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().apply { source.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        rule.runOnIdle {
            shadowOf(app.contentResolver).registerInputStream(uri, bytes.inputStream())
            val picker = shadowOf(rule.activity).nextStartedActivityForResult
            assertTrue(rule.activity.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK,
                Intent().setData(uri)))
        }
        see("左右移动")
        tap("下一步")
        tap("取消")
        assertTrue(writes.isEmpty())
        tap("下一步")
        tap("确认上传")
        rule.waitUntil(UI_WAIT) {
            val errors = rule.onAllNodesWithText("请刷新确认结果", substring = true)
            check(errors.fetchSemanticsNodes().isEmpty()) { errors.printToString() }
            rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                app.portal.calls.count { it.url.encodedPath == "/x/member/web/account" } == 2
        }
        see("选择新头像").assertIsDisplayed()
        val request = writes.single()
        assertEquals("https://api.bilibili.com/x/member/web/face/update?csrf=mock-csrf", request.url.toString())
        assertNotNull(request.header("Cookie"))
        val parts = (request.body as MultipartBody).parts
        assertEquals(listOf("save", "10000"), parts.take(2).map { part -> Buffer().also { part.body.writeTo(it) }.readUtf8() })
        assertEquals("image/jpeg", parts.last().body.contentType().toString())
        val jpeg = Buffer().also { parts.last().body.writeTo(it) }.readByteArray()
        val avatar = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(60, avatar.width)
        assertEquals(avatar.width, avatar.height)
    }

    @Test fun otherSpaceOffersFollowTimeRemoveFanAndReportWithoutAutomaticWrites() {
        enter(7)
        tap("关注时间")
        tap("关闭")
        tap("移除粉丝")
        tap("取消")
        rule.onNodeWithContentDescription("更多空间内容").performClick()
        see("分享UP主")
        tap("举报")
        see("头像违规")
        tap("取消")
        assertTrue(writes.isEmpty())
        tap("移除粉丝")
        tap("确认")
        rule.waitUntil(UI_WAIT) { writes.isNotEmpty() }
        val body = writes.single().body as FormBody
        assertEquals("7", body.value((0 until body.size).first { body.name(it) == "act" }))
    }
}
