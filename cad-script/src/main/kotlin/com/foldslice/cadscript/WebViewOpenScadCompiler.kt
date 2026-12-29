package com.foldslice.cadscript

import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

private const val JAVASCRIPT_BRIDGE_NAME: String = "FoldSliceCadBridge"
private const val HTTP_OK: Int = 200
private const val HTTP_FORBIDDEN: Int = 403
private const val HTTP_INTERNAL_ERROR: Int = 500
private const val SANDBOX_HOST: String = "openscad.foldslice.internal"
private const val RUNNER_URL: String = "${CadScriptLimits.OPENSCAD_SANDBOX_ORIGIN}/runner.html"
private const val OPENSCAD_JS_URL: String = "${CadScriptLimits.OPENSCAD_SANDBOX_ORIGIN}/openscad.js"
private const val RUNNER_PATH: String = "/runner.html"
private const val OPENSCAD_JS_PATH: String = "/openscad.js"

/**
 * Raw output produced by an OpenSCAD execution runtime prior to post-processing and mesh parsing.
 */
data class OpenScadRawOutput(
    val stlText: String?,
    val diagnosticLines: List<String>,
    val failureMessage: String? = null,
    val outputBytesExceeded: Long? = null,
)

/**
 * Seam abstracting the OpenSCAD WebAssembly execution runtime for JVM unit testing.
 */
fun interface OpenScadCompileRunner {
    suspend fun run(source: String, timeoutMs: Long, maxOutputBytes: Long): OpenScadRawOutput
}

/**
 * Strict URL allowlist policy for the offline sandboxed OpenSCAD WebView.
 */
internal object OpenScadSandboxPolicy {
    data class AssetEntry(val assetPath: String, val mimeType: String)

    fun resolveAllowedAsset(urlString: String?): AssetEntry? {
        if (urlString.isNullOrBlank()) {
            return null
        }
        val parsed =
            try {
                URI(urlString)
            } catch (_: URISyntaxException) {
                return null
            }
        if (parsed.scheme != "https" || parsed.host != SANDBOX_HOST || parsed.port != -1) {
            return null
        }
        if (parsed.rawQuery != null || parsed.rawFragment != null || parsed.rawUserInfo != null) {
            return null
        }
        return when (parsed.rawPath) {
            RUNNER_PATH -> AssetEntry(CadScriptLimits.OPENSCAD_RUNNER_ASSET_PATH, "text/html")
            OPENSCAD_JS_PATH -> AssetEntry(CadScriptLimits.OPENSCAD_ASSET_PATH, "text/javascript")
            else -> null
        }
    }

    fun isAllowedUrl(urlString: String?): Boolean = resolveAllowedAsset(urlString) != null

    const val ENTRY_RUNNER_URL: String = RUNNER_URL
    const val ENTRY_OPENSCAD_URL: String = OPENSCAD_JS_URL
}

/**
 * Offline OpenSCAD compiler backed by a sandboxed hidden Android WebView running `openscad-wasm`.
 */
