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

    val emittedAbsent = scala.collection.mutable.Set[String]()

    spec.asserts.foreach {
      case check: TestEquals if isNullExpr(check.expected) =>
        // `null` is not a literal of the KS expression language: it parses as
        // a Name and must never reach detectType()/translate().
        val (key, expectedCount) = absentFieldKey(check.actual)
        if (emittedAbsent.add(key)) {
          out.puts(s"# KST expects ${exprPath(check.actual)} (and other absent occurrences) to be null")
          out.puts(s"assert_field_count(self, fields, ${pythonString(key)}, $expectedCount)")
        }
      case check: TestEquals =>
        val ref = fieldRef(check.actual)
        val expected = expectedExpr(check.expected)
        if (ref.count) {
          out.puts(s"assert_field_count(self, fields, ${pythonString(ref.key)}, $expected)")
        } else {
          val idx = ref.index.orElse(ordinalIndex(check.actual, ref.key))
          val index = idx.map(i => s", index = $i").getOrElse("")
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

  private def isNullExpr(expr: Ast.expr): Boolean = expr match {
    case Ast.expr.Name(id) => id.name == "null"
    case _ => false
  }

  /** Non-null equality assertions: they identify the occurrences that exist. */
  private lazy val presentChecks: List[TestEquals] =
    spec.asserts.collect { case c: TestEquals if !isNullExpr(c.expected) => c }

  /** Human-readable form of an access path, for comments in generated tests. */
  private def exprPath(expr: Ast.expr): String = expr match {
    case Ast.expr.Name(id) => id.name
    case Ast.expr.Attribute(v, a) => s"${exprPath(v)}.${a.name}"
    case Ast.expr.Subscript(v, i) => s"${exprPath(v)}[${i.evaluateIntConst.getOrElse("?")}]"
    case other => other.toString
  }

  /** All object expressions an access path goes through (`a.b.c` -> `a.b`, `a`). */
  private def prefixes(expr: Ast.expr): List[Ast.expr] = expr match {
    case Ast.expr.Attribute(v, _) => v :: prefixes(v)
    case Ast.expr.Subscript(v, _) => prefixes(v)
    case _ => Nil
  }

  /** Stand-in for "the top-level object" as the owner of a root-level member. */
  private val rootInstance: Ast.expr = Ast.expr.Name(Ast.identifier("_root"))

  private def isSizeOfArray(expr: Ast.expr): Boolean = expr match {
    case Ast.expr.Attribute(v, attr) =>
      attr.name == "size" && translator.detectType(v).isInstanceOf[ArrayType]
    case _ => false
  }

  /**
   * Scalar field referenced by a plain `obj.member` assertion: its EK key and
   * the expression of the owning object instance.
   */
  private def scalarTarget(actual: Ast.expr): Option[(String, Ast.expr)] = actual match {
    case Ast.expr.Name(id) =>
      Some((fieldKey(provider.topClass, id.name), rootInstance))
    case Ast.expr.Attribute(value, attr) if !isSizeOfArray(actual) =>
      translator.detectType(value) match {
        case _: UserType => Some((fieldKey(userTypeOf(value), attr.name), value))
        case _ => None
      }
    case _ => None
  }

  /**
   * EK flattens the tree, so a field reached through several instances of the
   * same type (`op1.opcode`, `op2.opcode`, ...) shows up as one list. When no
   * explicit subscript selects the occurrence, pick it by the rank of this
   * instance among the distinct instances asserted for the same field. This
   * assumes assertions are listed in stream order and that every occurrence
   * is asserted (true for the standard KST files).
   */
  private def ordinalIndex(actual: Ast.expr, key: String): Option[Int] =
    scalarTarget(actual).flatMap { case (_, instance) =>
      val instances = presentChecks
        .filter(c => occurrenceIndex(c.actual).isEmpty)
        .flatMap(c => scalarTarget(c.actual))
        .collect { case (k, inst) if k == key => inst }
        .distinct
      if (instances.size > 1) Some(instances.indexOf(instance)) else None
    }

  /** First always-present scalar member: proves an instance of `childSpec` exists. */
  private def scalarWitness(childSpec: ClassSpec): String = {
    val typeName = childSpec.name.mkString("::")
    val member = childSpec.seq.find { candidate =>
      candidate.cond.ifExpr.isEmpty &&
        candidate.cond.repeat == io.kaitai.struct.format.NoRepeat &&
        !candidate.dataType.isInstanceOf[ArrayType] &&
        !candidate.dataType.isInstanceOf[UserType]
    }.getOrElse {
      throw new IllegalArgumentException(
        s"Cannot find an unconditional scalar field to detect absence of $typeName in ${spec.id}"
      )
    }
    fieldKey(childSpec, LuaCompiler.idToStr(member.id))
  }

  /**
   * In a dissector "null" means "nothing was added to the tree". A member
   * that is a structure has no ProtoField of its own, so absence is observed
   * through one of its scalar fields. Since EK cannot say which instance a
   * value belongs to, the check is on the total occurrence count: it must
   * equal the number of distinct instances the KST asserts as non-null.
   *
   * Returns the EK key to count and the expected number of occurrences.
   */
  private def absentFieldKey(actual: Ast.expr): (String, Int) = {
    val (ownerSpec, memberName) = actual match {
      case Ast.expr.Attribute(value, attr) if !isSizeOfArray(actual) => (userTypeOf(value), attr.name)
      case Ast.expr.Name(id) => (provider.topClass, id.name)
      case _ =>
        throw new IllegalArgumentException(s"Unsupported null assertion expression in ${spec.id}: $actual")
    }
    translator.detectType(actual) match {
      case userType: UserType =>
        val childSpec = userType.classSpec.getOrElse {
          throw new IllegalArgumentException(s"Missing class definition for null assertion in ${spec.id}: $actual")
        }
        val instances = presentChecks
          .flatMap(c => prefixes(c.actual))
          .filter { p =>
            translator.detectType(p) match {
              case ut: UserType => ut.classSpec.exists(_.name == childSpec.name)
              case _ => false
            }
          }
          .distinct
        (scalarWitness(childSpec), instances.size)
      case _: ArrayType =>
        throw new IllegalArgumentException(s"Unsupported null assertion on an array in ${spec.id}: $actual")
      case _ =>
        val key = fieldKey(ownerSpec, memberName)
        val instances = presentChecks
          .flatMap(c => scalarTarget(c.actual))
          .collect { case (k, inst) if k == key => inst }
          .distinct
        (key, instances.size)
    }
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
    case Ast.expr.Name(id) =>
      FieldRef(fieldKey(provider.topClass, id.name))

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
        scalarWitness(childSpec)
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
