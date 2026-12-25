# Wireshark Lua target: limitations and bug backlog

This note records KST cases tried while expanding the Wireshark test suite,
including items that have since been fixed and remaining open limitations.
It separates observed behavior from suspected causes so remaining items can be
investigated in focused bug-fix sessions.

## Test context

The observations below were verified with TShark 4.6.10, the generated
Wireshark Lua target, one Ethernet frame per fixture, EtherType `0x88B5`,
and `-T pdml` (the current KST test helper switched from `-T ek` to `-T pdml`
so nested paths and repeated structures are preserved). Candidate KST sources
remain in `tests/spec/ks`; unpromoted or failing candidates are not in the
100-test selected suite under `tests/spec/wireshark/`.

## Target/compiler issues

### WS-01: Repeated primitive fields were added as whole arrays (fixed)

**Candidates:** [`repeat_eos_u4.kst`](spec/ks/repeat_eos_u4.kst) and
[`repeat_n_strz.kst`](spec/ks/repeat_n_strz.kst).

**Observed:**

* `repeat_eos_u4` previously produced an empty protocol field map; the
  `numbers.size` and `numbers[index]` assertions could not find `numbers`.
* `repeat_n_strz` exposed `qty`, but not the repeated `lines` values.

The generated Lua used to pass the complete `self.numbers` or `self.lines`
table to `tree:add(...)` instead of adding each scalar/string occurrence.
This compiler bug has been fixed. Both `repeat_eos_u4` and `repeat_n_strz`
pass in the 100-test selected suite.

### WS-02: Switch-valued fields were not added to the protocol tree (fixed)

**Candidate:** [`switch_integers.kst`](spec/ks/switch_integers.kst).

**Original observation:** EK contained the repeated `opcode.code` values
`["1", "2", "4", "8"]`, but no `opcode.body` values, so the first `body`
assertion failed.

**Resolution and verification:** The compiler fix exposes the switch-valued
`body` fields, and `test_switch_integers` passes in the 100-test selected
suite.

### WS-03: Some decoded string fields were missing from EK output (fixed)

**Candidates:** [`term_strz.kst`](spec/ks/term_strz.kst) and
[`str_encodings.kst`](spec/ks/str_encodings.kst).

**Original observations:**

* `term_strz` produced an empty protocol field map, despite generated Lua
  registering and adding `s1`, `s2`, and `s3`.
* `str_encodings` exposed `str1` and `str2`, plus length fields through
  `len_of_3`; `str3`, `str4`, and `len_of_4` were absent.

**Resolution and verification:** The compiler emits string fields as
`ftypes.STRING`, correcting the Wireshark field type used for decoded strings.
`test_term_strz` and `test_str_encodings` both pass in the 100-test selected
suite, including the non-NUL terminators in `term_strz` and the ASCII, UTF-8,
Shift_JIS, and IBM437 fields in `str_encodings`.

### WS-04: Some instances were not traversed by TShark (fixed)

**Candidates:** [`fixed_struct.kst`](spec/ks/fixed_struct.kst),
[`position_abs.kst`](spec/ks/position_abs.kst),
[`instance_std.kst`](spec/ks/instance_std.kst), and
[`expr_io_ternary.kst`](spec/ks/expr_io_ternary.kst).

**Original observation:** Lazy instances (`hdr` in `fixed_struct`,
`index.entry` in `position_abs`, `header` in `instance_std`) were not
traversed when `_read()` had no direct reference to them, and
`expr_io_ternary` failed with `calling 'add' on bad self (string expected, got table)`.

**Resolution and verification:** The compiler now exposes instance fields in
the dissector tree and handles `expr_io_ternary`. All four tests
(`test_fixed_struct`, `test_position_abs`, `test_instance_std`, and
`test_expr_io_ternary`) are included in the 100-test selected suite and pass.

## Tree/path limitations

### WS-05: Cast-to-top instance path is absent from PDML (partially fixed)

**Candidates:** [`nested_types.kst`](spec/ks/nested_types.kst),
[`integers_min_max.kst`](spec/ks/integers_min_max.kst), and
[`cast_to_top.kst`](spec/ks/cast_to_top.kst).

