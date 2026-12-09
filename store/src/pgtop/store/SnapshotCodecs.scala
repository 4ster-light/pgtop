package pgtop.store

import java.time.{Duration, Instant}

import scala.util.Try

import pgtop.domain.*

import io.circe.{Decoder, Encoder}

/** Circe codecs for the snapshot body. The shape is stated here, once, so the
  * on-disk schema and the domain model cannot drift apart silently.
  */
private[store] object SnapshotCodecs:

  given Encoder[Instant] = Encoder.encodeString.contramap(_.toString)

  given Decoder[Instant] = Decoder.decodeString.emap(raw => attempt("instant", raw, Instant.parse(raw)))

  given Encoder[Duration] = Encoder.encodeString.contramap(_.toString)

  given Decoder[Duration] = Decoder.decodeString.emap(raw => attempt("duration", raw, Duration.parse(raw)))

  given Encoder[RelationName] = Encoder.forProduct2("schema", "name")(name => (name.schema, name.name))

  given Decoder[RelationName] = Decoder.forProduct2("schema", "name")(RelationName(_, _))

  given Encoder[IndexName] = Encoder.forProduct2("schema", "name")(name => (name.schema, name.name))

  given Decoder[IndexName] = Decoder.forProduct2("schema", "name")(IndexName(_, _))

  given Encoder[ClusterInfo] = Encoder.forProduct5(
    "serverVersion",
    "database",
    "postmasterStartedAt",
    "statisticsResetAt",
    "pgStatStatementsVersion"
  )(info =>
    (info.serverVersion, info.database, info.postmasterStartedAt, info.statisticsResetAt, info.pgStatStatementsVersion)
  )

  given Decoder[ClusterInfo] = Decoder.forProduct5(
    "serverVersion",
    "database",
    "postmasterStartedAt",
    "statisticsResetAt",
    "pgStatStatementsVersion"
  )(ClusterInfo(_, _, _, _, _))

  given Encoder[TableStats] = Encoder.forProduct17(
    "relation",
    "sequentialScans",
    "indexScans",
    "liveTuples",
    "deadTuples",
    "modificationsSinceAnalyze",
    "inserted",
    "updated",
    "deleted",
    "lastVacuum",
    "lastAutovacuum",
    "lastAnalyze",
    "lastAutoanalyze",
    "totalBytes",
    "tableBytes",
    "indexesBytes",
    "columns"
  )(table =>
    (
      table.relation,
      table.sequentialScans,
      table.indexScans,
      table.liveTuples,
      table.deadTuples,
      table.modificationsSinceAnalyze,
      table.inserted,
      table.updated,
      table.deleted,
      table.lastVacuum,
      table.lastAutovacuum,
      table.lastAnalyze,
      table.lastAutoanalyze,
      table.totalBytes,
      table.tableBytes,
      table.indexesBytes,
      table.columns
    )
  )

  given Decoder[TableStats] = Decoder.forProduct17(
    "relation",
    "sequentialScans",
    "indexScans",
    "liveTuples",
    "deadTuples",
    "modificationsSinceAnalyze",
    "inserted",
    "updated",
    "deleted",
    "lastVacuum",
    "lastAutovacuum",
    "lastAnalyze",
    "lastAutoanalyze",
    "totalBytes",
    "tableBytes",
    "indexesBytes",
    "columns"
  )(
    (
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
      columns: Vector[String]
    ) =>
      TableStats(
        relation = relation,
        sequentialScans = sequentialScans,
        indexScans = indexScans,
        liveTuples = liveTuples,
        deadTuples = deadTuples,
        modificationsSinceAnalyze = modificationsSinceAnalyze,
        inserted = inserted,
        updated = updated,
        deleted = deleted,
        lastVacuum = lastVacuum,
        lastAutovacuum = lastAutovacuum,
        lastAnalyze = lastAnalyze,
        lastAutoanalyze = lastAutoanalyze,
        totalBytes = totalBytes,
        tableBytes = tableBytes,
        indexesBytes = indexesBytes,
        columns = columns
      )
  )

  given Encoder[IndexStats] = Encoder.forProduct14(
    "relation",
    "name",
    "method",
    "isUnique",
    "isPrimary",
    "isValid",
    "definition",
    "keyColumns",
    "includeColumns",
    "predicate",
    "scans",
    "tuplesRead",
    "sizeBytes",
    "constraintBacked"
  )(index =>
    (
      index.relation,
      index.name,
      index.method,
      index.isUnique,
      index.isPrimary,
      index.isValid,
      index.definition,
      index.keyColumns,
      index.includeColumns,
      index.predicate,
      index.scans,
      index.tuplesRead,
      index.sizeBytes,
      index.constraintBacked
    )
  )

  given Decoder[IndexStats] = Decoder.forProduct14(
    "relation",
    "name",
    "method",
    "isUnique",
    "isPrimary",
    "isValid",
    "definition",
    "keyColumns",
    "includeColumns",
    "predicate",
    "scans",
    "tuplesRead",
    "sizeBytes",
    "constraintBacked"
  )(
    (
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
    ) =>
      IndexStats(
        relation = relation,
        name = name,
        method = method,
        isUnique = isUnique,
        isPrimary = isPrimary,
        isValid = isValid,
        definition = definition,
        keyColumns = keyColumns,
        includeColumns = includeColumns,
        predicate = predicate,
        scans = scans,
        tuplesRead = tuplesRead,
        sizeBytes = sizeBytes,
        constraintBacked = constraintBacked
      )
  )

  given Encoder[StatementStats] = Encoder.forProduct9(
    "queryId",
    "query",
    "calls",
    "totalExecMs",
    "meanExecMs",
    "rows",
    "sharedBlocksHit",
    "sharedBlocksRead",
    "tempBlocksWritten"
  )(statement =>
    (
      statement.queryId,
      statement.query,
      statement.calls,
      statement.totalExecMs,
      statement.meanExecMs,
      statement.rows,
      statement.sharedBlocksHit,
      statement.sharedBlocksRead,
      statement.tempBlocksWritten
    )
  )

  given Decoder[StatementStats] = Decoder.forProduct9(
    "queryId",
    "query",
    "calls",
    "totalExecMs",
    "meanExecMs",
    "rows",
    "sharedBlocksHit",
    "sharedBlocksRead",
    "tempBlocksWritten"
  )(
    (
      queryId: Long,
      query: String,
      calls: Long,
      totalExecMs: Double,
      meanExecMs: Double,
      rows: Long,
      sharedBlocksHit: Long,
      sharedBlocksRead: Long,
      tempBlocksWritten: Long
    ) =>
      StatementStats(
        queryId = queryId,
        query = query,
        calls = calls,
        totalExecMs = totalExecMs,
        meanExecMs = meanExecMs,
        rows = rows,
        sharedBlocksHit = sharedBlocksHit,
        sharedBlocksRead = sharedBlocksRead,
        tempBlocksWritten = tempBlocksWritten
      )
  )

  given Encoder[Snapshot] = Encoder.forProduct6(
    "capturedAt",
    "cluster",
    "tables",
    "indexes",
    "statements",
    "warnings"
  )(snapshot =>
    (snapshot.capturedAt, snapshot.cluster, snapshot.tables, snapshot.indexes, snapshot.statements, snapshot.warnings)
  )

  given Decoder[Snapshot] = Decoder.forProduct6(
    "capturedAt",
    "cluster",
    "tables",
    "indexes",
    "statements",
    "warnings"
  )(
    (
      capturedAt: Instant,
      cluster: ClusterInfo,
      tables: Vector[TableStats],
      indexes: Vector[IndexStats],
      statements: Vector[StatementStats],
      warnings: Vector[String]
    ) =>
      Snapshot(
        capturedAt = capturedAt,
        cluster = cluster,
        tables = tables,
        indexes = indexes,
        statements = statements,
        warnings = warnings
      )
  )

  /** Parses without throwing: `Instant.parse` and `Duration.parse` are the only fallible steps. */
  private def attempt[A](label: String, raw: String, value: => A): Either[String, A] =
    Try(value).toEither.left.map(_ => s"invalid $label: $raw")
