package pgtop.report

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat

import pgtop.domain.{Analysis, Evidence, Finding, Format, PlanSummary, Severity, SnapshotDiff, SuggestedFix}

/** SARIF 2.1.0 export with logical database locations and stable fingerprints. */
object SarifReport:
  private val Schema = "https://json.schemastore.org/sarif-2.1.0.json"
  private val SarifVersion = "2.1.0"
  private val InformationUri = "https://github.com/4ster-light/pgtop"

  def render(input: ReportInput, options: RenderOptions): String =
    val findings = TerminalReport.visibleFindings(input.analysis, options)
    renderDocument(
      findings = findings,
      database = input.analysis.cluster.database,
      rules = input.rules,
      toolVersion = input.toolVersion,
      runProperties = snapshotProperties(input.analysis, options),
      source = options.sarifSource
    )

  def renderDiff(input: DiffInput, options: RenderOptions): String =
    val findings = Finding.ranked(input.findings).take(math.max(options.limit, 0))
    renderDocument(
      findings = findings,
      database = input.diff.after.cluster.database,
      rules = input.rules,
      toolVersion = input.toolVersion,
      runProperties = diffProperties(input.diff, options),
      source = options.sarifSource
    )

  private def renderDocument(
    findings: Vector[Finding],
    database: String,
    rules: Vector[RuleDescriptor],
    toolVersion: String,
    runProperties: JsonValue,
    source: Option[SarifSource]
  ): String =
    val resolved = resolveRules(rules, findings)
    val indexById = resolved.map(_.id).zipWithIndex.toMap
    val results = findings.map { finding =>
      resultJson(finding, indexById.getOrElse(finding.rule, 0), database, source)
    }
    val document = JsonValue.Obj(
      Vector(
        "$schema" -> JsonValue.Str(Schema),
        "version" -> JsonValue.Str(SarifVersion),
        "runs" -> JsonValue.Arr(
          Vector(
            JsonValue.Obj(
              Vector(
                "tool" -> JsonValue.Obj(
                  Vector(
                    "driver" -> JsonValue.Obj(
                      Vector(
                        "name" -> JsonValue.Str("pgtop"),
                        "version" -> JsonValue.Str(toolVersion),
                        "informationUri" -> JsonValue.Str(InformationUri),
                        "rules" -> JsonValue.Arr(resolved.map(ruleJson))
                      )
                    )
                  )
                ),
                "results" -> JsonValue.Arr(results),
                "properties" -> runProperties
              )
            )
          )
        )
      )
    )
    JsonValue.render(document)

  private def resolveRules(descriptors: Vector[RuleDescriptor], findings: Vector[Finding]): Vector[RuleDescriptor] =
    val supplied = descriptors
      .sortBy(descriptor => (descriptor.id, descriptor.description))
      .foldLeft(Vector.empty[RuleDescriptor]) { (seen, descriptor) =>
        if seen.exists(_.id == descriptor.id) then seen else seen :+ descriptor
      }
    val suppliedIds = supplied.map(_.id).toSet
    val missing = findings
      .map(_.rule)
      .filterNot(suppliedIds.contains)
      .distinct
      .sorted
      .map(id => RuleDescriptor(id, ""))
    (supplied ++ missing).sortBy(_.id)

  private def ruleJson(rule: RuleDescriptor): JsonValue =
    val base = Vector("id" -> JsonValue.Str(rule.id))
    rule.description match
      case "" => JsonValue.Obj(base)
      case description =>
        JsonValue.Obj(base :+ ("shortDescription" -> JsonValue.Obj(Vector("text" -> JsonValue.Str(description)))))

  private def resultJson(
    finding: Finding,
    ruleIndex: Int,
    database: String,
    source: Option[SarifSource]
  ): JsonValue =
    JsonValue.Obj(
      Vector(
        "ruleId" -> JsonValue.Str(finding.rule),
        "ruleIndex" -> JsonValue.LongNum(ruleIndex.toLong),
        "level" -> JsonValue.Str(level(finding.severity)),
        "message" -> JsonValue.Obj(
          Vector(
            "text" -> JsonValue.Str(messageText(finding)),
            "markdown" -> JsonValue.Str(messageMarkdown(finding))
          )
        ),
        "locations" -> JsonValue.Arr(Vector(locationJson(finding, database, source))),
        "partialFingerprints" -> JsonValue.Obj(
          Vector("pgtop/v1" -> JsonValue.Str(fingerprint(finding, database)))
        ),
        "properties" -> findingProperties(finding)
      )
    )

  private def locationJson(finding: Finding, database: String, source: Option[SarifSource]): JsonValue =
    val logical = "logicalLocations" -> JsonValue.Arr(
      Vector(
        JsonValue.Obj(
          Vector(
            "name" -> JsonValue.Str(finding.subject),
            "fullyQualifiedName" -> JsonValue.Str(s"$database/${finding.subject}"),
            "kind" -> JsonValue.Str(logicalKind(finding.rule))
          )
        )
      )
    )
    val physical = source.toVector.map(mapping => "physicalLocation" -> physicalLocationJson(mapping))
    JsonValue.Obj(Vector(logical) ++ physical)

  private def physicalLocationJson(source: SarifSource): JsonValue =
    val artifact = "artifactLocation" -> JsonValue.Obj(Vector("uri" -> JsonValue.Str(source.uri)))
    val region = source.line.toVector.map(line =>
      "region" -> JsonValue.Obj(Vector("startLine" -> JsonValue.LongNum(line.toLong)))
    )
    JsonValue.Obj(Vector(artifact) ++ region)

  private def level(severity: Severity): String = severity match
    case Severity.Critical | Severity.High => "error"
    case Severity.Medium => "warning"
    case Severity.Low | Severity.Info => "note"

  /** Database-specific kinds; SARIF permits custom strings beyond its recommended vocabulary. */
  private def logicalKind(rule: String): String = rule match
    case "missing-index" | "vacuum-debt" => "table"
    case "unused-index" | "duplicate-index" => "index"
    case "expensive-statement" => "statement"
    case _ => "object"

  private def fingerprint(finding: Finding, database: String): String =
    val payload = s"${finding.rule}\u0000$database\u0000${finding.subject}"
    val digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8))
    HexFormat.of().formatHex(digest)

  private def findingProperties(finding: Finding): JsonValue =
    val base = Vector(
      "severity" -> JsonValue.Str(finding.severity.label),
      "weight" -> JsonValue.LongNum(finding.weight),
      "subject" -> JsonValue.Str(finding.subject),
      "evidence" -> JsonValue.Arr(
        finding.evidence.map(item =>
          JsonValue.Obj(Vector("label" -> JsonValue.Str(item.label), "value" -> JsonValue.Str(item.value)))
        )
      ),
      "fix" -> JsonValue.Obj(
        Vector(
          "summary" -> JsonValue.Str(finding.fix.summary),
          "sql" -> JsonValue.Str(finding.fix.sql),
          "caveats" -> JsonValue.Arr(finding.fix.caveats.map(caveat => JsonValue.Str(caveat)))
        )
      )
    )
    val withPlan = finding.plan.map(plan => "plan" -> planJson(plan)).toVector
    JsonValue.Obj(base ++ withPlan)

  private def planJson(plan: PlanSummary): JsonValue =
    JsonValue.Obj(
      Vector(
        "source" -> JsonValue.Str(JsonReport.livePlanSource),
        "planningMs" -> JsonValue.DoubleNum(plan.planningMs),
        "executionMs" -> JsonValue.DoubleNum(plan.executionMs),
        "slowestNodeType" -> JsonValue.Str(plan.slowestNodeType),
        "slowestNodeRelation" -> plan.slowestNodeRelation.fold[JsonValue](JsonValue.Null)(name =>
          JsonValue.Str(name)
        ),
        "slowestNodeMs" -> JsonValue.DoubleNum(plan.slowestNodeMs)
      )
    )

  private def snapshotProperties(analysis: Analysis, options: RenderOptions): JsonValue =
    JsonValue.Obj(
      Vector(
        "mode" -> JsonValue.Str("snapshot"),
        "database" -> JsonValue.Str(analysis.cluster.database),
        "capturedAt" -> JsonValue.Str(Format.instant(analysis.capturedAt)),
        "minSeverity" -> JsonValue.Str(options.minSeverity.label),
        "limit" -> JsonValue.LongNum(options.limit.toLong),
        "warnings" -> strings(analysis.warnings)
      )
    )

  private def diffProperties(diff: SnapshotDiff, options: RenderOptions): JsonValue =
    JsonValue.Obj(
      Vector(
        "mode" -> JsonValue.Str("diff"),
        "from" -> JsonValue.Str(Format.instant(diff.before.capturedAt)),
        "to" -> JsonValue.Str(Format.instant(diff.after.capturedAt)),
        "window" -> JsonValue.Str(Format.window(diff.window)),
        "countersReset" -> JsonValue.Bool(diff.countersReset),
        "databasesDiffer" -> JsonValue.Bool(diff.databasesDiffer),
        "beforeDatabase" -> JsonValue.Str(diff.before.cluster.database),
        "afterDatabase" -> JsonValue.Str(diff.after.cluster.database),
        "limit" -> JsonValue.LongNum(options.limit.toLong),
        "warnings" -> strings((diff.before.warnings ++ diff.after.warnings).distinct)
      )
    )

  private def strings(values: Vector[String]): JsonValue =
    JsonValue.Arr(values.map(value => JsonValue.Str(value)))

  private def messageText(finding: Finding): String =
    val lines = Vector.newBuilder[String]
    lines += finding.title
    lines += ""
    lines += finding.explanation
    if finding.evidence.nonEmpty then
      lines += ""
      lines += "Evidence:"
      finding.evidence.foreach(item => lines += s"${item.label}: ${item.value}")
    finding.plan.foreach(plan => lines ++= plainPlan(plan))
    lines += ""
    lines += s"Fix: ${finding.fix.summary}"
    lines += finding.fix.sql
    finding.fix.caveats.foreach(caveat => lines += s"- $caveat")
    lines.result().mkString("\n")

  private def plainPlan(plan: PlanSummary): Vector[String] =
    val relation = plan.slowestNodeRelation.fold("")(name => s" on $name")
    Vector(
      "",
      "Plan:",
      JsonReport.livePlanSource,
      s"Execution: ${Format.milliseconds(plan.executionMs)}",
      s"Planning: ${Format.milliseconds(plan.planningMs)}",
      s"Slowest node: ${plan.slowestNodeType}$relation at ${Format.milliseconds(plan.slowestNodeMs)}"
    )

  private def messageMarkdown(finding: Finding): String =
    val lines = Vector.newBuilder[String]
    lines += s"### ${finding.title}"
    lines += ""
    lines += finding.explanation
    lines += ""
    lines += s"**Rule** `${finding.rule}` · **Subject** `${finding.subject}`"
    lines ++= markdownEvidence(finding.evidence)
    finding.plan.foreach(plan => lines ++= markdownPlan(plan))
    lines ++= markdownFix(finding.fix)
    lines.result().mkString("\n")

  private def markdownEvidence(evidence: Vector[Evidence]): Vector[String] =
    evidence match
      case items if items.isEmpty => Vector.empty
      case items =>
        Vector("", "| Metric | Value |", "|---|---|") ++
          items.map(item => s"| ${Text.escapeCell(item.label)} | ${Text.escapeCell(item.value)} |")

  private def markdownPlan(plan: PlanSummary): Vector[String] =
    val node = plan.slowestNodeRelation.fold(plan.slowestNodeType)(name => s"${plan.slowestNodeType} on $name")
    Vector(
      "",
      s"**Plan** — ${JsonReport.livePlanSource}.",
      "",
      s"- Execution: ${Format.milliseconds(plan.executionMs)}",
      s"- Planning: ${Format.milliseconds(plan.planningMs)}",
      s"- Slowest node: ${Text.escapeCell(node)} (${Format.milliseconds(plan.slowestNodeMs)})"
    )

  private def markdownFix(fix: SuggestedFix): Vector[String] =
    val caveats = fix.caveats match
      case items if items.isEmpty => Vector.empty
      case items => Vector("") ++ items.map(caveat => s"- $caveat")
    Vector("", s"**Fix** ${fix.summary}", "", "```sql") ++
      fix.sql.linesIterator.toVector ++
      Vector("```") ++ caveats