class WebViewOpenScadCompiler(
    private val runner: OpenScadCompileRunner,
    private val timeoutMs: Long = CadScriptLimits.DEFAULT_COMPILE_TIMEOUT_MS,
    private val maxOutputBytes: Long = CadScriptLimits.MAX_STL_OUTPUT_BYTES,
) : CadScriptCompiler {
    constructor(
        context: Context,
        timeoutMs: Long = CadScriptLimits.DEFAULT_COMPILE_TIMEOUT_MS,
        maxOutputBytes: Long = CadScriptLimits.MAX_STL_OUTPUT_BYTES,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    ) : this(
        runner = AndroidWebViewOpenScadRunner(context.applicationContext, mainDispatcher),
        timeoutMs = timeoutMs,
        maxOutputBytes = maxOutputBytes,
    )

    init {
        require(timeoutMs > 0L) { "timeoutMs must be positive, got $timeoutMs." }
        require(maxOutputBytes > 0L) { "maxOutputBytes must be positive, got $maxOutputBytes." }
    }

    override suspend fun compile(
        source: String,
        language: CadScriptLanguage,
        outputStlFile: File,
        userApprovedExecution: Boolean,
    ): CadCompileResult {
        if (language != CadScriptLanguage.OPENSCAD) {
            throw CadScriptException.CompileFailed(
                diagnostics = emptyList(),
                message = "WebViewOpenScadCompiler only supports OpenSCAD; use CompanionCadClient for ${language.displayName}.",
            )
        }
        if (source.isBlank()) {
            throw CadScriptException.CompileFailed(
                diagnostics = emptyList(),
                message = "OpenSCAD source script is empty.",
            )
        }

        OpenScadSecurityValidator.validate(source)

        val raw =
            try {
                withTimeout(timeoutMs) {
                    runner.run(source = source, timeoutMs = timeoutMs, maxOutputBytes = maxOutputBytes)
                }
            } catch (e: TimeoutCancellationException) {
                throw CadScriptException.CompileTimeout(
                    message = "OpenSCAD compilation exceeded the timeout of ${timeoutMs}ms.",
                    cause = e,
                )
            }

        if (raw.outputBytesExceeded != null) {
            throw CadScriptException.OutputLimitExceeded(
                "Compiled OpenSCAD STL output (${raw.outputBytesExceeded} bytes) exceeds limit of $maxOutputBytes bytes.",
            )
        }

        val diagnostics = OpenScadSecurityValidator.parseDiagnostics(raw.diagnosticLines)
        val stlText = raw.stlText
        if (stlText == null || raw.failureMessage != null) {
            val message = buildFailureMessage(raw.failureMessage, diagnostics)
            throw CadScriptException.CompileFailed(diagnostics = diagnostics, message = message)
        }
        if (stlText.length.toLong() > maxOutputBytes) {
            throw CadScriptException.OutputLimitExceeded(
                "Compiled OpenSCAD STL output exceeds limit of $maxOutputBytes bytes.",
            )
        }
        val stlBytes = stlText.toByteArray(Charsets.UTF_8)
        if (stlBytes.size.toLong() > maxOutputBytes) {
            throw CadScriptException.OutputLimitExceeded(
                "Compiled OpenSCAD STL output (${stlBytes.size} bytes) exceeds limit of $maxOutputBytes bytes.",
            )
        }

        val warnings = diagnostics.filterNot { it.isError }.map { it.message }
        val sourceHash = CadCompilePostProcessor.sha256Hex(source)
        return CadCompilePostProcessor.writeAndParseStl(
            stlBytes = stlBytes,
            outputStlFile = outputStlFile,
            warnings = warnings,
            diagnostics = diagnostics,
            sourceHash = sourceHash,
            maxOutputBytes = maxOutputBytes,
        )
    }

    private fun buildFailureMessage(failureMessage: String?, diagnostics: List<CadDiagnostic>): String {
        val firstError = diagnostics.firstOrNull { it.isError }?.message
        return when {
            !firstError.isNullOrBlank() -> "OpenSCAD compilation failed: $firstError"
            !failureMessage.isNullOrBlank() -> "OpenSCAD compilation failed: $failureMessage"
            else -> "OpenSCAD compilation failed with no STL output."
        }
    }
}

private class AndroidWebViewOpenScadRunner(private val appContext: Context, private val mainDispatcher: CoroutineDispatcher) :
    OpenScadCompileRunner {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun run(source: String, timeoutMs: Long, maxOutputBytes: Long): OpenScadRawOutput {
        var webView: WebView? = null
        val destroyed = AtomicBoolean(false)

        suspend fun destroyWebViewOnMain() {
            if (!destroyed.compareAndSet(false, true)) {
                return
            }
            withContext(NonCancellable + mainDispatcher) {
                webView?.let { active ->
                    active.stopLoading()
                    active.removeJavascriptInterface(JAVASCRIPT_BRIDGE_NAME)
                    active.loadUrl("about:blank")
                    active.clearHistory()
                    active.clearCache(true)
                    active.destroy()
                }
                webView = null
            }
        }

        try {
            return withContext(mainDispatcher) {
                suspendCancellableCoroutine { continuation ->
                    val completed = AtomicBoolean(false)
                    val compileStarted = AtomicBoolean(false)
                    val createdView = WebView(appContext)
                    webView = createdView

                    configureHardenedSettings(createdView.settings)

                    val bridge =
                        FoldSliceCadBridge(
                            json = json,
                            onReadyCallback = {
                                if (compileStarted.compareAndSet(false, true) && continuation.isActive) {
                                    CoroutineScope(mainDispatcher).launch {
                                        if (continuation.isActive && !destroyed.get()) {
                                            val quotedSource = json.encodeToString(String.serializer(), source)
                                            createdView.evaluateJavascript(
                                                "window.foldsliceCompile($quotedSource, $maxOutputBytes);",
                                                null,
                                            )
                                        }
                                    }
                                }
                            },
                            onResultCallback = { rawResult ->
                                if (completed.compareAndSet(false, true) && continuation.isActive) {
                                    continuation.resume(rawResult)
                                }
                            },
                        )

                    createdView.addJavascriptInterface(bridge, JAVASCRIPT_BRIDGE_NAME)
                    createdView.webViewClient =
                        SandboxWebViewClient(
                            appContext = appContext,
                            onFatalError = { errorMessage ->
                                if (completed.compareAndSet(false, true) && continuation.isActive) {
                                    continuation.resume(
                                        OpenScadRawOutput(
                                            stlText = null,
                                            diagnosticLines = listOf("ERROR: $errorMessage"),
                                            failureMessage = errorMessage,
                                        ),
                                    )
                                }
                            },
                        )

                    continuation.invokeOnCancellation {
                        CoroutineScope(mainDispatcher).launch {
                            destroyWebViewOnMain()
                        }
                    }

                    createdView.loadUrl(OpenScadSandboxPolicy.ENTRY_RUNNER_URL)
                }
            }
        } finally {
            destroyWebViewOnMain()
        }
    }

    private fun configureHardenedSettings(settings: WebSettings) {
        // Offline OpenSCAD WASM compilation requires JS execution; network, file, content, and storage APIs stay locked down.
        // Web SQL database storage is disabled by default on minSdk 31+ and setDatabaseEnabled is deprecated in API 36.
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        settings.blockNetworkImage = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.safeBrowsingEnabled = true
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
    }
}

