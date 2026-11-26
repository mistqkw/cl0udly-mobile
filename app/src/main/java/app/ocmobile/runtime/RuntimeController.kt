package app.ocmobile.runtime

import app.ocmobile.data.Vault
import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import app.ocmobile.api.OpenCodeApi
import app.ocmobile.data.Prefs
import app.ocmobile.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Owns the local server: installs the Ubuntu rootfs and OpenCode, runs
 * `opencode serve` inside proot and keeps the process alive.
 */
class RuntimeController(
    private val app: Application,
    val paths: RuntimePaths,
    private val prefs: Prefs,
    private val api: OpenCodeApi,
) {
    companion object {
        const val ROOTFS_URL = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
        const val ROOTFS_SHA = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
        // Pin a tested version: the client is written against its API.
        const val OC_VERSION = "1.19.4"
        const val OC_SHA = "8568230ccd847dc93e95b9f6894379077d3e014a16b48040743573e77c23e85f"
        const val OC_BIN = "/usr/local/bin/opencode"
        // Node.js for the agent to run JS/npm; OpenCode itself is self-contained and doesn't need it.
        const val NODE_VERSION = "26.13.0"
        const val NODE_URL = "https://nodejs.org/dist/v$NODE_VERSION/node-v$NODE_VERSION-linux-arm64.tar.gz"
        const val NODE_SHA = "439e9c438acdf6a6ffe47418da709153d66c4bed812e30a473faacb107dd2791"
        const val NODE_BIN = "/usr/local/bin/node"
        fun ocUrl(v: String) = "https://github.com/anomalyco/opencode/releases/download/v$v/opencode-linux-arm64.tar.gz"
    }

    val state = MutableStateFlow<RuntimeState>(
        if (!paths.localSupported || prefs.runtimeReady && paths.opencodeBin.exists()) RuntimeState.Stopped else RuntimeState.NotInstalled
    )
    val log = MutableStateFlow<List<String>>(emptyList())

    private val proot = ProotCommand(paths, prefs)
    @Volatile private var process: Process? = null
    @Volatile private var stopRequested = false
    @Volatile private var installing = false

    fun logLine(s: String) = log.update { (it + s).takeLast(600) }

    // ---------- install ----------

    suspend fun install() = withContext(Dispatchers.IO) {
        if (installing || !paths.localSupported) return@withContext
        installing = true
        try {
            step("Preparing", null)
            paths.libDir.mkdirs()
            File(paths.nativeDir, "libtalloc.so").copyTo(File(paths.libDir, "libtalloc.so.2"), overwrite = true)

            if (!paths.rootfsReady) {
                val tgz = File(paths.downloads, "ubuntu-base.tar.gz")
                step("Downloading Ubuntu", 0f)
                Downloader.fetch(ROOTFS_URL, tgz, ROOTFS_SHA) { d, t -> step("Downloading Ubuntu", frac(d, t), mb(d, t)) }
                step("Unpacking Ubuntu", 0f)
                paths.rootfs.deleteRecursively()
                val r = TarExtractor.extract(tgz, paths.rootfs) { d, t -> step("Unpacking Ubuntu", frac(d, t)) }
                logLine("rootfs: ${r.files} files, skipped ${r.skipped}")
                configureRootfs()
                tgz.delete()
            }

            Vault.restore()
            installOpencode(OC_VERSION, OC_URL_OR(OC_VERSION), if (OC_VERSION == "1.19.4") OC_SHA else null)
            smokeTest()

            prefs.runtimeReady = true
            state.value = RuntimeState.Stopped
        } catch (e: Throwable) {
            logLine("Install failed: ${e.message}")
            state.value = RuntimeState.InstallFailed(e.message ?: e.javaClass.simpleName)
        } finally {
            installing = false
        }
    }

    private fun OC_URL_OR(v: String) = ocUrl(v)

    private fun installOpencode(version: String, url: String, sha: String?) {
        val tgz = File(paths.downloads, "opencode-$version.tar.gz")
        step("Downloading OpenCode $version", 0f)
        Downloader.fetch(url, tgz, sha) { d, t -> step("Downloading OpenCode $version", frac(d, t), mb(d, t)) }
        step("Installing OpenCode", 0f)
        val tmp = File(paths.downloads, "oc-extract")
        tmp.deleteRecursively()
        TarExtractor.extract(tgz, tmp) { d, t -> step("Installing OpenCode", frac(d, t)) }
        val bin = tmp.walkTopDown().firstOrNull { it.isFile && it.name == "opencode" } ?: error("No opencode binary in the archive")
        paths.opencodeBin.parentFile?.mkdirs()
        paths.opencodeBin.delete()
        bin.copyTo(paths.opencodeBin, overwrite = true)
        paths.opencodeBin.setExecutable(true, false)
        tmp.deleteRecursively()
        tgz.delete()
        prefs.opencodeVersion = version
    }

    /** Node.js + npm for the agent. Only called from the explicit "Install dev tools" action. */
    private fun installNode(onLine: (String) -> Unit) {
        val bin = paths.host(NODE_BIN)
        if (bin.exists()) return
        val tgz = File(paths.downloads, "node-$NODE_VERSION.tar.gz")
        Downloader.fetch(NODE_URL, tgz, NODE_SHA) { d, t ->
            onLine("Downloading Node.js $NODE_VERSION: ${mb(d, t)}")
        }
        TarExtractor.extract(tgz, paths.host("/usr/local"), strip = 1) { d, t ->
            onLine("Installing Node.js: ${(frac(d, t) ?: 0f).toInt() * 100}%")
        }
        bin.setExecutable(true, false)
        tgz.delete()
        onLine("node.js: $NODE_VERSION")
    }

    private suspend fun smokeTest() {
        step("Checking startup", null)
        suspend fun once(): Pair<Int, String> {
            val out = StringBuilder()
            val code = runGuest(listOf(OC_BIN, "--version"), timeoutSec = 120) { out.appendLine(it) }
            return code to out.toString()
        }
        var (code, out) = once()
        if (code != 0 || !Regex("\\d+\\.\\d+\\.\\d+").containsMatchIn(out)) {
            logLine("First launch failed (code $code), retrying with PROOT_NO_SECCOMP=1")
            prefs.noSeccomp = true
            val second = once()
            code = second.first; out = second.second
            if (code != 0 || !Regex("\\d+\\.\\d+\\.\\d+").containsMatchIn(out)) {
                prefs.noSeccomp = false
                error("opencode does not start in proot (code $code): ${out.trim().takeLast(400)}")
            }
        }
        logLine("opencode: ${out.trim()}")
    }

    private fun configureRootfs() {
        fun w(guest: String, text: String) {
            val f = paths.host(guest)
            f.parentFile?.mkdirs()
            f.delete()
            f.writeText(text)
        }
        w("/etc/resolv.conf", "nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        w("/etc/hosts", "127.0.0.1 localhost\n::1 localhost ip6-localhost\n")
        w("/etc/hostname", "opencode-mobile\n")
        // apt inside proot can't drop privileges to the _apt user.
        w("/etc/apt/apt.conf.d/99proot", "APT::Sandbox::User \"root\";\nAcquire::Retries \"3\";\n")
        val pem = app.assets.open("cacert.pem").use { it.readBytes() }
        for (p in listOf("/etc/ssl/certs/ca-certificates.crt", "/etc/ssl/cert.pem")) {
            val f = paths.host(p); f.parentFile?.mkdirs(); f.delete(); f.writeBytes(pem)
        }
        paths.host("/root/work").mkdirs()
        paths.host("/root/.config/opencode").mkdirs()
        paths.host("/tmp").mkdirs()
        File(paths.rootfs, ".oc-configured").writeText("1")
    }

    private fun step(name: String, p: Float?, detail: String = "") {
        state.value = RuntimeState.Installing(name, p, detail)
    }
    private fun frac(d: Long, t: Long) = if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else null
    private fun mb(d: Long, t: Long) = if (t > 0) "%.0f / %.0f MB".format(d / 1e6, t / 1e6) else "%.0f MB".format(d / 1e6)

    // ---------- run ----------

    /** Health of the server actually in use: the connected PC if one is selected, else this phone. */
    private suspend fun healthNow(port: Int): String? =
        if (Graph.devices.isRemote) api.healthVersionOrThrow() else api.localHealthVersion(port)

    suspend fun supervise() = withContext(Dispatchers.IO) {
        stopRequested = false
        var failures = 0
        var windowStart = System.currentTimeMillis()
        while (isActive && !stopRequested) {
            state.value = RuntimeState.Starting
            val cmd = proot.build(
                listOf(OC_BIN, "serve", "--hostname", "127.0.0.1", "--port", prefs.serverPort),
                cwd = "/root/work",
                extraEnv = mapOf(
                    "OPENCODE_SERVER_PASSWORD" to prefs.serverPassword,
                    "OPENCODE_DISABLE_AUTOUPDATE" to "true",
                ),
            )
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            pb.environment().putAll(proot.env())
            val p = try { pb.start() } catch (e: Exception) {
                state.value = RuntimeState.Crashed("Could not start proot: ${e.message}")
                return@withContext
            }
            process = p
            val port = (prefs.serverPort.toIntOrNull() ?: 4096)
            val tail = ArrayDeque<String>()
            val reader = launch {
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        logLine(line)
                        tail.addLast(line)
                        if (tail.size > 20) tail.removeFirst()
                    }
                }
            }
            try {
                var version: String? = null
                val deadline = System.currentTimeMillis() + 120_000
                while (isActive && p.isAlive && System.currentTimeMillis() < deadline && version == null) {
                    version = try { healthNow(port) } catch (e: Exception) { null }
                    if (version == null) delay(300)
                }
                if (version != null) {
                    state.value = RuntimeState.Running(version)
                    prefs.opencodeVersion = version
                    failures = 0
                }
                // Watchdog: only restart a process that is still alive but truly hung. Check whichever
                // server is in use — the connected PC, or this phone's local one — and be patient:
                // transient slow replies while an agent is busy must not kill the server.
                val dog = launch {
                    var bad = 0
                    while (isActive && p.isAlive) {
                        delay(30_000)
                        val ok = runCatching {
                            kotlinx.coroutines.withTimeout(20_000) { healthNow(port) != null }
                        }.getOrDefault(false)
                        bad = if (ok) 0 else bad + 1
                        if (bad >= 3) { logLine("Server did not answer — restarting"); p.destroy(); break }
                    }
                }
                runInterruptible { p.waitFor() }
                dog.cancel()
            } finally {
                p.destroy()
                if (p.isAlive) { runCatching { p.waitFor(3, TimeUnit.SECONDS) }; if (p.isAlive) p.destroyForcibly() }
                process = null
                reader.cancel()
            }
            if (stopRequested) break
            val code = runCatching { p.exitValue() }.getOrDefault(-1)
            logLine("Server exited (code $code)")
            val now = System.currentTimeMillis()
            if (now - windowStart > 120_000) { failures = 0; windowStart = now }
            failures++
            val reason = tail.lastOrNull { it.contains("error", true) || it.contains("EADDRINUSE", true) || it.contains("panic", true) }
                ?.take(140) ?: "code $code"
            state.value = RuntimeState.Crashed("Server exited ($reason). Restarting…")
            // don't give up: restart with a growing pause (up to 30 s) until the user stops the server
            delay((1500L * failures).coerceAtMost(30_000))
        }
        state.value = RuntimeState.Stopped
    }

    /** The user stopped the server: then we don't start it when they come back to the app. */
    @Volatile var userStopped = false

    /** The server process is still alive (after stopServer it doesn't exit right away). */
    val serverAlive get() = process != null

    fun requestStop() {
        stopRequested = true
        process?.destroy()
    }

    /** Start the server through a foreground service, otherwise Android kills the process in the background. */
    fun startServer() {
        val s = state.value
        if (!paths.localSupported) return
        if (s is RuntimeState.NotInstalled || s is RuntimeState.Installing || s is RuntimeState.InstallFailed) return
        userStopped = false
        ContextCompat.startForegroundService(app, Intent(app, ServerService::class.java).setAction(ServerService.ACTION_START))
    }

    fun stopServer() {
        userStopped = true
        requestStop()
        app.stopService(Intent(app, ServerService::class.java))
        if (state.value !is RuntimeState.NotInstalled) state.value = RuntimeState.Stopped
    }

    /** A long-running process inside Ubuntu (the updater's test server); the caller stops it. */
    fun startGuest(argv: List<String>, cwd: String, extraEnv: Map<String, String>, logTo: File): Process {
        val pb = ProcessBuilder(proot.build(argv, cwd, extraEnv)).redirectErrorStream(true).redirectOutput(logTo)
        pb.environment().putAll(proot.env())
        return pb.start()
    }

    /** Run a command inside Ubuntu (installing git and so on). */
    suspend fun runGuest(
        argv: List<String>,
        cwd: String = "/root",
        timeoutSec: Long = 900,
        extraEnv: Map<String, String> = emptyMap(),
        onLine: (String) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(proot.build(argv, cwd, extraEnv)).redirectErrorStream(true)
        pb.environment().putAll(proot.env())
        val p = pb.start()
        val rd = launch { runCatching { p.inputStream.bufferedReader().forEachLine { onLine(it); logLine(it) } } }
        val done = try { runInterruptible { p.waitFor(timeoutSec, TimeUnit.SECONDS) } } finally { if (p.isAlive) p.destroyForcibly() }
        if (!done) { rd.cancel(); return@withContext -1 }
        rd.join()
        p.exitValue()
    }

    /** Packages the "dev tools" action manages. apt itself only installs the ones that are missing. */
    private val DEV_PACKAGES = listOf(
        "git", "ripgrep", "curl", "ca-certificates", "openssh-client", "unzip", "less", "nano",
        "build-essential", "python3", "libatomic1", "file", "jq", "wget", "gh",
    )

    /**
     * Which managed tools are not installed. Runs in one shell pass (backgrounded checks) so it is
     * fast, and skips node by checking its binary directly.
     */
    suspend fun missingDevTools(): List<String> = withContext(Dispatchers.IO) {
        val out = StringBuilder()
        runGuest(
            listOf("/bin/bash", "-lc", """for p in ${DEV_PACKAGES.joinToString(" ")}; do """ +
                """dpkg-query -W -f='${'$'}{Status}' "${'$'}p" 2>/dev/null | grep -q 'install ok installed' || echo "${'$'}p"; done"""),
            timeoutSec = 120,
        ) { out.appendLine(it) }
        val missing = out.lines().map { it.trim() }.filter { it in DEV_PACKAGES }.toMutableList()
        if (!paths.host(NODE_BIN).exists() && !paths.host("/usr/local/bin/node").exists()) missing.add("node")
        missing
    }

    /**
     * Install only what is missing. apt-get update and the Node download/install run in parallel;
     * apt then installs all missing packages in one pass. Returns 0 when nothing was needed.
     */
    suspend fun installDevTools(onLine: (String) -> Unit): Int = withContext(Dispatchers.IO) {
        val missing = missingDevTools()
        if (missing.isEmpty()) { onLine("All dev tools already installed"); return@withContext 0 }
        val aptMissing = missing.filter { it != "node" }
        val needsNode = "node" in missing
        var nodeOk = true
        var result = 0
        kotlinx.coroutines.coroutineScope {
            val nodeJob = if (needsNode) launch { nodeOk = runCatching { installNode(onLine) }.isSuccess } else null
            // apt-get update only makes sense if we are installing something from apt
            if (aptMissing.isNotEmpty()) {
                onLine("Updating package lists…")
                val rc = runGuest(listOf("/bin/bash", "-lc", "apt-get update -qq"), onLine = onLine)
                result = if (rc == 0) {
                    onLine("Installing: ${aptMissing.joinToString(", ")}")
                    runGuest(
                        listOf("/bin/bash", "-lc",
                            "DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends " +
                                aptMissing.joinToString(" ") + " && ln -sf /usr/bin/python3 /usr/local/bin/python"),
                        onLine = onLine,
                    )
                } else rc
            }
            nodeJob?.join()
        }
        if (!nodeOk && result == 0) result = -1
        onLine(if (result == 0) "✓ Done" else "✗ Failed")
        result
    }

    /** Upgrade all managed packages to their latest versions through apt. */
    suspend fun updateDevTools(onLine: (String) -> Unit): Int = withContext(Dispatchers.IO) {
        onLine("Updating package lists…")
        val rc = runGuest(listOf("/bin/bash", "-lc", "apt-get update -qq"), onLine = onLine)
        if (rc != 0) return@withContext rc
        onLine("Updating dev tools…")
        runGuest(
            listOf("/bin/bash", "-lc", "DEBIAN_FRONTEND=noninteractive apt-get install -y --only-upgrade --no-install-recommends " +
                DEV_PACKAGES.filter { it != "node" }.joinToString(" ")),
            onLine = onLine,
        )
    }

    fun resetRuntime() {
        Vault.save()
        stopServer()
        paths.rootfs.deleteRecursively()
        paths.downloads.deleteRecursively()
        prefs.runtimeReady = false
        state.value = RuntimeState.NotInstalled
    }
}
