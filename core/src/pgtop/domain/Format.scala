package pgtop.domain

import java.time.{Duration, Instant}
import java.util.Locale

/** Number formatting shared by heuristics (explanations) and report rendering. */
object Format:
  private val KiB = 1024.0
  private val MiB = KiB * 1024.0
  private val GiB = MiB * 1024.0
  private val TiB = GiB * 1024.0

  /** Locale-independent formatting: reports must read the same on every machine. */
  private def fixed(value: Double, decimals: Int): String =
    String.format(Locale.ROOT, s"%.${decimals}f", Double.box(value))

  def bytes(value: Long): String = value.toDouble match
    case magnitude if magnitude >= TiB => s"${fixed(magnitude / TiB, 1)} TiB"
    case magnitude if magnitude >= GiB => s"${fixed(magnitude / GiB, 1)} GiB"
    case magnitude if magnitude >= MiB => s"${fixed(magnitude / MiB, 1)} MiB"
    case magnitude if magnitude >= KiB => s"${fixed(magnitude / KiB, 0)} KiB"
    case _ => s"$value B"

  def count(value: Long): String =
    val sign = if value < 0 then "-" else ""
    value.toDouble.abs match
      case magnitude if magnitude >= 1e12 => sign + fixed(magnitude / 1e12, 1) + "T"
      case magnitude if magnitude >= 1e9 => sign + fixed(magnitude / 1e9, 1) + "B"
      case magnitude if magnitude >= 1e6 => sign + fixed(magnitude / 1e6, 1) + "M"
      case magnitude if magnitude >= 1e3 => sign + fixed(magnitude / 1e3, 1) + "K"
      case _ => value.toString

  def milliseconds(value: Double): String = value.abs match
    case magnitude if magnitude >= 60_000 => s"${fixed(value / 60_000, 1)} min"
    case magnitude if magnitude >= 1_000 => s"${fixed(value / 1_000, 2)} s"
    case _ => s"${fixed(value, 1)} ms"

  def percent(ratio: Double): String = s"${fixed(ratio * 100, 1)}%"

  def instant(value: Instant): String = value.toString

  /** A per-hour rate: compact above a hundred, one decimal under it. */
  def rate(value: Double): String = value.abs match
    case magnitude if magnitude >= 100.0 => count(value.toLong) + "/h"
    case _ => String.format(Locale.ROOT, "%.1f/h", Double.box(value))

  /** The span between two captures, in its two largest units: `1d 6h`, `45m 30s`. */
  def window(value: Duration): String = value.toSeconds match
    case seconds if seconds >= 86_400 => s"${seconds / 86_400}d ${(seconds % 86_400) / 3_600}h"
    case seconds if seconds >= 3_600 => s"${seconds / 3_600}h ${(seconds % 3_600) / 60}m"
    case seconds if seconds >= 60 => s"${seconds / 60}m ${seconds % 60}s"
    case seconds => s"${seconds}s"
