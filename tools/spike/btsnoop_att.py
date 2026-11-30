#!/usr/bin/env python3
"""
Decode the Bluetooth traffic between the official Anova app and the cooker from an Android HCI
snoop log, to find out what the app reads and writes beyond Anova's published protocol (for
example a heater-power or heater-temperature value). Purely passive: it only reads a log file.

    ./btsnoop_att.py btsnoop_hci.log                    timeline + summary
    ./btsnoop_att.py btsnoop_hci.log --gatt mini.json   name handles from `mini_spike.py gatt MAC --json mini.json`
    ./btsnoop_att.py btsnoop_hci.log --summary          summary only
    ./btsnoop_att.py bugreport.zip                      the snoop file inside a bug report, or else
                                                        the bug report's in-memory BTSNOOP_LOG_SUMMARY

Getting the log (Android, no root): Settings > Developer options > "Enable Bluetooth HCI snoop log"
set to **Enabled** (not "Filtered", which strips the values). Toggle Bluetooth off and on, use
the Anova app for a cook (preheat, a setpoint change, stop), then take a bug report (Developer
options > "Take bug report", or `adb bugreport`). The log is inside the zip, usually at
FS/data/misc/bluetooth/logs/btsnoop_hci.log (on some phones under FS/data/log/bt/).

Handles are server-side numbers, so they are the same in the phone's log and in BlueZ on Linux.
If the phone had the cooker's services cached, the log has no discovery and handles stay unnamed:
pass --gatt with a dump from mini_spike.py to name them.

Some phones leave the snoop file out of the bug report. The report's BTSNOOP_LOG_SUMMARY section
still holds the last day or so of packets, but Android keeps only the first 14 bytes of each data
packet: enough for the ATT opcode, the handle and the first 3 value bytes, not whole values.
"""
import base64
import json
import re
import struct
import sys
import zipfile
import zlib
from collections import OrderedDict, defaultdict
from dataclasses import dataclass, field

try:
    from mini_spike import CHARS, SERVICE
except ImportError:  # run from elsewhere
    SERVICE, CHARS = "910772a8-a5e7-49a7-bc6d-701e9a783a5c", {}

DOCUMENTED = {v: k for k, v in CHARS.items()}
SIG = {
    0x1800: "GAP", 0x1801: "GATT", 0x180A: "Device Information", 0x180F: "Battery",
    0x2800: "Primary Service", 0x2803: "Characteristic", 0x2902: "CCCD (notify on/off)",
    0x2901: "User Description", 0x2A00: "Device Name", 0x2A01: "Appearance", 0x2A05: "Service Changed",
    0x2A19: "Battery Level", 0x2A24: "Model Number", 0x2A25: "Serial Number", 0x2A26: "Firmware Revision",
    0x2A27: "Hardware Revision", 0x2A28: "Software Revision", 0x2A29: "Manufacturer Name",
}
BTSNOOP_EPOCH_DELTA_US = 0x00DCDDB30F2F8000  # microseconds from year 0 to 1970

OPS = {
    0x01: "ERROR", 0x02: "MTU_REQ", 0x03: "MTU_RSP", 0x04: "FIND_INFO_REQ", 0x05: "FIND_INFO_RSP",
    0x08: "READ_BY_TYPE_REQ", 0x09: "READ_BY_TYPE_RSP", 0x0A: "READ_REQ", 0x0B: "READ_RSP",
    0x0C: "READ_BLOB_REQ", 0x0D: "READ_BLOB_RSP", 0x10: "READ_BY_GROUP_REQ", 0x11: "READ_BY_GROUP_RSP",
    0x12: "WRITE_REQ", 0x13: "WRITE_RSP", 0x16: "PREPARE_WRITE_REQ", 0x17: "PREPARE_WRITE_RSP",
    0x18: "EXECUTE_WRITE_REQ", 0x19: "EXECUTE_WRITE_RSP", 0x1B: "NOTIFY", 0x1D: "INDICATE", 0x1E: "CONFIRM",
    0x52: "WRITE_CMD",
}