**Resolution for `nested_types` and `integers_min_max`:** Switching the test
helper from `-T ek` to `-T pdml` preserves the packet tree hierarchy, so
identical nested class fields no longer collapse into a single flat key.
Generating and running `test_nested_types` and `test_integers_min_max` with
the PDML helper both pass (not yet added to `tests/spec/wireshark/`).

**Remaining failure (`cast_to_top`):** `test_cast_to_top` still fails with
`AssertionError: ['header_casted'] matches 0 items, expected one`. In
`cast_to_top`, `header_casted` is a cast/computed instance rather than a
separate subtree in PDML, so the PDML path lookup `["header_casted", "code"]`
does not find a `header_casted` node.

## Numeric edge cases

### WS-06: Signed 64-bit maximum was reported as the minimum (fixed)

**Candidate:** [`enum_long_range_s.kst`](spec/ks/enum_long_range_s.kst).

**Original observation:** `f7` (`long_max`, expected `9223372036854775807`)
was reported as `-9223372036854775808`.

**Resolution and verification:** Fixed in the compiler's `Int64`/`UInt64`
handling in `tree:add`. `test_enum_long_range_s` is included in the 100-test
selected suite and passes.

### WS-07: Unaligned 64-bit field lost integer precision (fixed)

**Candidates:** [`bits_unaligned_b64_be.kst`](spec/ks/bits_unaligned_b64_be.kst)
and [`type_int_unary_op.kst`](spec/ks/type_int_unary_op.kst).

**Original observation:** 64-bit values above `2^53` lost precision when
passing through Lua numbers before conversion to Wireshark's `UInt64`
(`15670070570729969769` became `15670070570729969664`;
`4706543082108963651` became `4706543082108963840`).

**Resolution and verification:** Fixed in the compiler's `Int64`/`UInt64`
handling. Both `test_bits_unaligned_b64_be` and `test_type_int_unary_op` pass
when generated and run against the current compiler and PDML helper (not yet
added to `tests/spec/wireshark/`).

## Module imports and computed fields

### WS-08: Imported dissectors fail during registration

**Candidates:** [`enum_import_seq.kst`](spec/ks/enum_import_seq.kst) and
[`enum_to_i_class_border_1.kst`](spec/ks/enum_to_i_class_border_1.kst).

**Observed:**

* `enum_import_seq` fails while loading the imported `enum_deep.lua`:
  `enum_deep.lua:100: expected an integer EtherType from 0x0600 to 0xFFFF`
  because `require("enum_deep")` passes the module name string as `...` rather
  than a numeric EtherType.
* `enum_to_i_class_border_1` fails while loading because `enum_to_i_class_border_1`
  requires `enum_to_i_class_border_2`, which requires `enum_to_i_class_border_1`
  again and triggers `Proto_new: there cannot be two protocols with the same description`.

Imported modules should guard top-level `Proto`/EtherType registration so they
can be loaded via `require()` without colliding or expecting a top-level
EtherType vararg.

### WS-09: Some computed enum instance fields fail at runtime

**Candidates:** [`enum_of_value_inst.kst`](spec/ks/enum_of_value_inst.kst),
[`combine_enum.kst`](spec/ks/combine_enum.kst), and
[`expr_array.kst`](spec/ks/expr_array.kst).

**Resolution for `expr_array`:** `test_expr_array` now passes when generated
and run against the current compiler and PDML helper (not yet added to
`tests/spec/wireshark/`).

**Remaining failures (`enum_of_value_inst` and `combine_enum`):** Both fail
at runtime in TShark with a Lua error during `_read()`:
`calling 'add' on bad self (number expected, got table)` (in
`enum_of_value_inst.lua:71` after adding `pet_1`, `pet_2`, and `pet_3`, and
in `combine_enum.lua:61` after adding `enum_u4` and `enum_u2`). Compare how
computed enum instances are passed to `tree:add` against working enum
expressions.

## Translator assertion and byte/repeat fixes

### WS-10: Floating-point assertions used exact equality (fixed)

**Candidate:** [`floating_points.kst`](spec/ks/floating_points.kst).

**Resolution and verification:** `WiresharkSG.scala` now emits
`assert_path_approx` (using `delta=1e-6` in `wireshark_test_helper.py`).
`test_floating_points` is included in the 100-test selected suite and passes.

