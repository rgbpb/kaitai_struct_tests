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
mkdir -p /tmp/ks-lua-root
ln -sfn "$PWD/../runtime/lua" /tmp/ks-lua-root/kaitai_runtime
LUA_PATH="/tmp/ks-lua-root/?.lua;;" tshark -r fixed_struct.pcap \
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

The generated dissector requires the Kaitai Lua runtime under the
`kaitai_runtime` module namespace (e.g. `require("kaitai_runtime.kaitaistruct")`).
`runtime/lua` stays flat so it remains shared with the regular `lua` target;
when running manually from the repository, expose it via a `kaitai_runtime`
symlink (as above) and put the parent directory on `LUA_PATH`. The target
requires Lua 5.3 or newer; check TShark's embedded Lua version with
`tshark -v`. Standard Wireshark builds include a sufficient Lua version
starting with 4.3, but the actual build's Lua version is authoritative.

## Deploying to Wireshark (`plugins/kaitai_runtime/`)

Generated dissectors automatically append their own directory (`<script_dir>/?.lua`)
to `package.path` (if not already present) and load the runtime from the
`kaitai_runtime` namespace so generic module names like `class`, `utils`, and
`enum` do not collide with other Wireshark Lua plugins.

To deploy into Wireshark's personal or global `plugins/` directory without
cluttering the top level:

1. Copy your generated `<dissector>.lua` file(s) into `plugins/`.
2. Copy the contents of `runtime/lua/` into `plugins/kaitai_runtime/`.
3. Add a marker `plugins/kaitai_runtime/init.lua` so Wireshark treats the
   folder as a package instead of recursively executing `class.lua`,
   `kaitaistruct.lua`, etc. as top-level dissectors:

```lua
-- Marker file for Wireshark.
--
-- Wireshark treats a plugins subdirectory containing init.lua as a package
-- entry-point and does not recursively auto-load sibling .lua files as
-- dissectors. Generated Kaitai Struct dissectors load the runtime modules
-- directly via require("kaitai_runtime.<module>"), preserving lazy loading
-- and keeping plugin load order independent.
```

> [!NOTE]
> Tested with TShark 4.6.10: despite the official Wireshark documentation
> describing `init.lua` as a package entry-point, TShark 4.6.10 still added
> `plugins/kaitai_runtime/?.lua` to `package.path` and executed sibling `.lua`
> files (e.g. `kaitaistruct.lua`) during automatic plugin scanning. They load
> without errors because the runtime files use a guarded module-relative
> `require`, but to prevent Wireshark from executing them at all on 4.6.x,
> place `kaitai_runtime/` outside `plugins/` (with its parent directory on
> `LUA_PATH` / `package.path`).
>
> Also note two separate behaviors observed during plugin auto-loading:
>
> - Do not rely on `init.lua` to modify `package.path`: Wireshark loads
>   `plugins/` entries in ASCIIbetical order, so a dissector named `abc.lua`
>   runs before `kaitai_runtime/init.lua`. Each generated dissector adds its own
>   directory to `package.path` itself.
> - When Wireshark auto-loads a plugin from `plugins/` via `require()`, Lua
>   passes the module name string as `...`. The existing `arg_ethertype = ...`
>   check in generated dissectors currently expects either `nil` or an integer
>   EtherType, so auto-loading a dissector directly from `plugins/` triggers an
>   assertion error until that check ignores non-numeric module-name varargs.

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
also checks enum values, nested fields, conditional fields, padded/terminated
bytes, and repeated nested structures.

### `-T pdml` - selected XML packet-details format

The Wireshark test helper uses TShark's PDML output (`-T pdml`):

```sh
LUA_PATH="/tmp/ks-lua-root/?.lua;;" tshark -r fixed_struct.pcap \
  -X lua_script:./bits_simple.lua -X lua_script1:0x88b5 -T pdml
```

PDML is Wireshark's XML packet-details output. It preserves the hierarchical
protocol tree, repeated fields as separate elements, and displayed/show values
with full 64-bit integer precision.

* **Advantages:** preserves tree hierarchy and parent-child context so KST
  paths such as `records1[0].value` can be followed directly without flat-key
  collisions; keeps repeated occurrences distinct; preserves 64-bit integer
  values in `show` attributes.
* **Disadvantages:** verbose XML; literal tabs/newlines in attributes must be
  escaped before XML parsing (handled in `wireshark_test_helper.py`).

### `-T ek` - Elasticsearch JSON-lines format

```sh
tshark -r fixed_struct.pcap \
  -X lua_script:./bits_simple.lua -X lua_script1:0x88b5 -T ek
```

`-T ek` was previously used by the test helper. It emits a JSON index record
followed by one JSON packet record per frame, with generated fields keyed by
flattened protocol/field names (for example, `bits_simple_BitsSimple_byte_1`).
While `-T ek` preserves repeated occurrences in arrays and keeps 64-bit
values exact as strings, flattening keys merges distinct paths that share a
nested class or field name, which led to switching the KST helper to `-T pdml`.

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

## KST translator implementation and workflow