@dataclass
class Record:
    time_us: int
    received: bool  # True: controller -> host (from the cooker)
    data: bytes  # H4 payload without the packet-type byte
    kind: int  # 1 command, 2 ACL, 3 SCO, 4 event
    truncated: bool = False  # Android's in-memory summary cut the packet short


@dataclass
class AttEvent:
    time_us: int
    from_device: bool
    conn: int
    op: str
    handle: int | None = None
    value: bytes = b""
    extra: dict = field(default_factory=dict)


def uuid_str(raw: bytes) -> str:
    """ATT UUIDs are little-endian on the wire."""
    if len(raw) == 2:
        return f"{struct.unpack('<H', raw)[0]:04x}"
    h = raw[::-1].hex()
    return f"{h[0:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:32]}"


def uuid_name(u: str) -> str:
    if u in DOCUMENTED:
        return f"Anova {DOCUMENTED[u]}"
    if u == SERVICE:
        return "Anova Mini service"
    short = None
    if len(u) == 4:
        short = int(u, 16)
    elif u.endswith("-0000-1000-8000-00805f9b34fb") and u.startswith("0000"):
        short = int(u[4:8], 16)
    if short is not None:
        return SIG.get(short, f"SIG 0x{short:04x}")
    return "unknown (vendor)"


def parse_btsnoop(blob: bytes) -> list[Record]:
    if blob[:8] != b"btsnoop\0":
        raise ValueError("not a btsnoop file")
    _version, datalink = struct.unpack(">II", blob[8:16])
    if datalink not in (1001, 1002):
        raise ValueError(f"unsupported datalink {datalink}")
    out, pos = [], 16
    while pos + 24 <= len(blob):
        _orig, incl, flags, _drops, ts = struct.unpack(">IIIIq", blob[pos:pos + 24])
        pos += 24
        pkt = blob[pos:pos + incl]
        pos += incl
        if len(pkt) < incl:
            break
        received = bool(flags & 1)
        if datalink == 1002:
            if not pkt:
                continue
            kind, data = pkt[0], pkt[1:]
        else:  # 1001: no type byte; bit 1 says command/event vs data
            kind = (4 if received else 1) if flags & 2 else 2
            data = pkt
        out.append(Record(ts - BTSNOOP_EPOCH_DELTA_US, received, data, kind))
    return out


# Android packet types in the in-memory summary (BT_HDR event types >> 8).
SUMMARY_KINDS = {0x10: (4, True), 0x20: (1, False), 0x11: (2, True), 0x21: (2, False), 0x12: (3, True), 0x22: (3, False)}


def parse_android_summary(text: str) -> list[Record]:
    """Records from a bug report's BTSNOOP_LOG_SUMMARY: base64 of [version u8][timestamp u64 µs]
    then zlib of records [length u16][original length u16][delta µs u32][type u8][length − 1 bytes]."""
    m = re.search(r"--- BEGIN:BTSNOOP_LOG_SUMMARY[^\n]*\n(.*?)--- END:BTSNOOP_LOG_SUMMARY", text, re.S)
    if not m:
        raise ValueError("no BTSNOOP_LOG_SUMMARY section")
    blob = base64.b64decode("".join(m.group(1).split()))
    t, data = struct.unpack("<Q", blob[1:9])[0], zlib.decompress(blob[9:])
    out, pos = [], 0
    while pos + 9 <= len(data):
        length, original, delta, kind = struct.unpack("<HHIB", data[pos:pos + 9])
        pkt = data[pos + 9:pos + 8 + length]
        pos += 8 + length
        t += delta
        if kind in SUMMARY_KINDS:
            k, received = SUMMARY_KINDS[kind]
            out.append(Record(t, received, pkt, k, truncated=original != length))
    return out


