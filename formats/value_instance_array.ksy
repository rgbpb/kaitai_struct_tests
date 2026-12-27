# Value instances of array types: each element is shown as its own item.
meta:
  id: value_instance_array
  encoding: ASCII
seq:
  - id: numbers
    type: u1
    repeat: expr
    repeat-expr: 2
  - id: letters
    type: u1
    enum: letter
    repeat: expr
    repeat-expr: 2
  - id: chunks
    size: 2
    repeat: expr
    repeat-expr: 2
  - id: records
    type: record
    repeat: expr
    repeat-expr: 2
  - id: nothing
    type: u1
    repeat: expr
    repeat-expr: 0
types:
  record:
    seq:
      - id: code
        type: u1
instances:
  numbers_alias:
    value: numbers
  int_literal:
    value: '[10, 1000, -1]'
  float_literal:
    value: '[1.5, 2.5]'
  str_literal:
    value: '["ab", "cd"]'
  letters_alias:
    value: letters
  chunks_alias:
    value: chunks
  records_alias:
    value: records
  records_literal:
    value: '[records[1], records[0]]'
  nothing_alias:
    value: nothing
enums:
  letter:
    0x43: c
    0x4b: k