The Wireshark target is a separate KST translator backend because dissectors
run inside TShark rather than as an in-process parser. It generates Python
`unittest` cases under `tests/spec/wireshark/` for selected KST specs. The
helper wraps each fixture in a temporary Ethernet pcap, loads the compiled Lua
dissector with `kaitai_runtime` on `LUA_PATH`, passes EtherType `0x88B5`,
parses the PDML packet tree (`run_tshark_tree`), and checks values in KST
assertion order using `assert_path`, `assert_path_approx`, and
`assert_path_count`. The helper normalizes booleans, integers, floats,
colon-separated hexadecimal byte strings, and singleton repeated fields.

The selected 100 cases cover:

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
  `enum_long_range_s`, `enum_long_range_u`, and `enum_negative`: additional
  enum layouts, signed/unsigned 32- and 64-bit ranges, and negative enum ids
* `enum_deep_literals` and `enum_to_i`: enum literals and enum-to-integer
  conversions
* `bits_signed_res_b32_be`, `bits_signed_res_b32_le`, and
  `bits_seq_endian_combo`: signed bit fields and mixed bit endianness
* `expr_io_pos_bits` and `expr_io_ternary`: bit-position and ternary IO
  expressions
* `floating_points` and `float_to_i`: floating-point fields (checked with
  tolerance via `assert_path_approx`) and conversions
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
* `user_type`, `fixed_struct`, `position_abs`, and `instance_std`: nested
  user types and lazy/positioned instances
* `if_struct`, `if_values`, and `if_instances`: conditional fields and `null`
  expectations (verified via `assert_path_count(..., 0)`)
* `bytes_eos_pad_term`, `bytes_pad_term`, `bytes_pad_term_empty`,
  `bytes_pad_term_roundtrip`, `struct_pad_term`, `term_bytes`, `term_bytes2`,
  `term_bytes3`, `term_struct`, `term_struct2`, and `term_struct3`: padded
  and terminated byte strings and structures
* `process_bytes_pad_term`, `process_repeat_usertype`,
  `process_repeat_usertype_dynarg_xor`, `process_struct_pad_term`, and
  `process_to_user`: `process:` transformations on bytes, structures, and
  repeated user types
* `repeat_n_struct` and `repeat_eos_struct`: repeated nested fields, constant
  indexing, and array `.size`
* `repeat_eos_u4` and `repeat_n_strz`: repeated primitive integers and strings
* `repeat_eos_bits_b1` and `repeat_eos_bits_b4`: end-of-stream repetitions of
  1-bit and 4-bit values
* `repeat_until_s4`: signed values repeated until a sentinel, followed by a
  string field
* `repeat_until_sized` and `repeat_until_calc_array_type`: repeat-until records
  with fixed-size record parsing
* `instance_in_repeat_until`: a repeat-until condition that evaluates a
  computed instance
* `repeat_n_strz_double`: repeated NUL-terminated strings in two adjacent
  repeated fields
* `repeat_eos_term_bytes`, `repeat_n_term_bytes`, `repeat_until_term_bytes`,
  `repeat_eos_bytes_pad`, `repeat_eos_bytes_pad_term`, `repeat_n_bytes_pad`,
  `repeat_n_bytes_pad_term`, `repeat_until_bytes_pad`, and
  `repeat_until_bytes_pad_term`: repeated byte fields with padding and
  terminators
* `switch_integers`: switch-valued fields in repeated records
* `term_strz` and `str_encodings`: terminated strings and strings using
  ASCII, UTF-8, Shift_JIS, and IBM437
* `hello_world`: a minimal scalar smoke test
* `valid_short` and `valid_long`: valid-input smoke tests; these KST files have
  no value assertions
* `fixed_contents` and `meta_tags`: smoke tests without value assertions

From `tests/`, rebuild dissectors and regenerate the selected tests after
publishing compiler changes locally:

```sh
./build-formats wireshark
specs=$(find spec/wireshark -maxdepth 1 -type f -name 'test_*.py' \
  -printf '%f\n' | sed 's/^test_//; s/\.py$//' | sort | tr '\n' ' ')
./spec_kst_to_all -t wireshark -f $specs
```

Because generated dissectors load `kaitai_runtime.*`, ensure `kaitai_runtime`
is resolvable on `LUA_PATH` before running `./run-wireshark`:

```sh
mkdir -p /tmp/ks-lua-root
ln -sfn "$PWD/../runtime/lua" /tmp/ks-lua-root/kaitai_runtime
LUA_PATH="/tmp/ks-lua-root/?.lua;;" ./run-wireshark
```

If compiler sources changed, publish the compiler library for the translator
before regenerating:

```sh
cd ../compiler && sbt publishLocal
cd ../tests
```

The current backend supports direct field assertions, nested user-type paths,
constant array indices, `.size` for repeated fields (`assert_path_count`),
floating-point tolerance (`assert_path_approx`), and `null` expectations
(`assert_path_count(..., 0)`). Expected parse exceptions, non-constant array
indices, and computed KST expressions are not supported yet. The generator
reports unsupported expressions instead of silently producing a misleading test.
Extend these cases incrementally as more target coverage is added.

See [`wireshark-limitations.md`](wireshark-limitations.md) for the excluded
candidate specs, observed behavior, and remaining target/compiler issues.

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
* `tests/spec/wireshark/wireshark_test_helper.py` - TShark PDML adapter and KST
  fixture runner