def load_records(path: str) -> tuple[list[Record], str]:
    """Records from a btsnoop file, a bug report .zip or a bug report .txt, and a note on the source."""
    if path.endswith(".zip"):
        with zipfile.ZipFile(path) as z:
            snoops = [n for n in z.namelist() if n.rsplit("/", 1)[-1].startswith("btsnoop_hci.log")]
            if snoops:
                return parse_btsnoop(z.read(snoops[0])), f"snoop file {snoops[0]}"
            report = next(n for n in z.namelist() if n.rsplit("/", 1)[-1].startswith("bugreport") and n.endswith(".txt"))
            return parse_android_summary(z.read(report).decode("utf-8", "replace")), "in-memory summary (values truncated to 3 bytes)"
    blob = open(path, "rb").read()
    if blob[:8] == b"btsnoop\0":
        return parse_btsnoop(blob), "snoop file"
    return parse_android_summary(blob.decode("utf-8", "replace")), "in-memory summary (values truncated to 3 bytes)"


def l2cap_frames(records):
    """Reassemble ACL fragments into L2CAP frames: yields (record, conn handle, cid, payload).

    A truncated first fragment is yielded at once with whatever payload survived."""
    partial = {}
    for r in records:
        if r.kind != 2 or len(r.data) < 4:
            continue
        hdr, length = struct.unpack("<HH", r.data[:4])
        conn, pb = hdr & 0x0FFF, (hdr >> 12) & 0x3
        body = r.data[4:4 + length]
        key = (conn, r.received)
        if r.truncated:
            partial.pop(key, None)
            if pb != 0b01 and len(body) >= 4:
                yield r, conn, struct.unpack("<H", body[2:4])[0], bytes(body[4:])
            continue
        if pb == 0b01:  # continuation
            if key not in partial:
                continue
            first, buf, need = partial[key]
            buf += body
        else:
            if len(body) < 4:
                continue
            need = struct.unpack("<H", body[:2])[0] + 4
            first, buf = r, bytearray(body)
        if len(buf) >= need:
            partial.pop(key, None)
            _l, cid = struct.unpack("<HH", buf[:4])
            yield first, conn, cid, bytes(buf[4:need])
        else:
            partial[key] = (first, buf, need)


def att_events(records) -> list[AttEvent]:
    events, pending_read = [], {}
    for r, conn, cid, pdu in l2cap_frames(records):
        if cid != 0x0004 or not pdu:
            continue
        op = pdu[0]
        name = OPS.get(op, f"OP_0x{op:02x}")
        ev = AttEvent(r.time_us, r.received, conn, name)
        p = pdu[1:]
        if op in (0x0A, 0x0C) and len(p) >= 2:
            ev.handle = struct.unpack("<H", p[:2])[0]
            pending_read[conn] = ev.handle
        elif op in (0x0B, 0x0D):
            ev.handle = pending_read.get(conn)
            ev.value = p
        elif op in (0x12, 0x52, 0x1B, 0x1D, 0x16) and len(p) >= 2:
            ev.handle = struct.unpack("<H", p[:2])[0]
            ev.value = p[2:] if op != 0x16 else p[4:]
        elif op == 0x01 and len(p) >= 4:
            req, handle, code = struct.unpack("<BHB", p[:4])
            ev.handle, ev.extra = handle, {"request": OPS.get(req, hex(req)), "code": f"0x{code:02x}"}
        elif op == 0x09 and p:
            n = p[0]
            items = [p[1 + i:1 + i + n] for i in range(0, len(p) - 1, n) if len(p[1 + i:1 + i + n]) == n]
            ev.extra = {"items": [(struct.unpack("<H", it[:2])[0], it[2:]) for it in items]}
        elif op == 0x05 and p:
            step = 4 if p[0] == 1 else 18
            body = p[1:]
            ev.extra = {"items": [(struct.unpack("<H", body[i:i + 2])[0], uuid_str(body[i + 2:i + step]))
                                  for i in range(0, len(body) - step + 1, step)]}
        elif op == 0x11 and p:
            n = p[0]
            items = [p[1 + i:1 + i + n] for i in range(0, len(p) - 1, n) if len(p[1 + i:1 + i + n]) == n]
            ev.extra = {"services": [(struct.unpack("<HH", it[:4]), uuid_str(it[4:])) for it in items]}
        elif op in (0x02, 0x03) and len(p) >= 2:
            ev.extra = {"mtu": struct.unpack("<H", p[:2])[0]}
        events.append(ev)
    return events


