package com.muyuchat.mca

import android.content.Intent
import android.os.SystemClock
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.muyuchat.api.local.McaLoopbackServer
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Run on a Chinese-language installation with a single test chat model. */
@RunWith(AndroidJUnit4::class)
class WebChatDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun pageStreamsFromTheModelLoadedByMainActivity() {
        val fixture = InstrumentationRegistry.getArguments().getString("webChatModel").orEmpty()
        assumeTrue("Supply webChatModel for the on-device test", fixture.isNotBlank())
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        device.wait(Until.findObject(By.text("稍后")), 5000)?.click()
        checkNotNull(device.wait(Until.findObject(By.desc("打开应用菜单")), 15000)).click()
        checkNotNull(device.wait(Until.findObject(By.text("模型管理")), 5000)).click()
        checkNotNull(device.wait(Until.findObject(By.text(fixture)), 15000))
        val load = device.findObjects(By.text("加载"))
        check(load.size == 1) { "Use one unloaded test model" }
        load.single().click()
        val host = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, host).use { it.localPort }
        val token = UUID.randomUUID().toString()
        val server = McaLoopbackServer(port = port, bindHost = host.hostAddress!!, apiKey = token)
        var page: WebView? = null
        try {
            server.start()
            val ready = CountDownLatch(1)
            instrumentation.runOnMainSync {
                page = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) { ready.countDown() }
                    }
                    loadUrl("http://127.0.0.1:$port/")
                }
            }
            check(ready.await(20, TimeUnit.SECONDS))
            val web = requireNotNull(page)
            val deadline = SystemClock.elapsedRealtime() + 90000
            while (evaluate(web, "document.getElementById('modelText').textContent") != org.json.JSONObject.quote(fixture)) {
                check(SystemClock.elapsedRealtime() < deadline) { "No loaded model in page" }
                SystemClock.sleep(500)
                evaluate(web, "void document.getElementById('refresh').click()")
            }
            evaluate(web, """
                (() => {
                    const byId = id => document.getElementById(id);
                    byId('connect').click();
                    byId('apiKey').value='$token';
                    byId('remember').checked=false;
                    byId('saveKey').click();
                    byId('params').click();
                    byId('tokens').value='32';
                    byId('apply').click();
                    byId('input').value='Reply only OK';
                    byId('input').dispatchEvent(new Event('input'));
                    byId('send').click();
                })()
            """.trimIndent())
            val end = SystemClock.elapsedRealtime() + 90000
            while (SystemClock.elapsedRealtime() < end) {
                val status = evaluate(web, """
                    (() => {
                        const error = document.getElementById('error');
                        if (!error.hidden) return error.textContent.match(/HTTP [0-9]+/)?.[0] || 'page error';
                        if (!document.getElementById('stop').hidden) return 'running';
                        return document.querySelector('.assistant .body')?.textContent.trim() ? 'ok' : 'empty';
                    })()
                """.trimIndent())
                if (status == "\"ok\"") return
                check(status == "\"running\"") { "Web Chat status $status" }
                SystemClock.sleep(300)
            }
            error("Web Chat timeout")
        } finally {
            instrumentation.runOnMainSync { page?.destroy() }
            server.shutdown()
        }
    }

    private fun evaluate(web: WebView, script: String): String {
        val done = CountDownLatch(1)
        var result = ""
        instrumentation.runOnMainSync {
            web.evaluateJavascript(script) {
                result = it
                done.countDown()
            }
        }
        check(done.await(10, TimeUnit.SECONDS))
        return result
    }
}
