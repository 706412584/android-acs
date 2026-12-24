package com.example.ubuntupythonservice

import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.appdevforall.codeonthego.plugins.services.IdeUbuntuService
import org.appdevforall.codeonthego.plugins.services.UbuntuCommandResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult

/**
 * 插件设置页（宿主不提供工具栏/返回键，页面自带返回按钮）：演示 `IdeUbuntuService` 的
 * `isUbuntuReady` / `runCommand` / `startService` / `status` / `logs` / `stopService`。
 */
class UbuntuPythonServiceFragment : Fragment() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private lateinit var statusView: TextView
  private lateinit var logView: TextView
  private var ubuntu: IdeUbuntuService? = null

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    val context = requireContext()
    val root =
      LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(32, 32, 32, 32)
      }
    root.addView(
      Button(context).apply {
        text = "← 返回"
        setOnClickListener { requireActivity().finish() }
      },
    )
    root.addView(
      TextView(context).apply {
        text = "Ubuntu Python 服务（示例）"
        textSize = 20f
        setPadding(0, 16, 0, 8)
      },
    )
    statusView =
      TextView(context).apply {
        text = "状态：未检查"
        setPadding(0, 0, 0, 16)
      }
    root.addView(statusView)

    fun addButton(
      label: String,
      action: () -> Unit,
    ) {
      root.addView(
        Button(context).apply {
          text = label
          setOnClickListener { action() }
        },
      )
    }

    addButton("检查 Ubuntu / Python") { checkPython() }
    addButton("启动 HTTP 服务（127.0.0.1:$PORT）") { startServer() }
    addButton("刷新状态与日志") { refresh() }
    addButton("停止服务") { stopServer() }

    val scroll =
      ScrollView(context).apply {
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
          )
      }
    logView =
      TextView(context).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12f
        text = "（日志显示在这里）"
      }
    scroll.addView(logView)
    root.addView(scroll)
    return root
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    ubuntu =
      UbuntuPythonServicePlugin.contextRef
        ?.services
        ?.get(IdeUbuntuService::class.java)
    if (ubuntu == null) {
      statusView.text = "状态：IdeUbuntuService 不可用（宿主过旧或插件未启用）"
      return
    }
    refresh()
  }

  override fun onDestroyView() {
    scope.cancel()
    super.onDestroyView()
  }

  private fun setStatus(text: String) {
    statusView.text = "状态：$text"
  }

  private fun launchAction(block: suspend IdeUbuntuService.() -> Unit) {
    val service = ubuntu ?: return
    scope.launch {
      try {
        service.block()
      } catch (e: CancellationException) {
        setStatus("插件已禁用或已卸载")
      } catch (e: SecurityException) {
        setStatus("缺少权限：${e.message}")
      } catch (e: Exception) {
        setStatus("出错：${e.message ?: e.javaClass.simpleName}")
      }
    }
  }

  private fun checkPython() {
    setStatus("检查中…")
    launchAction {
      if (!isUbuntuReady()) {
        setStatus("Ubuntu 环境未安装或不可用")
        return@launchAction
      }
      when (val result = runCommand("python3 --version")) {
        is UbuntuCommandResult.Completed -> {
          setStatus("Python 检查完成（退出码 ${result.exitCode}）")
          logView.text =
            buildString {
              append("stdout: ${result.stdout.trim()}\n")
              append("stderr: ${result.stderr.trim()}")
            }
        }

        is UbuntuCommandResult.TimedOut -> {
          setStatus("命令超时（${result.timeoutMs} ms）")
        }

        is UbuntuCommandResult.Failed -> {
          setStatus("失败：${result.reason} — ${result.message}")
        }
      }
    }
  }

  private fun startServer() {
    setStatus("启动中…")
    launchAction {
      when (
        val result =
          startService(
            id = "http",
            command = "python3 -m http.server $PORT --bind 127.0.0.1",
            port = PORT,
          )
      ) {
        is UbuntuServiceStartResult.Started -> {
          val status = result.status
          setStatus(
            "${status.state}，pid=${status.pid ?: "?"}，端口 ${status.port ?: "-"}，就绪=${status.portReady}",
          )
          logView.text = "服务已启动，可在浏览器打开 http://127.0.0.1:$PORT/"
        }

        is UbuntuServiceStartResult.Failed -> {
          setStatus("启动失败：${result.reason} — ${result.message}")
        }
      }
    }
  }

  private fun refresh() {
    setStatus("刷新中…")
    launchAction {
      val status = status("http")
      setStatus(
        if (status == null) {
          "服务未创建"
        } else {
          "${status.state}，pid=${status.pid ?: "?"}，端口 ${status.port ?: "-"}，就绪=${status.portReady}"
        },
      )
      val logs = logs("http", 50)
      logView.text = logs?.text?.ifBlank { "（暂无日志）" } ?: "（暂无日志）"
    }
  }

  private fun stopServer() {
    setStatus("停止中…")
    launchAction {
      val status = stopService("http")
      setStatus(if (status == null) "服务不存在" else "已停止（${status.state}）")
    }
  }

  companion object {
    private const val PORT = 18081
  }
}
