#!/usr/bin/env python3
"""Fake raw-port (9100) printer: saves each job to OUTDIR/job-N.hbpl.

    tools/fake-printer.py OUTDIR [PORT]

The Android emulator reaches the host's 127.0.0.1 as 10.0.2.2.
"""
import os
import socket
import sys

out = sys.argv[1]
port = int(sys.argv[2]) if len(sys.argv) > 2 else 9100
stall = "--stall" in sys.argv     # accept connections but never read (wedged printer)
os.makedirs(out, exist_ok=True)
srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
srv.bind(("127.0.0.1", port))
srv.listen(4)
print(f"listening on 127.0.0.1:{port}{' (stall mode)' if stall else ''}", flush=True)
n = 0
held = []
while True:
    conn, peer = srv.accept()
    if stall:
        held.append(conn)
        print(f"stalling connection from {peer}", flush=True)
        continue
    with conn:
        data = bytearray()
        while True:
            chunk = conn.recv(65536)
            if not chunk:
                break
            data += chunk
    if not data:            # reachability probes connect and close
        print(f"probe from {peer}", flush=True)
        continue
    n += 1
    path = os.path.join(out, f"job-{n}.hbpl")
    with open(path, "wb") as f:
        f.write(data)
    print(f"job {n}: {len(data)} bytes from {peer} -> {path}", flush=True)
