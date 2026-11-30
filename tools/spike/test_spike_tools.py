#!/usr/bin/env python3
"""Tests for the hardware-exploration tools. Run: python3 -m unittest discover tools/spike"""
import base64
import json
import os
import struct
import sys
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import btsnoop_att as snoop  # noqa: E402
import mini_spike as spike  # noqa: E402

CURRENT = spike.CHARS["CURRENT_TEMPERATURE"]
SET_TEMP = spike.CHARS["SET_TEMPERATURE"]
VENDOR = "0badc0de-1234-5678-9abc-def012345678"


def uuid_le(u):
    return bytes.fromhex(u.replace("-", ""))[::-1]


def acl(conn, payload, received, first=True, ts=0):
    """One H4 ACL record (datalink 1002)."""
    pb = 0b10 if first else 0b01
    data = bytes([0x02]) + struct.pack("<HH", conn | (pb << 12), len(payload)) + payload
    return struct.pack(">IIIIq", len(data), len(data), 1 if received else 0, 0, ts + snoop.BTSNOOP_EPOCH_DELTA_US) + data


def att(pdu):
    return struct.pack("<HH", len(pdu), 4) + pdu


def file_of(*records, datalink=1002):
    return b"btsnoop\0" + struct.pack(">II", 1, datalink) + b"".join(records)


class BtsnoopTest(unittest.TestCase):
    def setUp(self):
        temp_json = base64.b64encode(json.dumps({"current": 56.1}).encode())
        decls = b"".join([
            struct.pack("<HBH", 0x000F, 0x02, 0x0010) + uuid_le(CURRENT),
            struct.pack("<HBH", 0x001F, 0x12, 0x0020) + uuid_le(VENDOR),
        ])
        notify = att(bytes([0x1B]) + struct.pack("<H", 0x0020) + bytes(range(30)))
        self.blob = file_of(
            acl(0x40, att(bytes([0x02]) + struct.pack("<H", 247)), received=False, ts=1),
            acl(0x40, att(bytes([0x09, 21]) + decls), received=True, ts=2),
            acl(0x40, att(bytes([0x0A]) + struct.pack("<H", 0x0010)), received=False, ts=3),
            acl(0x40, att(bytes([0x0B]) + temp_json), received=True, ts=4),
            acl(0x40, att(bytes([0x52]) + struct.pack("<H", 0x0012) + base64.b64encode(b'{"setpoint":56.0}')), received=False, ts=5),
            # A notification split over two ACL fragments.
            acl(0x40, notify[:10], received=True, ts=6),
            acl(0x40, notify[10:], received=True, first=False, ts=7),
        )

    def test_decodes_reads_writes_and_fragmented_notifications(self):
        events = snoop.att_events(snoop.parse_btsnoop(self.blob))
        ops = [e.op for e in events]
        self.assertEqual(["MTU_REQ", "READ_BY_TYPE_RSP", "READ_REQ", "READ_RSP", "WRITE_CMD", "NOTIFY"], ops)
        read = events[3]
        self.assertEqual(0x0010, read.handle)
        self.assertTrue(read.from_device)
        self.assertEqual('json {"current": 56.1}', snoop.decode(read.value))
        self.assertEqual('json {"setpoint": 56.0}', snoop.decode(events[4].value))
        self.assertEqual(bytes(range(30)), events[5].value)
        self.assertEqual(247, events[0].extra["mtu"])

    def test_names_handles_and_flags_undocumented_ones(self):
        events = snoop.att_events(snoop.parse_btsnoop(self.blob))
        names = snoop.handle_map(events)
        self.assertEqual(CURRENT, names[0x0010])
        self.assertEqual(VENDOR, names[0x0020])
        rows = {h: documented for h, _u, _n, _ops, _s, documented in snoop.summarize(events, names)}
        self.assertTrue(rows[0x0010])
        self.assertFalse(rows[0x0020], "vendor characteristic not flagged")

    def test_gatt_dump_names_handles_when_discovery_was_cached(self):
        blob = file_of(
            acl(0x40, att(bytes([0x0A]) + struct.pack("<H", 0x0030)), received=False),
            acl(0x40, att(bytes([0x0B]) + b"\x10\x27"), received=True),
        )
        events = snoop.att_events(snoop.parse_btsnoop(blob))
        names = snoop.handle_map(events, {"characteristics": [{"uuid": SET_TEMP, "value_handle": 0x0030}]})
        self.assertEqual(SET_TEMP, names[0x0030])
        self.assertEqual("int 10000", snoop.decode(events[1].value))

    def test_unencapsulated_datalink(self):
        payload = struct.pack("<HH", 0x40 | (0b10 << 12), 7) + att(bytes([0x0A]) + struct.pack("<H", 0x0010))
        rec = struct.pack(">IIIIq", len(payload), len(payload), 0, 0, snoop.BTSNOOP_EPOCH_DELTA_US) + payload
        events = snoop.att_events(snoop.parse_btsnoop(file_of(rec, datalink=1001)))
        self.assertEqual("READ_REQ", events[0].op)

    def test_rejects_other_files(self):
        with self.assertRaises(ValueError):
            snoop.parse_btsnoop(b"PK\x03\x04 a zip, not a log")

    def test_uuid_names(self):
        self.assertEqual("Anova CURRENT_TEMPERATURE", snoop.uuid_name(CURRENT))
        self.assertEqual("Battery Level", snoop.uuid_name("00002a19-0000-1000-8000-00805f9b34fb"))
        self.assertEqual("unknown (vendor)", snoop.uuid_name(VENDOR))


