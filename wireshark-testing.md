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
  -t wireshark --wireshark-table ethertype --wireshark-pattern 0x88b5 \
  formats/bits_simple.ksy
mkdir -p /tmp/ks-lua-root
ln -sfn "$PWD/../runtime/lua" /tmp/ks-lua-root/kaitai_runtime
LUA_PATH="/tmp/ks-lua-root/?.lua;;" tshark -r fixed_struct.pcap \
  -X lua_script:./bits_simple.lua -V
```

The same flow works for `bits_enum.ksy` by substituting its KSY and generated
Lua filenames. The `.kst` names `fixed_struct.bin` as the input fixture for
both formats.

`spec/wireshark/gen_pcap_from_fixture.py` takes the fixture and capture output
paths as arguments. It writes a classic pcap with Ethernet link type, the
fixed local experimental EtherType `0x88B5`, and the fixture bytes as the
Ethernet payload. Generate the dissector with
`--wireshark-table ethertype --wireshark-pattern 0x88b5` to register it for
that EtherType. Keep the fixture payload unchanged and avoid padding it: a
dissector that reads to end-of-stream could otherwise see extra bytes.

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
>   passes the module name string as `...`. Generated dissectors no longer
>   consume chunk varargs; configure their registration at compile time with
>   `--wireshark-table` and `--wireshark-pattern`.

The compiler options `--wireshark-table` and `--wireshark-pattern` register
the generated dissector in the selected table. Supplying both replaces all
registrations in `meta: -x-wireshark:`; without them, static metadata is used
as before.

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
  -X lua_script:./bits_simple.lua -T pdml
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
  -X lua_script:./bits_simple.lua -T ek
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
constant array indices, bytes length and indexing, string length, integer
`.to_s`, and parsed substream size. Repeated-field `.size` uses
`assert_path_count`; floating-point values use `assert_path_approx`; `null`
expectations use `assert_path_count(..., 0)`. Expected `EndOfStreamError` and
validation parse exceptions are generated as calls to
`assert_tshark_exception`, which checks the Lua error reported in TShark's
PDML output against the KST exception type and optional message. Other
expected parse exception types, non-constant array indices, direct assertions
on constructor parameters, and computed KST expressions are not supported
yet. The generator reports unsupported cases instead of silently producing a
misleading test. Arbitrary computed KST expressions are not evaluated by the
PDML helper; only the listed projections are supported.

Extend these cases incrementally as more target coverage is added.

See [`wireshark-limitations.md`](wireshark-limitations.md) for the excluded
candidate specs, observed behavior, and remaining target/compiler issues.

TShark's exit code alone is not sufficient: the helper also checks for Lua
loading errors and verifies that exactly one packet with the expected
protocol layer was produced.

KSY files with `ks-debug: true` are currently not supported by the Wireshark
target. This compiler mode disables automatic parsing, while the generated
top-level dissector currently only constructs the object and does not invoke
`_read()` explicitly. Such dissectors can therefore produce an empty protocol
subtree without parsing the fixture or reporting parse errors. See
[`wireshark-limitations.md`](wireshark-limitations.md) for the affected EOF
bit-field cases.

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
