package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.permissions.LinklivePermissionStatus
import com.example.permissions.PermissionChecker
import com.example.viewmodel.WebViewLoadState

const val LINKLIVE_URL = "https://msdigital.site/linklive/adulto.php"
private const val LINKLIVE_HOST = "msdigital.site"

private data class PendingGeolocationPrompt(
    val origin: String,
    val callback: GeolocationPermissions.Callback
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LinkliveWebScreen(
    permissionStatus: LinklivePermissionStatus,
    isOnline: Boolean,
    loadState: WebViewLoadState,
    reloadTrigger: Int,
    onProgressChanged: (Int) -> Unit,
    onPageFinished: () -> Unit,
    onPageError: () -> Unit,
    onRequestReload: () -> Unit,
    onOpenPermissions: () -> Unit,
    onRequestLocationPermissionFromWeb: () -> Unit,
    onSessionCaptured: (userId: String?, token: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var hasFinishedFirstLoad by remember { mutableStateOf(false) }
    var pendingGeoPrompt by remember { mutableStateOf<PendingGeolocationPrompt?>(null) }
    var pendingFileChooserCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    // Zero-permission Android Photo Picker for any file/image input inside the web page
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        pendingFileChooserCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        pendingFileChooserCallback = null
    }

    // Resolve any pending WebView geolocation request once Android location permission updates
    LaunchedEffect(permissionStatus.hasForegroundLocation, pendingGeoPrompt) {
        val pending = pendingGeoPrompt
        if (pending != null && permissionStatus.hasForegroundLocation) {
            pending.callback.invoke(pending.origin, true, true)
            pendingGeoPrompt = null
        }
    }

    // Handle reload triggers (manual button or auto-reconnect)
    LaunchedEffect(reloadTrigger) {
        if (reloadTrigger > 0) {
            val wv = webViewRef
            if (wv != null) {
                if (wv.url.isNullOrBlank() || wv.url == "about:blank") {
                    wv.loadUrl(LINKLIVE_URL)
                } else {
                    wv.reload()
                }
            }
        }
    }

    // Persist cookies whenever app moves to background without pausing WebView JS timers
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    runCatching { CookieManager.getInstance().flush() }
                }
                Lifecycle.Event.ON_RESUME -> {
                    webViewRef?.onResume()
                    webViewRef?.resumeTimers()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { CookieManager.getInstance().flush() }
            pendingFileChooserCallback?.onReceiveValue(null)
            pendingFileChooserCallback = null
        }
    }

    BackHandler(enabled = canGoBack) {
        webViewRef?.goBack()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            LinkliveTopBar(
                permissionStatus = permissionStatus,
                isOnline = isOnline,
                onStatusClick = onOpenPermissions,
                onReloadClick = onRequestReload,
                onPermissionsClick = onOpenPermissions
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("linklive_webview"),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )

                        // Session & cookie persistence
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            setGeolocationEnabled(true)
                            cacheMode = WebSettings.LOAD_DEFAULT
                            loadsImagesAutomatically = true
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            builtInZoomControls = false
                            displayZoomControls = false
                            mediaPlaybackRequiresUserGesture = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            allowFileAccess = false
                            allowContentAccess = true
                            javaScriptCanOpenWindowsAutomatically = false
                        }

                        // JS bridge allowing adulto.php to share usuario_id & auth token directly with native services
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun setAuthToken(token: String?) {
                                    if (!token.isNullOrBlank()) {
                                        onSessionCaptured(null, token)
                                    }
                                }

                                @JavascriptInterface
                                fun setUserId(userId: String?) {
                                    if (!userId.isNullOrBlank()) {
                                        onSessionCaptured(userId, null)
                                    }
                                }

                                @JavascriptInterface
                                fun setSession(userId: String?, token: String?) {
                                    if (!userId.isNullOrBlank() || !token.isNullOrBlank()) {
                                        onSessionCaptured(userId, token)
                                    }
                                }
                            },
                            "LinkliveAndroid"
                        )

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(
                                view: WebView?,
                                url: String?,
                                favicon: Bitmap?
                            ) {
                                super.onPageStarted(view, url, favicon)
                                canGoBack = view?.canGoBack() == true
                                onProgressChanged(15)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                canGoBack = view?.canGoBack() == true
                                hasFinishedFirstLoad = true
                                runCatching { CookieManager.getInstance().flush() }
                                // Sync usuario_id and token stored by adulto.php in storage, globals, URL, or DOM
                                view?.evaluateJavascript(SESSION_SYNC_JS) { rawResult ->
                                    val unescaped = rawResult
                                        ?.trim()
                                        ?.removeSurrounding("\"")
                                        ?.replace("\\\"", "\"")
                                        ?.replace("\\\\", "\\")
                                        ?.takeIf { it.isNotBlank() && it != "null" && it != "undefined" }
                                    if (!unescaped.isNullOrBlank()) {
                                        runCatching {
                                            val obj = org.json.JSONObject(unescaped)
                                            val userId = obj.optString("userId", "").takeIf { it.isNotBlank() }
                                            val token = obj.optString("token", "").takeIf { it.isNotBlank() }
                                            if (userId != null || token != null) {
                                                onSessionCaptured(userId, token)
                                            }
                                        }
                                    }
                                }
                                onPageFinished()
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                if (request?.isForMainFrame == true) {
                                    onPageError()
                                }
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                val scheme = uri.scheme?.lowercase() ?: return false

                                // Handle phone calls, SMS, mail, WhatsApp natively
                                if (scheme == "tel" || scheme == "mailto" || scheme == "sms" || scheme == "whatsapp") {
                                    val action = if (scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW
                                    runCatching {
                                        ctx.startActivity(Intent(action, uri))
                                    }
                                    return true
                                }

                                // Keep Linklive domain inside the WebView
                                val host = uri.host?.lowercase() ?: ""
                                if ((scheme == "https" || scheme == "http") &&
                                    (host == LINKLIVE_HOST || host.endsWith(".$LINKLIVE_HOST"))
                                ) {
                                    return false
                                }

                                // Open other external links safely in system browser
                                if (scheme == "https" || scheme == "http") {
                                    runCatching {
                                        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                    }
                                    return true
                                }

                                return true
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                super.onProgressChanged(view, newProgress)
                                onProgressChanged(newProgress)
                            }

                            override fun onGeolocationPermissionsShowPrompt(
                                origin: String?,
                                callback: GeolocationPermissions.Callback?
                            ) {
                                if (origin == null || callback == null) return
                                val originUri = runCatching { origin.toUri() }.getOrNull()
                                val originHost = originUri?.host?.lowercase() ?: ""
                                val isTrustedOrigin =
                                    originHost == LINKLIVE_HOST || originHost.endsWith(".$LINKLIVE_HOST")

                                if (!isTrustedOrigin) {
                                    callback.invoke(origin, false, false)
                                    return
                                }

                                if (PermissionChecker.check(ctx).hasForegroundLocation) {
                                    callback.invoke(origin, true, true)
                                } else {
                                    pendingGeoPrompt = PendingGeolocationPrompt(origin, callback)
                                    onRequestLocationPermissionFromWeb()
                                }
                            }

                            override fun onPermissionRequest(request: PermissionRequest?) {
                                // Only allow safe protected media/audio resources on trusted origin
                                val originHost = request?.origin?.host?.lowercase() ?: ""
                                val isTrustedOrigin =
                                    originHost == LINKLIVE_HOST || originHost.endsWith(".$LINKLIVE_HOST")
                                if (!isTrustedOrigin) {
                                    request?.deny()
                                    return
                                }
                                request?.deny()
                            }

                            override fun onShowFileChooser(
                                webView: WebView?,
                                filePathCallback: ValueCallback<Array<Uri>>?,
                                fileChooserParams: FileChooserParams?
                            ): Boolean {
                                pendingFileChooserCallback?.onReceiveValue(null)
                                pendingFileChooserCallback = filePathCallback
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                                return true
                            }
                        }

                        webViewRef = this
                        loadUrl(LINKLIVE_URL)
                    }
                }
            )

            // Top thin progress bar during page transitions
            val loadingProgress = (loadState as? WebViewLoadState.Loading)?.progress
            if (loadingProgress != null && hasFinishedFirstLoad) {
                LinearProgressIndicator(
                    progress = { (loadingProgress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .align(Alignment.TopCenter),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primaryContainer
                )
            }

            // Initial calm loading screen before first page finishes
            AnimatedVisibility(
                visible = loadState is WebViewLoadState.Loading && !hasFinishedFirstLoad,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.padding(32.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(52.dp),
                            strokeWidth = 5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.loading_linklive),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            }

            // Friendly full-screen offline / error recovery overlay
            val errorState = loadState as? WebViewLoadState.Error
            AnimatedVisibility(
                visible = errorState != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                if (errorState != null) {
                    WebErrorOverlay(
                        isOffline = errorState.isOffline,
                        onRetry = onRequestReload
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkliveTopBar(
    permissionStatus: LinklivePermissionStatus,
    isOnline: Boolean,
    onStatusClick: () -> Unit,
    onReloadClick: () -> Unit,
    onPermissionsClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp)
            )

            Spacer(modifier = Modifier.weight(1f))

            // Interactive status chip
            val (statusIcon, statusText, chipBg, chipContent) = when {
                !isOnline -> Quadruple(
                    Icons.Filled.WifiOff,
                    stringResource(R.string.status_offline),
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer
                )
                permissionStatus.isFullGpsReady -> Quadruple(
                    Icons.Filled.GpsFixed,
                    stringResource(R.string.status_gps_full),
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer
                )
                permissionStatus.hasForegroundLocation && permissionStatus.isLocationServiceEnabled -> Quadruple(
                    Icons.Filled.GpsNotFixed,
                    stringResource(R.string.status_gps_foreground_only),
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer
                )
                else -> Quadruple(
                    Icons.Filled.GpsOff,
                    stringResource(R.string.status_gps_missing),
                    MaterialTheme.colorScheme.errorContainer,
                    MaterialTheme.colorScheme.onErrorContainer
                )
            }

            Surface(
                shape = CircleShape,
                color = chipBg,
                border = BorderStroke(1.dp, chipContent.copy(alpha = 0.25f)),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onStatusClick)
                    .testTag("status_pill")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = stringResource(R.string.cd_status_indicator),
                        tint = chipContent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = chipContent,
                        maxLines = 1
                    )
                }
            }

            IconButton(
                onClick = onReloadClick,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("reload_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.cd_reload_page),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }

            IconButton(
                onClick = onPermissionsClick,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("permissions_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = stringResource(R.string.cd_open_permissions),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun WebErrorOverlay(
    isOffline: Boolean,
    onRetry: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.size(84.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isOffline) Icons.Filled.WifiOff else Icons.Filled.CloudOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(42.dp)
                    )
                }
            }

            Text(
                text = stringResource(
                    if (isOffline) R.string.error_no_connection_title else R.string.error_page_title
                ),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )

            Text(
                text = stringResource(
                    if (isOffline) R.string.error_no_connection_body else R.string.error_page_body
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(6.dp))

            Button(
                onClick = onRetry,
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .testTag("retry_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.action_retry),
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
    }
}

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)

private const val SESSION_SYNC_JS = """
(function() {
  function readFromStorages(keys) {
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = window.localStorage && window.localStorage.getItem(k);
      if (v) return String(v);
      var s = window.sessionStorage && window.sessionStorage.getItem(k);
      if (s) return String(s);
    }
    return '';
  }
  function readCookie(keys) {
    var parts = (document.cookie || '').split(';');
    for (var i = 0; i < parts.length; i++) {
      var idx = parts[i].indexOf('=');
      if (idx <= 0) continue;
      var name = parts[i].slice(0, idx).trim();
      var val = parts[i].slice(idx + 1).trim();
      if (keys.indexOf(name) !== -1 && val) return decodeURIComponent(val);
    }
    return '';
  }
  try {
    var tokenKeys = ['token', 'auth_token', 'user_token', 'linklive_token', 'session_token', 'jwt', 'api_token'];
    var userKeys = ['usuario_id', 'user_id', 'id_usuario', 'adulto_id', 'uid'];
    var token = readFromStorages(tokenKeys) || readCookie(tokenKeys);
    var userId = readFromStorages(userKeys) || readCookie(userKeys);
    if (!userId) {
      for (var j = 0; j < userKeys.length; j++) {
        var g = window[userKeys[j]];
        if (g !== undefined && g !== null && String(g) !== '') { userId = String(g); break; }
      }
    }
    if (!userId && window.location && window.location.search) {
      var params = new URLSearchParams(window.location.search);
      for (var m = 0; m < userKeys.length; m++) {
        var p = params.get(userKeys[m]);
        if (p) { userId = p; break; }
      }
    }
    if (!userId && document && document.querySelector) {
      var el = document.querySelector('[data-usuario-id], [data-user-id]');
      if (el) userId = el.getAttribute('data-usuario-id') || el.getAttribute('data-user-id') || '';
    }
    return JSON.stringify({ userId: userId || '', token: token || '' });
  } catch (e) {}
  return '{}';
})();
"""
