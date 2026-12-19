package com.tom.rv2ide.services.localmodel.preflight

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import androidx.annotation.StringRes
import com.tom.rv2ide.R
import com.tom.rv2ide.app.configuration.CpuArch
import com.tom.rv2ide.app.configuration.IDEBuildConfigProvider
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.assets.LocalModelFormat
import java.io.File

internal object LocalModelPreflight {
  private const val MIB = 1024L * 1024L
  private const val DISK_RESERVE = 256 * MIB
  private const val SYSTEM_RESERVE = 512 * MIB
  // 黑鲨 4K 单 slot、F16 KV、ubatch=128 服务峰值分别约 881/1563 MiB，仍保留缓冲余量。
  private const val CPU_BUFFERS = 384 * MIB
  // Edge0 35B 的专家权重按需从存储读取；PJA110 32K 上下文实测峰值约 4.5–5.7 GiB。
  private const val EDGE0_RAM = 6L * 1024 * MIB
  private const val BLACK_SHARK_2 = "Snapdragon 855 (SKW-A0)"

  data class CpuCluster(val cores: Int, val maxKhz: Long, val currentKhz: Long?, val capacity: Long?)

  data class Device(
      val arm64: Boolean,
      val totalRam: Long,
      val availableRam: Long,
      val lowRamThreshold: Long,
      val lowMemory: Boolean,
      val availableDisk: Long,
      val soc: String?,
      val clusters: List<CpuCluster>,
      val threads: Int,
      val thermal: Int?,
      val cpuVariant: CpuVariant = CpuVariant.GENERIC,
  )

  data class Assessment(
      val modelBytesLeft: Long,
      val requiredDisk: Long,
      val requiredRam: Long,
      val installBlock: Block?,
      val startBlock: Block?,
  )

  enum class Block(@StringRes val messageRes: Int) {
    ABI(R.string.acs_local_abi_block),
    CPU(R.string.acs_local_cpu_block),
    DISK(R.string.acs_local_disk_block),
    TOTAL_RAM(R.string.acs_local_ram_block),
    AVAILABLE_RAM(R.string.acs_local_ram_start_block),
  }

  enum class CpuVariant { GENERIC, DOTPROD, I8MM }

  fun device(context: Context): Device {
    val memory = ActivityManager.MemoryInfo().also {
      checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(it)
    }
    val clusters = readClusters()
    val soc = when {
      Build.MANUFACTURER.equals("blackshark", ignoreCase = true) && Build.MODEL == "SKW-A0" &&
          Build.BOARD == "skywalker" -> BLACK_SHARK_2
      Build.VERSION.SDK_INT >= 31 -> Build.SOC_MODEL
      else -> Build.HARDWARE
    }?.takeUnless { it.isBlank() || it == Build.UNKNOWN }
    return Device(
        Process.is64Bit() && Build.SUPPORTED_ABIS.firstOrNull() == CpuArch.AARCH64.abi &&
            IDEBuildConfigProvider.getInstance().cpuAbiName == CpuArch.AARCH64.abi,
        memory.totalMem, memory.availMem, memory.threshold, memory.lowMemory,
        StatFs(context.filesDir.absolutePath).availableBytes, soc, clusters,
        threadsFor(Runtime.getRuntime().availableProcessors(), clusters),
        if (Build.VERSION.SDK_INT >= 29) context.getSystemService(PowerManager::class.java)?.currentThermalStatus else null,
        cpuVariant(),
    )
  }

  fun assess(asset: LocalModelAsset, device: Device, modelBytesLeft: Long, runtimeSpace: Long): Assessment {
    val disk = modelBytesLeft + runtimeSpace + DISK_RESERVE
    val ram = if (asset.format == LocalModelFormat.EDGE0) EDGE0_RAM
        else asset.bytes + asset.kvBytesPerTokenF16 * asset.target.contextTokens + CPU_BUFFERS +
            maxOf(device.lowRamThreshold, SYSTEM_RESERVE)
    val commonBlock = when {
      !device.arm64 -> Block.ABI
      asset.format == LocalModelFormat.EDGE0 && device.cpuVariant != CpuVariant.I8MM -> Block.CPU
      device.totalRam < ram -> Block.TOTAL_RAM
      else -> null
    }
    return Assessment(modelBytesLeft, disk, ram,
        commonBlock ?: Block.DISK.takeIf { device.availableDisk < disk },
        commonBlock ?: Block.AVAILABLE_RAM.takeIf { device.lowMemory || device.availableRam < ram })
  }

  /** 只判断系统有没有 OpenCL 库；能不能真正跑起来由运行时自检和启动检查决定。 */
  fun hasOpenCl(): Boolean = File("/vendor/lib64/libOpenCL.so").isFile

