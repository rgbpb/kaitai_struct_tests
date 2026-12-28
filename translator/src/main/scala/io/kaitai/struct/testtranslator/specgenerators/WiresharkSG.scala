package io.kaitai.struct.testtranslator.specgenerators

import io.kaitai.struct.{ClassTypeProvider, RuntimeConfig}
import io.kaitai.struct.datatype.DataType.{
  ArrayType,
  BytesType,
  CalcFloatType,
  FloatMultiType,
  IntType,
  KaitaiStreamType,
  OwnedKaitaiStreamType,
  StrType,
  UserType
}
import io.kaitai.struct.exprlang.Ast
import io.kaitai.struct.languages.PythonCompiler
import io.kaitai.struct.testtranslator.{Main, TestEquals, TestException, TestSpec}
import io.kaitai.struct.translators.PythonTranslator

class WiresharkSG(spec: TestSpec, provider: ClassTypeProvider) extends SpecGenerator {
  private val supportedParseExceptions = Set(
    "EndOfStreamError",
    "ValidationNotEqualError",
    "ValidationLessThanError",
    "ValidationGreaterThanError",
    "ValidationNotAnyOfError",
    "ValidationNotInEnumError",
    "ValidationExprError"
  )

  importList.add("import unittest")
  importList.add(
    "from wireshark_test_helper import assert_path, assert_path_approx, assert_path_bytes_index, " +
      "assert_path_bytes_size, assert_path_count, assert_path_io_size, assert_path_string_length, run_tshark_tree"
  )
  importList.add("from wireshark_test_helper import assert_tshark_exception")

  private val translator = new PythonTranslator(provider, importList, RuntimeConfig())
  private val className = PythonCompiler.type2class(spec.id)

  override def fileName(name: String): String = s"test_$name.py"
  override def indentStr: String = "    "

  override def run(): Unit = {
    spec.exception.foreach { expected =>
      if (!supportedParseExceptions.contains(expected.exception.name))
        throw new UnsupportedOperationException(
          s"Wireshark KST tests do not support expected ${expected.exception.name} parse exceptions yet"
        )
    }

    out.puts
    out.puts(s"class Test$className(unittest.TestCase):")
    out.inc
    out.puts(s"def test_${spec.id}(self):")
    out.inc

    spec.exception match {
      case Some(expected) =>
        val message = expected.message.map(msg => translator.translate(Ast.expr.Str(msg))).getOrElse("None")
        out.puts(
          s"assert_tshark_exception(self, ${pythonString(spec.id)}, ${pythonString(spec.data)}, " +
            s"${pythonString(expected.exception.name)}, $message)"
        )
      case None =>
        out.puts(s"tree = run_tshark_tree(${pythonString(spec.id)}, ${pythonString(spec.data)})")

        spec.asserts.foreach {
          case check: TestEquals if isNullExpr(check.expected) =>
            // `null` is not a literal of the KS expression language: it parses as
            // a Name and must never reach detectType()/translate().
            // In a dissector "null" means "nothing was added to the tree".
            out.puts(s"assert_path_count(self, tree, ${path(check.actual)}, 0)")
          case check: TestEquals if bytesIndex(check.actual).isDefined =>
            val (value, index) = bytesIndex(check.actual).get
            out.puts(
              s"assert_path_bytes_index(self, tree, ${path(value)}, $index, ${expectedExpr(check.expected)})"
            )
          case check: TestEquals if bytesLength(check.actual).isDefined =>
            val value = bytesLength(check.actual).get
            out.puts(
              s"assert_path_bytes_size(self, tree, ${path(value)}, ${expectedExpr(check.expected)})"
            )
          case check: TestEquals if stringLength(check.actual).isDefined =>
            val value = stringLength(check.actual).get
            out.puts(
              s"assert_path_string_length(self, tree, ${path(value)}, ${expectedExpr(check.expected)})"
            )
          case check: TestEquals if ioSize(check.actual).isDefined =>
            val value = ioSize(check.actual).get
            out.puts(
              s"assert_path_io_size(self, tree, ${path(value)}, ${expectedExpr(check.expected)})"
            )
          case check: TestEquals if integerToString(check.actual).isDefined =>
            val value = integerToString(check.actual).get
            out.puts(s"assert_path(self, tree, ${path(value)}, ${expectedExpr(check.expected)})")
          case check: TestEquals =>
            val expected = expectedExpr(check.expected)
            check.actual match {
              case Ast.expr.Attribute(array, attr) if isSizeOfArray(check.actual) =>
                out.puts(s"assert_path_count(self, tree, ${path(array)}, $expected)")
              case _ =>
                // Floating-point values pass through TShark's decimal formatting
                // (e.g. f4 1.2345 is shown as 1.23450005), so exact equality is wrong.
                val assertFn = if (isFloatExpr(check.expected)) "assert_path_approx" else "assert_path"
                out.puts(s"$assertFn(self, tree, ${path(check.actual)}, $expected)")
            }
          case TestException(_, _) =>
            throw new UnsupportedOperationException("Wireshark KST tests do not support expected exceptions yet")
        }

        if (spec.asserts.isEmpty)
          out.puts("pass")
    }

    out.dec
    out.dec
  }

