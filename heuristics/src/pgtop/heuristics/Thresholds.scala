package pgtop.heuristics

/** Rule tuning knobs. Defaults are deliberately conservative: a finding that
  * cannot be justified from the snapshot should not be printed at all.
  */
final case class Thresholds(
  unusedIndexMinBytes: Long = 4L * 1024 * 1024,
  unusedIndexMaxScans: Long = 50,
  missingIndexMinSequentialScans: Long = 1_000,
  missingIndexSequentialToIndexRatio: Double = 10.0,
  missingIndexMinLiveTuples: Long = 10_000,
  vacuumDebtMinDeadTuples: Long = 1_000,
  vacuumDebtRatio: Double = 0.10,
  vacuumDebtHighRatio: Double = 0.30,
  duplicateIndexMinBytes: Long = 0,
  expensiveStatementMinTotalMs: Double = 60_000,
  expensiveStatementLimit: Int = 5,
  scanGrowthMinScans: Long = 100
)

object Thresholds:
  val default: Thresholds = Thresholds()

  /** Overrides from a config file or `--threshold key=value` flags. Unknown keys
    * are refused so a typo cannot silently keep the default.
    */
  def fromMap(values: Map[String, String]): Either[String, Thresholds] =
    values.toVector.foldLeft[Either[String, Thresholds]](Right(default)) {
      case (current, (key, raw)) => current.flatMap(thresholds => applyOne(thresholds, key, raw))
    }

  private def applyOne(current: Thresholds, key: String, raw: String): Either[String, Thresholds] =
    def long: Either[String, Long] = raw.toLongOption.toRight(s"$key needs an integer, got: $raw")
    def int: Either[String, Int] = raw.toIntOption.toRight(s"$key needs an integer, got: $raw")
    def double: Either[String, Double] = raw.toDoubleOption.toRight(s"$key needs a number, got: $raw")

    key match
      case "unused-index-min-bytes" => long.map(value => current.copy(unusedIndexMinBytes = value))
      case "unused-index-max-scans" => long.map(value => current.copy(unusedIndexMaxScans = value))
      case "missing-index-min-sequential-scans" =>
        long.map(value => current.copy(missingIndexMinSequentialScans = value))
      case "missing-index-sequential-to-index-ratio" =>
        double.map(value => current.copy(missingIndexSequentialToIndexRatio = value))
      case "missing-index-min-live-tuples" => long.map(value => current.copy(missingIndexMinLiveTuples = value))
      case "vacuum-debt-min-dead-tuples" => long.map(value => current.copy(vacuumDebtMinDeadTuples = value))
      case "vacuum-debt-ratio" => double.map(value => current.copy(vacuumDebtRatio = value))
      case "vacuum-debt-high-ratio" => double.map(value => current.copy(vacuumDebtHighRatio = value))
      case "duplicate-index-min-bytes" => long.map(value => current.copy(duplicateIndexMinBytes = value))
      case "expensive-statement-min-total-ms" =>
        double.map(value => current.copy(expensiveStatementMinTotalMs = value))
      case "expensive-statement-limit" => int.map(value => current.copy(expensiveStatementLimit = value))
      case "scan-growth-min-scans" => long.map(value => current.copy(scanGrowthMinScans = value))
      case other => Left(s"unknown threshold: $other")
