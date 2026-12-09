package pgtop.heuristics

import java.time.Instant

import pgtop.domain.{Severity, Snapshot, SnapshotDiff}

class WindowRulesSuite extends munit.FunSuite:
  private val start = Instant.parse("2026-11-20T08:00:00Z")
  private val end = Instant.parse("2026-11-20T14:00:00Z")
  private val registry = DiffRuleRegistry.default()

  private def diffOf(before: Snapshot, after: Snapshot): SnapshotDiff =
    SnapshotDiff.between(before.copy(capturedAt = start), after.copy(capturedAt = end))

  private def findings(diff: SnapshotDiff) = registry.evaluate(diff)

  private def window(before: Snapshot, after: Snapshot) = findings(diffOf(before, after))

  test("an index untouched across the window becomes an unused-index finding"):
    val index = Fixtures.index("orders", "idx_orders_status", scans = 4, sizeBytes = 200L * 1024 * 1024)
    val result = window(Fixtures.snapshot(indexes = Vector(index)), Fixtures.snapshot(indexes = Vector(index)))

    assertEquals(result.map(_.rule), Vector("unused-index"))
    assertEquals(result.head.severity, Severity.High)
    assert(result.head.fix.sql.startsWith("DROP INDEX CONCURRENTLY"))
    assert(result.head.evidence.exists(_.label == "window length"))

  test("an index read during the window stays quiet"):
    val before = Fixtures.index("orders", "idx_id", scans = 4, sizeBytes = 200L * 1024 * 1024)
    val after = Fixtures.index("orders", "idx_id", scans = 40, sizeBytes = 200L * 1024 * 1024)

    assertEquals(
      window(Fixtures.snapshot(indexes = Vector(before)), Fixtures.snapshot(indexes = Vector(after))),
      Vector.empty
    )

  test("an index below the size floor stays quiet"):
    val index = Fixtures.index("orders", "idx_id", scans = 4, sizeBytes = 1024 * 1024)

    assertEquals(
      window(Fixtures.snapshot(indexes = Vector(index)), Fixtures.snapshot(indexes = Vector(index))),
      Vector.empty
    )

  test("an index created during the window stays quiet"):
    val index = Fixtures.index("orders", "idx_id", scans = 4, sizeBytes = 200L * 1024 * 1024)

    assertEquals(window(Fixtures.snapshot(), Fixtures.snapshot(indexes = Vector(index))), Vector.empty)

  test("scan growth becomes a missing-index finding"):
    val statement = Fixtures.statement("SELECT count(*) FROM orders WHERE status = 'new'", calls = 700)
    val before =
      Fixtures.table("orders", sequentialScans = 1_000, liveTuples = 1_000_000, columns = Vector("id", "status"))
    val after =
      Fixtures.table("orders", sequentialScans = 1_600, liveTuples = 1_000_000, columns = Vector("id", "status"))
    val result = window(
      Fixtures.snapshot(tables = Vector(before), statements = Vector(statement)),
      Fixtures.snapshot(tables = Vector(after), statements = Vector(statement))
    )

    assertEquals(result.map(_.rule), Vector("missing-index"))
    assert(result.head.title.contains("Sequential scans are growing on public.orders"))
    assert(result.head.fix.sql.startsWith("CREATE INDEX CONCURRENTLY"))
    assert(result.head.evidence.exists(_.label == "sequential scans in window"))

  test("growth below the scan floor stays quiet"):
    val before =
      Fixtures.table("orders", sequentialScans = 1_000, liveTuples = 1_000_000, columns = Vector("id", "status"))
    val after =
      Fixtures.table("orders", sequentialScans = 1_050, liveTuples = 1_000_000, columns = Vector("id", "status"))

    assertEquals(
      window(Fixtures.snapshot(tables = Vector(before)), Fixtures.snapshot(tables = Vector(after))),
      Vector.empty
    )

  test("index growth absorbs the sequential growth"):
    val before =
      Fixtures.table("orders", sequentialScans = 1_000, liveTuples = 1_000_000, columns = Vector("id", "status"))
    val after = Fixtures.table(
      "orders",
      sequentialScans = 1_100,
      indexScans = 500,
      liveTuples = 1_000_000,
      columns = Vector("id", "status")
    )

    assertEquals(
      window(Fixtures.snapshot(tables = Vector(before)), Fixtures.snapshot(tables = Vector(after))),
      Vector.empty
    )

  test("tables below the live-row floor stay quiet"):
    val before = Fixtures.table("orders", sequentialScans = 1_000, liveTuples = 500)
    val after = Fixtures.table("orders", sequentialScans = 1_600, liveTuples = 500)

    assertEquals(
      window(Fixtures.snapshot(tables = Vector(before)), Fixtures.snapshot(tables = Vector(after))),
      Vector.empty
    )
