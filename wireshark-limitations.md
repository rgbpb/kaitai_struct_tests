# Wireshark Lua target: limitations and bug backlog

This page tracks unresolved Wireshark target and test-generator issues. The
runtime observations were collected with TShark 4.6.10, PDML output, and one
Ethernet frame per fixture using EtherType `0x88B5`. The broad failure groups
below come from an earlier full KST sweep; they are observations to verify
when investigating a specific case, not a claim that every case was retested
after later changes.

## KST test-generation gaps

* `default_endian_expr_exception` expects `UndecidedEndiannessError`, which
  the Wireshark test generator does not currently handle.
* `expr_to_i_trailing` uses expected test exceptions (`ConversionError`);
  generation of KST `TestException` assertions is unsupported.
* `params_pass_bool` asserts constructor parameters directly. Parameters are
  not represented in the PDML tree, so the current tree-based helper cannot
  verify those assertions.

## Other observed assertion failures

These failures were reported by the earlier full sweep:

* **Expected fields or subtrees are absent (1):** `instance_io_user`
  (`Entry.name` uses `io: _root.strings._io`, which is still `nil` when
  `entries` is parsed).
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

These cases were reported by the earlier full sweep:

* **UTF-16 decoding unsupported by the Lua runtime (6):**
  `str_encodings_utf16`, `str_pad_term_utf16`, and `term_strz_utf16_v1`
  through `term_strz_utf16_v4` reported that UTF-16BE/LE encodings are
  unsupported.
* **Custom process modules unavailable (4):** `process_custom`,
  `process_custom_no_args`, `process_repeat_usertype_dynarg_custom`, and
  `process_term_struct` require custom Lua modules not present in the test
  environment.

For test generation and execution instructions, see
[`wireshark-testing.md`](wireshark-testing.md).
