package com.example.piliplus.nativeapp

import android.os.Build
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*

internal enum class LoginMethod(val title: String) { QR("扫码"), PASSWORD("密码"), SMS("短信"), COOKIE("Cookie") }

// Keep secret text out of Compose saved state, navigation, autofill and content capture.
private class Field(val label: String, val limit: Int, val secret: Boolean = false, val digits: Boolean = false) {
    private var view: EditText? = null
    fun value() = view?.text?.toString().orEmpty()
    fun clear() { view?.text?.clear() }

    @Composable
    fun Render(enabled: Boolean, initial: String = "") {
        val color = MaterialTheme.colorScheme.onSurface
        Text(label, style = MaterialTheme.typography.labelLarge)
        AndroidView(modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), factory = { context ->
            EditText(context).apply {
                tag = label
                hint = label
                isSaveEnabled = false
                if (Build.VERSION.SDK_INT >= 26) {
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
                if (Build.VERSION.SDK_INT >= 29) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
                setSingleLine(true)
                inputType = when {
                    digits -> InputType.TYPE_CLASS_NUMBER or (if (secret) InputType.TYPE_NUMBER_VARIATION_PASSWORD else 0)
                    secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                filters = arrayOf(InputFilter.LengthFilter(limit + 1))
                setText(initial)
                view = this
            }
        }, update = {
            it.isEnabled = enabled
            it.setTextColor(color.toArgb())
            it.setHintTextColor(color.copy(alpha = 0.6f).toArgb())
        }, onReset = null, onRelease = {
            it.text.clear()
            view = null
        })
    }
}

@Composable
internal fun PassportForm(method: LoginMethod, addOnly: Boolean) {
    val app = LocalApp.current
    val accounts = app.accounts
    val scope = rememberCoroutineScope()
    val username = remember { Field("手机号或邮箱", 128) }
    val prefix = remember { Field("国际区号", 4, digits = true) }
    val phone = remember { Field("手机号", 14, digits = true) }
    val secret = remember {
        when (method) {
            LoginMethod.COOKIE -> Field("本人账号的 Cookie", 16384, true)
            LoginMethod.SMS -> Field("短信验证码", 8, true, true)
            else -> Field("登录密码", 128, true)
        }
    }
    val boundCode = remember { Field("绑定手机验证码", 8, true, true) }
    var bound by remember { mutableStateOf<BoundPhone?>(null) }
    var boundSms by remember { mutableStateOf<BoundSms?>(null) }
    var prompt by remember { mutableStateOf<CaptchaPrompt?>(null) }
    suspend fun solve(registration: Registration): CaptchaProof {
        val request = CaptchaPrompt(registration)
        prompt = request
        return try { request.answer.await() } finally { prompt = null }
    }
    suspend fun <T> withChallenge(operation: suspend (CaptchaProof?) -> T): T =
        try {
            operation(null)
        } catch (challenge: Registration) {
            operation(solve(challenge))
        } catch (missing: MissingRegistration) {
            if (method != LoginMethod.SMS) throw missing
            val fresh = cancellableCalls { accounts.api.observing(it).registration() }
            operation(solve(fresh))
        }
    var sms by remember { mutableStateOf<SmsTicket?>(null) }
    var seconds by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var token by remember { mutableLongStateOf(0L) }
    DisposableEffect(accounts) { onDispose { accounts.cancel(token) } }
    LaunchedEffect(sms, boundSms) {
        val sent = boundSms?.sent ?: sms?.sent ?: return@LaunchedEffect
        while (true) {
            seconds = ((60000L - (SystemClock.elapsedRealtime() - sent) + 999) / 1000).coerceIn(0, 60).toInt()
            if (seconds == 0) break
            delay(1000)
        }
    }

    fun submit(send: Boolean = false) {
        if (busy || (send && seconds > 0)) return
        val name = username.value()
        val cid = prefix.value()
        val tel = phone.value()
        val phoneCheck = bound
        val challengeSms = boundSms
        val value = if (send) "" else if (phoneCheck == null) secret.value() else boundCode.value()
        val ticket = sms
        secret.clear()
        boundCode.clear()
        busy = true
        status = if (send) "正在发送验证码" else "正在核对账号"
        error = false
        val attempt = accounts.ticket()
        token = attempt
        scope.launch {
            try {
                if (send) {
                    if (phoneCheck != null) {
                        val registration = cancellableCalls { accounts.api.observing(it).registration() }
                        val proof = solve(registration)
                        boundSms = cancellableCalls { accounts.api.observing(it).sendBoundSms(phoneCheck, proof) }
                    } else {
                        sms = withChallenge { proof ->
                            cancellableCalls { accounts.api.observing(it).requestSms(cid, tel, proof) }
                        }
                    }
                    seconds = 60
                    status = "验证码已发送，5 分钟内有效"
                } else {
                    val session = try {
                        if (phoneCheck != null) {
                            if (challengeSms == null || challengeSms.phone !== phoneCheck)
                                throw AccountFailure("请先获取绑定手机验证码")
                            cancellableCalls { accounts.api.observing(it).confirmBoundSms(challengeSms, value) }
                        } else when (method) {
                            LoginMethod.PASSWORD -> withChallenge { proof ->
                                cancellableCalls { accounts.api.observing(it).passwordLogin(name, value, proof) }
                            }
                            LoginMethod.SMS -> cancellableCalls { accounts.api.observing(it).smsLogin(ticket, cid, tel, value) }
                            LoginMethod.COOKIE -> importedSession(value)
                            LoginMethod.QR -> error("Unexpected login method")
                        }
                    } catch (risk: PhoneCheck) {
                        if (phoneCheck != null || method != LoginMethod.PASSWORD) throw risk
                        bound = cancellableCalls { accounts.api.observing(it).boundPhone(risk) }
                        status = "请使用账号已绑定的手机号验证身份"
                        return@launch
                    }
                    val ok = cancellableCalls { accounts.login(attempt, session, addOnly, it) }
                    status = if (ok) "登录成功" else "登录已取消"
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                error = true
                status = e.readable()
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        prompt?.let {
            key(it) { CaptchaWidget(it) }
        }
        val phoneCheck = bound
        if (phoneCheck != null) {
            Text("绑定手机验证 · ${phoneCheck.masked}")
            OutlinedButton({ submit(true) }, enabled = !busy && seconds == 0) {
                Text(if (seconds > 0) "$seconds 秒后重发" else "获取绑定手机验证码")
            }
            boundCode.Render(!busy)
            TextButton({
                bound = null
                boundSms = null
                seconds = 0
                status = ""
            }, enabled = !busy) { Text("取消手机验证") }
        } else when (method) {
            LoginMethod.PASSWORD -> username.Render(!busy)
            LoginMethod.SMS -> {
                prefix.Render(!busy, "86")
                phone.Render(!busy)
                OutlinedButton({ submit(true) }, enabled = !busy && seconds == 0) {
                    Text(if (seconds > 0) "$seconds 秒后重发" else "获取验证码")
                }
            }
            LoginMethod.COOKIE -> Text("仅导入本人账号。请手动粘贴完整 Cookie，包含 SESSDATA、bili_jct 和 DedeUserID。请勿分享。")
            LoginMethod.QR -> return@Column
        }
        if (phoneCheck == null) secret.Render(!busy)
        if (status.isNotBlank()) Text(status, color = if (error) MaterialTheme.colorScheme.error else LocalContentColor.current)
        Button({ submit() }, Modifier.fillMaxWidth(), enabled = !busy) {
            Text(if (method == LoginMethod.COOKIE) "验证并导入" else "确认登录")
        }
        if (!busy && method == LoginMethod.PASSWORD && phoneCheck == null) TextButton({
            app.external("https://passport.bilibili.com/h5-app/passport/login/findPassword")
        }) { Text("忘记密码？") }
        Text("核验成功后将切换至此账号。仅加密保存登录会话，密码和验证码不保存。请本人完成安全验证。",
            style = MaterialTheme.typography.bodySmall)
    }
}
