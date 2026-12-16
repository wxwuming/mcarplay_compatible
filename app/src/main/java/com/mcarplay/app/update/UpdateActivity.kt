/** 设置页的手动更新流程：查询本仓库、下载并校验更新，由用户确认系统安装。 */
package com.mcarplay.app.update

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import com.mcarplay.app.BuildConfig
import com.mcarplay.app.R
import com.mcarplay.app.SessionController
import com.mcarplay.app.carlife.CarLifeDiagnostics
import com.mcarplay.app.i18n.AppLanguage
import com.mcarplay.app.ui.EdgeToEdge
import com.mcarplay.app.ui.WhatsNewDialog
import com.mcarplay.app.util.Bg
import com.mcarplay.app.util.DebugFileLog
import java.io.File

/** APK 大小显示采用的每 KiB 字节数。 */
private const val BYTES_PER_KIB = 1024

/** 启动新下载前保留的最近已下载 APK 个数。 */
private const val CACHED_APK_COUNT = 2

/** 除最后一次进度外，刷新主线程的最短间隔，单位为毫秒。 */
private const val PROGRESS_INTERVAL_MS = 250L

/** 进度条满刻度，单位为百分比。 */
private const val FULL_PROGRESS = 100L

/** 不可操作控件的透明度，范围为 0 至 1。 */
private const val DISABLED_ALPHA = 0.45f

/** 由 Android 无参构造的更新页，退出页面即取消尚未完成的任务。 */
class UpdateActivity : AppCompatActivity() {
    /** 当前操作状态和错误提示。 */
    private lateinit var status: TextView

    /** 当前候选版本的本地化说明。 */
    private lateinit var notes: TextView

    /** 查询与下载进度。 */
    private lateinit var progress: ProgressBar

    /** 手动重查按钮。 */
    private lateinit var check: Button

    /** 下载候选 APK 的入口。 */
    private lateinit var download: Button

    /** 交给系统安装器的入口。 */
    private lateinit var install: Button

    /** 取消当前任务的入口。 */
    private lateinit var cancel: Button

    /** 是否检查预发布版本。 */
    private lateinit var preview: CheckBox

    /** 当前频道选出的最新发行项。 */
    private var candidate: GitHubRelease? = null

    /** 完成下载并通过第一轮身份校验的文件。 */
    private var verified: DownloadedUpdate? = null

    /** 本页面持有的可取消任务。 */
    private var activeJob: UpdateJob? = null

    /** 是否正在执行更新任务。 */
    private val busy: Boolean get() = activeJob != null

    /** 是否正在等待用户批准此应用作为安装来源。 */
    private var pendingInstall = false

