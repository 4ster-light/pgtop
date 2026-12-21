package pgtop.report

import pgtop.domain.{Finding, Format}

/** Machine-readable output. The schema is small and stable; it is the step
  * before SARIF and is meant for scripts, not for people.
  */
object JsonReport:

  private val livePlanSource = "live EXPLAIN (ANALYZE), rolled back; not snapshot evidence"

  def render(input: ReportInput, options: RenderOptions): String =
    val findings = TerminalReport.visibleFindings(input.analysis, options)
    val cluster = input.analysis.cluster
    val lines = Vector.newBuilder[String]
    lines += "{"
    lines += s"""  "tool": "pgtop","""
    lines += s"""  "version": ${quote(input.toolVersion)},"""
    lines += s"""  "capturedAt": ${quote(Format.instant(input.analysis.capturedAt))},"""
    lines += """  "cluster": {"""
    lines += s"""    "database": ${quote(cluster.database)},"""
    lines += s"""    "serverVersion": ${quote(cluster.serverVersion)},"""
    lines +=
      s"""    "statisticsResetAt": ${cluster.statisticsResetAt.fold("null")(value => quote(Format.instant(value)))}"""
    lines += "  },"
    lines += """  "findings": ["""
    findings.zipWithIndex.foreach { case (finding, index) =>
      lines += findingJson(finding, last = index == findings.length - 1)
    }
    lines += "  ],"
    lines += s"""  "warnings": [${input.analysis.warnings.map(quote).mkString(", ")}]"""
    lines += "}"
    lines.result().mkString("\n") + "\n"

  def renderDiff(input: DiffInput, options: RenderOptions): String =
    val diff = input.diff
    val findings = Finding.ranked(input.findings).take(math.max(options.limit, 0))
    val lines = Vector.newBuilder[String]
    lines += "{"
    lines += s"""  "tool": "pgtop","""
    lines += s"""  "version": ${quote(input.toolVersion)},"""
    lines += s"""  "from": ${quote(Format.instant(diff.before.capturedAt))},"""
    lines += s"""  "to": ${quote(Format.instant(diff.after.capturedAt))},"""
    lines += s"""  "window": ${quote(Format.window(diff.window))},"""
    lines += s"""  "countersReset": ${diff.countersReset},"""
    lines += s"""  "databasesDiffer": ${diff.databasesDiffer},"""
    lines += """  "findings": ["""
    findings.zipWithIndex.foreach { case (finding, index) =>
      lines += findingJson(finding, last = index == findings.length - 1)
    }
    lines += "  ],"
    lines += """  "tables": ["""
    diff.movedTables.take(math.max(options.limit, 0)).zipWithIndex.foreach { case (table, index) =>
      val comma = if index == diff.movedTables.take(math.max(options.limit, 0)).length - 1 then "" else ","
      lines += s"""    {"relation": ${quote(
          table.relation.qualified
        )}, "appeared": ${table.appeared}, "dropped": ${table.dropped}}${comma}"""
    }
    lines += "  ],"
    lines += """  "indexes": ["""
    diff.untouchedIndexes.take(math.max(options.limit, 0)).zipWithIndex.foreach { case (index, position) =>
      val comma = if position == diff.untouchedIndexes.take(math.max(options.limit, 0)).length - 1 then "" else ","
      lines +=
        s"""    {"index": ${quote(index.name.qualified)}, "sizeBytes": ${index.sizeBytes.getOrElse(0L)}}${comma}"""
    }
    lines += "  ],"
    lines += """  "statements": ["""
    diff.movedStatements.take(math.max(options.limit, 0)).zipWithIndex.foreach { case (statement, position) =>
      val comma = if position == diff.movedStatements.take(math.max(options.limit, 0)).length - 1 then "" else ","
      lines += s"""    {"queryId": ${statement.queryId}, "query": ${quote(statement.query)}}${comma}"""
    }
    lines += "  ]"
    lines += "}"
    lines.result().mkString("\n") + "\n"

  private def findingJson(finding: Finding, last: Boolean): String =
    val evidence = finding.evidence
      .map(item => s"""{"label": ${quote(item.label)}, "value": ${quote(item.value)}}""")
      .mkString(", ")
    val caveats = finding.fix.caveats.map(quote).mkString(", ")
    val plan = finding.plan.fold("") { plan =>
      s""",
         |      "plan": {
         |        "source": ${quote(livePlanSource)},
         |        "planningMs": ${plan.planningMs},
         |        "executionMs": ${plan.executionMs},
         |        "slowestNodeType": ${quote(plan.slowestNodeType)},
         |        "slowestNodeRelation": ${plan.slowestNodeRelation.fold("null")(quote)},
         |        "slowestNodeMs": ${plan.slowestNodeMs}
         |      }""".stripMargin
    }
    val comma = if last then "" else ","
    s"""    {
       |      "rule": ${quote(finding.rule)},
       |      "severity": ${quote(finding.severity.label)},
       |      "title": ${quote(finding.title)},
       |      "subject": ${quote(finding.subject)},
       |      "explanation": ${quote(finding.explanation)},
       |      "weight": ${finding.weight},
       |      "evidence": [$evidence],
       |      "fix": {"summary": ${quote(finding.fix.summary)}, "sql": ${quote(
        finding.fix.sql
      )}, "caveats": [$caveats]}$plan
       |    }$comma""".stripMargin

  private def quote(value: String): String =
    val builder = new StringBuilder("\"")
    value.foreach {
      case '"' => builder.append("\\\"")
      case '\\' => builder.append("\\\\")
      case '\n' => builder.append("\\n")
      case '\r' => builder.append("\\r")
      case '\t' => builder.append("\\t")
      case character if character < ' ' => builder.append(f"\\u${character.toInt}%04x")
      case character => builder.append(character)
    }
    builder.append('"').toString
