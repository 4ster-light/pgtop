package pgtop.report

import java.time.Instant

import pgtop.domain.*

import io.circe.Json
import io.circe.parser.parse

class SarifSuite extends munit.FunSuite:
  private val capturedAt = Instant.parse("2026-11-13T10:00:00Z")

  private val cluster = ClusterInfo(
    serverVersion = "PostgreSQL 17.2 on x86_64-pc-linux-gnu",
    database = "app",
    postmasterStartedAt = Some(Instant.parse("2026-11-02T08:00:00Z")),
    statisticsResetAt = Some(Instant.parse("2026-11-01T00:00:00Z")),
    pgStatStatementsVersion = Some("1.11")
  )

  private val unusedIndex = Finding(
    rule = "unused-index",
    severity = Severity.High,
    title = "Index public.idx_orders_email has not been used",
    subject = "public.idx_orders_email",
    explanation = "Zero scans since the statistics were last reset while occupying 200 MiB.",
    evidence = Vector(Evidence("index size", "200.0 MiB")),
    fix = SuggestedFix(
      summary = "Drop public.idx_orders_email; nothing reads it.",
      sql = "DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_email;",
      caveats = Vector("Counters reset with pg_stat_reset().")
    ),
    weight = 200L * 1024 * 1024
  )

  private val vacuumDebt = Finding(
    rule = "vacuum-debt",
    severity = Severity.Medium,
    title = "Vacuum debt on public.events",
    subject = "public.events",
    explanation = "Dead tuples are piling up.",
    evidence = Vector(Evidence("dead tuples", "60.0K")),
    fix = SuggestedFix(
      summary = "Vacuum public.events now.",
      sql = "VACUUM (ANALYZE, VERBOSE) public.events;",
      caveats = Vector.empty
    ),
    weight = 90L * 1024 * 1024
  )

  private val statementLabel = "SELECT * FROM orders WHERE customer_id = $1 [42]"

  private val planSummary =
    PlanSummary(statementLabel, 0.4, 812.5, "Seq Scan", Some("orders"), 790.0)

  private val expensiveStatement = Finding(
    rule = "expensive-statement",
    severity = Severity.High,
    title = s"Expensive statement: $statementLabel",
    subject = statementLabel,
    explanation = "812.5 ms of cumulative execution time over 1.2K calls.",
    evidence = Vector(Evidence("total execution time", "812.5 ms")),
    fix = SuggestedFix(
      summary = "Look at the plan before changing anything.",
      sql = "EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) SELECT * FROM orders WHERE customer_id = $1;",
      caveats = Vector("EXPLAIN ANALYZE executes the statement.")
    ),
    weight = 812L,
    plan = Some(planSummary)
  )

  private def analysis(
    findings: Vector[Finding],
    warnings: Vector[String] = Vector("pg_stat_statements is not installed in this database")
  ): Analysis =
    Analysis(cluster, capturedAt, findings, warnings)

  private def snapshot(
    at: Instant,
    warnings: Vector[String],
    database: String = "app",
    statisticsResetAt: Option[Instant] = None
  ): Snapshot =
    Snapshot(
      capturedAt = at,
      cluster = ClusterInfo("PostgreSQL 17.2", database, None, statisticsResetAt, None),
      tables = Vector.empty,
      indexes = Vector.empty,
      statements = Vector.empty,
      warnings = warnings
    )

  private def parseJson(text: String): Json =
    parse(text) match
      case Right(json) => json
      case Left(error) => fail(s"invalid JSON: ${error.getMessage}")

  private def field(json: Json, name: String): Json =
    json.hcursor.downField(name).focus.getOrElse(fail(s"missing field $name"))

  private def optionalField(json: Json, name: String): Option[Json] =
    json.hcursor.downField(name).focus

  private def text(json: Json): String =
    json.asString.getOrElse(fail(s"expected a JSON string, got $json"))

  private def elements(json: Json): Vector[Json] =
    json.asArray.map(_.toVector).getOrElse(fail(s"expected a JSON array, got $json"))

  private def onlyRun(json: Json): Json =
    elements(field(json, "runs")) match
      case Vector(run) => run
      case runs => fail(s"expected one SARIF run, got ${runs.length}")

  private def results(json: Json): Vector[Json] =
    elements(field(onlyRun(json), "results"))

  private def driver(json: Json): Json =
    field(field(onlyRun(json), "tool"), "driver")

  private def rules(json: Json): Vector[Json] =
    elements(field(driver(json), "rules"))

  private def ruleIds(json: Json): Vector[String] =
    rules(json).map(rule => text(field(rule, "id")))

  private def runProperties(json: Json): Json =
    field(onlyRun(json), "properties")

  private def resultFor(json: Json, subject: String): Json =
    results(json)
      .find(result => text(field(field(result, "properties"), "subject")) == subject)
      .getOrElse(fail(s"missing result for $subject"))

  private def logicalLocation(result: Json): Json =
    elements(field(result, "locations")) match
      case Vector(location) =>
        elements(field(location, "logicalLocations")) match
          case Vector(logical) => logical
          case logicals => fail(s"expected one logical location, got ${logicals.length}")
      case locations => fail(s"expected one location, got ${locations.length}")

  private val unusedFingerprint = "c79407d01e3d0d618bc8e2eb41c12448312843f848ee23940edd336a83fd13c7"
  private val unusedOtherDatabaseFingerprint = "2df4a4032282413e3ef86df75afb7f11822915f4429c6cb1b269c9759852d87d"

  private def renderedFingerprint(finding: Finding, database: String = "app"): String =
    val baseAnalysis = analysis(Vector(finding))
    val scopedAnalysis = baseAnalysis.copy(cluster = baseAnalysis.cluster.copy(database = database))
    val rendered = SarifReport.render(
      ReportInput(scopedAnalysis, "0.1.0"),
      RenderOptions(color = false)
    )
    text(field(field(resultFor(parseJson(rendered), finding.subject), "partialFingerprints"), "pgtop/v1"))

  private def resource(name: String): String =
    val stream = getClass.getClassLoader.getResourceAsStream(name)
    Option(stream) match
      case None => fail(s"missing test resource $name")
      case Some(input) =>
        val source = scala.io.Source.fromInputStream(input, "UTF-8")
        try source.mkString
        finally source.close()

  test("emits a valid SARIF 2.1.0 skeleton with sorted rules and matching ruleIndex"):
    val descriptors = Vector(
      RuleDescriptor("vacuum-debt", "Dead tuples accumulating past the vacuum thresholds"),
      RuleDescriptor("unused-index", "Valid, non-constraint indexes with no or negligible scans"),
      RuleDescriptor("unused-index", "Valid, non-constraint indexes with no or negligible scans")
    )
    val rendered = SarifReport.render(
      ReportInput(analysis(Vector(vacuumDebt, unusedIndex)), "0.2.0", descriptors),
      RenderOptions(color = false)
    )
    val json = parseJson(rendered)

    assertEquals(text(field(json, "$schema")), "https://json.schemastore.org/sarif-2.1.0.json")
    assertEquals(text(field(json, "version")), "2.1.0")
    assertEquals(text(field(driver(json), "name")), "pgtop")
    assertEquals(text(field(driver(json), "version")), "0.2.0")
    assertEquals(text(field(driver(json), "informationUri")), "https://github.com/4ster-light/pgtop")
    assertEquals(ruleIds(json), Vector("unused-index", "vacuum-debt"))
    assertEquals(
      optionalField(field(rules(json)(0), "shortDescription"), "text").map(text),
      Some("Valid, non-constraint indexes with no or negligible scans")
    )
    results(json).foreach { result =>
      val id = text(field(result, "ruleId"))
      assertEquals(field(result, "ruleIndex").asNumber.flatMap(_.toInt), Some(ruleIds(json).indexOf(id)))
    }
    assertEquals(
      results(json).map(result => text(field(field(result, "properties"), "subject"))),
      Vector(unusedIndex.subject, vacuumDebt.subject)
    )

  test("maps every severity level and preserves the original label"):
    val findings = Vector(
      Severity.Critical,
      Severity.High,
      Severity.Medium,
      Severity.Low,
      Severity.Info
    ).map(severity =>
      unusedIndex.copy(
        rule = s"rule-${severity.label}",
        severity = severity,
        subject = s"public.${severity.label}"
      )
    )
    val rendered = SarifReport.render(ReportInput(analysis(findings), "0.1.0"), RenderOptions(color = false))
    val json = parseJson(rendered)

    assertEquals(
      results(json).map(result => text(field(result, "level"))),
      Vector("error", "error", "warning", "note", "note")
    )
    assertEquals(
      results(json).map(result => text(field(field(result, "properties"), "severity"))),
      Vector("critical", "high", "medium", "low", "info")
    )

  test("emits logical database locations only and maps known rule kinds"):
    val findings = Vector(
      unusedIndex,
      vacuumDebt,
      expensiveStatement,
      unusedIndex.copy(rule = "duplicate-index", subject = "public.idx_dup"),
      unusedIndex.copy(rule = "missing-index", subject = "public.orders"),
      unusedIndex.copy(rule = "custom-rule", subject = "public.custom")
    )
    val rendered = SarifReport.render(ReportInput(analysis(findings), "0.1.0"), RenderOptions(color = false))
    val json = parseJson(rendered)
    val expectedKinds = Vector(
      unusedIndex.subject -> "index",
      vacuumDebt.subject -> "table",
      expensiveStatement.subject -> "statement",
      "public.idx_dup" -> "index",
      "public.orders" -> "table",
      "public.custom" -> "object"
    )
    expectedKinds.foreach { case (subject, kind) =>
      val logical = logicalLocation(resultFor(json, subject))
      assertEquals(text(field(logical, "name")), subject)
      assertEquals(text(field(logical, "fullyQualifiedName")), s"app/$subject")
      assertEquals(text(field(logical, "kind")), kind)
    }
    assert(!rendered.contains("\"physicalLocation\""))
    assert(!rendered.contains("\"artifactLocation\""))
    assert(!rendered.contains("\"region\""))
    assert(!rendered.contains("\"fixes\""))

  test("emits physical locations only when an explicit source mapping is supplied"):
    val findings = Vector(unusedIndex, vacuumDebt)
    val mapped = RenderOptions(color = false, sarifSource = Some(SarifSource("db/schema.sql", Some(12))))
    val withLine = parseJson(SarifReport.render(ReportInput(analysis(findings), "0.1.0"), mapped))
    results(withLine).foreach { result =>
      val locations = elements(field(result, "locations"))
      assertEquals(locations.length, 1)
      val location = locations.head
      assertEquals(text(field(logicalLocation(result), "name")), text(field(field(result, "properties"), "subject")))
      val physical = field(location, "physicalLocation")
      assertEquals(text(field(field(physical, "artifactLocation"), "uri")), "db/schema.sql")
      assertEquals(field(field(physical, "region"), "startLine").asNumber.flatMap(_.toInt), Some(12))
      assert(!field(logicalLocation(result), "kind").asString.isEmpty)
    }

    val withoutLine = RenderOptions(color = false, sarifSource = Some(SarifSource("db/schema.sql")))
    val rendered = SarifReport.render(ReportInput(analysis(findings), "0.1.0"), withoutLine)
    val parsed = parseJson(rendered)
    results(parsed).foreach { result =>
      val physical = field(elements(field(result, "locations")).head, "physicalLocation")
      assertEquals(text(field(field(physical, "artifactLocation"), "uri")), "db/schema.sql")
      assertEquals(optionalField(physical, "region"), None)
    }
    assert(!rendered.contains("\"startLine\""))

  test("matches the golden SARIF document"):
    val input = ReportInput(
      analysis(Vector(expensiveStatement, unusedIndex)),
      "0.1.0",
      Vector(
        RuleDescriptor("unused-index", "Valid, non-constraint indexes with no or negligible scans"),
        RuleDescriptor("expensive-statement", "Statements with the largest cumulative execution time")
      )
    )
    val options = RenderOptions(color = false, sarifSource = Some(SarifSource("db/schema.sql", Some(12))))
    assertEquals(SarifReport.render(input, options), resource("pgtop-sarif-golden.json"))

  test("keeps fixes and plans in properties and messages"):
    val noRelation = expensiveStatement.copy(
      plan = Some(planSummary.copy(slowestNodeRelation = None)),
      subject = "SELECT no relation"
    )
    val rendered = SarifReport.render(
      ReportInput(analysis(Vector(unusedIndex, expensiveStatement, noRelation)), "0.1.0"),
      RenderOptions(color = false)
    )
    val json = parseJson(rendered)

    val unusedResult = resultFor(json, unusedIndex.subject)
    val unusedProps = field(unusedResult, "properties")
    val fix = field(unusedProps, "fix")
    assertEquals(text(field(fix, "summary")), unusedIndex.fix.summary)
    assertEquals(text(field(fix, "sql")), unusedIndex.fix.sql)
    assertEquals(elements(field(fix, "caveats")).map(text), unusedIndex.fix.caveats)
    assertEquals(optionalField(unusedProps, "plan"), None)
    val unusedMessage = field(unusedResult, "message")
    val unusedMarkdown = text(field(unusedMessage, "markdown"))
    assert(unusedMarkdown.contains(unusedIndex.fix.summary))
    assert(unusedMarkdown.contains("```sql"))
    assert(unusedMarkdown.contains(unusedIndex.fix.sql))
    assert(unusedMarkdown.contains(s"- ${unusedIndex.fix.caveats.head}"))
    val unusedText = text(field(unusedMessage, "text"))
    assert(unusedText.contains(unusedIndex.fix.summary))
    assert(unusedText.contains(unusedIndex.fix.sql))
    assert(unusedText.contains(unusedIndex.fix.caveats.head))

    val planResult = resultFor(json, expensiveStatement.subject)
    val planProps = field(field(planResult, "properties"), "plan")
    assertEquals(text(field(planProps, "source")), JsonReport.livePlanSource)
    assertEquals(field(planProps, "planningMs").asNumber.map(_.toDouble), Some(0.4))
    assertEquals(field(planProps, "executionMs").asNumber.map(_.toDouble), Some(812.5))
    assertEquals(text(field(planProps, "slowestNodeType")), "Seq Scan")
    assertEquals(field(planProps, "slowestNodeRelation").asString, Some("orders"))
    assertEquals(field(planProps, "slowestNodeMs").asNumber.map(_.toDouble), Some(790.0))
    val planMessage = field(planResult, "message")
    assert(text(field(planMessage, "markdown")).contains(JsonReport.livePlanSource))
    assert(text(field(planMessage, "text")).contains(JsonReport.livePlanSource))

    val noRelationPlan = field(field(resultFor(json, noRelation.subject), "properties"), "plan")
    assert(field(noRelationPlan, "slowestNodeRelation").isNull)

  test("renders deterministically regardless of input order or color options"):
    val descriptors = Vector(
      RuleDescriptor("expensive-statement", "Statements with the largest cumulative execution time"),
      RuleDescriptor("unused-index", "Valid, non-constraint indexes with no or negligible scans"),
      RuleDescriptor("vacuum-debt", "Dead tuples accumulating past the vacuum thresholds")
    )
    val forward = ReportInput(
      analysis(Vector(unusedIndex, vacuumDebt, expensiveStatement)),
      "0.1.0",
      descriptors
    )
    val options = RenderOptions(color = true, width = 40)
    val first = SarifReport.render(forward, options)
    assertEquals(SarifReport.render(forward, options), first)
    val reversed = ReportInput(
      analysis(Vector(expensiveStatement, vacuumDebt, unusedIndex)),
      "0.1.0",
      descriptors.reverse
    )
    assertEquals(SarifReport.render(reversed, options), first)
    assert(!first.contains("\u001b["))
    assert(first.endsWith("\n"))

  test("honours min-severity and limit and records snapshot run properties"):
    val options = RenderOptions(minSeverity = Severity.High, limit = 5, color = false)
    val rendered =
      SarifReport.render(ReportInput(analysis(Vector(vacuumDebt, unusedIndex)), "0.1.0"), options)
    val json = parseJson(rendered)

    assertEquals(
      results(json).map(result => text(field(field(result, "properties"), "subject"))),
      Vector(unusedIndex.subject)
    )
    val props = runProperties(json)
    assertEquals(text(field(props, "mode")), "snapshot")
    assertEquals(text(field(props, "database")), "app")
    assertEquals(text(field(props, "capturedAt")), "2026-11-13T10:00:00Z")
    assertEquals(text(field(props, "minSeverity")), "high")
    assertEquals(field(props, "limit").asNumber.flatMap(_.toInt), Some(5))
    assertEquals(
      elements(field(props, "warnings")).map(text),
      Vector("pg_stat_statements is not installed in this database")
    )

    val limited =
      SarifReport.render(
        ReportInput(analysis(Vector(vacuumDebt, unusedIndex)), "0.1.0"),
        RenderOptions(limit = 1, color = false)
      )
    assertEquals(
      results(parseJson(limited)).map(result => text(field(field(result, "properties"), "subject"))),
      Vector(unusedIndex.subject)
    )

  test("an empty report is valid SARIF with empty results"):
    val rendered = SarifReport.render(ReportInput(Analysis.empty, "0.1.0"), RenderOptions(color = false))
    val json = parseJson(rendered)

    assertEquals(results(json), Vector.empty)
    assertEquals(ruleIds(json), Vector.empty)
    val props = runProperties(json)
    assertEquals(text(field(props, "mode")), "snapshot")
    assertEquals(text(field(props, "database")), "unknown")
    assertEquals(elements(field(props, "warnings")), Vector.empty)

  test("diff renders ranked window findings with the limit and diff run properties"):
    val morning = Instant.parse("2026-11-20T08:00:00Z")
    val evening = Instant.parse("2026-11-20T20:00:00Z")
    val before = snapshot(morning, warnings = Vector("before warning", "shared"))
    val after = snapshot(
      evening,
      warnings = Vector("shared", "after warning"),
      database = "other",
      statisticsResetAt = Some(Instant.parse("2026-11-20T09:00:00Z"))
    )
    val diff = SnapshotDiff.between(before, after)
    val descriptors = Vector(
      RuleDescriptor("unused-index", "Indexes that were not read in the window"),
      RuleDescriptor("vacuum-debt", "Dead tuples accumulating past the vacuum thresholds")
    )
    val input = DiffInput(diff, "0.1.0", Vector(vacuumDebt, unusedIndex), descriptors)
    val options = RenderOptions(limit = 1, color = true)
    val rendered = SarifReport.renderDiff(input, options)
    val json = parseJson(rendered)

    assertEquals(
      results(json).map(result => text(field(field(result, "properties"), "subject"))),
      Vector(unusedIndex.subject)
    )
    val result = results(json).head
    val logical = logicalLocation(result)
    assertEquals(text(field(logical, "name")), unusedIndex.subject)
    assertEquals(text(field(logical, "fullyQualifiedName")), s"other/${unusedIndex.subject}")
    assertEquals(
      text(field(field(result, "partialFingerprints"), "pgtop/v1")),
      unusedOtherDatabaseFingerprint
    )
    val props = runProperties(json)
    assertEquals(text(field(props, "mode")), "diff")
    assertEquals(text(field(props, "from")), "2026-11-20T08:00:00Z")
    assertEquals(text(field(props, "to")), "2026-11-20T20:00:00Z")
    assertEquals(text(field(props, "window")), "12h 0m")
    assertEquals(field(props, "countersReset").asBoolean, Some(true))
    assertEquals(field(props, "databasesDiffer").asBoolean, Some(true))
    assertEquals(text(field(props, "beforeDatabase")), "app")
    assertEquals(text(field(props, "afterDatabase")), "other")
    assertEquals(field(props, "limit").asNumber.flatMap(_.toInt), Some(1))
    assertEquals(
      elements(field(props, "warnings")).map(text),
      Vector("before warning", "shared", "after warning")
    )
    val reversed = DiffInput(diff, "0.1.0", Vector(unusedIndex, vacuumDebt), descriptors.reverse)
    assertEquals(SarifReport.renderDiff(reversed, options), rendered)
    assert(!rendered.contains("\u001b["))

  test("escapes special characters and round-trips them through JSON"):
    val tricky = "quote \" slash \\ newline \n tab \t control \u0001 pipe | end"
    val finding = unusedIndex.copy(
      title = s"title $tricky",
      subject = s"public.$tricky",
      explanation = s"explanation $tricky",
      evidence = Vector(Evidence(s"label $tricky", s"value $tricky")),
      fix = SuggestedFix(s"summary $tricky", s"SELECT '$tricky';", Vector(s"caveat $tricky"))
    )
    val rendered = SarifReport.render(
      ReportInput(analysis(Vector(finding)), "0.1.0"),
      RenderOptions(color = false)
    )
    val json = parseJson(rendered)
    val result = resultFor(json, finding.subject)
    val props = field(result, "properties")

    assertEquals(text(field(props, "subject")), finding.subject)
    val evidence = elements(field(props, "evidence"))
    assertEquals(evidence.length, 1)
    assertEquals(text(field(evidence.head, "label")), finding.evidence.head.label)
    assertEquals(text(field(evidence.head, "value")), finding.evidence.head.value)
    val fix = field(props, "fix")
    assertEquals(text(field(fix, "summary")), finding.fix.summary)
    assertEquals(text(field(fix, "sql")), finding.fix.sql)
    assertEquals(elements(field(fix, "caveats")).map(text), finding.fix.caveats)
    val message = field(result, "message")
    val plain = text(field(message, "text"))
    assert(plain.contains(finding.title))
    assert(plain.contains(finding.explanation))
    assert(plain.contains(finding.evidence.head.value))
    val markdown = text(field(message, "markdown"))
    assert(markdown.contains("\\|"))
    assert(!rendered.contains("\u0001"))

  test("derives id-only rule metadata for omitted and unknown rules"):
    val unknown = unusedIndex.copy(rule = "future-rule", subject = "public.future")
    val descriptors =
      Vector(RuleDescriptor("unused-index", "Valid, non-constraint indexes with no or negligible scans"))
    val rendered = SarifReport.render(
      ReportInput(analysis(Vector(unknown, unusedIndex)), "0.1.0", descriptors),
      RenderOptions(color = false)
    )
    val json = parseJson(rendered)

    assertEquals(ruleIds(json), Vector("future-rule", "unused-index"))
    assertEquals(optionalField(rules(json).head, "shortDescription"), None)
    assertEquals(
      optionalField(field(rules(json)(1), "shortDescription"), "text").map(text),
      Some("Valid, non-constraint indexes with no or negligible scans")
    )
    assertEquals(text(field(logicalLocation(resultFor(json, unknown.subject)), "kind")), "object")

    val derived = parseJson(
      SarifReport.render(
        ReportInput(analysis(Vector(unknown)), "0.1.0"),
        RenderOptions(color = false)
      )
    )
    assertEquals(ruleIds(derived), Vector("future-rule"))
    assertEquals(optionalField(rules(derived).head, "shortDescription"), None)

  test("fingerprints rule, database and subject deterministically"):
    val rendered = SarifReport.render(
      ReportInput(analysis(Vector(unusedIndex)), "0.1.0"),
      RenderOptions(color = false)
    )
    val result = resultFor(parseJson(rendered), unusedIndex.subject)
    val fingerprints = field(result, "partialFingerprints")

    assertEquals(text(field(fingerprints, "pgtop/v1")), unusedFingerprint)
    assert(unusedFingerprint.matches("[0-9a-f]{64}"))
    assertEquals(renderedFingerprint(unusedIndex, "other"), unusedOtherDatabaseFingerprint)
    assertNotEquals(renderedFingerprint(unusedIndex, "other"), unusedFingerprint)
    assertNotEquals(renderedFingerprint(unusedIndex.copy(subject = "public.other")), unusedFingerprint)
    assertNotEquals(renderedFingerprint(unusedIndex.copy(rule = "duplicate-index")), unusedFingerprint)

  test("the JSON writer maps non-finite doubles to null and keeps field order"):
    val rendered = JsonValue.render(
      JsonValue.Obj(
        Vector(
          "first" -> JsonValue.Str("a\"b"),
          "nan" -> JsonValue.DoubleNum(Double.NaN),
          "infinity" -> JsonValue.DoubleNum(Double.PositiveInfinity),
          "items" -> JsonValue.Arr(Vector(JsonValue.LongNum(1), JsonValue.Bool(true), JsonValue.Null))
        )
      )
    )
    val json = parseJson(rendered)

    assertEquals(text(field(json, "first")), "a\"b")
    assert(field(json, "nan").isNull)
    assert(field(json, "infinity").isNull)
    assertEquals(field(json, "items").noSpaces, "[1,true,null]")
    assert(rendered.indexOf("\"first\"") < rendered.indexOf("\"nan\""))
    assert(rendered.indexOf("\"nan\"") < rendered.indexOf("\"infinity\""))
    assert(rendered.indexOf("\"infinity\"") < rendered.indexOf("\"items\""))
    assert(rendered.endsWith("\n"))
