"""Wrap a binary fixture in a one-packet Ethernet capture.

Run from the tests directory with:
    python3 spec/wireshark/gen_pcap_from_fixture.py <fixture.bin> <output.pcap>
"""

import argparse
from pathlib import Path
import struct

DESTINATION_MAC = bytes.fromhex("02 00 00 00 00 01")
SOURCE_MAC = bytes.fromhex("02 00 00 00 00 02")
ETHERTYPE = 0x88B5 # IEEE Std 802 - Local Experimental EtherType 1.


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixture", type=Path, help="path to the binary fixture")
    parser.add_argument("output", type=Path, help="path for the output pcap")
    args = parser.parse_args()

    payload = args.fixture.read_bytes()

    # Ethernet II fields use network byte order.
    ethernet = struct.pack("!6s6sH", DESTINATION_MAC, SOURCE_MAC, ETHERTYPE)
    frame = ethernet + payload

    with args.output.open("wb") as f:
        # Classic pcap, little-endian, Ethernet link type (1).
        f.write(struct.pack("<IHHIIII", 0xa1b2c3d4, 2, 4, 0, 0, 65535, 1))
        # One packet record; pcap captures normally omit the Ethernet FCS.
        f.write(struct.pack("<IIII", 0, 0, len(frame), len(frame)))
        f.write(frame)


if __name__ == "__main__":
    main()