    /** 安装来源权限页面返回后，仅对用户主动发起的安装重新校验。 */
    private val unknownSources =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (pendingInstall) {
                pendingInstall = false
                if (packageManager.canRequestPackageInstalls()) {
                    requestInstall()
                } else {
                    status.setText(R.string.update_source_denied)
                }
            }
        }

    /** 使用 [savedInstanceState] 恢复页面，绑定操作并检查当前频道，无返回值。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_update)
        EdgeToEdge.padContent(this)
        status = findViewById(R.id.updateStatus)
        notes = findViewById(R.id.updateNotes)
        // 没有内容时不显示空卡片
        notes.doAfterTextChanged { notes.visibility = if (it.isNullOrEmpty()) View.GONE else View.VISIBLE }
        progress = findViewById(R.id.updateProgress)
        check = findViewById(R.id.updateCheck)
        download = findViewById(R.id.updateDownload)
        install = findViewById(R.id.updateInstall)
        cancel = findViewById(R.id.updateCancel)
        preview = findViewById(R.id.updatePreview)
        findViewById<TextView>(R.id.updateCurrent).text =
            getString(
                R.string.update_current,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
                BuildConfig.RELEASE_TAG.ifBlank { getString(R.string.update_unknown_tag) },
                UpdateSource.REPOSITORY,
            )
        val preferences = getSharedPreferences("updates", MODE_PRIVATE)
        preview.isChecked = preferences.getBoolean("includePreviews", true)
        preview.setOnCheckedChangeListener { _, value ->
            preferences.edit().putBoolean("includePreviews", value).apply()
            requestCheck()
        }
        check.setOnClickListener { requestCheck() }
        download.setOnClickListener { requestDownload() }
        install.setOnClickListener { requestInstall() }
        cancel.setOnClickListener {
            activeJob?.cancel()
            status.setText(R.string.update_cancelling)
            cancel.isEnabled = false
        }
        findViewById<Button>(R.id.updateBrowser).setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(candidate?.pageUrl ?: UpdateSource.RELEASES_URL))) }
                .onFailure { status.text = getString(R.string.update_browser_failed, UpdateSource.RELEASES_URL) }
        }
        findViewById<View>(R.id.updateBack).setOnClickListener { finish() }
        refresh()
        requestCheck()
    }

    /** 无入参；返回当前是否没有连接、建连或自检任务，忙碌时提示用户。 */
    private fun connectionIdle(): Boolean {
        if (SessionController.isSessionRunning() || SessionController.sessionStarting.get() || CarLifeDiagnostics.isRunning()) {
            status.setText(R.string.update_connection_active)
            return false
        }
        return true
    }

    /** 按用户选择的频道异步查询本仓库，刷新状态和版本说明，无入参和返回值。 */
    private fun requestCheck() {
        if (busy || !connectionIdle()) return
        candidate = null
        verified = null
        notes.text = ""
        val includePreviews = preview.isChecked
        status.setText(R.string.update_checking)
        task({ job ->
            UpdateSource.fetch(GitHubHttp, includePreviews, job)
        }) { release ->
            candidate = release
            if (release == null) {
                status.setText(R.string.update_no_release)
            } else {
                val relation = relation(release)
                status.text =
                    when (relation) {
                        UpdateRelation.Newer ->
                            getString(if (release.preview) R.string.update_new_preview else R.string.update_new_stable, release.version.tag)
                        UpdateRelation.Same -> getString(R.string.update_latest, release.version.tag)
                        UpdateRelation.Older -> getString(R.string.update_older, release.version.tag)
                        UpdateRelation.UnknownSameBase -> getString(R.string.update_same_base, release.version.tag)
                    }
                // 发行说明是中英双语的 CHANGELOG 条目：只显示当前界面语言那一半
                val body =
                    ReleaseNotes.localize(release.notes, AppLanguage.current(this))?.let(WhatsNewDialog::render)
                        ?: release.notes.ifBlank { getString(R.string.update_no_notes) }
                notes.text =
                    SpannableStringBuilder(getString(R.string.update_release_notes, release.title, release.apk.size / BYTES_PER_KIB))
                        .append(body)
                if (BuildConfig.DEBUG) notes.append(getString(R.string.update_debug_warning))
                if (BuildConfig.FLAVOR != "standard") notes.append(getString(R.string.update_remote_warning))
            }
        }
    }

    /** 比较 [release] 与安装包内的版本和发行标签，返回更新关系。 */
    private fun relation(release: GitHubRelease): UpdateRelation {
        val base =
            ReleaseVersion.parse(BuildConfig.BASE_VERSION)
                ?: throw UpdateException("LOCAL_VERSION", "当前版本格式无法识别，请打开发行页")
        return compareRelease(release.version, base, BuildConfig.RELEASE_TAG)
    }

    /** 下载并校验当前候选版本，报告进度并移除验证失败的文件，无入参和返回值。 */
    private fun requestDownload() {
        val release = candidate ?: return
        if (!connectionIdle() || relation(release) != UpdateRelation.Newer) return
        status.text = getString(R.string.update_downloading, release.version.tag)
        verified = null
        task({ job ->
            val directory = File(cacheDir, "updates")
            directory.listFiles()?.filter { it.name.startsWith("update-") && it.extension == "part" }?.forEach { it.delete() }
            directory
                .listFiles()
                ?.filter { it.name.startsWith("mcarplay-update-") && it.extension == "apk" }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(CACHED_APK_COUNT)
                ?.forEach { it.delete() }
            var lastProgress = 0L
            val artifact =
                UpdateDownloader().download(release, directory, job) { received, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastProgress >= PROGRESS_INTERVAL_MS || received == total) {
                        lastProgress = now
                        ui {
                            progress.isIndeterminate = false
                            progress.progress = (received * FULL_PROGRESS / total).toInt()
                            status.text = getString(R.string.update_download_progress, received / BYTES_PER_KIB, total / BYTES_PER_KIB)
                        }
                    }
                }
            try {
                ApkUpdateVerifier.verify(applicationContext, artifact, release, job)
                check(artifact.file.setReadOnly()) { "Cannot protect verified update file" }
                artifact
            } catch (error: Exception) {
                artifact.file.delete()
                throw error
            }
        }) { artifact ->
            verified = artifact
            status.setText(R.string.update_verified)
            notes.append(getString(R.string.update_hash, artifact.sha256))
        }
    }

    /** 再次校验 APK，经用户授权后调用系统安装器，无入参和返回值。 */
    private fun requestInstall() {
        val artifact = verified ?: return
        val release = candidate ?: return
        if (!connectionIdle()) return
        status.setText(R.string.update_verifying)
        task({ job -> ApkUpdateVerifier.verify(applicationContext, artifact, release, job) }) {
            if (!connectionIdle()) return@task
            if (!packageManager.canRequestPackageInstalls()) {
                pendingInstall = true
                runCatching {
                    unknownSources.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }.onFailure {
                    pendingInstall = false
                    status.setText(R.string.update_source_failed)
                }
            } else {
                runCatching {
                    val uri = FileProvider.getUriForFile(this, "$packageName.updates", artifact.file)
                    startActivity(
                        Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                    )
                    status.setText(R.string.update_installer_opened)
                }.onFailure { status.setText(R.string.update_installer_failed) }
            }
        }
    }

    /** 后台执行可取消的 [work]，成功后在主线程调用 [success]，统一显示错误；无返回值。 */
    private fun <T> task(
        work: (UpdateJob) -> T,
        success: (T) -> Unit,
    ) {
        if (busy) return
        val job = UpdateJobs.acquire()
        if (job == null) {
            status.setText(R.string.update_busy)
            return
        }
        activeJob = job
        refresh()
        Bg.run("github-update") {
            val result = runCatching { work(job).also { job.check() } }
            result.exceptionOrNull()?.let { error ->
                DebugFileLog.append(
                    applicationContext,
                    "UPDATE: failed type=${error.javaClass.simpleName} code=${(error as? UpdateException)?.code}",
                )
            }
            UpdateJobs.release(job)
            ui {
                activeJob = null
                val outcome = if (job.isCancelled) Result.failure<T>(UpdateException("CANCELLED", "更新操作已取消")) else result
                outcome.fold(success) { error ->
                    status.text =
                        if (error is UpdateException) {
                            getString(R.string.update_error, UpdateErrorText.message(this, error), error.code)
                        } else {
                            getString(R.string.update_failed)
                        }
                }
                refresh()
            }
        }
    }

    /** 根据当前任务、版本和验证结果设置可用操作，无入参和返回值。 */
    private fun refresh() {
        check.isEnabled = !busy
        preview.isEnabled = !busy
        cancel.visibility = if (busy) View.VISIBLE else View.GONE
        cancel.isEnabled = busy
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        progress.isIndeterminate = true
        download.isEnabled = !busy &&
            verified == null &&
            BuildConfig.FLAVOR == "standard" &&
            candidate?.let { relation(it) == UpdateRelation.Newer } == true
        install.isEnabled = !busy && verified != null
        listOf(check, download, install, cancel, preview).forEach { it.alpha = if (it.isEnabled) 1f else DISABLED_ALPHA }
    }

    /** 页面仍有效时在主线程执行 [block]，无返回值。 */
    private fun ui(block: () -> Unit) {
        runOnUiThread { if (!isFinishing && !isDestroyed) block() }
    }

    /** 页面销毁时取消当前更新任务，无入参和返回值。 */
    override fun onDestroy() {
        activeJob?.cancel()
        super.onDestroy()
    }
}
