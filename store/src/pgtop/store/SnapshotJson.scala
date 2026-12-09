package pgtop.store

import pgtop.domain.Snapshot

import io.circe.{Json, JsonObject, Printer, parser}
import io.circe.syntax.*

/** The on-disk snapshot format: one JSON document per point in time.
  *
  * The envelope names the format and its version, so a later pgtop can refuse a
  * file it cannot read honestly instead of misreading it. The body is the
  * snapshot exactly as the collector took it; nothing is summarised away.
  */
object SnapshotJson:
  val format: String = "pgtop-snapshot"
  val version: Int = 2

  private val printer = Printer.spaces2

  import SnapshotCodecs.given

  /** The file text: the envelope first, then the snapshot body. */
  def encode(snapshot: Snapshot): String =
    val body = snapshot.asJson.asObject.getOrElse(JsonObject.empty)
    val envelope = JsonObject("format" -> Json.fromString(format), "version" -> Json.fromInt(version))
    printer.print(Json.fromJsonObject(JsonObject.fromIterable(envelope.toVector ++ body.toVector)))

  def decode(raw: String): Either[String, Snapshot] =
    parser.parse(raw) match
      case Left(error) => Left(s"not valid JSON: ${error.message}")
      case Right(document) =>
        for
          _ <- checkFormat(document)
          _ <- checkVersion(document)
          snapshot <- document.as[Snapshot].left.map(failure => s"not a pgtop snapshot: ${failure.message}")
        yield snapshot

  private def checkFormat(document: Json): Either[String, Unit] =
    document.hcursor.get[String]("format") match
      case Right(value) if value == format => Right(())
      case Right(value) => Left(s"unknown snapshot format: $value")
      case Left(_) => Left("""not a pgtop snapshot file: no "format" field""")

  private def checkVersion(document: Json): Either[String, Unit] =
    document.hcursor.get[Int]("version") match
      case Right(value) if value == version => Right(())
      case Right(value) => Left(s"unsupported snapshot version: $value (this build reads version $version)")
      case Left(_) => Left("""not a pgtop snapshot file: no "version" field""")