private class SandboxWebViewClient(private val appContext: Context, private val onFatalError: (String) -> Unit) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
        val url = request?.url?.toString()
        val method = request?.method
        if (method != null && !method.equals("GET", ignoreCase = true)) {
            return forbiddenResponse()
        }
        val assetEntry = OpenScadSandboxPolicy.resolveAllowedAsset(url) ?: return forbiddenResponse()
        return try {
            val stream = appContext.assets.open(assetEntry.assetPath)
            WebResourceResponse(
                assetEntry.mimeType,
                Charsets.UTF_8.name(),
                HTTP_OK,
                "OK",
                mapOf(
                    "Cache-Control" to "no-store",
                    "X-Content-Type-Options" to "nosniff",
                ),
                stream,
            )
        } catch (e: IOException) {
            onFatalError("Failed to load bundled OpenSCAD asset '${assetEntry.assetPath}': ${e.message}")
            WebResourceResponse(
                "text/plain",
                Charsets.UTF_8.name(),
                HTTP_INTERNAL_ERROR,
                "Internal Server Error",
                emptyMap(),
                ByteArrayInputStream("Missing OpenSCAD asset.".toByteArray(Charsets.UTF_8)),
            )
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
        val reason = if (detail?.didCrash() == true) "crashed" else "was killed by the system"
        onFatalError("OpenSCAD WebView renderer process $reason.")
        return true
    }

    private fun forbiddenResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        Charsets.UTF_8.name(),
        HTTP_FORBIDDEN,
        "Forbidden",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream("Blocked by FoldSlice offline sandbox policy.".toByteArray(Charsets.UTF_8)),
    )
}

private class FoldSliceCadBridge(
    private val json: Json,
    private val onReadyCallback: () -> Unit,
    private val onResultCallback: (OpenScadRawOutput) -> Unit,
) {
    @JavascriptInterface
    fun onReady() {
        onReadyCallback()
    }

    @JavascriptInterface
    fun onSuccess(stlText: String, diagnosticsJson: String) {
        onResultCallback(
            OpenScadRawOutput(
                stlText = stlText,
                diagnosticLines = decodeLines(diagnosticsJson),
            ),
        )
    }

    @JavascriptInterface
    fun onError(diagnosticsJson: String, message: String) {
        onResultCallback(
            OpenScadRawOutput(
                stlText = null,
                diagnosticLines = decodeLines(diagnosticsJson),
                failureMessage = message.ifBlank { "OpenSCAD compilation failed." },
            ),
        )
    }

    @JavascriptInterface
    fun onOutputLimitExceeded(actualBytes: Long, maxBytes: Long) {
        onResultCallback(
            OpenScadRawOutput(
                stlText = null,
                diagnosticLines = listOf("ERROR: Output exceeded limit ($actualBytes > $maxBytes bytes)."),
                outputBytesExceeded = actualBytes,
            ),
        )
    }

    private fun decodeLines(rawJson: String): List<String> = try {
        json.decodeFromString(ListSerializer(String.serializer()), rawJson)
    } catch (_: IllegalArgumentException) {
        if (rawJson.isBlank()) emptyList() else listOf(rawJson)
    }
}
