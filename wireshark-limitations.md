# Wireshark Lua target: limitations and bug backlog

This page tracks unresolved Wireshark target and test-generator issues. The
runtime observations were collected with TShark 4.6.10, PDML output, and one
Ethernet frame per fixture using EtherType `0x88B5`. The broad failure groups
below come from an earlier full KST sweep; they are observations to verify
when investigating a specific case, not a claim that every case was retested
after later changes.

## WS-08: Cyclic imports register a duplicate protocol

**Candidate:** [`enum_to_i_class_border_1.kst`](spec/ks/enum_to_i_class_border_1.kst).

**Observed:** `enum_to_i_class_border_1` imports
`enum_to_i_class_border_2`, which imports `enum_to_i_class_border_1` again.
Loading the second module attempts to create a `Proto` with the same
description and TShark reports:

```text
Proto_new: there cannot be two protocols with the same description
```

Imported modules need to be loadable through `require()` without performing
top-level protocol registration. Keep registration associated with the
top-level dissector instead of running it for every imported module.

## KST test-generation gaps

* `default_endian_expr_exception` expects `UndecidedEndiannessError`, which
  the Wireshark test generator does not currently handle.
* `expr_to_i_trailing` uses expected test exceptions (`ConversionError`);
  generation of KST `TestException` assertions is unsupported.
* `params_pass_bool` asserts constructor parameters directly. Parameters are
  not represented in the PDML tree, so the current tree-based helper cannot
  verify those assertions.

## `ks-debug` prevents EOF-error tests from parsing

The following cases set `ks-debug: true` and fail to report the expected
end-of-stream error:

* `eof_exception_bits_be`
* `eof_exception_bits_be2`
* `eof_exception_bits_le`
* `eof_exception_bits_le2`

Debug mode disables automatic parsing, but the generated Wireshark
`proto.dissector` only constructs the top-level object and does not explicitly
call `_read()`. The dissector therefore adds an empty protocol subtree without
reading the fixture; the EOF condition is never reached. This is a
Wireshark-target code-generation limitation, not a permissive bit-reader EOF
check. If parsing were invoked, the first 7- or 8-bit field consumes one byte,
then the 17-bit read needs three bytes while only two remain.
`TVBStream:read` returns the available bytes, and the shared runtime's
[`_read_bytes_not_aligned`](../runtime/lua/kaitaistruct.lua) raises when fewer
bytes are returned than requested.

The corresponding schemas are
[`eof_exception_bits_be.ksy`](formats/eof_exception_bits_be.ksy),
[`eof_exception_bits_be2.ksy`](formats/eof_exception_bits_be2.ksy),
[`eof_exception_bits_le.ksy`](formats/eof_exception_bits_le.ksy), and
[`eof_exception_bits_le2.ksy`](formats/eof_exception_bits_le2.ksy).

## Other observed assertion failures

These failures were reported by the earlier full sweep:

* **Expected fields or subtrees are absent (17):** `debug_0`,
  `debug_array_user`, `debug_array_user_current_excluded`,
  `debug_array_user_eof_exception`, `debug_enum_name`, `debug_switch_user`,
  `enum_import_literals`, `expr_io_eof_bits`, `instance_io_user`,
  `nested_type_param`, `params_pass_array_int`, `params_pass_array_str`,
  `params_pass_array_struct`, `params_pass_array_usertype`,
  `params_pass_struct`, `switch_manual_int_size`, and
  `switch_manual_int_size_eos`.
* **Padding or terminator byte differs from the KST expectation (4):**
  `bytes_pad_term_equal`, `str_eos_pad_term_equal`, `str_pad_term_equal`, and
  `struct_pad_term_equal` omit the expected final `.` byte or character.
* **Calculated or processed byte fields are empty (2):** `combine_bytes`
  (`bytes_calc`) and `process_coerce_bytes` (`records[0].buf`).
* **Switch-repeat value is absent (1):** `switch_repeat_expr_invalid` returns
  an empty second `body`.
* **String literal comparison differs (1):** `str_literals_latin1` reports
  `parsed_eq_literal` as false.
* **Unsigned 64-bit display is signed (1):** `yaml_ints` reports
  `18446744073709551615` as `-1`.

## Other observed TShark/runtime errors

These cases were reported by the earlier full sweep, excluding the WS-08
failure above:

* **Imported-type failures (3):** `imports_params_def_enum_imported` did not
  expose the expected `two.pet_1_param` field. `opaque_external_type` and
  `type_ternary_opaque` failed with a nil `_tree` while constructing
  `HelloWorld`.
* **UTF-16 decoding unsupported by the Lua runtime (6):**
  `str_encodings_utf16`, `str_pad_term_utf16`, and `term_strz_utf16_v1`
  through `term_strz_utf16_v4` reported that UTF-16BE/LE encodings are
  unsupported.
* **Custom process modules unavailable (4):** `process_custom`,
  `process_custom_no_args`, `process_repeat_usertype_dynarg_custom`, and
  `process_term_struct` require custom Lua modules not present in the test
  environment.
* **Other Lua runtime abort (1):** `process_coerce_switch` produced
  Wireshark's `exception stack mismatch` critical error while dissecting.

For test generation and execution instructions, see
[`wireshark-testing.md`](wireshark-testing.md).
