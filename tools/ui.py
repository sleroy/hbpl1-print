#!/usr/bin/env python3
"""Tiny adb UI driver for the end-to-end print test.

    ui.py dump                     list visible text / resource ids with bounds
    ui.py tap <text-or-id-regex>   tap the first matching node's centre
    ui.py wait <regex> [secs]      wait until a node matches
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = os.environ.get("ADB", "adb")


def nodes():
    subprocess.run([ADB, "shell", "uiautomator", "dump", "/sdcard/ui.xml"],
                   check=True, capture_output=True)
    xml = subprocess.run([ADB, "exec-out", "cat", "/sdcard/ui.xml"],
                         check=True, capture_output=True).stdout
    for n in ET.fromstring(xml).iter("node"):
        b = [int(v) for v in re.findall(r"\d+", n.get("bounds", ""))]
        if len(b) == 4:
            yield n, b


def find(pattern):
    rx = re.compile(pattern, re.I)
    for n, b in nodes():
        for attr in ("text", "content-desc", "resource-id"):
            if n.get(attr) and rx.search(n.get(attr)):
                return n, b
    return None, None


def main():
    cmd = sys.argv[1]
    if cmd == "dump":
        for n, b in nodes():
            t = n.get("text") or n.get("content-desc") or ""
            rid = n.get("resource-id") or ""
            if t or rid:
                print(f"{b} {n.get('class').split('.')[-1]:14} id={rid.split('/')[-1]:18} {t!r}")
    elif cmd == "tap":
        n, b = find(sys.argv[2])
        if n is None:
            sys.exit(f"not found: {sys.argv[2]}")
        x, y = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
        subprocess.run([ADB, "shell", "input", "tap", str(x), str(y)], check=True)
        print(f"tapped {sys.argv[2]!r} at {x},{y}")
    elif cmd == "wait":
        deadline = time.time() + float(sys.argv[3] if len(sys.argv) > 3 else 20)
        while time.time() < deadline:
            if find(sys.argv[2])[0] is not None:
                print(f"found {sys.argv[2]!r}")
                return
            time.sleep(1)
        sys.exit(f"timeout waiting for {sys.argv[2]}")


if __name__ == "__main__":
    main()
