# Value instances referring to `switch-on` attributes, directly or through a path.
meta:
  id: value_instance_switch
  encoding: ASCII
  endian: be
seq:
  - id: entries
    type: entry
    repeat: eos
instances:
  # all cases are user types
  obj:
    pos: 8
    type: obj_entry
  # user type or string
  mixed_obj:
    pos: 0
    type: mixed_entry
  # user type or raw bytes (no case matches)
  sized:
    pos: 8
    type: sized_entry
  # integers of different widths
  widths:
    pos: 8
    type: width_entry
  # repeated switch
  repeated:
    pos: 8
    type: repeated_entry
  # repeated number or string
  repeated_mixed:
    pos: 8
    type: repeated_mixed_entry
  marker:
    pos: 9
    type: u1
    enum: kind
  # enum or string
  enum_or_string:
    value: 'entries[0].code == 0x53 ? marker : entries[0].body'
  number_via_path:
    value: entries[1].body
  string_via_path:
    value: entries[0].body
  empty_string_via_path:
    value: entries[3].body
  obj_via_path:
    value: obj.body
types:
  rec:
    seq:
      - id: value
        type: u1
  rec2:
    seq:
      - id: other
        type: u1
  entry:
    seq:
      - id: code
        type: u1
      - id: body
        type:
          switch-on: code
          cases:
            0x49: u1
            0x53: strz
    instances:
      alias:
        value: body
  obj_entry:
    seq:
      - id: code
        type: u1
      - id: body
        type:
          switch-on: code
          cases:
            0x49: rec
            0x53: rec2
    instances:
      alias:
        value: body
  mixed_entry:
    seq:
      - id: code
        type: u1
      - id: body
        type:
          switch-on: code
          cases:
            0x49: rec
            0x53: strz
    instances:
      alias:
        value: body
  sized_entry:
    seq:
      - id: code
        type: u1
      - id: body
        size: 1
        type:
          switch-on: code
          cases:
            0: rec
    instances:
      alias:
        value: body
  width_entry:
    seq:
      - id: code
        type: u1
      - id: body
        type:
          switch-on: code
          cases:
            0x49: u1
            0x53: u2
    instances:
      alias:
        value: body
  repeated_entry:
    seq:
      - id: codes
        type: u1
      - id: bodies
        type:
          switch-on: codes
          cases:
            0x49: rec
            0x53: rec2
        repeat: expr
        repeat-expr: 2
    instances:
      alias:
        value: bodies
      second:
        value: bodies[1]
  repeated_mixed_entry:
    seq:
      - id: codes
        type: u1
      - id: bodies
        type:
          switch-on: codes
          cases:
            0x49: u1
            0x53: strz
        repeat: expr
        repeat-expr: 2
    instances:
      alias:
        value: bodies
enums:
  kind:
    0x42: b
    0x01: unknown_a
