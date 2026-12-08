package pgtop.heuristics

import pgtop.domain.{Finding, SnapshotDiff}

/** One piece of window analysis. Rules are pure: they compare the two sides of a
  * diff and return findings. Adding one means adding an object and appending it to
  * `DiffRuleRegistry.default`, no other file changes.
  */
trait DiffRule:
  /** Stable identifier, shared with the single-snapshot rule of the same name. */
  def id: String

  /** One line describing what the rule looks for. */
  def description: String

  def evaluate(diff: SnapshotDiff): Vector[Finding]