### WS-11: Byte-valued fields normalization (fixed)

**Candidates:** [`bits_byte_aligned.kst`](spec/ks/bits_byte_aligned.kst),
[`default_endian_expr_is_be.kst`](spec/ks/default_endian_expr_is_be.kst),
[`default_endian_expr_is_le.kst`](spec/ks/default_endian_expr_is_le.kst),
[`default_endian_expr_inherited.kst`](spec/ks/default_endian_expr_inherited.kst),
and [`expr_if_int_ops.kst`](spec/ks/expr_if_int_ops.kst).

**Resolution and verification:** `wireshark_test_helper.py` normalizes
colon-separated hexadecimal byte text to `bytes`. All five candidates pass
when generated and run with the current compiler and PDML helper (not yet
added to `tests/spec/wireshark/`).

### WS-12: Expected null values generated invalid Python tests (fixed)

**Candidates:** [`if_struct.kst`](spec/ks/if_struct.kst),
[`if_values.kst`](spec/ks/if_values.kst), and
[`if_instances.kst`](spec/ks/if_instances.kst).

**Resolution and verification:** `WiresharkSG.scala` now translates KST
`null` expectations to `assert_path_count(self, tree, ..., 0)`. All three
tests (`test_if_struct`, `test_if_values`, and `test_if_instances`) are
included in the 100-test selected suite and pass.

### WS-13: Byte-string field value differed from the KST expectation (fixed)

**Candidate:** [`bytes_pad_term_empty.kst`](spec/ks/bytes_pad_term_empty.kst).

**Resolution and verification:** Fixed in the compiler's substream and byte
array length handling. `test_bytes_pad_term_empty` is included in the
100-test selected suite and passes.

### WS-14: Other repeat modes (fixed)

**Candidates:** [`repeat_until_complex.kst`](spec/ks/repeat_until_complex.kst),
[`repeat_n_term_struct.kst`](spec/ks/repeat_n_term_struct.kst),
[`repeat_until_term_struct.kst`](spec/ks/repeat_until_term_struct.kst),
[`repeat_n_term_bytes.kst`](spec/ks/repeat_n_term_bytes.kst),
[`repeat_until_term_bytes.kst`](spec/ks/repeat_until_term_bytes.kst),
[`repeat_n_bytes_pad_term.kst`](spec/ks/repeat_n_bytes_pad_term.kst), and
[`repeat_until_bytes_pad_term.kst`](spec/ks/repeat_until_bytes_pad_term.kst).

**Resolution and verification:** With the compiler's byte/substream fixes and
the switch to `-T pdml`, all seven candidates now pass:

* `repeat_n_term_bytes`, `repeat_until_term_bytes`, `repeat_n_bytes_pad_term`,
  and `repeat_until_bytes_pad_term` are included in the 100-test selected
  suite and pass.
* `repeat_until_complex`, `repeat_n_term_struct`, and
  `repeat_until_term_struct` pass when generated and run with the current
  compiler and PDML helper (not yet added to `tests/spec/wireshark/`).

## Summary of remaining gaps

The 100 passing tests in the selected suite and the regeneration workflow are
listed in [`wireshark-testing.md`](wireshark-testing.md). Remaining open
failures from this backlog are:

* **WS-05 (`cast_to_top`):** cast instance `header_casted` has no PDML node.
* **WS-08 (`enum_import_seq`, `enum_to_i_class_border_1`):** imported
  dissector `Proto`/EtherType registration conflicts.
* **WS-09 (`enum_of_value_inst`, `combine_enum`):** Lua `calling 'add' on bad self (number expected, got table)` runtime error on computed enum fields.

In addition, several newly passing candidates verified above (`nested_types`,
`integers_min_max`, `bits_unaligned_b64_be`, `type_int_unary_op`,
`expr_array`, `bits_byte_aligned`, `default_endian_expr_is_be`,
`default_endian_expr_is_le`, `default_endian_expr_inherited`, `expr_if_int_ops`,
`repeat_until_complex`, `repeat_n_term_struct`, and `repeat_until_term_struct`)
can be promoted into `tests/spec/wireshark/` when ready.
