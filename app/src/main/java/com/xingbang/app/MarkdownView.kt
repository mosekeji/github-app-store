package com.xingbang.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.TextUtils
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReadmeWebView(
    doc: ReadmeDoc,
    owner: String,
    repo: String,
    branch: String,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    reloadKey: Int = 0
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val onRefreshState = rememberUpdatedState(onRefresh)
    val html = remember(doc, owner, repo, branch, dark, reloadKey) {
        buildReadmeHtml(context, doc, owner, repo, branch, dark)
    }
    // SwipeRefreshLayout 内部会自带下拉指示器等子 View，不能用 getChildAt(0) 找 WebView；
    // 这里在 factory 里保存 WebView 引用，update 直接使用。
    val webRef = remember { arrayOfNulls<WebView>(1) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val webView = WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.loadsImagesAutomatically = true
                settings.blockNetworkLoads = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setBackgroundColor(if (dark) 0xFF111A2B.toInt() else 0xFFFFFFFF.toInt())
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        if (request == null || request.isForMainFrame) return null
                        if (!request.method.equals("GET", ignoreCase = true)) return null
                        val uri = request.url ?: return null
                        if (uri.scheme != "https") return null
                        // 仅 GitHub 图片主机经镜像竞速加载；外部图床保持 WebView 直连。
                        return try {
                            ReadmeImageLoader.responseFor(uri.toString())
                        } catch (_: Exception) {
                            null
                        }
                    }

                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val uri = request?.url ?: return false
                        val scheme = uri.scheme?.lowercase()
                        if (scheme == "http" || scheme == "https") {
                            try {
                                view?.context?.startActivity(
                                    Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (_: Exception) {
                            }
                            return true
                        }
                        return false
                    }
                }
            }
            webRef[0] = webView
            SwipeRefreshLayout(ctx).apply {
                setBackgroundColor(if (dark) 0xFF111A2B.toInt() else 0xFFFFFFFF.toInt())
                addView(webView, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ))
                setOnRefreshListener { onRefreshState.value() }
            }
        },
        update = { swipe ->
            swipe.isRefreshing = refreshing
            val webView = webRef[0] ?: return@AndroidView
            webView.setBackgroundColor(if (dark) 0xFF111A2B.toInt() else 0xFFFFFFFF.toInt())
            if (webView.tag != html) {
                webView.tag = html
                val base = "https://raw.githubusercontent.com/$owner/$repo/${branch.ifBlank { "main" }}/"
                webView.loadDataWithBaseURL(base, html, "text/html", "UTF-8", null)
            }
        },
        onRelease = { swipe ->
            // Compose 移除该节点时释放 WebView，避免内存泄漏
            val webView = webRef[0]
            webRef[0] = null
            try {
                swipe.removeView(webView)
                webView?.destroy()
            } catch (_: Exception) {
            }
        }
    )
}

private fun loadAsset(context: Context, name: String): String =
    context.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

