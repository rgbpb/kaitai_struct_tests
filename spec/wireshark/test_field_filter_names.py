"""Display filter names of fields, which the KST-based tests don't look at."""

import unittest

from wireshark_test_helper import run_tshark_tree


def _filter_names(spec_id: str, fixture_name: str) -> set:
    tree = run_tshark_tree(spec_id, fixture_name)
    names = (field.get("name", "") for field in tree.iter("field"))
    return {name for name in names if name and not name.startswith("_ws.")}


class TestFieldFilterNames(unittest.TestCase):
    def test_own_and_imported_types(self):
        self.assertEqual(
            _filter_names("imports0", "fixed_struct.bin"),
            {"imports0.two", "imports0.hw_one", "imports0.hello_world.one"},
        )

    def test_several_imported_specs(self):
        self.assertEqual(
            _filter_names("imports_params_def_enum_imported", "enum_0.bin"),
            {
                "imports_params_def_enum_imported.enum_import_seq.pet_1",
                "imports_params_def_enum_imported.enum_import_seq.pet_2",
                "imports_params_def_enum_imported.params_def_enum_imported.pet_1_param",
                "imports_params_def_enum_imported.params_def_enum_imported.pet_2_param",
            },
        )

    def test_nested_types(self):
        names = _filter_names("nested_types", "fixed_struct.bin")
        self.assertIn("nested_types.subtype_a.subtype_c.value_c", names)

    def test_nested_type_of_imported_spec(self):
        names = _filter_names("imports_abs", "fixed_struct.bin")
        self.assertIn("imports_abs.vlq_base128_le.group.has_next", names)


if __name__ == "__main__":
    unittest.main()
