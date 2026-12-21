package pgtop.domain

import java.time.Instant

/** Fully qualified relation name, as `schema.table`. */
final case class RelationName(schema: String, name: String):
  def qualified: String = s"$schema.$name"

/** Fully qualified index name. Indexes live in the schema of their table. */
final case class IndexName(schema: String, name: String):
  def qualified: String = s"$schema.$name"

/** Cluster identity plus the freshness of the statistics we are reading. */
final case class ClusterInfo(
  serverVersion: String,
  database: String,
  postmasterStartedAt: Option[Instant],
  statisticsResetAt: Option[Instant],
  pgStatStatementsVersion: Option[String]
)

object ClusterInfo:
  val unknown: ClusterInfo = ClusterInfo(
    serverVersion = "unknown",
    database = "unknown",
    postmasterStartedAt = None,
    statisticsResetAt = None,
    pgStatStatementsVersion = None
  )

/** Cumulative per-table counters from `pg_stat_user_tables`, plus sizes. */
final case class TableStats(
  relation: RelationName,
  sequentialScans: Long,
  indexScans: Long,
  liveTuples: Long,
  deadTuples: Long,
  modificationsSinceAnalyze: Long,
  inserted: Long,
  updated: Long,
  deleted: Long,
  lastVacuum: Option[Instant],
  lastAutovacuum: Option[Instant],
  lastAnalyze: Option[Instant],
  lastAutoanalyze: Option[Instant],
  totalBytes: Long,
  tableBytes: Long,
  indexesBytes: Long,
  columns: Vector[String] = Vector.empty
):
  def writes: Long = inserted + updated + deleted

  def scans: Long = sequentialScans + indexScans

  def deadTupleRatio: Double =
    val accounted = liveTuples + deadTuples
    if accounted <= 0 then 0.0 else deadTuples.toDouble / accounted.toDouble

  def sequentialScanRatio: Double =
    val total = scans
    if total <= 0 then 0.0 else sequentialScans.toDouble / total.toDouble

  def lastVacuumOrAutovacuum: Option[Instant] = (lastVacuum.toList ++ lastAutovacuum.toList).maxOption

/** Cumulative per-index counters from `pg_stat_user_indexes`, plus size and shape. */
final case class IndexStats(
  relation: RelationName,
  name: IndexName,
  method: String,
  isUnique: Boolean,
  isPrimary: Boolean,
  isValid: Boolean,
  definition: String,
  keyColumns: Vector[String],
  includeColumns: Vector[String],
  predicate: Option[String],
  scans: Long,
  tuplesRead: Long,
  sizeBytes: Long,
  constraintBacked: Boolean
):
  def signature: IndexSignature = IndexSignature(
    relation = relation,
    method = method,
    unique = isUnique,
    keyColumns = keyColumns.map(IndexSignature.normalise),
    predicate = predicate.map(IndexSignature.normalise).filter(_.nonEmpty),
    includeColumns = includeColumns.map(IndexSignature.normalise),
    shape = IndexSignature.shapeOf(definition)
  )

/** Two indexes with the same signature serve the same accesses; one of them is dead weight. */
final case class IndexSignature(
  relation: RelationName,
  method: String,
  unique: Boolean,
  keyColumns: Vector[String],
  predicate: Option[String],
  includeColumns: Vector[String],
  shape: String
):
  /** True when this wider non-unique btree index strictly extends `other`'s
    * ordered key prefix and therefore serves every lookup `other` serves.
    * Predicate, INCLUDE columns and normalized key descriptors (expression,
    * ordering, null ordering, opclass, collation) must match exactly, so
    * modifiers fail closed.
    */
  def coversPrefix(other: IndexSignature): Boolean =
    val widerKeys = keyColumns.map(IndexSignature.normalise)
    val narrowerKeys = other.keyColumns.map(IndexSignature.normalise)
    relation == other.relation &&
    method == "btree" &&
    other.method == "btree" &&
    !unique &&
    !other.unique &&
    predicate == other.predicate &&
    includeColumns.map(IndexSignature.normalise) == other.includeColumns.map(IndexSignature.normalise) &&
    narrowerKeys.nonEmpty &&
    narrowerKeys.length < widerKeys.length &&
    widerKeys.take(narrowerKeys.length) == narrowerKeys

object IndexSignature:
  /** Collapses the quoting and whitespace differences in `pg_get_indexdef` renderings. */
  def normalise(expression: String): String =
    expression.toLowerCase.replace("\"", "").replaceAll("\\s+", " ").trim

  /** Everything after the index name: table, method, key expressions, order, opclass and predicate.
    * Two indexes with the same shape are interchangeable; the name is not part of the shape.
    */
  def shapeOf(definition: String): String =
    val normalised = normalise(definition)
    val at = normalised.indexOf(" on ")
    if at >= 0 then normalised.substring(at + 4) else normalised

/** One row of `pg_stat_statements`, as reported by the extension. */
final case class StatementStats(
  queryId: Long,
  query: String,
  calls: Long,
  totalExecMs: Double,
  meanExecMs: Double,
  rows: Long,
  sharedBlocksHit: Long,
  sharedBlocksRead: Long,
  tempBlocksWritten: Long
):
  def hasParameters: Boolean = StatementStats.ParameterPattern.findFirstIn(query).isDefined

  def normalisedQuery: String = query.replaceAll("\\s+", " ").trim

object StatementStats:
  private val ParameterPattern = "\\$[0-9]+".r

/** Everything the heuristics need, captured at a single point in time. */
final case class Snapshot(
  capturedAt: Instant,
  cluster: ClusterInfo,
  tables: Vector[TableStats],
  indexes: Vector[IndexStats],
  statements: Vector[StatementStats],
  warnings: Vector[String]
):
  def tableOf(relation: RelationName): Option[TableStats] = tables.find(_.relation == relation)

  /** Restrict analysis to a set of schemas or tables, or drop them. */
  def filter(
    onlySchemas: Set[String],
    onlyTables: Set[String],
    withoutSchemas: Set[String],
    withoutTables: Set[String]
  ): Snapshot =
    def keep(relation: RelationName): Boolean = (onlySchemas.isEmpty || onlySchemas.contains(relation.schema)) &&
      (onlyTables.isEmpty || onlyTables.contains(relation.name)) &&
      !withoutSchemas.contains(relation.schema) &&
      !withoutTables.contains(relation.name)
    copy(
      tables = tables.filter(table => keep(table.relation)),
      indexes = indexes.filter(index => keep(index.relation))
    )

object Snapshot:
  def empty(capturedAt: Instant): Snapshot = Snapshot(
    capturedAt = capturedAt,
    cluster = ClusterInfo.unknown,
    tables = Vector.empty,
    indexes = Vector.empty,
    statements = Vector.empty,
    warnings = Vector.empty
  )
