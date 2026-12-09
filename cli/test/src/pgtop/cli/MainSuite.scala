package pgtop.cli

import java.io.{ByteArrayOutputStream, PrintStream}

import pgtop.domain.{Finding, Severity, SuggestedFix}

class MainSuite extends munit.FunSuite:

  private def finding(severity: Severity): Finding =
    Finding(
      rule = "test",
      severity = severity,
      title = "title",
      subject = "subject",
      explanation = "explanation",
      evidence = Vector.empty,
      fix = SuggestedFix("summary", "SELECT 1;", Vector.empty),
      weight = 1
    )

  test("gate exits 3 when a finding meets the threshold"):
    assertEquals(Main.gate(Vector(finding(Severity.High)), Some(Severity.High)), 3)
    assertEquals(Main.gate(Vector(finding(Severity.Medium)), Some(Severity.High)), 0)
    assertEquals(Main.gate(Vector.empty, Some(Severity.Info)), 0)

  test("a usage error exits 2"):
    val out = new ByteArrayOutputStream()
    val err = new ByteArrayOutputStream()

    val code = Main.run(Vector("--nope"), Map.empty, new PrintStream(out), new PrintStream(err))

    assertEquals(code, 2)
    assert(err.toString.contains("unknown option"), err.toString)

  test("help and version exit 0"):
    val out = new ByteArrayOutputStream()
    val err = new ByteArrayOutputStream()

    assertEquals(Main.run(Vector("--help"), Map.empty, new PrintStream(out), new PrintStream(err)), 0)
    assertEquals(Main.run(Vector("--version"), Map.empty, new PrintStream(out), new PrintStream(err)), 0)
