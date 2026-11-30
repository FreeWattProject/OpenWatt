#!/usr/bin/env python3
"""
Phase 0 hardware spike for the Anova Precision Cooker Mini, using only what ships with Linux:
BlueZ over D-Bus via `busctl`, and `bluetoothctl` for pairing. Python standard library only.

    ./mini_spike.py scan                       find Minis (advertises the Gen 3 service)
    ./mini_spike.py pair AA:BB:CC:DD:EE:FF     pair + trust + connect (accept the prompt if asked)
    ./mini_spike.py info MAC                   read SYSTEM_INFO, STATE, temperature, timer, setpoint
    ./mini_spike.py clock MAC                  sync the device clock (do this after connecting)
    ./mini_spike.py start MAC 60 [TIMER_S]     start cooking at 60 °C (device unit!), optional timer
    ./mini_spike.py setpoint MAC 55            change setpoint (device unit)
    ./mini_spike.py stop MAC
    ./mini_spike.py raw MAC STATE '{"command":"stop"}'   write any JSON to any characteristic
    ./mini_spike.py log MAC run1               poll every 2 s -> run1.csv + run1.capture

Exploring what else the cooker offers (read-only; see "GATT exploration" in docs/protocols/mini.md):

    ./mini_spike.py gatt MAC [--json F]        list every service/characteristic BlueZ discovered
    ./mini_spike.py gatt MAC --read            ...and read the Anova and standard ones
    ./mini_spike.py gatt MAC --read-unknown    ...and also unknown vendor ones (never firmware-update ones)
    ./mini_spike.py watch MAC 120 [--unknown]  subscribe to notifications for 120 s and print them

`.capture` files use the RecordingLink format (millis R|W|w uuid base64) and can be dropped
into core/src/test/resources/captures/ as replay fixtures.
"""
import base64
import csv
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime, timezone

SERVICE = "910772a8-a5e7-49a7-bc6d-701e9a783a5c"
CHARS = {
    "SET_TEMPERATURE": "0f5639f7-3c4e-47d0-9496-0672c89ea48a",
    "CURRENT_TEMPERATURE": "6ffdca46-d6a8-4fb2-8fd9-c6330f1939e3",
    "TIMER": "a2b179f8-944e-436f-a246-c66caaf7061f",
    "STATE": "54e53c60-367a-4783-a5c1-b1770c54142b",
    "SET_CLOCK": "d8a89692-cae8-4b74-96e3-0b99d3637793",
    "SYSTEM_INFO": "153c9432-7c83-4b88-9252-7588229d5473",
}
ADAPTER = "/org/bluez/hci0"

# Firmware-update services. Nothing in this tool reads, writes or subscribes to anything in them:
# a stray write to a DFU control point can put a device into its bootloader.
DANGEROUS_SERVICES = {
    "0000fe59-0000-1000-8000-00805f9b34fb": "Nordic Secure DFU",
    "00001530-1212-efde-1523-785feabcd123": "Nordic legacy DFU",
    "8d53dc1d-1db7-4cd3-868b-8a527460aa84": "MCUmgr SMP (firmware update)",
    "f000ffc0-0451-4000-b000-000000000000": "TI OAD (firmware update)",
    "1d14d6ee-fd63-4fa1-bfa4-8f47b42119f0": "Silicon Labs OTA",
    "0000fef5-0000-1000-8000-00805f9b34fb": "Dialog SUOTA",
    "00060000-f8ce-11e4-abf4-0002a5d5c51b": "Cypress OTA",
}
STANDARD_SERVICES = {"1800": "GAP", "1801": "GATT", "180a": "Device Information", "180f": "Battery"}


def classify(service_uuid):
    """'anova', 'standard', 'dangerous' or 'unknown' for a service UUID."""
    u = service_uuid.lower()
    if u == SERVICE:
        return "anova"
    if u in DANGEROUS_SERVICES:
        return "dangerous"
    if u.startswith("0000") and u.endswith("-0000-1000-8000-00805f9b34fb") and u[4:8] in STANDARD_SERVICES:
        return "standard"
    return "unknown"


