package pgtop.cli

import pgtop.collector.ConnectionConfig
import pgtop.domain.Severity
import pgtop.report.Format

/** When to emit ANSI colours. `Auto` means "only on a terminal, honouring NO_COLOR". */
enum ColorMode:
  case Auto, Always, Never

/** What the user asked for on the command line. */
final case class Args(
  connection: ConnectionConfig,
  format: Format = Format.Terminal,
  output: Option[String] = None,
  minSeverity: Severity = Severity.Info,
  limit: Int = 25,
  colorMode: ColorMode = ColorMode.Auto,
  explain: Boolean = false,
  explainLimit: Int = 3,
  failOn: Option[Severity] = None,
  configFile: Option[String] = None,
  thresholds: Map[String, String] = Map.empty,
  onlyRules: Set[String] = Set.empty,
  skipRules: Set[String] = Set.empty,
  schemas: Set[String] = Set.empty,
  excludeSchemas: Set[String] = Set.empty,
  tables: Set[String] = Set.empty,
  excludeTables: Set[String] = Set.empty,
  sarifSource: Option[String] = None,
  sarifLine: Option[Int] = None
)

/** The diff view needs no connection, only presentation and window filters. */
final case class DiffArgs(
  format: Format = Format.Terminal,
  output: Option[String] = None,
  limit: Int = 25,
  colorMode: ColorMode = ColorMode.Auto,
  failOn: Option[Severity] = None,
  onlyRules: Set[String] = Set.empty,
  skipRules: Set[String] = Set.empty,
  schemas: Set[String] = Set.empty,
  excludeSchemas: Set[String] = Set.empty,
  tables: Set[String] = Set.empty,
  excludeTables: Set[String] = Set.empty,
  sarifSource: Option[String] = None,
  sarifLine: Option[Int] = None
)

/** Parsing the command line, including the built-in help and version entries. */
enum Invocation:
  case Help
  case Version
  case Run(args: Args)
  case Save(args: Args, path: String)
  case Diff(before: String, after: String, args: DiffArgs)