  /** 按 /proc/cpuinfo 的 Features 选择已编译的 CPU 变体；识别不了时回退通用包。 */
  fun cpuVariant(): CpuVariant {
    val features = runCatching {
      File("/proc/cpuinfo").useLines { lines ->
        lines.firstOrNull { it.startsWith("Features") }?.substringAfter(':', "")
      }
    }.getOrNull()
    return classifyCpuFeatures(features)
  }

  internal fun classifyCpuFeatures(features: String?): CpuVariant {
    val set = features.orEmpty().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()
    return when {
      "i8mm" in set && "asimddp" in set && "asimdhp" in set -> CpuVariant.I8MM
      "asimddp" in set && "asimdhp" in set -> CpuVariant.DOTPROD
      else -> CpuVariant.GENERIC
    }
  }

  internal fun threadsFor(available: Int, clusters: List<CpuCluster>): Int {
    val usable = available.coerceAtLeast(1)
    if (clusters.size < 2) return minOf(2, usable)
    val useCapacity = clusters.all { it.capacity != null } && clusters.map { it.capacity }.distinct().size > 1
    val rank: (CpuCluster) -> Long = { if (useCapacity) it.capacity!! else it.maxKhz }
    val slowest = clusters.minOf(rank)
    val fasterCores = clusters.filter { rank(it) > slowest }.sumOf { it.cores }
    return minOf(4, usable, if (fasterCores == 0) 2 else fasterCores)
  }

  // SKW-A0 同构建 llama-bench 预热后 5 次 tg128，CPU/F16，batch 256/128，关闭 repack。
  // 仅作为同机型 4K 配置的解码参考，不包含提示处理与首字等待。
  fun estimateDecodeSeconds(
      target: com.tom.rv2ide.services.localmodel.contract.LocalModelTarget,
      device: Device,
      runtime: String,
  ): ClosedFloatingPointRange<Double>? {
    if (!device.arm64 || device.soc != BLACK_SHARK_2 || device.threads != 4 ||
        (device.thermal ?: 0) >= 2 || runtime != "1.1.1-1+acs1" || target.contextTokens != 4096) return null
    if (device.clusters.map { it.cores to it.maxKhz } !=
        listOf(4 to 1785600L, 3 to 2419200L, 1 to 2841600L)) return null
    return when (target.sha256) {
      "ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a" -> secondsPerToken(20.4566, 25.64)
      "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897" -> secondsPerToken(7.76864, 7.77624)
      else -> null
    }
  }

  internal fun secondsPerToken(lowTokensPerSecond: Double, highTokensPerSecond: Double): ClosedFloatingPointRange<Double> {
    require(lowTokensPerSecond.isFinite() && highTokensPerSecond.isFinite() &&
        lowTokensPerSecond > 0.0 && lowTokensPerSecond <= highTokensPerSecond)
    return 1.0 / highTokensPerSecond..1.0 / lowTokensPerSecond
  }

  private fun readClusters(): List<CpuCluster> {
    val sysCpu = File("/sys/devices/system/cpu")
    val allowed = runCatching {
      File("/proc/self/status").useLines { lines ->
        lines.firstOrNull { it.startsWith("Cpus_allowed_list:") }?.substringAfter(':')?.let(::cpuIds)
      }
    }.getOrNull()
    return File(sysCpu, "cpufreq").listFiles().orEmpty().filter { it.name.matches(Regex("policy[0-9]+")) }
        .mapNotNull { policy ->
          val maxKhz = readPositive(File(policy, "cpuinfo_max_freq")) ?: return@mapNotNull null
          val ids = runCatching { cpuIds(File(policy, "related_cpus").readText()) }.getOrNull()
              ?.filter { allowed == null || it in allowed }.orEmpty()
          if (ids.isEmpty()) return@mapNotNull null
          CpuCluster(ids.size, maxKhz, readPositive(File(policy, "scaling_cur_freq")),
              readPositive(File(sysCpu, "cpu${ids[0]}/cpu_capacity")))
        }.sortedBy { it.maxKhz }
  }

  private fun readPositive(file: File): Long? =
      runCatching { file.readText().trim().toLongOrNull()?.takeIf { it > 0 } }.getOrNull()

  private fun cpuIds(text: String): Set<Int> = buildSet {
    for (part in text.trim().split(Regex("[,\\s]+"))) {
      val start = part.substringBefore('-').toIntOrNull() ?: continue
      val end = part.substringAfter('-', part).toIntOrNull() ?: continue
      if (start in 0..1023 && end in start..1023) addAll(start..end)
    }
  }
}
