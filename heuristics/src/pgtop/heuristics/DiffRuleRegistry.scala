package pgtop.heuristics

import pgtop.domain.{Finding, SnapshotDiff}
import pgtop.heuristics.rules.*

/** An ordered collection of window rules, evaluated independently over one diff. */
final case class DiffRuleRegistry(rules: Vector[DiffRule]):
  def ids: Vector[String] = rules.map(_.id)

  def evaluate(diff: SnapshotDiff): Vector[Finding] = rules.flatMap(_.evaluate(diff))

  def withRule(rule: DiffRule): DiffRuleRegistry =
    if rules.exists(_.id == rule.id) then this else copy(rules = rules :+ rule)

  def only(ids: Set[String]): DiffRuleRegistry =
    if ids.isEmpty then this else copy(rules = rules.filter(rule => ids.contains(rule.id)))

  def without(ids: Set[String]): DiffRuleRegistry =
    if ids.isEmpty then this else copy(rules = rules.filterNot(rule => ids.contains(rule.id)))

object DiffRuleRegistry:
  def default(thresholds: Thresholds = Thresholds.default): DiffRuleRegistry =
    DiffRuleRegistry(
      Vector(
        UnusedIndexWindowRule(thresholds),
        ScanGrowthRule(thresholds)
      )
    )
