package pgtop.report

import java.time.Instant

import pgtop.domain.*

class RenderSuite extends munit.FunSuite:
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

  private def analysis(findings: Vector[Finding]): Analysis =
    Analysis(cluster, capturedAt, findings, Vector("pg_stat_statements is not installed in this database"))

  test("markdown export carries the advice, the SQL fence and the notes"):
    val rendered = MarkdownReport.render(
      ReportInput(analysis(Vector(unusedIndex)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(rendered.startsWith("# pgtop report"))
    assert(rendered.contains("[HIGH] Index public.idx_orders_email has not been used"))
    assert(rendered.contains("```sql"))
    assert(rendered.contains("DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_email;"))
    assert(rendered.contains("- Counters reset with pg_stat_reset()."))
    assert(rendered.contains("## Notes"))
    assert(rendered.contains("pg_stat_statements is not installed"))

  test("markdown escapes pipes so table rows survive"):
    val withPipe = unusedIndex.copy(evidence = Vector(Evidence("definition", "a | b")))
    val rendered = MarkdownReport.render(
      ReportInput(analysis(Vector(withPipe)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(rendered.contains("| definition | a \\| b |"))

  test("terminal output without color has no ANSI escapes"):
    val rendered = TerminalReport.render(
      ReportInput(analysis(Vector(unusedIndex)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(!rendered.contains("\u001b["))
    assert(rendered.contains("HIGH"))
    assert(rendered.contains("DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_email;"))

  test("terminal output with color uses ANSI escapes"):
    val rendered = TerminalReport.render(
      ReportInput(analysis(Vector(unusedIndex)), "0.1.0"),
      RenderOptions(color = true)
    )

    assert(rendered.contains("\u001b["))

  test("the limit keeps the highest ranked findings only"):
    val rendered = TerminalReport.render(
      ReportInput(analysis(Vector(vacuumDebt, unusedIndex)), "0.1.0"),
      RenderOptions(limit = 1, color = false)
    )

    assert(rendered.contains("Index public.idx_orders_email has not been used"))
    assert(!rendered.contains("Vacuum debt on public.events"))

  test("min-severity hides findings below the threshold"):
    val rendered = TerminalReport.render(
      ReportInput(analysis(Vector(vacuumDebt)), "0.1.0"),
      RenderOptions(minSeverity = Severity.High, color = false)
    )

    assert(rendered.contains("No findings above the current threshold."))

  test("an empty report says so instead of printing an empty table"):
    val rendered =
      TerminalReport.render(ReportInput(Analysis.empty, "0.1.0"), RenderOptions(color = false))

    assert(rendered.contains("No findings above the current threshold."))

  test("terminal renders an attached plan inside its finding before the fix"):
    val rendered = TerminalReport.render(
      ReportInput(analysis(Vector(expensiveStatement)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(!rendered.contains("query plans"))
    assert(rendered.contains("live EXPLAIN (ANALYZE), rolled back; not from the snapshot"))
    assert(rendered.contains("execution 812.5 ms · planning 0.4 ms"))
    assert(rendered.contains("slowest node Seq Scan on orders at 790.0 ms"))
    val planAt = rendered.indexOf("live EXPLAIN")
    val fixAt = rendered.indexOf("\n      fix  ")
    assert(planAt >= 0 && fixAt > planAt)

  test("markdown renders an attached plan inside its finding before the fix"):
    val rendered = MarkdownReport.render(
      ReportInput(analysis(Vector(expensiveStatement)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(!rendered.contains("## Query plans"))
    assert(rendered.contains("### Plan"))
    assert(rendered.contains("Live `EXPLAIN (ANALYZE)`, rolled back; this is not snapshot evidence."))
    assert(rendered.contains("| Execution | 812.5 ms |"))
    assert(rendered.contains("| Planning | 0.4 ms |"))
    assert(rendered.contains("| Slowest node | Seq Scan on orders (790.0 ms) |"))
    val planAt = rendered.indexOf("### Plan")
    val fixAt = rendered.indexOf("### Fix")
    assert(planAt >= 0 && fixAt > planAt)

  test("markdown escapes pipes in plan node cells"):
    val escaped = expensiveStatement.copy(
      plan = Some(planSummary.copy(slowestNodeType = "Index Scan", slowestNodeRelation = Some("orders | archive")))
    )
    val rendered = MarkdownReport.render(
      ReportInput(analysis(Vector(escaped)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(rendered.contains("| Slowest node | Index Scan on orders \\| archive (790.0 ms) |"))

  test("json renders an attached plan inside its finding"):
    val rendered = JsonReport.render(
      ReportInput(analysis(Vector(expensiveStatement)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(!rendered.contains("\"plans\""))
    assert(rendered.contains("\"plan\": {"))
    assert(rendered.contains("\"source\": \"live EXPLAIN (ANALYZE), rolled back; not snapshot evidence\""))
    assert(rendered.contains("\"planningMs\": 0.4"))
    assert(rendered.contains("\"executionMs\": 812.5"))
    assert(rendered.contains("\"slowestNodeType\": \"Seq Scan\""))
    assert(rendered.contains("\"slowestNodeRelation\": \"orders\""))
    assert(rendered.contains("\"slowestNodeMs\": 790.0"))

  test("json renders a missing slowest node relation as null"):
    val noRelation = expensiveStatement.copy(plan = Some(planSummary.copy(slowestNodeRelation = None)))
    val rendered = JsonReport.render(
      ReportInput(analysis(Vector(noRelation)), "0.1.0"),
      RenderOptions(color = false)
    )

    assert(rendered.contains("\"slowestNodeRelation\": null"))

  test("terminal and markdown render a missing slowest node relation without a placeholder"):
    val noRelation = expensiveStatement.copy(plan = Some(planSummary.copy(slowestNodeRelation = None)))
    val input = ReportInput(analysis(Vector(noRelation)), "0.1.0")
    val terminal = TerminalReport.render(input, RenderOptions(color = false))
    val markdown = MarkdownReport.render(input, RenderOptions(color = false))

    assert(terminal.contains("slowest node Seq Scan at 790.0 ms"))
    assert(!terminal.contains("Seq Scan on"))
    assert(markdown.contains("| Slowest node | Seq Scan (790.0 ms) |"))

  test("plan-less findings emit no plan content"):
    val input = ReportInput(analysis(Vector(unusedIndex)), "0.1.0")
    val terminal = TerminalReport.render(input, RenderOptions(color = false))
    val markdown = MarkdownReport.render(input, RenderOptions(color = false))
    val json = JsonReport.render(input, RenderOptions(color = false))

    assert(!terminal.contains("live EXPLAIN"))
    assert(!terminal.contains("query plans"))
    assert(!markdown.contains("### Plan"))
    assert(!markdown.contains("## Query plans"))
    assert(!json.contains("\"plan\""))
    assert(!json.contains("\"plans\""))

  test("plans appear only in the matching statement finding in markdown and json"):
    val (findings, unmatched) = PlanSummary.attachAll(
      Vector(unusedIndex, expensiveStatement.copy(plan = None)),
      Vector(planSummary)
    )
    assertEquals(unmatched, Vector.empty)
    val input = ReportInput(analysis(findings), "0.1.0")
    val markdown = MarkdownReport.render(input, RenderOptions(color = false))
    val json = JsonReport.render(input, RenderOptions(color = false))

    assertEquals("### Plan".r.findAllIn(markdown).length, 1)
    val expensiveAt = markdown.indexOf("Expensive statement:")
    val planAt = markdown.indexOf("### Plan")
    val fixAt = markdown.indexOf("### Fix", expensiveAt)
    assert(expensiveAt >= 0 && planAt > expensiveAt && planAt < fixAt)
    assertEquals("\"plan\":".r.findAllIn(json).length, 1)
    val expensiveRuleAt = json.indexOf("\"rule\": \"expensive-statement\"")
    assert(expensiveRuleAt >= 0 && json.indexOf("\"plan\":") > expensiveRuleAt)

  test("golden: the empty markdown report is stable"):
    val rendered = MarkdownReport.render(ReportInput(Analysis.empty, "0.1.0"), RenderOptions())

    assertEquals(
      rendered,
      """# pgtop report
        |
        || | |
        ||---|---|
        || Database | `unknown` |
        || Server | unknown |
        || Captured | 1970-01-01T00:00:00Z |
        || pg_stat_statements | not installed |
        || Statistics reset | never |
        |
        |No findings above the current threshold.
        |""".stripMargin
    )