# The only characteristics this tool will ever write a value to. Everything else, including the
# undocumented characteristics inside the Anova service, is never written.
WRITABLE = {CHARS["SET_TEMPERATURE"], CHARS["STATE"], CHARS["SET_CLOCK"]}


def may_touch(service_uuid, unknown_allowed, char_uuid=None):
    """Whether gatt --read / watch may read or subscribe to a characteristic.

    Decided per characteristic: the Anova service also holds characteristics Anova doesn't
    document, and those count as unknown. Firmware-update services are never touched."""
    kind = classify(service_uuid)
    if kind == "dangerous":
        return False
    if kind == "anova" and char_uuid is not None and char_uuid.lower() not in CHARS.values():
        return unknown_allowed
    return kind in ("anova", "standard") or (kind == "unknown" and unknown_allowed)


def busctl(*args):
    out = subprocess.run(["busctl", "--json=short", *args], check=True, capture_output=True, text=True).stdout
    return json.loads(out) if out.strip() else None


DEVICE_PROPS = ("Address", "Name", "Alias", "UUIDs", "Paired", "RSSI", "ServicesResolved")


def props(path, iface, names=()):
    """Properties of one interface, as {name: {"type", "data"}}. Falls back to one property at a time
    when GetAll can't be rendered as JSON; properties that can't be read are left out."""
    try:
        return busctl("call", "org.bluez", path, "org.freedesktop.DBus.Properties", "GetAll", "s", iface)["data"][0]
    except subprocess.CalledProcessError:
        out = {}
        for n in names:
            try:
                out[n] = busctl("get-property", "org.bluez", path, iface, n)
            except subprocess.CalledProcessError:
                pass
        return out


def objects():
    """BlueZ device, service and characteristic objects, shaped like GetManagedObjects.

    Built one object at a time: busctl (systemd 257) can't render the full GetManagedObjects reply as
    JSON ("Failed to create new json object"), because Device1.ManufacturerData is an integer-keyed dict."""
    paths = subprocess.run(["busctl", "tree", "--list", "org.bluez"], check=True, capture_output=True, text=True).stdout.split()
    out = {}
    for p in paths:
        if not p.startswith(ADAPTER + "/dev_"):
            continue
        leaf = p.rsplit("/", 1)[1]
        if leaf.startswith("dev_"):
            out[p] = {"org.bluez.Device1": props(p, "org.bluez.Device1", DEVICE_PROPS)}
        elif leaf.startswith("service"):
            out[p] = {"org.bluez.GattService1": props(p, "org.bluez.GattService1")}
        elif leaf.startswith("char"):
            out[p] = {"org.bluez.GattCharacteristic1": props(p, "org.bluez.GattCharacteristic1")}
    return out


def dev_path(mac):
    return f"{ADAPTER}/dev_{mac.upper().replace(':', '_')}"


def char_path(mac, name):
    want = CHARS[name]
    prefix = dev_path(mac) + "/"
    for path, ifaces in objects().items():
        c = ifaces.get("org.bluez.GattCharacteristic1")
        if c and path.startswith(prefix) and c["UUID"]["data"].lower() == want:
            return path
    sys.exit(f"{name} not found on {mac}: is it connected and are services resolved? (./mini_spike.py pair {mac})")


def read_raw(mac, name):
    data = busctl("call", "org.bluez", char_path(mac, name), "org.bluez.GattCharacteristic1", "ReadValue", "a{sv}", "0")
    return bytes(data["data"][0])


def decode(raw):
    try:
        return json.loads(base64.b64decode(raw).decode("utf-8"))
    except Exception:
        return {"_undecodable": raw.hex()}


