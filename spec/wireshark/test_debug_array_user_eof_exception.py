# Written by hand: the KST has no `exception:` entry (it is commented out), but
# the fixture is too short, so parsing fails and leaves a partial tree behind.

import unittest

from wireshark_test_helper import _parse_pdml, _tshark_pdml, assert_tshark_exception


class TestDebugArrayUserEofException(unittest.TestCase):
    def test_debug_array_user_eof_exception(self):
        spec_id = "debug_array_user_eof_exception"
        fixture = "nav_parent_codes.bin"
        assert_tshark_exception(self, spec_id, fixture, "EndOfStreamError", None)

        packet = _parse_pdml(_tshark_pdml(spec_id, fixture, allow_lua_error=True))[0]

        def values(name):
            path = f".//field[@name='{spec_id}.cat.{name}']"
            return [int(f.get("show")) for f in packet.findall(path)]

        self.assertEqual(values("meow"), [0x03, 0x31, 0x33, 0x62])
        self.assertEqual(values("chirp"), [0x49, 0x32, 0x42])


if __name__ == "__main__":
    unittest.main()
