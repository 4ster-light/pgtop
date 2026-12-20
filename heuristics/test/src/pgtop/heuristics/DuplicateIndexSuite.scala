package pgtop.heuristics

import pgtop.domain.{Finding, IndexStats, Severity}
import pgtop.heuristics.rules.DuplicateIndexRule

class DuplicateIndexSuite extends munit.FunSuite:
  private val rule = DuplicateIndexRule(Thresholds.default)

  private val keeper = Fixtures.index(
    tableName = "orders",
    indexName = "idx_orders_customer_id",
    keyColumns = Vector("customer_id"),
    scans = 40_000,
    sizeBytes = 180L * 1024 * 1024
  )

  private val duplicate = Fixtures.index(
    tableName = "orders",
    indexName = "idx_orders_customer_id_old",
    keyColumns = Vector("customer_id"),
    scans = 0,
    sizeBytes = 200L * 1024 * 1024
  )

  private def ordersIndex(
    name: String,
    keyColumns: Vector[String],
    scans: Long = 0,
    sizeBytes: Long = 8L * 1024 * 1024,
    isUnique: Boolean = false,
    isPrimary: Boolean = false,
    constraintBacked: Boolean = false,
    includeColumns: Vector[String] = Vector.empty,
    predicate: Option[String] = None,
    method: String = "btree"
  ): IndexStats =
    Fixtures.index(
      tableName = "orders",
      indexName = name,
      keyColumns = keyColumns,
      scans = scans,
      sizeBytes = sizeBytes,
      isUnique = isUnique,
      isPrimary = isPrimary,
      constraintBacked = constraintBacked,
      includeColumns = includeColumns,
      predicate = predicate,
      method = method
    )

  test("drops the unused twin and keeps the index the planner uses"):
    val findings =
      rule.evaluate(Fixtures.snapshot(tables = Vector(Fixtures.table("orders")), indexes = Vector(keeper, duplicate)))

    assertEquals(findings.length, 1)
    val finding = findings.head
    assertEquals(finding.rule, "duplicate-index")
    assertEquals(finding.severity, Severity.Medium)
    assertEquals(finding.subject, "public.idx_orders_customer_id_old")
    assert(finding.fix.sql.contains("DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_customer_id_old"))

  test("keeps the constraint-backed index when one of the twins backs a constraint"):
    val uniqueKeeper = keeper.copy(isUnique = true)
    val constraintBacked = duplicate.copy(constraintBacked = true, isUnique = true)
    val findings = rule.evaluate(Fixtures.snapshot(indexes = Vector(uniqueKeeper, constraintBacked)))

    assertEquals(findings.length, 1)
    assertEquals(findings.head.subject, "public.idx_orders_customer_id")

  test("treats different predicates as different indexes"):
    val partial = duplicate.copy(predicate = Some("status = 'new'"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(keeper, partial))), Vector.empty)

  test("treats a different key order as a different index"):
    val reordered = duplicate.copy(keyColumns = Vector("status", "customer_id"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(keeper, reordered))), Vector.empty)

  test("ignores invalid duplicates"):
    val invalid = duplicate.copy(isValid = false)
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(keeper, invalid))), Vector.empty)

  test("fixture definitions render INCLUDE columns"):
    val included = ordersIndex("idx_orders_customer_status", Vector("customer_id"), includeColumns = Vector("status"))
    assert(included.definition.contains("INCLUDE (status)"), included.definition)

  test("drops a narrower non-unique btree index covered by a wider key prefix"):
    val narrow = ordersIndex("idx_orders_status", Vector("status"), scans = 10, sizeBytes = 20L * 1024 * 1024)
    val wide = ordersIndex(
      "idx_orders_status_created_at",
      Vector("status", "created_at"),
      scans = 100,
      sizeBytes = 80L * 1024 * 1024
    )
    val findings = rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, wide)))

    assertEquals(findings.map(_.subject), Vector("public.idx_orders_status"))
    val finding = findings.head
    assertEquals(finding.rule, "duplicate-index")
    assertEquals(finding.severity, Severity.Low)
    assert(finding.title.contains("Prefix-covered"), finding.title)
    assert(finding.fix.sql.contains("DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_status"), finding.fix.sql)
    assertEquals(evidenceValue(finding, "covered prefix"), "status")
    assertEquals(evidenceValue(finding, "keeper keys"), "status, created_at")
    assert(evidenceValue(finding, "kept").contains("idx_orders_status_created_at"))
    assert(evidenceValue(finding, "dropped").contains("idx_orders_status"))
    assert(finding.fix.caveats.exists(_.contains("wider keeper")), finding.fix.caveats.toString)
    assert(finding.fix.caveats.exists(_.contains("tablespace")), finding.fix.caveats.toString)
    assert(!findings.exists(_.subject == "public.idx_orders_status_created_at"))

  test("does not treat reordered keys as covered by a wider prefix"):
    val narrow = ordersIndex("idx_orders_status", Vector("status"))
    val reversed = ordersIndex("idx_orders_created_status", Vector("created_at", "status"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, reversed))), Vector.empty)

  test("resolves chains to the final surviving wider index"):
    val narrow = ordersIndex("idx_a", Vector("a"), scans = 1_000, sizeBytes = 1L * 1024 * 1024)
    val middle = ordersIndex("idx_a_b", Vector("a", "b"), scans = 500, sizeBytes = 2L * 1024 * 1024)
    val wide = ordersIndex("idx_a_b_c", Vector("a", "b", "c"), scans = 1, sizeBytes = 3L * 1024 * 1024)
    val findings = rule.evaluate(Fixtures.snapshot(indexes = Vector(wide, middle, narrow)))

    assertEquals(findings.map(_.subject), Vector("public.idx_a", "public.idx_a_b"))
    findings.foreach { finding =>
      assert(evidenceValue(finding, "kept").contains("idx_a_b_c"), evidenceValue(finding, "kept"))
      assertEquals(finding.title, s"Prefix-covered index ${finding.subject}")
    }

  test("drops exact duplicates of a covered index against the surviving coverer"):
    val wide = ordersIndex("idx_wide", Vector("a", "b"), sizeBytes = 90L * 1024 * 1024)
    val narrowA = ordersIndex("idx_narrow_a", Vector("a"), scans = 100, sizeBytes = 10L * 1024 * 1024)
    val narrowB = ordersIndex("idx_narrow_b", Vector("a"), scans = 50, sizeBytes = 20L * 1024 * 1024)
    val findings = rule.evaluate(Fixtures.snapshot(indexes = Vector(narrowB, wide, narrowA)))

    assertEquals(findings.map(_.subject), Vector("public.idx_narrow_a", "public.idx_narrow_b"))
    findings.foreach { finding =>
      assert(evidenceValue(finding, "kept").contains("idx_wide"))
      assert(finding.title.contains("Prefix-covered"))
    }
    assertEquals(evidenceValue(findings.head, "kept"), evidenceValue(findings.last, "kept"))

  test("picks a deterministic surviving coverer when multiple wider indexes cover the prefix"):
    val narrow = ordersIndex("idx_orders_customer", Vector("customer_id"), sizeBytes = 16L * 1024 * 1024)
    val coverA = ordersIndex("idx_orders_customer_status", Vector("customer_id", "status"), scans = 10)
    val coverB = ordersIndex("idx_orders_customer_created", Vector("customer_id", "created_at"), scans = 10)
    val findings = rule.evaluate(Fixtures.snapshot(indexes = Vector(coverB, narrow, coverA)))

    assertEquals(findings.length, 1)
    assertEquals(findings.head.subject, "public.idx_orders_customer")
    assert(evidenceValue(findings.head, "kept").contains("idx_orders_customer_created"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(coverA, coverB, narrow))), findings)

  test("excludes unique indexes from prefix coverage"):
    val narrow = ordersIndex("idx_narrow", Vector("a"))
    val uniqueWide = ordersIndex("idx_unique_wide", Vector("a", "b"), isUnique = true)
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, uniqueWide))), Vector.empty)

    val uniqueNarrow = ordersIndex("idx_unique_narrow", Vector("a"), isUnique = true)
    val wide = ordersIndex("idx_wide", Vector("a", "b"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(uniqueNarrow, wide))), Vector.empty)

  test("excludes non-btree prefix pairs"):
    val hashNarrow = ordersIndex("idx_hash_narrow", Vector("a"), method = "hash")
    val hashWide = ordersIndex("idx_hash_wide", Vector("a", "b"), method = "hash")
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(hashNarrow, hashWide))), Vector.empty)

    val btreeNarrow = ordersIndex("idx_btree_narrow", Vector("a"))
    val hashOther = ordersIndex("idx_hash_other", Vector("a", "b"), method = "hash")
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(btreeNarrow, hashOther))), Vector.empty)

  test("excludes different predicates and includes from prefix coverage"):
    val narrow = ordersIndex("idx_narrow", Vector("a"))
    val partialWide = ordersIndex("idx_partial_wide", Vector("a", "b"), predicate = Some("status = 'new'"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, partialWide))), Vector.empty)

    val partialNarrow = ordersIndex("idx_partial_narrow", Vector("a"), predicate = Some("status = 'new'"))
    val matchingWide =
      ordersIndex("idx_matching_wide", Vector("a", "b"), predicate = Some("status = 'new'"))
    val partialFindings = rule.evaluate(Fixtures.snapshot(indexes = Vector(partialNarrow, matchingWide)))
    assertEquals(partialFindings.map(_.subject), Vector("public.idx_partial_narrow"))

    val includedWide = ordersIndex("idx_included_wide", Vector("a", "b"), includeColumns = Vector("status"))
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, includedWide))), Vector.empty)

    val includedNarrow = ordersIndex("idx_included_narrow", Vector("a"), includeColumns = Vector("status"))
    val includedFindings = rule.evaluate(Fixtures.snapshot(indexes = Vector(includedNarrow, includedWide)))
    assertEquals(includedFindings.map(_.subject), Vector("public.idx_included_narrow"))
    assert(includedFindings.head.fix.caveats.exists(_.contains("INCLUDE (status)")))

  test("excludes key modifiers, opclass, collation and expression mismatches from prefix coverage"):
    val narrow = ordersIndex("idx_narrow", Vector("created_at"))
    val mismatches = Vector(
      ordersIndex("idx_wide_desc", Vector("created_at DESC", "customer_id")),
      ordersIndex("idx_wide_nulls", Vector("created_at DESC NULLS FIRST", "customer_id")),
      ordersIndex("idx_wide_opclass", Vector("created_at text_pattern_ops", "customer_id")),
      ordersIndex("idx_wide_collate", Vector("created_at COLLATE \"C\"", "customer_id")),
      ordersIndex("idx_wide_expr", Vector("lower(created_at)", "customer_id"))
    )
    mismatches.foreach { wide =>
      assertEquals(
        rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, wide))),
        Vector.empty,
        wide.name.name
      )
    }

    val matchingNarrow = ordersIndex("idx_matching_narrow", Vector("created_at DESC NULLS LAST"))
    val matchingWide =
      ordersIndex("idx_matching_wide", Vector("created_at DESC NULLS LAST", "customer_id"))
    val findings = rule.evaluate(Fixtures.snapshot(indexes = Vector(matchingNarrow, matchingWide)))
    assertEquals(findings.map(_.subject), Vector("public.idx_matching_narrow"))

  test("protects constraint-backed and primary indexes from being dropped as prefixes"):
    val wide = ordersIndex("idx_wide", Vector("customer_id", "created_at"))
    val constraintNarrow =
      ordersIndex("idx_constraint_narrow", Vector("customer_id"), constraintBacked = true)
    val primaryNarrow = ordersIndex("idx_primary_narrow", Vector("customer_id"), isPrimary = true)
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(wide, constraintNarrow))), Vector.empty)
    assertEquals(rule.evaluate(Fixtures.snapshot(indexes = Vector(wide, primaryNarrow))), Vector.empty)

    val plainDuplicate = ordersIndex("idx_constraint_duplicate", Vector("customer_id"))
    val findings =
      rule.evaluate(Fixtures.snapshot(indexes = Vector(wide, plainDuplicate, constraintNarrow)))
    assertEquals(findings.map(_.subject), Vector("public.idx_constraint_duplicate"))
    assert(findings.head.title.startsWith("Duplicate index"), findings.head.title)
    assert(evidenceValue(findings.head, "kept").contains("idx_constraint_narrow"))

  test("orders findings deterministically regardless of input order"):
    val narrow = ordersIndex("idx_orders_customer", Vector("customer_id"), sizeBytes = 16L * 1024 * 1024)
    val wide = ordersIndex("idx_orders_customer_created", Vector("customer_id", "created_at"))
    val otherDuplicate = ordersIndex("idx_orders_customer_old", Vector("customer_id"), scans = 0)
    val first =
      rule.evaluate(Fixtures.snapshot(indexes = Vector(narrow, keeper, wide, duplicate, otherDuplicate)))
    val second =
      rule.evaluate(Fixtures.snapshot(indexes = Vector(otherDuplicate, duplicate, wide, keeper, narrow)))
    assertEquals(first.map(_.subject), first.map(_.subject).sorted)
    assertEquals(first.map(finding => (finding.subject, finding.title)), second.map(f => (f.subject, f.title)))

  private def evidenceValue(finding: Finding, label: String): String =
    finding.evidence.find(_.label == label).map(_.value).getOrElse("")
