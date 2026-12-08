package pgtop.heuristics.rules

import pgtop.domain.{Evidence, Finding, Format, IndexDelta, Severity, SnapshotDiff, SuggestedFix}
import pgtop.heuristics.{DiffRule, SqlName, Thresholds}

/** Indexes present on both sides of a window that no scan or tuple read touched. */
final case class UnusedIndexWindowRule(thresholds: Thresholds) extends DiffRule:
  def id: String = "unused-index"
  def description: String = "Indexes that were not read in the window"

  def evaluate(diff: SnapshotDiff): Vector[Finding] =
    diff.indexes.filter(qualifies).flatMap(index => finding(diff, index))

  private def qualifies(index: IndexDelta): Boolean =
    index.before.isDefined &&
      index.usedInWindow.contains(false) &&
      index.after.exists(after =>
        after.isValid && !after.constraintBacked && !after.isPrimary &&
          after.sizeBytes >= thresholds.unusedIndexMinBytes
      )

  private def finding(diff: SnapshotDiff, index: IndexDelta): Option[Finding] =
    for after <- index.after yield
      val severity = after.sizeBytes match
        case bytes if bytes >= 1024L * 1024 * 1024 => Severity.Critical
        case bytes if bytes >= 100L * 1024 * 1024 => Severity.High
        case bytes if bytes >= 10L * 1024 * 1024 => Severity.Medium
        case _ => Severity.Low
      Finding(
        rule = id,
        severity = severity,
        title = s"Index ${after.name.qualified} was not used in the window",
        subject = after.name.qualified,
        explanation =
          s"Not one scan or tuple read touched ${after.name.qualified} between " +
            s"${Format.instant(diff.before.capturedAt)} and ${Format.instant(diff.after.capturedAt)}, " +
            s"a window of ${Format.window(diff.window)}. It occupies ${Format.bytes(after.sizeBytes)} " +
            s"and every write to ${after.relation.qualified} maintains it.",
        evidence = Vector(
          Evidence("window from", Format.instant(diff.before.capturedAt)),
          Evidence("window to", Format.instant(diff.after.capturedAt)),
          Evidence("window length", Format.window(diff.window)),
          Evidence("index scans in window", "0"),
          Evidence("index size", Format.bytes(after.sizeBytes)),
          Evidence("definition", after.definition)
        ),
        fix = SuggestedFix(
          summary = s"Drop ${after.name.qualified}; it was not read in the window.",
          sql = s"DROP INDEX CONCURRENTLY IF EXISTS ${SqlName.qualified(after.name)};",
          caveats = Vector(
            s"A window of ${Format.window(diff.window)} covers that window only; check for reports that run less often.",
            "A recreated index restarts its counters, so the window says nothing about usage before a reset.",
            "DROP INDEX CONCURRENTLY cannot run inside a transaction block."
          )
        ),
        weight = after.sizeBytes
      )
