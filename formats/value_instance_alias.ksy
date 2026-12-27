# Plain value instances referring to byte arrays and enum values.
meta:
  id: value_instance_alias
seq:
  - id: raw
    size: 4
  - id: colors
    type: u1
    enum: color
    repeat: expr
    repeat-expr: 2
  - id: nothing
    size: 0
  - id: wrapper
    type: wrapper
types:
  wrapper:
    seq:
      - id: data
        size: 2
    instances:
      data_alias:
        value: data
instances:
  bytes_alias:
    value: raw
  bytes_literal:
    value: '[0x01, 0x00, 0xff]'
  bytes_if:
    value: raw
    if: raw.size == 4
  bytes_absent:
    value: raw
    if: raw.size == 0
  empty_alias:
    value: nothing
  # the copy of `wrapper` has to include its bytes alias
  wrapper_alias:
    value: wrapper
  # not listed in the enum
  unknown_enum_alias:
    value: colors[0]
  known_enum_alias:
    value: colors[1]
enums:
  color:
    0x31: one
