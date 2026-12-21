package pgtop.heuristics.rules

import pgtop.domain.{Evidence, Finding, Format, IndexStats, Severity, Snapshot, SuggestedFix}
import pgtop.heuristics.{Rule, SqlName, Thresholds}

/** Indexes that are interchangeable for the planner: exact signatures (same
  * table, access method, key columns, predicate and uniqueness) and non-unique
  * btree indexes whose ordered key list is a strict prefix of a wider index.
  * Constraint-backed and primary indexes are never proposed as subjects.
  */
final case class DuplicateIndexRule(thresholds: Thresholds) extends Rule:
  def id: String = "duplicate-index"
  def description: String = "Indexes that are interchangeable for the planner or cover only a wider index's prefix"

  def evaluate(snapshot: Snapshot): Vector[Finding] =
    val eligible =
      snapshot.indexes.filter(index => index.isValid && index.sizeBytes >= thresholds.duplicateIndexMinBytes)
    val groups = eligible.groupBy(_.signature).values.map(_.sortBy(rank)).toVector
    val representatives = groups.map(_.head)
    val survivors = representatives.filter { representative =>
      isProtected(representative) ||
      !representatives.exists(other => other.signature.coversPrefix(representative.signature))
    }
    val survivorNames = survivors.map(_.name.qualified).toSet
    groups
      .flatMap { members =>
        val representative = members.head
        if survivorNames.contains(representative.name.qualified) then
          members.tail.filterNot(isProtected).map(duplicate => exactFinding(representative, duplicate))
        else
          survivingCoverer(representative, survivors) match
            case Some(coverer) => members.filterNot(isProtected).map(duplicate => prefixFinding(coverer, duplicate))
            case None => Vector.empty
      }
      .sortBy(finding => (finding.subject, finding.title))

  private def isProtected(index: IndexStats): Boolean =
    index.constraintBacked || index.isPrimary

  /** Deterministic total order: prefer constraint-backed, then primary, most
    * scans, smaller size, and finally the qualified index name.
    */
  private def rank(index: IndexStats): ((Int, Int, Long, Long), String) =
    (keepPriority(index), index.name.qualified)

  /** Prefer the index that also backs a constraint, then the one the planner uses most. */
  private def keepPriority(index: IndexStats): (Int, Int, Long, Long) =
    (
      if index.constraintBacked then 0 else 1,
      if index.isPrimary then 0 else 1,
      -index.scans,
      index.sizeBytes
    )

  private def survivingCoverer(representative: IndexStats, survivors: Vector[IndexStats]): Option[IndexStats] =
    survivors
      .filter(_.signature.coversPrefix(representative.signature))
      .minByOption(rank)

  private def reclaimSeverity(bytes: Long): Severity = bytes match
    case value if value >= 1024L * 1024 * 1024 => Severity.High
    case value if value >= 100L * 1024 * 1024 => Severity.Medium
    case _ => Severity.Low

  private def includeNote(includeColumns: Vector[String]): Vector[String] =
    if includeColumns.isEmpty then Vector.empty
    else Vector(s"Both indexes carry INCLUDE (${includeColumns.mkString(", ")}).")

  private def exactFinding(keeper: IndexStats, duplicate: IndexStats): Finding =
    val signature = keeper.signature
    Finding(
      rule = id,
      severity = reclaimSeverity(duplicate.sizeBytes),
      title = s"Duplicate index ${duplicate.name.qualified}",
      subject = duplicate.name.qualified,
      explanation =
        s"${duplicate.name.qualified} and ${keeper.name.qualified} cover the same key columns " +
          s"(${signature.keyColumns.mkString(", ")}) with the same method and predicate. " +
          s"Keeping ${keeper.name.qualified} and dropping the other removes ${Format.bytes(duplicate.sizeBytes)} " +
          s"and one index update per write.",
      evidence = Vector(
        Evidence("kept", keeper.definition),
        Evidence("dropped", duplicate.definition),
        Evidence("duplicate scans", Format.count(duplicate.scans)),
        Evidence("keeper scans", Format.count(keeper.scans)),
        Evidence("duplicate size", Format.bytes(duplicate.sizeBytes))
      ),
      fix = SuggestedFix(
        summary = s"Drop ${duplicate.name.qualified}; ${keeper.name.qualified} serves the same accesses.",
        sql = s"DROP INDEX CONCURRENTLY IF EXISTS ${SqlName.qualified(duplicate.name)};",
        caveats = Vector(
          "CONCURRENTLY cannot run inside a transaction block and takes longer than a plain DROP.",
          "Verify with EXPLAIN that the keeper is chosen for the queries that used the duplicate."
        ) ++ includeNote(signature.includeColumns)
      ),
      weight = duplicate.sizeBytes
    )

  private def prefixFinding(keeper: IndexStats, duplicate: IndexStats): Finding =
    val coveredPrefix = duplicate.keyColumns.mkString(", ")
    val keeperKeys = keeper.keyColumns.mkString(", ")
    Finding(
      rule = id,
      severity = reclaimSeverity(duplicate.sizeBytes),
      title = s"Prefix-covered index ${duplicate.name.qualified}",
      subject = duplicate.name.qualified,
      explanation =
        s"${duplicate.name.qualified} covers only the leading key prefix ($coveredPrefix) of " +
          s"${keeper.name.qualified} ($keeperKeys) with the same method and predicate. " +
          s"Keeping the wider index and dropping the narrower removes ${Format.bytes(duplicate.sizeBytes)} " +
          s"and one index update per write.",
      evidence = Vector(
        Evidence("kept", keeper.definition),
        Evidence("dropped", duplicate.definition),
        Evidence("covered prefix", coveredPrefix),
        Evidence("keeper keys", keeperKeys),
        Evidence("duplicate scans", Format.count(duplicate.scans)),
        Evidence("keeper scans", Format.count(keeper.scans)),
        Evidence("duplicate size", Format.bytes(duplicate.sizeBytes)),
        Evidence("keeper size", Format.bytes(keeper.sizeBytes))
      ),
      fix = SuggestedFix(
        summary = s"Drop ${duplicate.name.qualified}; the wider ${keeper.name.qualified} serves its prefix accesses.",
        sql = s"DROP INDEX CONCURRENTLY IF EXISTS ${SqlName.qualified(duplicate.name)};",
        caveats = Vector(
          "CONCURRENTLY cannot run inside a transaction block and takes longer than a plain DROP.",
          "Verify with EXPLAIN that the wider keeper is chosen for the queries that used the prefix index.",
          s"The wider keeper is ${Format.bytes(keeper.sizeBytes)} ($keeperKeys) versus " +
            s"${Format.bytes(duplicate.sizeBytes)} for the dropped index; confirm its extra key columns are worth the storage.",
          "The snapshot does not record tablespace or storage parameters; check them if the two indexes differ."
        ) ++ includeNote(duplicate.signature.includeColumns)
      ),
      weight = duplicate.sizeBytes
    )