object Args:
  val usage: String =
    """pgtop — PostgreSQL workload advisor
      |
      |Usage: pgtop [options]                   analyse a live database
      |       pgtop save PATH [connection]      capture a snapshot to a JSON file
      |       pgtop diff BEFORE AFTER [output]  compare two saved snapshots
      |
      |Commands:
      |  save PATH      collect now and write the snapshot as JSON; the file carries a
      |                 format and version envelope, ready for a later diff
      |  diff A B       pair two snapshot files by capture time and turn their counters
      |                 into deltas and per-hour rates over the window
      |
      |Connection (flags win over the environment; `save` takes these too):
      |  -u, --url URL          PostgreSQL URL, e.g. postgresql://user@host:5432/db
      |      --host HOST        database host (PGHOST)
      |      --port PORT        database port (PGPORT)
      |  -d, --dbname NAME      database name (PGDATABASE)
      |      --user USER        user name (PGUSER)
      |      --sslmode MODE     sslmode passed to the driver (PGSSLMODE)
      |
      |Output:
      |  -f, --format FORMAT    terminal (default), markdown, json or sarif
      |  -o, --output PATH      write the report to a file
      |  -n, --limit N          maximum number of findings or rows to print (default 25)
      |  -m, --min-severity S   critical, high, medium, low or info (default info)
      |      --sarif-source URI use this repo-relative path for SARIF physicalLocation
      |      --sarif-line N     1-based start line for --sarif-source (optional)
      |      --color            always emit ANSI colours
      |      --no-color         never emit ANSI colours (also honoured: NO_COLOR)
      |
      |Analysis:
      |      --explain          run EXPLAIN (ANALYZE) and attach plans to matching statement findings
      |      --explain-limit N  how many statements to explain (default 3)
      |      --config PATH      read threshold overrides from a properties file
      |      --threshold K=V    override a rule threshold (repeatable)
      |      --rule ID          run only this rule (repeatable)
      |      --skip-rule ID     skip this rule (repeatable)
      |      --schema NAME      analyse only this schema (repeatable)
      |      --exclude-schema N skip this schema (repeatable)
      |      --table NAME       analyse only this table (repeatable)
      |      --exclude-table N  skip this table (repeatable)
      |      --fail-on S        exit with status 3 when a finding at S or worse exists
      |
      |Other:
      |  -h, --help             show this help
      |  -V, --version          show the version
      |""".stripMargin

  def parse(argv: Vector[String], env: Map[String, String]): Either[String, Invocation] =
    argv match
      case "save" +: rest => parseSave(rest, env)
      case "diff" +: rest => parseDiff(rest)
      case _ => loop(argv.toList, Args(connection = ConnectionConfig.fromEnvironment(env.get)))

  /** `pgtop save PATH`: the path is the first token, the rest is connection flags. */
  private def parseSave(rest: Vector[String], env: Map[String, String]): Either[String, Invocation] =
    rest.headOption match
      case Some("-h" | "--help") => Right(Invocation.Help)
      case Some("-V" | "--version") => Right(Invocation.Version)
      case Some(path) if !path.startsWith("-") =>
        loop(rest.tail.toList, Args(connection = ConnectionConfig.fromEnvironment(env.get))).map {
          case Invocation.Run(args) => Invocation.Save(args, path)
          case other => other
        }
      case _ => Left("save needs a file path: pgtop save PATH [connection options]")

  /** `pgtop diff BEFORE AFTER`: two paths first, then presentation and window filters. */
  private def parseDiff(rest: Vector[String]): Either[String, Invocation] =
    rest.headOption match
      case Some("-h" | "--help") => Right(Invocation.Help)
      case Some("-V" | "--version") => Right(Invocation.Version)
      case _ =>
        rest match
          case before +: after +: flags =>
            diffFlags(flags.toList, DiffArgs()).map(Invocation.Diff(before, after, _))
          case _ => Left("diff needs two snapshot files: pgtop diff BEFORE AFTER [output options]")

  private def loop(remaining: List[String], args: Args): Either[String, Invocation] =
    remaining match
      case Nil =>
        validateSarifLine(args.sarifSource, args.sarifLine) match
          case Some(error) => Left(error)
          case None => Right(Invocation.Run(args))
      case ("-h" | "--help") :: _ => Right(Invocation.Help)
      case ("-V" | "--version") :: _ => Right(Invocation.Version)
      case "--color" :: rest => loop(rest, args.copy(colorMode = ColorMode.Always))
      case "--no-color" :: rest => loop(rest, args.copy(colorMode = ColorMode.Never))
      case "--explain" :: rest => loop(rest, args.copy(explain = true))
      case flag :: rest =>
        val (name, inlineValue) = splitFlag(flag)
        withValue(name, inlineValue, rest, knownValueOption) match
          case None => Left(s"unknown option: $flag")
          case Some(Left(error)) => Left(error)
          case Some(Right((value, tail))) => applyOption(name, value, tail, args)

  private def diffFlags(remaining: List[String], args: DiffArgs): Either[String, DiffArgs] =
    remaining match
      case Nil =>
        validateSarifLine(args.sarifSource, args.sarifLine) match
          case Some(error) => Left(error)
          case None => Right(args)
      case "--color" :: rest => diffFlags(rest, args.copy(colorMode = ColorMode.Always))
      case "--no-color" :: rest => diffFlags(rest, args.copy(colorMode = ColorMode.Never))
      case flag :: rest =>
        val (name, inlineValue) = splitFlag(flag)
        withValue(name, inlineValue, rest, knownDiffOption) match
          case None => Left(s"unknown option for diff: $flag")
          case Some(Left(error)) => Left(error)
          case Some(Right((value, tail))) => applyDiffOption(name, value, tail, args)

  private def splitFlag(flag: String): (String, Option[String]) =
    flag.indexOf('=') match
      case -1 => (flag, None)
      case at => (flag.take(at), Some(flag.drop(at + 1)))

  private val knownValueOption: Set[String] = Set(
    "-u",
    "--url",
    "--host",
    "--port",
    "-d",
    "--dbname",
    "--user",
    "--sslmode",
    "-f",
    "--format",
    "-o",
    "--output",
    "-n",
    "--limit",
    "-m",
    "--min-severity",
    "--explain-limit",
    "--fail-on",
    "--config",
    "--threshold",
    "--rule",
    "--skip-rule",
    "--schema",
    "--exclude-schema",
    "--table",
    "--exclude-table",
    "--sarif-source",
    "--sarif-line"
  )

  private val knownDiffOption: Set[String] = Set(
    "-f",
    "--format",
    "-o",
    "--output",
    "-n",
    "--limit",
    "--fail-on",
    "--rule",
    "--skip-rule",
    "--schema",
    "--exclude-schema",
    "--table",
    "--exclude-table",
    "--sarif-source",
    "--sarif-line"
  )

  private def withValue(
    name: String,
    inlineValue: Option[String],
    rest: List[String],
    known: Set[String]
  ): Option[Either[String, (String, List[String])]] =
    if !known.contains(name) then None
    else
      Some(
        (inlineValue, rest) match
          case (Some(value), tail) => Right((value, tail))
          case (None, value :: tail) => Right((value, tail))
          case (None, Nil) => Left(s"$name needs a value")
      )

  private def validateSarifSource(value: String): Either[String, String] =
    val segments = value.split("/", -1).toVector
    val invalid =
      value.isEmpty ||
        value.exists(_.isWhitespace) ||
        value.startsWith("/") ||
        value.contains("\\") ||
        value.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*") ||
        segments.exists(segment => segment.isEmpty || segment == "." || segment == "..")
    if invalid then Left(s"invalid --sarif-source: $value (expected a repo-relative URI path)")
    else Right(value)

  private def validateSarifLine(source: Option[String], line: Option[Int]): Option[String] =
    line match
      case Some(_) if source.isEmpty => Some("--sarif-line needs --sarif-source")
      case _ => None

  private def applyOption(
    name: String,
    value: String,
    rest: List[String],
    args: Args
  ): Either[String, Invocation] =
    val connection = args.connection
    name match
      case "-u" | "--url" => loop(rest, args.copy(connection = connection.copy(url = Some(value))))
      case "--host" => loop(rest, args.copy(connection = connection.copy(host = Some(value))))
      case "--port" =>
        value.toIntOption.filter(port => port > 0 && port < 65536) match
          case Some(port) => loop(rest, args.copy(connection = connection.copy(port = Some(port))))
          case None => Left(s"invalid port: $value")
      case "-d" | "--dbname" => loop(rest, args.copy(connection = connection.copy(database = Some(value))))
      case "--user" => loop(rest, args.copy(connection = connection.copy(user = Some(value))))
      case "--sslmode" => loop(rest, args.copy(connection = connection.copy(sslMode = Some(value))))
      case "-f" | "--format" =>
        Format.parse(value) match
          case Some(format) => loop(rest, args.copy(format = format))
          case None => Left(s"unknown format: $value (expected terminal, markdown, json or sarif)")
      case "-o" | "--output" => loop(rest, args.copy(output = Some(value)))
      case "-n" | "--limit" =>
        value.toIntOption.filter(_ >= 0) match
          case Some(limit) => loop(rest, args.copy(limit = limit))
          case None => Left(s"invalid limit: $value")
      case "-m" | "--min-severity" =>
        Severity.parse(value) match
          case Some(severity) => loop(rest, args.copy(minSeverity = severity))
          case None => Left(s"unknown severity: $value")
      case "--sarif-source" =>
        validateSarifSource(value) match
          case Left(error) => Left(error)
          case Right(uri) => loop(rest, args.copy(sarifSource = Some(uri)))
      case "--sarif-line" =>
        value.toIntOption.filter(_ > 0) match
          case Some(line) => loop(rest, args.copy(sarifLine = Some(line)))
          case None => Left(s"invalid sarif line: $value")
      case "--explain-limit" =>
        value.toIntOption.filter(_ >= 0) match
          case Some(limit) => loop(rest, args.copy(explainLimit = limit))
          case None => Left(s"invalid explain limit: $value")
      case "--fail-on" =>
        Severity.parse(value) match
          case Some(severity) => loop(rest, args.copy(failOn = Some(severity)))
          case None => Left(s"unknown severity: $value")
      case "--config" => loop(rest, args.copy(configFile = Some(value)))
      case "--threshold" =>
        value.split("=", 2).toList match
          case key :: threshold :: Nil if key.nonEmpty =>
            loop(rest, args.copy(thresholds = args.thresholds + (key -> threshold)))
          case _ => Left(s"--threshold needs key=value, got: $value")
      case "--rule" => loop(rest, args.copy(onlyRules = args.onlyRules + value))
      case "--skip-rule" => loop(rest, args.copy(skipRules = args.skipRules + value))
      case "--schema" => loop(rest, args.copy(schemas = args.schemas + value))
      case "--exclude-schema" => loop(rest, args.copy(excludeSchemas = args.excludeSchemas + value))
      case "--table" => loop(rest, args.copy(tables = args.tables + value))
      case "--exclude-table" => loop(rest, args.copy(excludeTables = args.excludeTables + value))
      case other => Left(s"unknown option: $other")

  private def applyDiffOption(
    name: String,
    value: String,
    rest: List[String],
    args: DiffArgs
  ): Either[String, DiffArgs] =
    name match
      case "-f" | "--format" =>
        Format.parse(value) match
          case Some(format) => diffFlags(rest, args.copy(format = format))
          case None => Left(s"unknown format: $value (expected terminal, markdown, json or sarif)")
      case "-o" | "--output" => diffFlags(rest, args.copy(output = Some(value)))
      case "-n" | "--limit" =>
        value.toIntOption.filter(_ >= 0) match
          case Some(limit) => diffFlags(rest, args.copy(limit = limit))
          case None => Left(s"invalid limit: $value")
      case "--fail-on" =>
        Severity.parse(value) match
          case Some(severity) => diffFlags(rest, args.copy(failOn = Some(severity)))
          case None => Left(s"unknown severity: $value")
      case "--sarif-source" =>
        validateSarifSource(value) match
          case Left(error) => Left(error)
          case Right(uri) => diffFlags(rest, args.copy(sarifSource = Some(uri)))
      case "--sarif-line" =>
        value.toIntOption.filter(_ > 0) match
          case Some(line) => diffFlags(rest, args.copy(sarifLine = Some(line)))
          case None => Left(s"invalid sarif line: $value")
      case "--rule" => diffFlags(rest, args.copy(onlyRules = args.onlyRules + value))
      case "--skip-rule" => diffFlags(rest, args.copy(skipRules = args.skipRules + value))
      case "--schema" => diffFlags(rest, args.copy(schemas = args.schemas + value))
      case "--exclude-schema" => diffFlags(rest, args.copy(excludeSchemas = args.excludeSchemas + value))
      case "--table" => diffFlags(rest, args.copy(tables = args.tables + value))
      case "--exclude-table" => diffFlags(rest, args.copy(excludeTables = args.excludeTables + value))
      case other => Left(s"unknown option for diff: $other")