  private def isNullExpr(expr: Ast.expr): Boolean = expr match {
    case Ast.expr.Name(id) => id.name == "null"
    case _ => false
  }

  private def isSizeOfArray(expr: Ast.expr): Boolean = expr match {
    case Ast.expr.Attribute(v, attr) =>
      attr.name == "size" && translator.detectType(v).isInstanceOf[ArrayType]
    case _ => false
  }

  private def bytesLength(expr: Ast.expr): Option[Ast.expr] = expr match {
    case Ast.expr.Attribute(value, attr)
      if Set("size", "length").contains(attr.name) &&
        translator.detectType(value).isInstanceOf[BytesType] =>
      Some(value)
    case _ => None
  }

  private def bytesIndex(expr: Ast.expr): Option[(Ast.expr, Int)] = expr match {
    case Ast.expr.Subscript(value, idx) if translator.detectType(value).isInstanceOf[BytesType] =>
      Some((value, constantIndex(idx, expr)))
    case _ => None
  }

  private def stringLength(expr: Ast.expr): Option[Ast.expr] = expr match {
    case Ast.expr.Attribute(value, attr)
      if attr.name == "length" && translator.detectType(value).isInstanceOf[StrType] =>
      Some(value)
    case _ => None
  }

  private def ioSize(expr: Ast.expr): Option[Ast.expr] = expr match {
    case Ast.expr.Attribute(
          stream @ Ast.expr.Attribute(value, ioAttr),
          sizeAttr
        ) if ioAttr.name == "_io" && sizeAttr.name == "size" =>
      translator.detectType(stream) match {
        case KaitaiStreamType | OwnedKaitaiStreamType => Some(value)
        case _ => None
      }
    case _ => None
  }

  private def integerToString(expr: Ast.expr): Option[Ast.expr] = expr match {
    case Ast.expr.Attribute(value, attr)
      if attr.name == "to_s" && translator.detectType(value).isInstanceOf[IntType] =>
      Some(value)
    case _ => None
  }

  private def constantIndex(index: Ast.expr, wholeExpr: Ast.expr): Int =
    index.evaluateIntConst.filter(_.isValidInt).map(_.toInt).getOrElse {
      throw new IllegalArgumentException(s"Non-constant array index in KST assertion for ${spec.id}: $wholeExpr")
    }

  private def isFloatExpr(expr: Ast.expr): Boolean =
    translator.detectType(expr) match {
      case CalcFloatType | _: FloatMultiType => true
      case _ => false
    }

  private def expectedExpr(expr: Ast.expr): String = expr match {
    case Ast.expr.EnumByLabel(enumName, label, inType) =>
      val enumSpec = provider.resolveEnum(inType, enumName.name)
      val enumId = enumSpec.map.collectFirst {
        case (id, value) if value.name == label.name => id
      }.getOrElse {
        throw new IllegalArgumentException(s"Unknown enum label ${enumName.name}::${label.name} in ${spec.id}")
      }
      enumId.toString
    case _ =>
      translator.translate(expr)
  }

  /**
   * Python list describing where a KST access path is found in the packet tree:
   * `records1[0].value` -> `["records1", 0, "value"]`.
   */
  private def path(expr: Ast.expr): String = pathSteps(expr).mkString("[", ", ", "]")

  private def pathSteps(expr: Ast.expr): List[String] = expr match {
    // The translator's stand-in for the top-level object: it is the PDML
    // protocol element itself, not a step below it.
    case Ast.expr.Name(id) if id.name == Main.INIT_OBJ_NAME =>
      Nil

    case Ast.expr.Name(id) =>
      List(pythonString(id.name))

    case Ast.expr.Attribute(value, attr) =>
      translator.detectType(value) match {
        case _: UserType => pathSteps(value) :+ pythonString(attr.name)
        case other =>
          throw new IllegalArgumentException(s"Expected a structure in KST assertion for ${spec.id}, got $other")
      }

    // `.as<T>` only changes the static type, not where the item is in the tree.
    case Ast.expr.CastToType(value, _) =>
      pathSteps(value)

    case Ast.expr.Subscript(value, idx) =>
      val index = constantIndex(idx, expr)
      pathSteps(value) :+ index.toString

    case _ =>
      throw new IllegalArgumentException(s"Unsupported KST assertion expression for Wireshark in ${spec.id}: $expr")
  }

  private def pythonString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

  override def results: String =
    "# " + AUTOGEN_COMMENT + "\n\n" + super.results
}
