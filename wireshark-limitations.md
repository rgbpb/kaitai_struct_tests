# Wireshark Lua target: limitations and bug backlog

This note records KST cases tried while expanding the Wireshark test suite
that are not included because the generated dissector, TShark EK output, or
translator could not validate them. It separates observed behavior from
suspected causes so these items can be investigated in focused bug-fix
sessions.

## Test context

The observations below were made with TShark 4.6.10, the generated
Wireshark Lua target, one Ethernet frame per fixture, EtherType `0x88B5`,
and `-T ek`. Candidate KST sources remain in `tests/spec/ks`; generated
Python tests for failed candidates are not in the selected suite.

## Target/compiler issues

### WS-01: Repeated primitive fields are added as whole arrays

**Candidates:** [`repeat_eos_u4.kst`](spec/ks/repeat_eos_u4.kst) and
[`repeat_n_strz.kst`](spec/ks/repeat_n_strz.kst).

**Observed:**

* `repeat_eos_u4` produced an empty protocol field map; the `numbers.size` and
  `numbers[index]` assertions could not find `numbers`.
* `repeat_n_strz` exposed `qty`, but not the repeated `lines` values.

The generated Lua registers the repeated field, but passes the complete
`self.numbers` or `self.lines` table to `tree:add(...)`, including from inside
the repetition loop. Wireshark needs the current scalar/string element at each
occurrence. This is a likely target compiler bug in repeated-field emission.
Inspect [`WiresharkLuaCompiler.scala`](../compiler/shared/src/main/scala/io/kaitai/struct/languages/WiresharkLuaCompiler.scala)
and the repeat assignment/debug hooks when fixing it.

### WS-02: Switch-valued fields are not added to the protocol tree

**Candidate:** [`switch_integers.kst`](spec/ks/switch_integers.kst).

**Observed:** EK contained the repeated `opcode.code` values
`["1", "2", "4", "8"]`, but no `opcode.body` values. The generated Lua reads
`body` for each switch case but does not register or add a corresponding
ProtoField. `attrDebugEnd` currently skips `SwitchType`, which appears to be
the direct cause. This prevents KST assertions on switch values from being
checked.

### WS-03: Some decoded string fields are missing from EK output

**Candidates:** [`term_strz.kst`](spec/ks/term_strz.kst) and
[`str_encodings.kst`](spec/ks/str_encodings.kst).

**Observed:**

* `term_strz` produced an empty protocol field map, despite generated Lua
  registering and adding `s1`, `s2`, and `s3`.
* `str_encodings` exposed `str1` and `str2`, plus length fields through
  `len_of_3`; `str3`, `str4`, and `len_of_4` were absent.

The generated target currently maps `StrType` to `STRINGZ`. The `term_strz`
fixture uses `|` and `@` terminators rather than NUL, while `str_encodings`
uses ASCII, UTF-8, Shift_JIS, and IBM437. A mismatch between Wireshark field
types, encoded TVB bytes, and decoded string values is a plausible cause, but
the exact point of failure has not been isolated. Check both TShark diagnostics
and PDML output before changing the mapping.

### WS-04: Some instances are not traversed by TShark

**Candidates:** [`fixed_struct.kst`](spec/ks/fixed_struct.kst),
[`position_abs.kst`](spec/ks/position_abs.kst),
[`instance_std.kst`](spec/ks/instance_std.kst), and
[`expr_io_ternary.kst`](spec/ks/expr_io_ternary.kst).

**Observed:** The KST assertions access scalar fields through `hdr`, but
TShark's EK protocol field map was empty. In the KSY, `hdr` is a user-type
instance at position zero; there are no top-level `seq` fields. The generated
root `_read()` is empty, and the `hdr` getter parses the nested header lazily.
TShark only runs the generated parser; it does not evaluate KST assertion
paths, so the instance is never accessed and its fields are not added to the
tree. In `position_abs`, the nested instance field `index.entry` is likewise
absent from EK output. `instance_std.header` and the computed IO-size fields
in `expr_io_ternary` were also absent.

This is a target coverage/semantics question: decide whether the dissector
should eagerly expose such instances, and how to do so without changing
Kaitai's lazy-instance behavior unexpectedly.

## EK/KST path limitation

### WS-05: Identical nested class fields lose instance-path identity

**Candidates:** [`nested_types.kst`](spec/ks/nested_types.kst),
[`integers_min_max.kst`](spec/ks/integers_min_max.kst), and
[`cast_to_top.kst`](spec/ks/cast_to_top.kst).

**Observed:** The KST distinguishes `one.typed_at_root.value_b` from
`two.value_b`. EK exposes both under the same type-derived key,
`nested_types_NestedTypes_SubtypeB_value_b`, with values `["80", "67"]`.
The generated ProtoField abbreviation is based on class and member names,
not the path by which each instance was reached. The current KST translator
therefore cannot select the individual values for these two non-array paths.
`integers_min_max` returned both `unsigned_min.u1` and `unsigned_max.u1` under
one EK key as `["0", "255"]`; `cast_to_top` returned the nested
`header.code` value under the root `code` key. Both observations fit the same
field-key/path collision.

This may be addressed in the KST adapter by retaining more tree context or
mapping occurrence order, or in the target by making instance paths
distinguishable. Evaluate against PDML before choosing an approach; EK's
flattened keys may not carry enough information for every nested path.

