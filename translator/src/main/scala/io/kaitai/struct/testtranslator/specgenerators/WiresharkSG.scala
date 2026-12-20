package io.kaitai.struct.testtranslator.specgenerators

import io.kaitai.struct.{ClassTypeProvider, RuntimeConfig}
import io.kaitai.struct.datatype.DataType.{ArrayType, CalcFloatType, FloatMultiType, UserType}
import io.kaitai.struct.exprlang.Ast
import io.kaitai.struct.format.ClassSpec
import io.kaitai.struct.languages.{LuaCompiler, PythonCompiler}
import io.kaitai.struct.testtranslator.{TestEquals, TestException, TestSpec}
import io.kaitai.struct.translators.PythonTranslator

class WiresharkSG(spec: TestSpec, provider: ClassTypeProvider) extends SpecGenerator {
  importList.add("import unittest")
  importList.add("from wireshark_test_helper import assert_field, assert_field_approx, assert_field_count, run_tshark")

  private val translator = new PythonTranslator(provider, importList, RuntimeConfig())
  private val className = PythonCompiler.type2class(spec.id)

  private case class FieldRef(
    key: String,
    index: Option[Int] = None,
    count: Boolean = false
  )

  override def fileName(name: String): String = s"test_$name.py"
  override def indentStr: String = "    "

  override def run(): Unit = {
    if (spec.exception.isDefined)
      throw new UnsupportedOperationException("Wireshark KST tests do not support expected parse exceptions yet")

    out.puts
    out.puts(s"class Test$className(unittest.TestCase):")
    out.inc
    out.puts(s"def test_${spec.id}(self):")
    out.inc
    out.puts(s"fields = run_tshark(${pythonString(spec.id)}, ${pythonString(spec.data)})")

    spec.asserts.foreach {
      case check: TestEquals =>
        val ref = fieldRef(check.actual)
        val expected = expectedExpr(check.expected)
        if (ref.count) {
          out.puts(s"assert_field_count(self, fields, ${pythonString(ref.key)}, $expected)")
        } else {
          val index = ref.index.map(i => s", index = $i").getOrElse("")
          // Floating-point values pass through TShark's decimal formatting
          // (e.g. f4 1.2345 is shown as 1.23450005), so exact equality is wrong.
          val assertFn = if (isFloatExpr(check.expected)) "assert_field_approx" else "assert_field"
          out.puts(s"$assertFn(self, fields, ${pythonString(ref.key)}, $expected$index)")
        }
      case TestException(_, _) =>
        throw new UnsupportedOperationException("Wireshark KST tests do not support expected exceptions yet")
    }

    if (spec.asserts.isEmpty)
      out.puts("pass")

    out.dec
    out.dec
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

  private def fieldRef(expr: Ast.expr): FieldRef = expr match {
    case Ast.expr.Attribute(value, attr) =>
      (attr.name, translator.detectType(value)) match {
        case ("size", arrayType: ArrayType) =>
          FieldRef(arraySizeFieldKey(value, arrayType), count = true)
        case _ =>
          val owner = userTypeOf(value)
          FieldRef(fieldKey(owner, attr.name), occurrenceIndex(value))
      }

    case Ast.expr.Subscript(value, idx) =>
      val index = idx.evaluateIntConst.filter(_.isValidInt).map(_.toInt).getOrElse {
        throw new IllegalArgumentException(s"Non-constant array index in KST assertion for ${spec.id}: $expr")
      }
      fieldRef(value) match {
        case FieldRef(key, None, false) =>
          FieldRef(key, Some(index))
        case FieldRef(key, Some(existing), false) =>
          throw new IllegalArgumentException(
            s"Multiple repeated array indexes in KST assertion for ${spec.id}: $existing, $index"
          )
        case _ =>
          throw new IllegalArgumentException(s"Unsupported indexed KST assertion in ${spec.id}: $expr")
      }

    case _ =>
      throw new IllegalArgumentException(s"Unsupported KST assertion expression for Wireshark in ${spec.id}: $expr")
  }

  private def arraySizeFieldKey(arrayExpr: Ast.expr, arrayType: ArrayType): String =
    arrayType.elType match {
      case userType: UserType =>
        val childSpec = userType.classSpec.getOrElse {
          throw new IllegalArgumentException(s"Missing child class for array size assertion in ${spec.id}")
        }
        val member = childSpec.seq.find { candidate =>
          candidate.cond.ifExpr.isEmpty &&
            candidate.cond.repeat == io.kaitai.struct.format.NoRepeat &&
            !candidate.dataType.isInstanceOf[ArrayType] &&
            !candidate.dataType.isInstanceOf[UserType]
        }.getOrElse {
          throw new IllegalArgumentException(s"Cannot find a scalar field to count array elements in ${spec.id}")
        }
        fieldKey(childSpec, LuaCompiler.idToStr(member.id))
      case _ =>
        fieldRef(arrayExpr).key
    }

  private def userTypeOf(expr: Ast.expr): ClassSpec =
    translator.detectType(expr) match {
      case userType: UserType =>
        userType.classSpec.getOrElse {
          throw new IllegalArgumentException(s"Missing class definition for KST assertion in ${spec.id}: $expr")
        }
      case other =>
        throw new IllegalArgumentException(s"Expected a structure in KST assertion for ${spec.id}, got $other")
    }

  private def fieldKey(owner: ClassSpec, memberName: String): String = {
    val classPath = owner.name.map(LuaCompiler.type2class).mkString("_")
    s"${spec.id}_${classPath}_${memberName}"
  }

  private def occurrenceIndex(expr: Ast.expr): Option[Int] = expr match {
    case Ast.expr.Subscript(_, idx) =>
      Some(idx.evaluateIntConst.filter(_.isValidInt).map(_.toInt).getOrElse {
        throw new IllegalArgumentException(s"Non-constant array index in KST assertion for ${spec.id}: $expr")
      })
    case Ast.expr.Attribute(value, _) =>
      occurrenceIndex(value)
    case _ =>
      None
  }

  private def pythonString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

  override def results: String =
    "# " + AUTOGEN_COMMENT + "\n\n" + super.results
}
