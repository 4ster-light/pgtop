package pgtop.explain

class ExplainJsonSuite extends munit.FunSuite:

  test("uses exclusive node time so a child can be the slowest node"):
    val json =
      """[
        |  {
        |    "Plan": {
        |      "Node Type": "Seq Scan",
        |      "Relation Name": "orders",
        |      "Actual Total Time": 50.0,
        |      "Actual Loops": 2,
        |      "Plans": [
        |        {
        |          "Node Type": "Index Scan",
        |          "Relation Name": "orders_pkey",
        |          "Actual Total Time": 95.0,
        |          "Actual Loops": 1
        |        }
        |      ]
        |    },
        |    "Planning Time": 1.0,
        |    "Execution Time": 101.0
        |  }
        |]""".stripMargin

    val summary = ExplainJson.parse("q", json).toOption.getOrElse(fail("expected a parsed plan"))

    assertEquals(summary.slowestNodeType, "Index Scan")
    assertEquals(summary.slowestNodeMs, 95.0)
    assertEquals(summary.executionMs, 101.0)

  test("rejects malformed JSON"):
    assert(ExplainJson.parse("q", "not json").isLeft)

  test("rejects a plan without a node type"):
    assert(ExplainJson.parse("q", """[{"Plan": {}}]""").isLeft)