class AndroidSummaryTest(unittest.TestCase):
    def test_parses_bugreport_snoop_summary_with_truncated_packets(self):
        import base64, struct, zlib
        # A notification on handle 0x0025 whose value Android cut to 3 bytes, then an HCI event.
        acl = bytes.fromhex("0220") + struct.pack("<HHH", 24, 20, 4) + bytes([0x1B, 0x25, 0x00]) + b"eyJ"
        evt = bytes.fromhex("0e0401030c00")
        recs = struct.pack("<HHIB", len(acl) + 1, 29, 1000, 0x11) + acl + struct.pack("<HHIB", len(evt) + 1, len(evt) + 1, 500, 0x10) + evt
        blob = bytes([2]) + struct.pack("<Q", 1_000_000) + zlib.compress(recs)
        text = "x\n--- BEGIN:BTSNOOP_LOG_SUMMARY (n bytes in) ---\n" + base64.b64encode(blob).decode() + "\n--- END:BTSNOOP_LOG_SUMMARY ---\n"
        records = snoop.parse_android_summary(text)
        self.assertEqual([(2, True, True), (4, True, False)], [(r.kind, r.received, r.truncated) for r in records])
        self.assertEqual([1_001_000, 1_001_500], [r.time_us for r in records])
        [ev] = snoop.att_events(records)
        self.assertEqual(("NOTIFY", 0x0025, b"eyJ"), (ev.op, ev.handle, ev.value))


class SafetyTest(unittest.TestCase):
    def test_classifies_services(self):
        self.assertEqual("anova", spike.classify(spike.SERVICE))
        self.assertEqual("standard", spike.classify("0000180a-0000-1000-8000-00805f9b34fb"))
        self.assertEqual("dangerous", spike.classify("0000FE59-0000-1000-8000-00805F9B34FB"))
        self.assertEqual("unknown", spike.classify(VENDOR))

    def test_firmware_update_services_are_never_touched(self):
        for svc in spike.DANGEROUS_SERVICES:
            self.assertFalse(spike.may_touch(svc, unknown_allowed=True), svc)
        self.assertFalse(spike.may_touch(VENDOR, unknown_allowed=False))
        self.assertTrue(spike.may_touch(VENDOR, unknown_allowed=True))
        self.assertTrue(spike.may_touch(spike.SERVICE, unknown_allowed=False))

    def test_undocumented_anova_characteristics_need_opt_in(self):
        undocumented = "59cff486-ffad-421c-8fc2-b1b246171751"  # in the Anova service on real hardware
        self.assertFalse(spike.may_touch(spike.SERVICE, unknown_allowed=False, char_uuid=undocumented))
        self.assertTrue(spike.may_touch(spike.SERVICE, unknown_allowed=True, char_uuid=undocumented))
        self.assertTrue(spike.may_touch(spike.SERVICE, unknown_allowed=False, char_uuid=spike.CHARS["STATE"]))

    def test_writes_only_documented_writable_characteristics(self):
        self.assertEqual({spike.CHARS[n] for n in ("SET_TEMPERATURE", "STATE", "SET_CLOCK")}, spike.WRITABLE)
        for name in ("CURRENT_TEMPERATURE", "TIMER", "SYSTEM_INFO", "NOT_A_NAME"):
            with self.assertRaises(SystemExit):
                spike.write_json("AA:BB:CC:DD:EE:FF", name, {})

    def test_parses_gdbus_notifications(self):
        path = "/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF/service000c/char000d"
        line = f"{path}: org.freedesktop.DBus.Properties.PropertiesChanged ('org.bluez.GattCharacteristic1', {{'Value': <[byte 0x65, 0x79, 0x4a]>}}, @as [])"
        self.assertEqual((path, b"eyJ"), spike.parse_gdbus_line(line))
        one = f"{path}: org.freedesktop.DBus.Properties.PropertiesChanged ('org.bluez.GattCharacteristic1', {{'Value': <[byte 0x01]>}}, @as [])"
        self.assertEqual((path, b"\x01"), spike.parse_gdbus_line(one))
        other = f"{path}: org.freedesktop.DBus.Properties.PropertiesChanged ('org.bluez.GattCharacteristic1', {{'Notifying': <true>}}, @as [])"
        self.assertIsNone(spike.parse_gdbus_line(other))


if __name__ == "__main__":
    unittest.main()
