package com.adarsha.puretube.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.adarsha.puretube.data.ChannelItem
import com.adarsha.puretube.data.Store
import org.json.JSONArray

/**
 * Sign in with Google in a normal web page, then read the channel list from
 * youtube.com/feed/channels and save it as your subscriptions. Nothing else is sent anywhere.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SignInScreen(newAccount: Boolean, onDone: (Int) -> Unit, onBack: () -> Unit) {
    var status by remember { mutableStateOf("Sign in with your Google account. Your subscriptions are copied into the app. If Google asks for extra checks, you can instead import a Google Takeout file from Library → Subscriptions.") }
    var importing by remember { mutableStateOf(false) }
    var accountName by remember { mutableStateOf<String?>(null) }
    val scrapeJs = """
        (function(){
          var last = -1, same = 0;
          function grab(){
            var out = {}, as = document.querySelectorAll('a[href^="/@"], a[href^="/channel/"], a[href*="youtube.com/@"], a[href*="youtube.com/channel/"]');
            as.forEach(function(a){
              var href = a.getAttribute('href'); if (!href) return;
              var path = href.replace(/^https?:\/\/[^/]+/, '').split('?')[0];
              var parts = path.split('/'); var key = parts[1] === 'channel' ? '/channel/' + parts[2] : '/' + parts[1];
              if (key.length < 3 || /\/(videos|shorts|streams|featured)$/.test(key)) return;
              var name = (a.getAttribute('title') || a.innerText || a.getAttribute('aria-label') || '').trim().split('\n')[0];
              var img = a.querySelector('img'); var av = img ? (img.src || '') : '';
              if (!out[key] || (!out[key].n && name)) out[key] = {u: 'https://www.youtube.com' + key, n: name, a: av};
            });
            return Object.values(out).filter(function(c){ return c.n && c.n.length > 0; });
          }
          try {
            var nm = (window.ytcfg && ytcfg.get && (ytcfg.get('LOGGED_IN_USER_NAME') || '')) || '';
            var img = document.querySelector('ytm-topbar-menu-button-renderer img, #avatar-btn img, img.yt-spec-avatar-shape__avatar');
            if (!nm && img) nm = img.getAttribute('alt') || '';
            PureTube.account(nm);
          } catch(e) {}
          function step(){
            window.scrollTo(0, document.body.scrollHeight);
            var list = grab();
            if (list.length === last) same++; else { same = 0; last = list.length; }
            PureTube.progress(list.length);
            if (same >= 4) PureTube.done(JSON.stringify(list)); else setTimeout(step, 1200);
          }
          step();
        })();
    """.trimIndent()

    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) }
            Text(if (newAccount) "Add a Google account" else "Sign in with Google", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        Text(status, color = TextDim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
        AndroidView(factory = { ctx ->
            WebView(ctx).apply {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // A regular mobile Chrome user agent (the "; wv" WebView marker is removed)
                settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
                addJavascriptInterface(object {
                    @JavascriptInterface fun progress(n: Int) { post { status = "Reading your subscriptions… $n found" } }
                    @JavascriptInterface fun account(name: String) { post { if (name.isNotBlank()) accountName = name.take(40) } }
                    @JavascriptInterface fun done(json: String) {
                        post {
                            val arr = JSONArray(json)
                            val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                                ChannelItem(it.getString("u"), it.getString("n"), it.optString("a").takeIf { a -> a.startsWith("http") })
                            }
                            importing = false
                            if (list.isEmpty()) status = "No channels found on the page. Make sure you are signed in, then try Sync again from Settings."
                            else {
                                val cookies = CookieManager.getInstance().getCookie("https://www.youtube.com")
                                val target = if (newAccount) Store.addAccount("Google account ${Store.accounts.value.size + 1}").id
                                    else (Store.currentAccount()?.id ?: Store.lastAccount)
                                Store.markSignedIn(target, cookies, accountName)
                                Store.setProfile(target)
                                val added = Store.addAll(list)
                                onDone(added)
                            }
                        }
                    }
                }, "PureTube")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (url.contains("youtube.com/feed/channels") && !importing) {
                            importing = true
                            status = "Signed in. Reading your subscriptions…"
                            view.postDelayed({ view.evaluateJavascript(scrapeJs, null) }, 1500)
                        }
                    }
                }
                val cm = CookieManager.getInstance()
                val saved = if (newAccount) null else Store.currentAccount()?.cookies
                cm.removeAllCookies {
                    saved?.split(";")?.map { it.trim() }?.filter { it.contains("=") }?.forEach { c ->
                        cm.setCookie("https://www.youtube.com", "$c; Domain=.youtube.com; Path=/; Secure")
                    }
                    cm.flush()
                    post {
                        if (saved != null) loadUrl("https://m.youtube.com/feed/channels")
                        else loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=" +
                            java.net.URLEncoder.encode("https://m.youtube.com/feed/channels", "UTF-8"))
                    }
                }
            }
        }, modifier = Modifier.fillMaxSize())
    }
}