def write_json(mac, name, obj, response=False):
    if CHARS.get(name) not in WRITABLE:
        sys.exit(f"refusing to write {name}: only {sorted(k for k, v in CHARS.items() if v in WRITABLE)} are writable")
    raw = base64.b64encode(json.dumps(obj, separators=(",", ":")).encode("utf-8"))
    args = ["call", "org.bluez", char_path(mac, name), "org.bluez.GattCharacteristic1", "WriteValue",
            "aya{sv}", str(len(raw)), *map(str, raw), "1", "type", "s", "request" if response else "command"]
    busctl(*args)
    return raw


def gatt_table(mac):
    """Services and characteristics BlueZ discovered for the device (its local cache: no radio traffic)."""
    prefix = dev_path(mac) + "/"
    objs = objects()
    services, chars = {}, []
    for path, ifaces in objs.items():
        if path.startswith(prefix) and "org.bluez.GattService1" in ifaces:
            services[path] = ifaces["org.bluez.GattService1"]["UUID"]["data"].lower()
    for path, ifaces in sorted(objs.items()):
        c = ifaces.get("org.bluez.GattCharacteristic1")
        if not c or not path.startswith(prefix):
            continue
        service_path = c["Service"]["data"]
        # BlueZ's object path and Handle property give the declaration handle; the value handle (what
        # appears on the air, e.g. in a phone's snoop log) is the next one. Verified on the Mini: BlueZ
        # char0021 / Handle 0x21 is SET_TEMPERATURE, whose value the official app reads at 0x0022.
        handle = c.get("Handle", {}).get("data")
        decl = handle or (int(path.rsplit("char", 1)[1], 16) if "char" in path.rsplit("/", 1)[1] else None)
        chars.append({
            "path": path,
            "uuid": c["UUID"]["data"].lower(),
            "service": services.get(service_path, "?"),
            "flags": c.get("Flags", {}).get("data", []),
            "value_handle": decl + 1 if decl is not None else None,
        })
    return services, chars


def cmd_gatt(mac, read=False, read_unknown=False, json_path=None):
    services, chars = gatt_table(mac)
    if not chars:
        sys.exit(f"No characteristics known for {mac}. Connect first: ./mini_spike.py pair {mac}")
    names = {v: k for k, v in CHARS.items()}
    for svc in sorted(set(services.values())):
        kind = classify(svc)
        label = DANGEROUS_SERVICES.get(svc, STANDARD_SERVICES.get(svc[4:8], "")) if kind != "anova" else "Anova Mini"
        print(f"service {svc}  [{kind}] {label}")
        for c in (c for c in chars if c["service"] == svc):
            known = names.get(c["uuid"], "")
            print(f"    handle 0x{c['value_handle'] or 0:04x}  {c['uuid']}  {','.join(c['flags']):40} {known}")
            if not (read or read_unknown) or "read" not in c["flags"] or not may_touch(svc, read_unknown, c["uuid"]):
                continue
            try:
                raw = bytes(busctl("call", "org.bluez", c["path"], "org.bluez.GattCharacteristic1", "ReadValue", "a{sv}", "0")["data"][0])
                print(f"        = {raw.hex()}  {decode(raw)}")
            except subprocess.CalledProcessError as e:
                print(f"        read failed: {e.stderr.strip()}")
    if json_path:
        with open(json_path, "w") as f:
            json.dump({"device": mac, "services": sorted(set(services.values())), "characteristics": chars}, f, indent=1)
        print(f"wrote {json_path} (use with btsnoop_att.py --gatt)")


def parse_gdbus_line(line):
    """(object path, value bytes) from a `gdbus monitor` PropertiesChanged line with a Value, else None."""
    m = re.match(r"(/org/bluez/\S+): org\.freedesktop\.DBus\.Properties\.PropertiesChanged \('org\.bluez\.GattCharacteristic1', \{.*'Value': <(.*?)>", line)
    if not m:
        return None
    raw = m.group(2)
    if raw.startswith("@ay []") or raw == "[]":
        return m.group(1), b""
    return m.group(1), bytes(int(x, 16) for x in re.findall(r"0x([0-9a-f]{2})", raw))


