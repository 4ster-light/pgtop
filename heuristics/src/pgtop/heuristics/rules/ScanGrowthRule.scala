package pgtop.heuristics.rules

import pgtop.domain.{Evidence, Finding, Format, Severity, SnapshotDiff, SuggestedFix, TableDelta, TableStats}
import pgtop.heuristics.{ColumnCandidate, DiffRule, QueryShapes, SqlName, Thresholds}

/** Tables whose sequential scans grew over the window faster than index scans,
  * with an index candidate inferred from the later snapshot.
  */
final case class ScanGrowthRule(thresholds: Thresholds) extends DiffRule:
  def id: String = "missing-index"
  def description: String = "Sequential scans that grew over the window"

  def evaluate(diff: SnapshotDiff): Vector[Finding] =
    diff.tables.filter(qualifies).flatMap(table => finding(diff, table))

  private def qualifies(table: TableDelta): Boolean =
    val sequentialGrowth = table.sequentialScansDelta.getOrElse(0L)
    val indexGrowth = table.indexScansDelta.getOrElse(0L)
    table.before.isDefined &&
    table.after.exists(_.liveTuples >= thresholds.missingIndexMinLiveTuples) &&
    sequentialGrowth >= thresholds.scanGrowthMinScans &&
    sequentialGrowth.toDouble >= thresholds.missingIndexSequentialToIndexRatio * (indexGrowth.toDouble + 1.0)

  private def finding(diff: SnapshotDiff, table: TableDelta): Option[Finding] =
    for after <- table.after yield
      val candidates = QueryShapes.columnCandidates(after.relation, diff.after.statements)
      val sequentialGrowth = table.sequentialScansDelta.getOrElse(0L)
      val indexGrowth = table.indexScansDelta.getOrElse(0L)
      val wastedBytes = sequentialGrowth.toDouble * after.tableBytes.toDouble
      val severity = wastedBytes match
        case bytes if bytes >= 100L * 1024 * 1024 * 1024 => Severity.Critical
        case bytes if bytes >= 10L * 1024 * 1024 * 1024 => Severity.High
        case bytes if bytes >= 1024L * 1024 * 1024 => Severity.Medium
        case _ => Severity.Low
      val growthRate = table.sequentialScansPerHour.fold("")(value => s" (${Format.rate(value)})")
      Finding(
        rule = id,
        severity = severity,
        title = s"Sequential scans are growing on ${after.relation.qualified}",
        subject = after.relation.qualified,
        explanation =
          s"${after.relation.qualified} collected ${Format.count(sequentialGrowth)} sequential scans over " +
            s"${Format.window(diff.window)}, against ${Format.count(indexGrowth)} index scans. " +
            s"Each scan walks the table (${Format.bytes(after.tableBytes)}), so roughly " +
            s"${Format.bytes(wastedBytes.toLong)} of full-table reads happened in the window.",
        evidence = Vector(
          Evidence("sequential scans in window", s"+${Format.count(sequentialGrowth)}$growthRate"),
          Evidence("index scans in window", s"+${Format.count(indexGrowth)}"),
          Evidence("live rows", Format.count(after.liveTuples)),
          Evidence("table size", Format.bytes(after.totalBytes)),
          Evidence("rows walked in window", Format.count(sequentialGrowth * after.liveTuples)),
          Evidence("window", Format.window(diff.window))
        ) ++ candidates.headOption.map(candidate => Evidence("inferred filter column", candidate.column)).toVector,
        fix = fixFor(diff, after, candidates.headOption),
        weight = math.min(wastedBytes, Long.MaxValue.toDouble).toLong
      )

  private def fixFor(diff: SnapshotDiff, table: TableStats, candidate: Option[ColumnCandidate]): SuggestedFix =
    candidate match
      case Some(column) =>
        val indexName = SqlName.proposedIndexName(table.relation, column.column)
        SuggestedFix(
          summary = s"Index ${table.relation.qualified} on (${column.column}); it leads the filters of " +
            s"${Format.count(column.calls)} calls seen in pg_stat_statements.",
          sql =
            s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${SqlName.quote(indexName)} " +
              s"ON ${SqlName.qualified(table.relation)} (${SqlName.quote(column.column)});",
          caveats = Vector(
            "CONCURRENTLY cannot run inside a transaction block and briefly doubles index write cost.",
            "The column was inferred from query text; confirm it with EXPLAIN (ANALYZE, BUFFERS).",
            "Diff the snapshots again after the index is live to see whether the growth stops."
          )
        )
      case None if diff.after.cluster.pgStatStatementsVersion.isDefined =>
        SuggestedFix(
          summary =
            s"No filter column could be inferred for ${table.relation.qualified}; find the statements hitting it, then index the leading filter column.",
          sql =
            s"SELECT calls, total_exec_time, query FROM pg_stat_statements\n" +
              s"WHERE query ILIKE '%${table.relation.name}%' AND query NOT ILIKE '%pg_stat_statements%'\n" +
              "ORDER BY total_exec_time DESC LIMIT 10;",
          caveats = Vector(
            "This is a diagnostic query, not the index itself: it names the statements that scan the table."
          )
        )
      case None =>
        SuggestedFix(
          summary =
            "pg_stat_statements is not installed, so pgtop cannot name the filter columns; install it and re-run.",
          sql = "CREATE EXTENSION IF NOT EXISTS pg_stat_statements;",
          caveats = Vector(
            "Adding pg_stat_statements requires shared_preload_libraries and a PostgreSQL restart."
          )
        )
