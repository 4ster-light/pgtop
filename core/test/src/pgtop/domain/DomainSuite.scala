package pgtop.domain

import java.time.Instant

class DomainSuite extends munit.FunSuite:
  test("severity parses its labels case-insensitively"):
    assertEquals(Severity.parse("HIGH"), Some(Severity.High))
    assertEquals(Severity.parse(" info "), Some(Severity.Info))
    assertEquals(Severity.parse("urgent"), None)

  test("severity levels order critical first"):
    assertEquals(Severity.atLeast(Severity.Medium), Vector(Severity.Critical, Severity.High, Severity.Medium))
    assert(Severity.Critical.level < Severity.Info.level)

  test("dead tuple ratio accounts for live and dead tuples only"):
    val table = TableStats(
      relation = RelationName("public", "orders"),
      sequentialScans = 10,
      indexScans = 20,
      liveTuples = 75,
      deadTuples = 25,
      modificationsSinceAnalyze = 0,
      inserted = 0,
      updated = 0,
      deleted = 0,
      lastVacuum = None,
      lastAutovacuum = None,
      lastAnalyze = None,
      lastAutoanalyze = None,
      totalBytes = 1024,
      tableBytes = 1024,
      indexesBytes = 0
    )

    assertEquals(table.deadTupleRatio, 0.25)
    assertEquals(table.scans, 30L)
    assertEquals(table.sequentialScanRatio, 10.0 / 30.0)

  test("an empty table has no ratios to divide by zero"):
    val empty = Snapshot.empty(Instant.EPOCH).tables
    assertEquals(empty, Vector.empty)
    assertEquals(RelationName("public", "orders").qualified, "public.orders")

  test("index signatures normalise quoting and whitespace"):
    assertEquals(IndexSignature.normalise("  LOWER(\"Email\")  "), "lower(email)")
    assertEquals(IndexSignature.normalise("customer_id"), "customer_id")

  private def signature(
    keyColumns: Vector[String],
    relation: RelationName = RelationName("public", "orders"),
    method: String = "btree",
    unique: Boolean = false,
    predicate: Option[String] = None,
    includeColumns: Vector[String] = Vector.empty
  ): IndexSignature =
    IndexSignature(
      relation = relation,
      method = method,
      unique = unique,
      keyColumns = keyColumns,
      predicate = predicate,
      includeColumns = includeColumns,
      shape = ""
    )

  test("prefix coverage requires a non-empty strict ordered key prefix"):
    val narrow = signature(keyColumns = Vector("customer_id"))
    val wide = signature(keyColumns = Vector("customer_id", "created_at"))
    assert(wide.coversPrefix(narrow))
    assert(!narrow.coversPrefix(wide))
    assert(!wide.coversPrefix(wide))
    assert(!wide.coversPrefix(signature(keyColumns = Vector.empty)))
    assert(!wide.coversPrefix(signature(keyColumns = Vector("status"))))
    assert(!signature(keyColumns = Vector("created_at", "customer_id")).coversPrefix(narrow))
    assert(
      signature(keyColumns = Vector("LOWER(\"Email\")", "created_at"))
        .coversPrefix(signature(keyColumns = Vector("lower(email)")))
    )

  test("prefix coverage excludes unique, non-btree, different relations, predicates and INCLUDE"):
    val narrow = signature(keyColumns = Vector("a"))
    val wide = signature(keyColumns = Vector("a", "b"))
    assert(!wide.copy(unique = true).coversPrefix(narrow))
    assert(!wide.coversPrefix(narrow.copy(unique = true)))
    assert(!wide.copy(method = "hash").coversPrefix(narrow.copy(method = "hash")))
    assert(!wide.copy(method = "gist").coversPrefix(narrow))
    assert(!wide.copy(relation = RelationName("public", "events")).coversPrefix(narrow))
    assert(!wide.copy(predicate = Some("status = 'new'")).coversPrefix(narrow))
    assert(!wide.coversPrefix(narrow.copy(predicate = Some("status = 'new'"))))
    assert(
      wide.copy(predicate = Some("status = 'new'")).coversPrefix(narrow.copy(predicate = Some("status = 'new'")))
    )
    assert(!wide.copy(includeColumns = Vector("x")).coversPrefix(narrow))
    assert(wide.copy(includeColumns = Vector("x")).coversPrefix(narrow.copy(includeColumns = Vector("x"))))

  test("prefix coverage compares key modifiers, opclass and collation fail-closed"):
    val narrow = signature(keyColumns = Vector("created_at"))
    val wide = signature(keyColumns = Vector("created_at", "customer_id"))
    assert(wide.coversPrefix(narrow))
    assert(!signature(keyColumns = Vector("created_at DESC", "customer_id")).coversPrefix(narrow))
    assert(
      !signature(keyColumns = Vector("created_at DESC NULLS LAST", "customer_id"))
        .coversPrefix(signature(keyColumns = Vector("created_at DESC")))
    )
    assert(
      signature(keyColumns = Vector("created_at DESC NULLS LAST", "customer_id"))
        .coversPrefix(signature(keyColumns = Vector("created_at DESC NULLS LAST")))
    )
    assert(!signature(keyColumns =
      Vector("status text_pattern_ops", "created_at")
    ).coversPrefix(signature(keyColumns = Vector("status"))))
    assert(
      signature(keyColumns = Vector("status text_pattern_ops", "created_at"))
        .coversPrefix(signature(keyColumns = Vector("status text_pattern_ops")))
    )
    assert(!signature(keyColumns =
      Vector("status COLLATE \"C\"", "created_at")
    ).coversPrefix(signature(keyColumns = Vector("status"))))
    assert(
      signature(keyColumns = Vector("status COLLATE \"C\"", "created_at"))
        .coversPrefix(signature(keyColumns = Vector("status collate c")))
    )
    assert(!signature(keyColumns =
      Vector("lower(status)", "created_at")
    ).coversPrefix(signature(keyColumns = Vector("status"))))

  test("findings sort by severity then by impact"):
    val base = Finding(
      rule = "test",
      severity = Severity.Low,
      title = "title",
      subject = "subject",
      explanation = "explanation",
      evidence = Vector.empty,
      fix = SuggestedFix("summary", "SELECT 1;", Vector.empty),
      weight = 1
    )

    val ranked = Finding.ranked(Vector(base.copy(weight = 10), base.copy(severity = Severity.Critical)))

    assertEquals(ranked.head.severity, Severity.Critical)
    assertEquals(ranked.last.weight, 10L)

  test("formatting helpers use binary units and compact counts"):
    assertEquals(Format.bytes(2048), "2 KiB")
    assertEquals(Format.count(999), "999")
    assertEquals(Format.count(1500), "1.5K")
    assertEquals(Format.percent(0.6), "60.0%")
    assertEquals(Format.milliseconds(90_000), "1.5 min")

  test("plan summaries attach to the first matching finding and preserve order"):
    val first = Finding(
      rule = "expensive-statement",
      severity = Severity.High,
      title = "first",
      subject = "SELECT 1 [1]",
      explanation = "explanation",
      evidence = Vector.empty,
      fix = SuggestedFix("summary", "SELECT 1;", Vector.empty),
      weight = 1
    )
    val middle = first.copy(rule = "vacuum-debt", subject = "public.events")
    val last = first.copy(subject = "SELECT 2 [2]")
    val duplicate = first.copy(rule = "other")
    val firstPlan = PlanSummary("SELECT 1 [1]", 0.4, 10.0, "Seq Scan", Some("orders"), 9.0)
    val lastPlan = PlanSummary("SELECT 2 [2]", 0.2, 20.0, "Index Scan", None, 19.5)
    val unmatchedPlan = PlanSummary("SELECT 3 [3]", 0.1, 30.0, "Seq Scan", Some("events"), 29.0)

    val (attached, unmatched) =
      PlanSummary.attachAll(Vector(first, middle, last, duplicate), Vector(firstPlan, lastPlan, unmatchedPlan))

    assertEquals(attached.map(_.subject), Vector("SELECT 1 [1]", "public.events", "SELECT 2 [2]", "SELECT 1 [1]"))
    assertEquals(attached.map(_.plan), Vector(Some(firstPlan), None, Some(lastPlan), None))
    assertEquals(middle.plan, None)
    assertEquals(unmatched, Vector(unmatchedPlan))

  test("plans with the same query label fill duplicate-subject findings without overwriting"):
    val first = Finding(
      rule = "expensive-statement",
      severity = Severity.High,
      title = "first",
      subject = "SELECT 1 [1]",
      explanation = "explanation",
      evidence = Vector.empty,
      fix = SuggestedFix("summary", "SELECT 1;", Vector.empty),
      weight = 1
    )
    val second = first.copy(title = "second")
    val firstPlan = PlanSummary("SELECT 1 [1]", 0.4, 10.0, "Seq Scan", Some("orders"), 9.0)
    val secondPlan = PlanSummary("SELECT 1 [1]", 0.3, 20.0, "Index Scan", Some("orders"), 19.0)
    val extraPlan = PlanSummary("SELECT 1 [1]", 0.2, 30.0, "Bitmap Heap Scan", Some("orders"), 29.0)

    val (attached, unmatched) = PlanSummary.attachAll(Vector(first, second), Vector(firstPlan, secondPlan, extraPlan))

    assertEquals(attached.map(_.plan), Vector(Some(firstPlan), Some(secondPlan)))
    assertEquals(unmatched, Vector(extraPlan))

  test("a suggested fix refuses empty SQL"):
    intercept[IllegalArgumentException](SuggestedFix("summary", "", Vector.empty))