def cmd_watch(mac, seconds, unknown=False):
    """Subscribe to every notifying characteristic (outside firmware-update services) and print values."""
    _, chars = gatt_table(mac)
    targets = [c for c in chars if ("notify" in c["flags"] or "indicate" in c["flags"]) and may_touch(c["service"], unknown, c["uuid"])]
    if not targets:
        sys.exit("No notifying characteristics (outside firmware-update services). Try --unknown, or nothing notifies.")
    names = {v: k for k, v in CHARS.items()}
    by_path = {c["path"]: c for c in targets}
    mon = subprocess.Popen(["gdbus", "monitor", "--system", "--dest", "org.bluez", "--object-path", dev_path(mac)],
                           stdout=subprocess.PIPE, text=True)
    started = []
    try:
        for c in targets:
            try:
                busctl("call", "org.bluez", c["path"], "org.bluez.GattCharacteristic1", "StartNotify")
                started.append(c)
                print(f"subscribed 0x{c['value_handle'] or 0:04x} {c['uuid']} {names.get(c['uuid'], '')}")
            except subprocess.CalledProcessError as e:
                print(f"could not subscribe {c['uuid']}: {e.stderr.strip()}")
        end = time.time() + float(seconds)
        os.set_blocking(mon.stdout.fileno(), False)
        while time.time() < end:
            line = mon.stdout.readline()
            if not line:
                time.sleep(0.05)
                continue
            hit = parse_gdbus_line(line)
            if hit and hit[0] in by_path:
                c = by_path[hit[0]]
                print(f"{time.strftime('%H:%M:%S')} 0x{c['value_handle'] or 0:04x} {names.get(c['uuid'], c['uuid'])}: {hit[1].hex()}  {decode(hit[1])}")
    finally:
        for c in started:
            subprocess.run(["busctl", "call", "org.bluez", c["path"], "org.bluez.GattCharacteristic1", "StopNotify"], check=False)
        mon.terminate()


def cmd_scan(secs=10):
    # BlueZ ends a discovery when the D-Bus client that started it goes away, so a one-shot
    # `busctl call StartDiscovery` finds nothing. Keep bluetoothctl open for the whole scan instead.
    bt = subprocess.Popen(["bluetoothctl"], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, text=True)
    bt.stdin.write("scan on\n")
    bt.stdin.flush()
    time.sleep(float(secs))
    found_objects = objects()
    bt.communicate("scan off\nquit\n", timeout=10)
    found = False
    for path, ifaces in found_objects.items():
        d = ifaces.get("org.bluez.Device1")
        if not d:
            continue
        uuids = [u.lower() for u in d.get("UUIDs", {}).get("data", [])]
        name = d.get("Name", d.get("Alias", {})).get("data", "?")
        if not d.get("Address"):
            continue
        if SERVICE in uuids or "anova" in name.lower():
            found = True
            print(f'{d["Address"]["data"]}  {name}  RSSI={d.get("RSSI", {}).get("data", "?")}  paired={d["Paired"]["data"]}')
    if not found:
        print("No Mini seen. Power it on, keep it close, and make sure the phone app is not connected to it.")


def cmd_pair(mac):
    # bluetoothctl registers a default agent in single-command mode, so pairing prompts work.
    for step in (["pair", mac], ["trust", mac], ["connect", mac]):
        subprocess.run(["bluetoothctl", "--timeout", "30", *step], check=False)
    for _ in range(30):
        props = objects().get(dev_path(mac), {}).get("org.bluez.Device1", {})
        if props.get("ServicesResolved", {}).get("data"):
            print("Connected, services resolved.")
            return
        time.sleep(1)
    print("Not resolved yet; try `bluetoothctl connect` again.")


