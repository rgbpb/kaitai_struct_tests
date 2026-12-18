# Testing the Wireshark Lua target

This note describes the working workflow for running generated Wireshark Lua
dissectors against Kaitai Struct fixtures, the selected KST translator, and the
TShark output format used for assertions.

## Manual workflow

Run these commands from the `tests` directory. The helper wraps the raw KST
fixture in one Ethernet II frame, and the compiler writes the generated
dissector to the current directory:

```sh
python3 spec/wireshark/gen_pcap_from_fixture.py \
  src/fixed_struct.bin fixed_struct.pcap
../compiler/jvm/target/universal/stage/bin/kaitai-struct-compiler \
  -t wireshark formats/bits_simple.ksy
LUA_PATH="$PWD/../runtime/lua/?.lua;;" tshark -r fixed_struct.pcap \
  -X lua_script:./bits_simple.lua -X lua_script1:0x88b5 -V
```

The same flow works for `bits_enum.ksy` by substituting its KSY and generated
Lua filenames. The `.kst` names `fixed_struct.bin` as the input fixture for
both formats.

`spec/wireshark/gen_pcap_from_fixture.py` takes the fixture and capture output
paths as arguments. It writes a classic pcap with Ethernet link type, the
fixed local experimental EtherType `0x88B5`, and the fixture bytes as the
Ethernet payload. The same value must be passed to the dissector with
TShark's `lua_script1` argument. Keep the fixture payload unchanged and
avoid padding it: a dissector that reads to end-of-stream could otherwise
see extra bytes.

The generated dissector requires the Kaitai Lua runtime, so `LUA_PATH` must
include `runtime/lua`. The target requires Lua 5.3 or newer; check TShark's
embedded Lua version with `tshark -v`. Standard Wireshark builds include a
sufficient Lua version starting with 4.3, but the actual build's Lua version
is authoritative.

The Wireshark compiler reads the first `-X lua_scriptN:` value as the
dissector's EtherType argument. If present, it overrides any static
`ethertype` registration in `meta: -x-wireshark:`; other explicit
registrations remain. Without an argument, static metadata is used as before.
TShark supplies the script argument as a top-level Lua chunk vararg.

Use `-V` for a human-readable smoke test. Do not rely on TShark's exit status
alone: Lua script load errors can be printed even when TShark exits
successfully.

## TShark output formats for KST assertions

The `bits_simple.kst` assertions check scalar values, a boolean and bit fields,
64-bit integers, and the computed instance `test_if_b1`. The selected KST suite
also checks enum values, nested fields, and repeated nested structures.

### `-T ek` - selected JSON-lines format

The Wireshark translator uses TShark's Elasticsearch bulk JSON format:

```sh
tshark -r fixed_struct.pcap \
  -X lua_script:./bits_simple.lua -X lua_script1:0x88b5 -T ek
```

`-T ek` emits a JSON index record followed by one JSON packet record per
frame. The packet record has a `layers` object. Generated fields are keyed
using the protocol id plus the Wireshark field abbreviation, with dots
flattened to underscores; for example,
`bits_simple_BitsSimple_byte_1`. Integer values are usually decimal strings,
booleans are JSON booleans, and repeated fields are JSON arrays.

* **Advantages:** standard JSON parsing; field names are protocol-qualified;
  repeated ProtoField occurrences are preserved in arrays; 64-bit values stay
  exact as strings.
* **Disadvantages:** JSON-lines needs to be handled as separate JSON objects;
  generated keys are flattened rather than mirroring the protocol tree; most
  numeric strings need type normalization against KST expected values.

The repetitions behavior is the deciding factor. In the tested Wireshark
version, plain `-T json` and `-T jsonraw` collapse repeated generated fields
to the last value, while `-T ek` preserves each occurrence. That makes plain
JSON unsuitable for KST assertions such as `chunks[0].offset` and
`chunks[1].offset` without changing the dissector or collecting values by a
different mechanism.

### `-T fields` - compact scalar assertions

Request only fields referenced by KST assertions using `-e` selectors.

* **Advantages:** compact and fast; direct mapping from a KST field to a
  selector; all requested assertions can be collected in one invocation.
* **Disadvantages:** flat output loses structure; values are textual; repeated
  occurrences require explicit occurrence and delimiter handling; missing
  values can be ambiguous. Parse the delimited output with a proper TSV/CSV
  parser rather than splitting it manually.

This remains a good option for scalar-only suites, but is less convenient for
the current repeated-structure coverage.

### `-T json` - standard JSON packet tree