private fun buildReadmeHtml(
    context: Context,
    doc: ReadmeDoc,
    owner: String,
    repo: String,
    branch: String,
    dark: Boolean
): String {
    val bg = if (dark) "#111A2B" else "#FFFFFF"
    val fg = if (dark) "#E6EDF7" else "#1D2939"
    val muted = if (dark) "#97A6BA" else "#667085"
    val border = if (dark) "#243247" else "#E4E7EC"
    val codeBg = if (dark) "#0B1220" else "#F6F8FA"
    val link = if (dark) "#4ADE80" else "#0B7A3B"
    val rawBase = "https://raw.githubusercontent.com/$owner/$repo/${branch.replace("\"", "").ifBlank { "main" }}/"

    val css = """
        * { box-sizing: border-box; }
        html, body { margin: 0; padding: 0; background: $bg; color: $fg; }
        body { font-family: -apple-system, "PingFang SC", "Noto Sans CJK SC", Roboto, sans-serif; font-size: 14px; line-height: 1.65; padding: 14px 16px 30px; word-wrap: break-word; }
        .md > :first-child { margin-top: 0; }
        h1, h2, h3, h4, h5, h6 { line-height: 1.35; margin: 1.25em 0 .55em; font-weight: 700; }
        h1 { font-size: 1.5em; padding-bottom: .3em; border-bottom: 1px solid $border; }
        h2 { font-size: 1.28em; padding-bottom: .25em; border-bottom: 1px solid $border; }
        h3 { font-size: 1.12em; }
        h4 { font-size: 1em; }
        p { margin: .55em 0; }
        a { color: $link; text-decoration: none; }
        img { max-width: 100%; height: auto; border-radius: 6px; }
        code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: .88em; background: $codeBg; padding: .14em .38em; border-radius: 5px; }
        pre { background: $codeBg; padding: 12px; border-radius: 10px; overflow-x: auto; border: 1px solid $border; }
        pre code { background: transparent; padding: 0; font-size: 12px; }
        blockquote { margin: .8em 0; padding: .1em 1em; color: $muted; border-left: 4px solid $border; }
        ul, ol { padding-left: 1.35em; margin: .5em 0; }
        li { margin: .2em 0; }
        table { border-collapse: collapse; display: block; max-width: 100%; overflow-x: auto; margin: .8em 0; }
        th, td { border: 1px solid $border; padding: 6px 10px; font-size: 12.5px; }
        th { background: $codeBg; }
        hr { border: 0; border-top: 1px solid $border; margin: 1.2em 0; }
        .note { color: $muted; font-size: 12.5px; }
    """.trimIndent()

    val content: String = if (doc.renderable) {
        val marked = loadAsset(context, "marked.min.js").replace("</script", "<\\/script")
        val purify = loadAsset(context, "purify.min.js").replace("</script", "<\\/script")
        val mdJson = JSONObject.quote(doc.text).replace("</", "<\\/")
        val ownerJs = JSONObject.quote(owner)
        val repoJs = JSONObject.quote(repo)
        val branchJs = JSONObject.quote(branch.ifBlank { "main" })
        """
        <div id="content" class="md">正在渲染 README…</div>
        <script>$marked</script>
        <script>$purify</script>
        <script>
        (function () {
          var md = $mdJson;
          var el = document.getElementById('content');
          try {
            var raw = marked.parse(md, { gfm: true, breaks: false });
            el.innerHTML = DOMPurify.sanitize(raw, { ADD_ATTR: ['target'] });
          } catch (e) {
            // 极旧 WebView 不支持脚本语法时兜底：显示原文，保证可读
            el.innerHTML = '';
            var p = document.createElement('p');
            p.className = 'note';
            p.textContent = 'README 排版渲染失败，以下显示原文，也可用右上角按钮在浏览器中打开。';
            el.appendChild(p);
            var pre = document.createElement('pre');
            pre.textContent = md;
            el.appendChild(pre);
          }
          var base = 'https://github.com/' + $ownerJs + '/' + $repoJs + '/blob/' + $branchJs + '/';
          el.querySelectorAll('a[href]').forEach(function (a) {
            var h = a.getAttribute('href') || '';
            if (!/^[a-z][a-z0-9+.-]*:/i.test(h) && h.charAt(0) !== '#') {
              a.setAttribute('href', base + h.replace(/^\.?\//, ''));
            }
          });
          el.querySelectorAll('img').forEach(function (img) {
            img.setAttribute('loading', 'lazy');
            img.addEventListener('error', function () { img.style.display = 'none'; });
          });
        })();
        </script>
        """.trimIndent()
    } else {
        val escaped = TextUtils.htmlEncode(doc.text)
        "<div class=\"md\"><p class=\"note\">该 README 不是 Markdown 格式（${TextUtils.htmlEncode(doc.fileName)}），以下为原文。</p><pre>$escaped</pre></div>"
    }

    return """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<base href="$rawBase">
<style>$css</style></head>
<body>$content</body></html>"""
}