def cmd_info(mac):
    for name in ("SYSTEM_INFO", "STATE", "CURRENT_TEMPERATURE", "TIMER", "SET_TEMPERATURE"):
        try:
            print(f"{name:20} {json.dumps(decode(read_raw(mac, name)))}")
        except subprocess.CalledProcessError as e:
            print(f"{name:20} read failed: {e.stderr.strip()}")


def cmd_clock(mac):
    now = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    write_json(mac, "SET_CLOCK", {"currentTime": now}, response=True)
    print("clock set to", now)


def cmd_log(mac, stem, interval=2.0):
    """Poll until Ctrl-C. Do heat-up / coast-down runs with water only (see docs/protocols/mini.md)."""
    cmd_clock(mac)
    t0 = time.time()
    with open(f"{stem}.csv", "w", newline="") as fcsv, open(f"{stem}.capture", "w") as fcap:
        w = csv.writer(fcsv)
        w.writerow(["seconds", "water_c", "state", "unit", "setpoint", "timer"])
        try:
            while True:
                row = {}
                for name in ("STATE", "CURRENT_TEMPERATURE", "TIMER", "SET_TEMPERATURE"):
                    try:
                        raw = read_raw(mac, name)
                    except subprocess.CalledProcessError as e:
                        print("read failed:", e.stderr.strip())
                        continue
                    fcap.write(f"{int(time.time() * 1000)} R {CHARS[name]} {base64.b64encode(raw).decode()}\n")
                    row[name] = decode(raw)
                st, tp, tm, sp = (row.get(k, {}) for k in ("STATE", "CURRENT_TEMPERATURE", "TIMER", "SET_TEMPERATURE"))
                secs = round(time.time() - t0, 1)
                # The Mini reports {"mode": ...}; Anova's reference code calls it "state".
                state = st.get("mode", st.get("state"))
                w.writerow([secs, tp.get("current"), state, st.get("temperatureUnit"), sp.get("setpoint"), json.dumps(tm)])
                fcsv.flush()
                fcap.flush()
                print(f"{secs:8.0f}s  water={tp.get('current')}  state={state}  setpoint={sp.get('setpoint')}  timer={tm}")
                time.sleep(interval)
        except KeyboardInterrupt:
            print(f"\nwrote {stem}.csv and {stem}.capture")


def main(argv):
    if len(argv) < 2:
        sys.exit(__doc__)
    cmd, args = argv[1], argv[2:]
    if cmd == "scan":
        cmd_scan(*args)
    elif cmd == "pair":
        cmd_pair(args[0])
    elif cmd == "info":
        cmd_info(args[0])
    elif cmd == "clock":
        cmd_clock(args[0])
    elif cmd == "start":
        timer = int(args[2]) if len(args) > 2 else 0
        print(write_json(args[0], "STATE", {"command": "start", "payload": {
            "setpoint": float(args[1]), "timer": timer, "cookableId": "openjoule", "cookableType": "recipe"}}))
    elif cmd == "setpoint":
        print(write_json(args[0], "SET_TEMPERATURE", {"setpoint": float(args[1])}))
    elif cmd == "stop":
        print(write_json(args[0], "STATE", {"command": "stop"}))
    elif cmd == "raw":
        print(write_json(args[0], args[1], json.loads(args[2]), response="--response" in args))
    elif cmd == "gatt":
        out = args[args.index("--json") + 1] if "--json" in args else None
        cmd_gatt(args[0], read="--read" in args, read_unknown="--read-unknown" in args, json_path=out)
    elif cmd == "watch":
        cmd_watch(args[0], args[1] if len(args) > 1 and not args[1].startswith("--") else 60, unknown="--unknown" in args)
    elif cmd == "log":
        cmd_log(args[0], args[1] if len(args) > 1 else "run", float(args[2]) if len(args) > 2 else 2.0)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
