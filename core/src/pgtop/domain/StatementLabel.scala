package pgtop.domain

/** A short, stable label for a statement, for titles and report subjects. */
object StatementLabel:
  private val MaxLength = 80

  def withoutSemicolon(query: String): String =
    val trimmed = query.trim
    if trimmed.endsWith(";") then trimmed.dropRight(1) else trimmed

  def of(statement: StatementStats): String =
    val normalised = statement.normalisedQuery
    val head = if normalised.length > MaxLength then normalised.take(MaxLength) + "..." else normalised
    s"$head [${statement.queryId}]"