## Numeric edge cases

### WS-06: Signed 64-bit maximum is reported as the minimum

**Candidate:** [`enum_long_range_s.kst`](spec/ks/enum_long_range_s.kst).

**Observed:** The KST expects `f7` (`long_max`) to equal
`9223372036854775807`; EK reports `-9223372036854775808`. Other assertions in
the candidate passed. This points to an overflow or signed conversion issue
at the `Int64` boundary. The exact conversion step (Kaitai runtime, generated
Lua, or Wireshark field handling) has not yet been isolated.

### WS-07: Unaligned 64-bit field loses integer precision

**Candidate:** [`bits_unaligned_b64_be.kst`](spec/ks/bits_unaligned_b64_be.kst).

**Observed:** The KST expects field `b` to equal
`15670070570729969769`; EK reports `15670070570729969664`. This is consistent
with precision loss while a 64-bit bit value passes through a Lua number
before conversion to Wireshark's `UInt64`. Trace the bit-reading and
`UInt64` conversion path and confirm whether the runtime can preserve this
value without using an imprecise Lua number.

The same precision loss was observed in
[`type_int_unary_op.kst`](spec/ks/type_int_unary_op.kst): expected
`4706543082108963651`, reported `4706543082108963840`.

### WS-08: Imported dissectors fail during registration

**Candidates:** [`enum_import_seq.kst`](spec/ks/enum_import_seq.kst) and
[`enum_to_i_class_border_1.kst`](spec/ks/enum_to_i_class_border_1.kst).

**Observed:** `enum_import_seq` fails while loading the imported
`enum_deep.lua`, which expects the EtherType argument supplied only to the
top-level script. `enum_to_i_class_border_1` fails to load because imported
dissectors attempt to register duplicate `Proto` descriptions. This points to
the target's script-argument registration and module-import behavior needing
coordination; imported modules should not require top-level registration
arguments or register duplicate protocols.

### WS-09: Some computed instance fields are absent

**Candidates:** [`enum_of_value_inst.kst`](spec/ks/enum_of_value_inst.kst),
[`combine_enum.kst`](spec/ks/combine_enum.kst), and
[`expr_array.kst`](spec/ks/expr_array.kst).

**Observed:** Assertions for earlier fields pass, but the expected
`pet_4` field is absent from EK output. `combine_enum.enum_u4_u2` and the
computed aggregate fields in `expr_array` were also absent. The cause is not
yet isolated; compare instance evaluation and tree-addition behavior with
computed fields that are exposed successfully.

## Translator assertion limitations

### WS-10: Floating-point assertions use exact equality

**Candidate:** [`floating_points.kst`](spec/ks/floating_points.kst).

**Observed:** KST expects `1.2345`, while EK reports `1.23450005`; the
candidate fails because the generated Python assertion compares floats
exactly. This is a KST translator/helper limitation rather than evidence of
incorrect dissector decoding. Add a comparison tolerance consistent with the
other Kaitai KST translators before including this candidate.

### WS-11: Byte-valued fields are not normalized from EK text

**Candidates:** [`bits_byte_aligned.kst`](spec/ks/bits_byte_aligned.kst),
[`default_endian_expr_is_be.kst`](spec/ks/default_endian_expr_is_be.kst),
[`default_endian_expr_is_le.kst`](spec/ks/default_endian_expr_is_le.kst),
[`default_endian_expr_inherited.kst`](spec/ks/default_endian_expr_inherited.kst),
and [`expr_if_int_ops.kst`](spec/ks/expr_if_int_ops.kst).

**Observed:** EK represented byte values as hexadecimal text such as `"4b"`
or `"49:49"`, while generated Python tests compared them with `bytes`
objects. The fields were present, but the helper did not normalize this EK
representation to KST byte expectations. Fix normalization before treating
these cases as target decoding failures.

### WS-12: Expected null values generate invalid Python tests

**Candidates:** [`if_struct.kst`](spec/ks/if_struct.kst),
[`if_values.kst`](spec/ks/if_values.kst), and
[`if_instances.kst`](spec/ks/if_instances.kst).

**Observed:** Generated tests refer to `self.null`, which is not defined, and
raise `AttributeError` before comparing any field. The translator needs to
emit Python `None` (and the helper must define how an absent conditional field
is represented) for KST `null` expectations.

### WS-13: Byte-string field value differs from the KST expectation

**Candidate:** [`bytes_pad_term_empty.kst`](spec/ks/bytes_pad_term_empty.kst).

**Observed:** The KST expects an empty padded byte string, but EK returned a
colon-delimited sequence containing bytes from later input. Unlike WS-11,
this is not only a Python-vs-EK representation mismatch: the reported field
value itself does not match the expected empty value. Investigate the
generated field's range and the target's byte-field emission.

## Not included in the selected suite

These are known test gaps, not claims that the corresponding KSY features are
unsupported in every form. The 54 passing tests and regeneration workflow are
listed in [`wireshark-testing.md`](wireshark-testing.md). Prioritize the
confirmed target emission issues (WS-01 and WS-02), then investigate the
64-bit numeric errors (WS-06 and WS-07), imported-module registration (WS-08),
computed instances (WS-09), and translator/helper gaps (WS-11 and WS-12).
