package pgtop.heuristics

import pgtop.domain.{Analysis, Snapshot, SnapshotDiff}

/** Runs a registry of rules over one snapshot. Pure: no IO happens here. */
object Engine:
  def analyse(snapshot: Snapshot, registry: RuleRegistry = RuleRegistry.default()): Analysis =
    Analysis(
      cluster = snapshot.cluster,
      capturedAt = snapshot.capturedAt,
      findings = registry.evaluate(snapshot),
      warnings = snapshot.warnings
    )

  /** Window analysis: rules that compare the two sides of a diff. */
  def analyseWindow(diff: SnapshotDiff, registry: DiffRuleRegistry = DiffRuleRegistry.default()): Analysis =
    Analysis(
      cluster = diff.after.cluster,
      capturedAt = diff.after.capturedAt,
      findings = registry.evaluate(diff),
      warnings = (diff.before.warnings ++ diff.after.warnings).distinct
    )
