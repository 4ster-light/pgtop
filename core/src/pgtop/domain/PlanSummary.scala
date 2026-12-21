package pgtop.domain

/** A digested EXPLAIN result, small enough to travel with the report. */
final case class PlanSummary(
  queryLabel: String,
  planningMs: Double,
  executionMs: Double,
  slowestNodeType: String,
  slowestNodeRelation: Option[String],
  slowestNodeMs: Double
)

object PlanSummary:
  /** Attach each live plan to the first finding with the same subject that has no plan yet.
    *
    * Findings keep their original order; plans that match no such finding are returned.
    */
  def attachAll(findings: Vector[Finding], plans: Vector[PlanSummary]): (Vector[Finding], Vector[PlanSummary]) =
    plans.foldLeft((findings, Vector.empty[PlanSummary])) { case ((current, unmatched), plan) =>
      current.indexWhere(finding => finding.subject == plan.queryLabel && finding.plan.isEmpty) match
        case -1 => (current, unmatched :+ plan)
        case index => (current.updated(index, current(index).copy(plan = Some(plan))), unmatched)
    }
