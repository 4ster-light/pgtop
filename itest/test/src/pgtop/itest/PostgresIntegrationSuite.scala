package pgtop.itest

import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.Files
import java.sql.DriverManager
import scala.concurrent.duration.*
import scala.util.Using

import pgtop.cli.Main
import pgtop.collector.SnapshotCollector
import pgtop.domain.Snapshot
import pgtop.heuristics.{Engine, RuleRegistry, Thresholds}
import pgtop.report.{Format, RenderOptions, Report, ReportInput, RuleDescriptor, SarifSource}
import pgtop.store.SnapshotFile

class PostgresIntegrationSuite extends munit.FunSuite:
  override def munitTimeout: Duration = 5.minutes

  /** Thresholds small enough to fire on the tiny fixture schema. */
  private val testThresholds = Thresholds(
    unusedIndexMinBytes = 0,
    unusedIndexMaxScans = 0,
    missingIndexMinSequentialScans = 1,
    missingIndexSequentialToIndexRatio = 1.0,
    missingIndexMinLiveTuples = 1,
    vacuumDebtMinDeadTuples = 1,
    vacuumDebtRatio = 0.0,
    expensiveStatementMinTotalMs = 0
  )

  private def snapshot(): Snapshot =
    SnapshotCollector.jdbc(TestPostgres.config).collect()

  test("collects tables, indexes, statements and cluster information over JDBC"):
    val collected = snapshot()

    assertEquals(collected.cluster.database, "pgtop")
    assert(collected.cluster.serverVersion.startsWith("PostgreSQL"), collected.cluster.serverVersion)
    assert(collected.tables.exists(_.relation.name == "orders"), collected.tables.map(_.relation.name))
    assert(collected.indexes.exists(_.name.name == "idx_orders_customer_id"), collected.indexes.map(_.name.name))
    assert(collected.statements.nonEmpty, "pg_stat_statements should report the seeded workload")
    assert(
      !collected.warnings.exists(_.startsWith("could not read")),
      collected.warnings.mkString("; ")
    )
    val orders = collected.tables.find(_.relation.name == "orders").getOrElse(fail("orders table missing"))
    assert(orders.liveTuples > 1000, orders.liveTuples.toString)
    assert(orders.sequentialScans > 0, orders.sequentialScans.toString)

  test("turns a real workload into ranked, actionable findings"):
    val collected = snapshot()
    val analysis = Engine.analyse(collected, RuleRegistry.default(testThresholds))

    assert(analysis.findings.nonEmpty, "expected findings on the fixture schema")
    val rules = analysis.findings.map(_.rule).toSet
    assert(rules.contains("duplicate-index"), rules.toString)
    assert(rules.contains("unused-index"), rules.toString)
    assert(rules.contains("vacuum-debt"), rules.toString)
    assert(analysis.ranked.map(_.severity.level) == analysis.ranked.map(_.severity.level).sorted)
    val duplicate = analysis.findings.filter(_.rule == "duplicate-index")
    assert(duplicate.forall(_.fix.sql.startsWith("DROP INDEX CONCURRENTLY")), duplicate.map(_.fix.sql))

  test("reports prefix-covered indexes but not reordered keys"):
    val collected = snapshot()
    val duplicate = Engine
      .analyse(collected, RuleRegistry.default(testThresholds).only(Set("duplicate-index")))
      .findings
    val subjects = duplicate.map(_.subject).toSet

    assert(subjects.contains("public.idx_orders_status_unused"), subjects.toString)
    val covered =
      duplicate.find(_.subject == "public.idx_orders_status_unused").getOrElse(fail("prefix finding missing"))
    assert(
      covered.evidence.exists(evidence =>
        evidence.label == "kept" && evidence.value.contains("idx_orders_status_created_at")
      ),
      covered.evidence.toString
    )
    assert(
      covered.fix.sql.contains("DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_status_unused"),
      covered.fix.sql
    )
    assert(!subjects.contains("public.idx_orders_status_created_at"), subjects.toString)
    assert(!subjects.contains("public.idx_orders_created_at"), subjects.toString)

  test("renders the collected snapshot as terminal, markdown and sarif reports"):
    val registry = RuleRegistry.default(testThresholds)
    val analysis = Engine.analyse(snapshot(), registry)
    val descriptors = registry.rules.map(rule => RuleDescriptor(rule.id, rule.description))
    val input = ReportInput(analysis, "0.1.0", descriptors)

    val terminal = Report.render(input, Format.Terminal, RenderOptions(color = false))
    val markdown = Report.render(input, Format.Markdown, RenderOptions(color = false))
    val sarif = Report.render(input, Format.Sarif, RenderOptions(color = false))

    assert(terminal.contains("pgtop 0.1.0"))
    assert(terminal.contains("database pgtop"))
    assert(terminal.contains("CREATE INDEX CONCURRENTLY") || terminal.contains("DROP INDEX CONCURRENTLY"))
    assert(markdown.startsWith("# pgtop report"))
    assert(markdown.contains("```sql"))
    assert(sarif.contains("\"version\": \"2.1.0\""), sarif)
    assert(sarif.contains("\"ruleId\": \"duplicate-index\""), sarif)
    assert(sarif.contains("\"logicalLocations\""), sarif)
    assert(!sarif.contains("\"physicalLocation\""), sarif)
    assert(!sarif.contains("\"artifactLocation\""), sarif)
    val mapped = Report.render(
      input,
      Format.Sarif,
      RenderOptions(color = false, sarifSource = Some(SarifSource("db/schema.sql", Some(7))))
    )
    assert(mapped.contains("\"physicalLocation\""), mapped)
    assert(mapped.contains("\"logicalLocations\""), mapped)
    assert(mapped.contains("\"uri\": \"db/schema.sql\""), mapped)
    assert(mapped.contains("\"startLine\": 7"), mapped)

  test("the explain runner returns a parsed plan for a read-only statement"):
    val collected = snapshot()
    val outcome = pgtop.explain.Explainer.run(TestPostgres.config, collected.statements, 1)

    assert(outcome.summaries.nonEmpty || outcome.warnings.nonEmpty, "explain produced neither plans nor warnings")
    outcome.summaries.foreach { plan =>
      assert(plan.executionMs >= 0.0, plan.executionMs.toString)
      assert(plan.slowestNodeType.nonEmpty, plan.slowestNodeType)
    }

  test("the CLI renders explain plans inside findings without a separate plans section"):
    Using.resource(
      DriverManager.getConnection(
        TestPostgres.container.getJdbcUrl,
        TestPostgres.container.getUsername,
        TestPostgres.container.getPassword
      )
    ) { connection =>
      Using.resource(connection.createStatement())(statement =>
        statement.execute("SELECT count(*) FROM public.orders")
      )
    }
    Thread.sleep(1_500)
    val connection = Vector("-u", TestPostgres.container.getJdbcUrl, "--user", TestPostgres.container.getUsername)
    val env = Map("PGPASSWORD" -> TestPostgres.container.getPassword)
    val output = ByteArrayOutputStream()
    val errors = ByteArrayOutputStream()
    val code = Main.run(
      connection ++ Vector(
        "--explain",
        "--explain-limit",
        "5",
        "--threshold",
        "expensive-statement-min-total-ms=0",
        "--threshold",
        "expensive-statement-limit=100",
        "--rule",
        "expensive-statement",
        "--format",
        "markdown",
        "--limit",
        "100",
        "--no-color"
      ),
      env,
      PrintStream(output),
      PrintStream(errors)
    )

    assertEquals(code, 0, errors.toString)
    val text = output.toString
    assert(text.contains("### Plan"), text)
    assert(text.contains("Live `EXPLAIN (ANALYZE)`, rolled back; this is not snapshot evidence."), text)
    assert(!text.contains("## Query plans"), text)
    val planAt = text.indexOf("### Plan")
    val fixAt = text.indexOf("### Fix", planAt)
    assert(planAt >= 0 && fixAt > planAt, text)

  test("saves a snapshot to JSON and reads it back unchanged"):
    val collected = snapshot()
    val path = Files.createTempFile("pgtop-snapshot", ".json")
    try
      SnapshotFile.write(path, collected) match
        case Left(message) => fail(s"could not write the snapshot: $message")
        case Right(()) =>
          assertEquals(SnapshotFile.read(path), Right(collected))
    finally Files.deleteIfExists(path)

  test("the CLI saves snapshots and diffs them end to end"):
    val connection = Vector("-u", TestPostgres.container.getJdbcUrl, "--user", TestPostgres.container.getUsername)
    val env = Map("PGPASSWORD" -> TestPostgres.container.getPassword)
    val first = Files.createTempFile("pgtop-first", ".json")
    val second = Files.createTempFile("pgtop-second", ".json")
    val output = ByteArrayOutputStream()
    val printed = PrintStream(output)
    try
      assertEquals(Main.run("save" +: first.toString +: connection, env, printed, printed), 0)
      runWorkload()
      assertEquals(Main.run("save" +: second.toString +: connection, env, printed, printed), 0)
      output.reset()
      assertEquals(Main.run(Vector("diff", first.toString, second.toString), Map.empty, printed, printed), 0)
      val text = output.toString
      assert(text.contains("database pgtop"), text)
      assert(text.contains("window"), text)
      assert(text.contains("seq scans +2"), text)
      assert(!text.contains("\u001b["), text)
    finally
      Files.deleteIfExists(first)
      Files.deleteIfExists(second)

  /** Two more sequential scans of public.events, which no index can serve. */
  private def runWorkload(): Unit =
    Using.resource(
      DriverManager.getConnection(
        TestPostgres.container.getJdbcUrl,
        TestPostgres.container.getUsername,
        TestPostgres.container.getPassword
      )
    ) { connection =>
      (1 to 2).foreach(_ =>
        Using.resource(connection.createStatement())(statement =>
          statement.execute("SELECT count(*) FROM public.events WHERE payload LIKE 'x%'")
        )
      )
      // pg_stat_* counters are flushed by the statistics collector, not instantly.
      Thread.sleep(1_500)
    }
