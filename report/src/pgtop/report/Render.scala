package pgtop.report

import pgtop.domain.{Analysis, Finding, Severity, SnapshotDiff}

/** Output formats the CLI can ask for. */
enum Format:
  case Terminal, Markdown, Json, Sarif

object Format:
  def parse(raw: String): Option[Format] = raw.trim.toLowerCase match
    case "terminal" | "text" | "tty" => Some(Format.Terminal)
    case "markdown" | "md" => Some(Format.Markdown)
    case "json" => Some(Format.Json)
    case "sarif" => Some(Format.Sarif)
    case _ => None

/** Stable rule metadata supplied by the caller without coupling the renderers to heuristics. */
final case class RuleDescriptor(id: String, description: String)

/** Opt-in source mapping for SARIF physical locations; [uri] is repo-relative and [line] is 1-based. */
final case class SarifSource(uri: String, line: Option[Int] = None)

/** Everything the renderers need. Rendering depends on nothing else. */
final case class ReportInput(
  analysis: Analysis,
  toolVersion: String,
  rules: Vector[RuleDescriptor] = Vector.empty
)

/** The diff view: two snapshots already paired, plus the window findings worth printing. */
final case class DiffInput(
  diff: SnapshotDiff,
  toolVersion: String,
  findings: Vector[Finding] = Vector.empty,
  rules: Vector[RuleDescriptor] = Vector.empty
)

final case class RenderOptions(
  minSeverity: Severity = Severity.Info,
  limit: Int = 25,
  color: Boolean = true,
  width: Int = 100,
  sarifSource: Option[SarifSource] = None
)

object Report:
  def render(input: ReportInput, format: Format, options: RenderOptions): String =
    format match
      case Format.Terminal => TerminalReport.render(input, options)
      case Format.Markdown => MarkdownReport.render(input, options)
      case Format.Json => JsonReport.render(input, options)
      case Format.Sarif => SarifReport.render(input, options)

  /** The diff view over two saved snapshots. */
  def renderDiff(input: DiffInput, format: Format, options: RenderOptions): String =
    format match
      case Format.Terminal => DiffReport.terminal(input, options)
      case Format.Markdown => DiffReport.markdown(input, options)
      case Format.Json => JsonReport.renderDiff(input, options)
      case Format.Sarif => SarifReport.renderDiff(input, options)