def handle_map(events, gatt_dump=None) -> dict:
    """handle -> UUID, from discovery in the log and/or a mini_spike.py gatt dump."""
    names = {}
    for e in events:
        if e.op == "READ_BY_TYPE_RSP":
            for _decl, val in e.extra.get("items", []):
                if len(val) in (5, 19):  # characteristic declaration: props, value handle, uuid
                    names[struct.unpack("<H", val[1:3])[0]] = uuid_str(val[3:])
        elif e.op == "FIND_INFO_RSP":
            for h, u in e.extra.get("items", []):
                names.setdefault(h, u)
    for c in (gatt_dump or {}).get("characteristics", []):
        if c.get("value_handle") is not None:
            names.setdefault(c["value_handle"], c["uuid"])
    return names


def decode(value: bytes) -> str:
    """Best-effort readable form: Anova's Base64 JSON, else JSON/ASCII, else nothing."""
    if not value:
        return ""
    try:
        return "json " + json.dumps(json.loads(base64.b64decode(value, validate=True).decode()))
    except Exception:
        pass
    try:
        text = value.decode()
        if text.isprintable():
            return f"text {text!r}"
    except UnicodeDecodeError:
        pass
    if len(value) in (1, 2, 4):
        return "int " + str(int.from_bytes(value, "little"))
    return ""


def summarize(events, names):
    per = OrderedDict()
    for e in events:
        if e.handle is None or e.op not in ("READ_RSP", "READ_BLOB_RSP", "WRITE_REQ", "WRITE_CMD", "NOTIFY", "INDICATE"):
            continue
        s = per.setdefault(e.handle, {"ops": defaultdict(int), "samples": []})
        s["ops"][e.op] += 1
        d = decode(e.value)
        if d and d not in s["samples"] and len(s["samples"]) < 3:
            s["samples"].append(d)
    rows = []
    for h, s in sorted(per.items()):
        u = names.get(h, "?")
        documented = u != "?" and not uuid_name(u).startswith("unknown")
        rows.append((h, u, uuid_name(u) if u != "?" else "unnamed (use --gatt)", dict(s["ops"]), s["samples"], documented))
    return rows


def main(argv):
    if len(argv) < 2 or argv[1] in ("-h", "--help"):
        sys.exit(__doc__)
    records, source = load_records(argv[1])
    print(f"source: {source}")
    gatt = None
    if "--gatt" in argv:
        gatt = json.load(open(argv[argv.index("--gatt") + 1]))
    events = att_events(records)
    names = handle_map(events, gatt)
    if not events:
        print("No ATT traffic found. Was the snoop log set to 'Enabled' (not 'Filtered') before connecting?")
        return
    t0 = events[0].time_us
    if "--summary" not in argv:
        for e in events:
            arrow = "<- cooker" if e.from_device else "-> cooker"
            h = f"0x{e.handle:04x} {uuid_name(names[e.handle]) if e.handle in names else '?'}" if e.handle is not None else ""
            extra = f" {e.extra}" if e.extra and e.op not in ("READ_BY_TYPE_RSP", "FIND_INFO_RSP") else ""
            print(f"{(e.time_us - t0) / 1e6:9.3f}s {arrow} {e.op:18} {h:34} {e.value.hex()[:48]:48} {decode(e.value)}{extra}")
        print()
    print("Handles used (* = not in Anova's published protocol or the Bluetooth standard, ? = unnamed):")
    for h, u, name, ops, samples, documented in summarize(events, names):
        mark = "?" if u == "?" else " " if documented else "*"
        print(f"{mark} 0x{h:04x} {u:38} {name:28} {ops}")
        for s in samples:
            print(f"      {s}")


if __name__ == "__main__":
    main(sys.argv)