Standard JSON retains packet and protocol context and can be filtered with
`-J`. It is easy to parse for non-repeated values, but the tested output
collapsed duplicate generated fields. Numeric values are also commonly
strings, such as `"18446744073709551615"`, so a consumer must preserve
precision when comparing them.

### `-T pdml` - detailed diagnostics

PDML is Wireshark's XML packet-details output. It preserves repeated fields as
separate elements and includes displayed values, raw values, offsets, and
lengths.

* **Advantages:** detailed tree and byte-level information, useful for
  debugging offsets and dissector ranges.
* **Disadvantages:** verbose XML; the adapter must choose between displayed
  and raw values, and sub-byte fields do not always have byte-sized raw
  values.

PDML is useful for diagnostics, but is not the simplest routine KST assertion
format.

## KST translator implementation and workflow

The Wireshark target is a separate KST translator backend because dissectors
run inside TShark rather than as an in-process parser. It currently generates
Python `unittest` cases for selected KST specs. The helper wraps each fixture
in a temporary Ethernet pcap, loads the compiled Lua dissector with the
runtime `LUA_PATH`, passes EtherType `0x88B5`, parses the EK packet record, and
compares values in KST assertion order.

The selected 54 cases cover:

* `bits_simple`, `bits_simple_le`, and `bits_unaligned_b32_le`: scalar and
  bit fields, both bit endiannesses, and the computed instance `test_if_b1`
* `bits_shift_by_b32_le`, `bits_shift_by_b64_le`,
  `bits_signed_shift_b32_le`, `bits_signed_shift_b64_le`, and
  `bits_unaligned_b32_be`: 32- and 64-bit shifts, signed shifts, and
  big-endian unaligned bit fields
* `integers`, `default_big_endian`, and `default_endian_mod`: signed and
  unsigned widths plus default and nested endianness
* `enum_0`, `enum_1`, `enum_deep`, and `bits_enum`: top-level, nested, and
  bit-field enums, with labels resolved to their numeric ids
* `enum_fancy`, `enum_int_range_s`, `enum_int_range_u`,
  `enum_long_range_u`, and `enum_negative`: additional enum layouts,
  signed/unsigned ranges, and negative enum ids
* `enum_deep_literals` and `enum_to_i`: enum literals and enum-to-integer
  conversions
* `bits_signed_res_b32_be`, `bits_signed_res_b32_le`, and
  `bits_seq_endian_combo`: signed bit fields and mixed bit endianness
* `expr_io_pos_bits`: bit-position expressions
* `float_to_i`: floating-point fields and conversions
* `non_standard`: non-standard KSY metadata
* `bcd_user_type_be` and `bcd_user_type_le`: BCD decoding in both
  endiannesses, including numeric and string representations
* `default_bit_endian_mod`: nested bit endianness overrides
* `combine_bool`, `expr_if_int_eq`, and `expr_enum`: boolean expressions,
  conditional comparisons, and enum-valued expressions
* `expr_0`, `expr_1`, `expr_int_div`, `expr_mod`, and `expr_ops_parens`:
  string, integer division/modulo, and compound expression evaluation
* `expr_sizeof_type_0`, `expr_sizeof_type_1`, `expr_sizeof_value_0`,
  `expr_sizeof_value_sized`, and `expr_calc_array_ops`: type/value sizes and
  aggregate array calculations
* `js_signed_right_shift`: signed right-shift behavior
* `ts_packet_header`: scalar and enum fields from a transport-stream header
* `user_type`: fields in a nested type; `nested_types` is intentionally not
  included because multiple instances of the same nested class currently
  collapse to one EK field key
* `repeat_n_struct` and `repeat_eos_struct`: repeated nested fields, constant
  indexing, and array `.size`
* `hello_world`: a minimal scalar smoke test
* `valid_short` and `valid_long`: valid-input smoke tests; these KST files have
  no value assertions
* `fixed_contents` and `meta_tags`: smoke tests without value assertions

From `tests/`, regenerate these tests after publishing the compiler locally:

```sh
mkdir -p compiled/wireshark
../compiler/jvm/target/universal/stage/bin/kaitai-struct-compiler \
  -t wireshark --outdir compiled/wireshark \
  formats/bits_simple.ksy formats/bits_simple_le.ksy \
  formats/bits_unaligned_b32_le.ksy formats/integers.ksy \
  formats/default_big_endian.ksy formats/default_endian_mod.ksy \
  formats/enum_0.ksy formats/enum_1.ksy formats/enum_deep.ksy \
  formats/bits_enum.ksy formats/user_type.ksy \
  formats/repeat_n_struct.ksy formats/repeat_eos_struct.ksy \
  formats/hello_world.ksy formats/bits_shift_by_b32_le.ksy \
  formats/bits_shift_by_b64_le.ksy formats/bits_signed_shift_b32_le.ksy \
  formats/bits_signed_shift_b64_le.ksy formats/bits_unaligned_b32_be.ksy \
  formats/enum_fancy.ksy formats/enum_int_range_s.ksy \
  formats/enum_int_range_u.ksy formats/enum_long_range_u.ksy \
  formats/enum_negative.ksy \
  formats/bits_signed_res_b32_be.ksy formats/bits_signed_res_b32_le.ksy \
  formats/bits_seq_endian_combo.ksy formats/enum_deep_literals.ksy \
  formats/enum_to_i.ksy formats/float_to_i.ksy formats/non_standard.ksy \
  formats/expr_io_pos_bits.ksy formats/valid_short.ksy formats/valid_long.ksy \
  formats/combine_bool.ksy formats/default_bit_endian_mod.ksy \
  formats/expr_0.ksy formats/expr_1.ksy formats/expr_if_int_eq.ksy \
  formats/expr_sizeof_type_0.ksy formats/expr_sizeof_value_0.ksy \
  formats/fixed_contents.ksy formats/meta_tags.ksy \
  formats/bcd_user_type_be.ksy formats/bcd_user_type_le.ksy \
  formats/expr_int_div.ksy formats/expr_mod.ksy formats/expr_ops_parens.ksy \
  formats/expr_sizeof_type_1.ksy formats/expr_sizeof_value_sized.ksy \
  formats/expr_calc_array_ops.ksy formats/expr_enum.ksy \
  formats/js_signed_right_shift.ksy formats/ts_packet_header.ksy
./spec_kst_to_all -t wireshark -f bits_simple bits_simple_le \
  bits_unaligned_b32_le integers default_big_endian default_endian_mod \
  enum_0 enum_1 enum_deep bits_enum user_type repeat_n_struct \
  repeat_eos_struct hello_world bits_shift_by_b32_le bits_shift_by_b64_le \
  bits_signed_shift_b32_le bits_signed_shift_b64_le bits_unaligned_b32_be \
  enum_fancy enum_int_range_s enum_int_range_u enum_long_range_u enum_negative \
  bits_signed_res_b32_be bits_signed_res_b32_le bits_seq_endian_combo \
  enum_deep_literals enum_to_i float_to_i non_standard expr_io_pos_bits \
  valid_short valid_long combine_bool default_bit_endian_mod expr_0 expr_1 \
  expr_if_int_eq expr_sizeof_type_0 expr_sizeof_value_0 fixed_contents \
  meta_tags bcd_user_type_be bcd_user_type_le expr_int_div expr_mod \
  expr_ops_parens expr_sizeof_type_1 expr_sizeof_value_sized \
  expr_calc_array_ops expr_enum js_signed_right_shift ts_packet_header
./run-wireshark
```

If compiler sources changed, publish the compiler library for the translator
before regenerating:

```sh
cd ../compiler && sbt publishLocal
cd ../tests
```

The current backend supports direct field assertions, constant array indices,
and `.size` for repeated structures. Repeated-structure size is measured by
counting occurrences of a scalar field in the element type. Computed KST
expressions and expected parse exceptions are not supported yet; nor are
fields that the dissector does not expose in EK output, such as some byte,
string, and primitive-array cases. The generator reports unsupported
expressions instead of silently producing a misleading test. Extend these
cases incrementally as more target coverage is added.

See [`wireshark-limitations.md`](wireshark-limitations.md) for the excluded
candidate specs, observed EK output, and suspected target/compiler issues.

TShark's exit code alone is not sufficient: the helper also checks for Lua
loading errors and verifies that exactly one packet with the expected
protocol layer was produced.

Useful repository references:

* `doc/kst.adoc` - KST format and translator workflow
* `tests/translator/src/main/scala/io/kaitai/struct/testtranslator/Main.scala` -
  KST translator target list
* `tests/translator/src/main/scala/io/kaitai/struct/testtranslator/TestTranslator.scala` -
  target generator selection
* `tests/translator/src/main/scala/io/kaitai/struct/testtranslator/specgenerators/WiresharkSG.scala` -
  Wireshark KST generator
* `tests/spec/wireshark/wireshark_test_helper.py` - TShark EK adapter and KST
  fixture runner
