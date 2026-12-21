package pgtop.report

/** A small JSON tree with a deterministic pretty-printer. */
private[report] enum JsonValue:
  case Str(value: String)
  case LongNum(value: Long)
  case DoubleNum(value: Double)
  case Bool(value: Boolean)
  case Null
  case Arr(values: Vector[JsonValue])
  case Obj(fields: Vector[(String, JsonValue)])

private[report] object JsonValue:
  def render(value: JsonValue): String =
    val builder = new StringBuilder
    write(value, 0, builder)
    builder.append('\n')
    builder.toString

  def quote(value: String): String =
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

  private def write(value: JsonValue, depth: Int, builder: StringBuilder): Unit =
    value match
      case Str(text) => builder.append(quote(text))
      case LongNum(number) => builder.append(java.lang.Long.toString(number))
      case DoubleNum(number) if number.isFinite => builder.append(java.lang.Double.toString(number))
      case DoubleNum(_) => builder.append("null")
      case Bool(flag) => builder.append(flag.toString)
      case Null => builder.append("null")
      case Arr(values) if values.isEmpty => builder.append("[]")
      case Arr(values) =>
        builder.append("[\n")
        values.zipWithIndex.foreach { case (item, index) =>
          indent(builder, depth + 1)
          write(item, depth + 1, builder)
          if index < values.length - 1 then builder.append(',')
          builder.append('\n')
        }
        indent(builder, depth)
        builder.append(']')
      case Obj(fields) if fields.isEmpty => builder.append("{}")
      case Obj(fields) =>
        builder.append("{\n")
        fields.zipWithIndex.foreach { case ((key, fieldValue), index) =>
          indent(builder, depth + 1)
          builder.append(quote(key)).append(": ")
          write(fieldValue, depth + 1, builder)
          if index < fields.length - 1 then builder.append(',')
          builder.append('\n')
        }
        indent(builder, depth)
        builder.append('}')

  private def indent(builder: StringBuilder, depth: Int): Unit =
    builder.append("  " * depth)
