#!/usr/bin/env python3
"""
Casper-S9-HUD test sender (pure Python 3 stdlib).

Streams high-rate UDP telemetry (10-20+ Hz) with sequence numbers and optional
out-of-order injection, while sending album art once over TCP NDJSON (or HTTP POST /media)
and re-selecting the same track_id WITHOUT art_b64 to verify S9 cache hit.
"""

import argparse
import base64
import hashlib
import json
import socket
import struct
import threading
import time
import urllib.request
import zlib


def make_png_bytes(width: int, height: int, pattern: int) -> bytes:
    """Generate a crisp RGB PNG entirely in Python stdlib (no Pillow needed)."""
    rows = []
    for y in range(height):
        row = bytearray([0])  # filter type 0 (None)
        for x in range(width):
            if pattern == 0:
                # Cyan-blue electric gradient with diagonal stripe
                r = int(20 + 60 * (x / width))
                g = int(120 + 115 * (y / height))
                b = int(200 + 55 * ((x + y) / (width + height)))
                if abs((x - y)) < 14:
                    r, g, b = 230, 250, 255
            elif pattern == 1:
                # Warm amber/coral concentric rings
                dx = x - width / 2
                dy = y - height / 2
                dist = (dx * dx + dy * dy) ** 0.5
                ring = int(dist / 10) % 2
                r = 255 if ring else 190
                g = int(140 * (1 - y / height)) + (50 if ring else 10)
                b = 45 if ring else 80
            else:
                # Emerald-violet checker waves
                wave = ((x // 16) + (y // 16)) % 2
                r = 40 if wave else 130
                g = 210 if wave else 70
                b = 150 if wave else 220
            row.extend((r, g, b))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(tag: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(tag + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")


def build_tracks(art_file: str | None = None):
    if art_file:
        with open(art_file, "rb") as f:
            png_bytes = f.read()
        tid = "file_" + hashlib.sha1(png_bytes).hexdigest()[:12]
        return [
            {"track_id": tid, "title": "Custom Test Art", "artist": "Local File", "png": png_bytes},
            {"track_id": "track_casper_02", "title": "Seoul Ring Road", "artist": "EV Drive", "png": make_png_bytes(128, 128, 1)},
        ]
    png1 = make_png_bytes(128, 128, 0)
    png2 = make_png_bytes(128, 128, 1)
    return [
        {
            "track_id": "sha1_" + hashlib.sha1(png1).hexdigest()[:12],
            "title": "밤의 드라이브 (Cache Test)",
            "artist": "Casper Electric",
            "png": png1,
        },
        {
            "track_id": "sha1_" + hashlib.sha1(png2).hexdigest()[:12],
            "title": "강변북로 Night Run",
            "artist": "HMG Audio",
            "png": png2,
        },
    ]


def send_media_tcp(host: str, port: int, payload: dict, timeout: float = 3.0) -> dict:
    raw = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
    with socket.create_connection((host, port), timeout=timeout) as sock:
        sock.settimeout(timeout)
        sock.sendall(raw)
        buf = b""
        while b"\n" not in buf:
            chunk = sock.recv(4096)
            if not chunk:
                break
            buf += chunk
    line = buf.decode("utf-8", errors="replace").strip()
    return json.loads(line) if line else {"ok": False, "error": "empty_response"}


def send_media_http(host: str, port: int, payload: dict, timeout: float = 3.0) -> dict:
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url=f"http://{host}:{port}/media",
        data=body,
        headers={"Content-Type": "application/json", "Content-Length": str(len(body))},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def send_media(host: str, port: int, track: dict, include_art: bool, use_http: bool) -> dict:
    payload = {
        "type": "media",
        "track_id": track["track_id"],
        "title": track["title"],
        "artist": track["artist"],
    }
    if include_art:
        payload["art_b64"] = base64.b64encode(track["png"]).decode("ascii")
    if use_http:
        return send_media_http(host, port, payload)
    return send_media_tcp(host, port, payload)


def telemetry_frame(seq: int, t: float) -> dict:
    # Smooth EV speed profile cycling 20 -> 108 -> 45 km/h
    cycle = t % 20.0
    if cycle < 8.0:
        speed = int(20 + (cycle / 8.0) * 88)
    elif cycle < 14.0:
        speed = int(108 - ((cycle - 8.0) / 6.0) * 63)
    else:
        speed = int(45 + ((cycle - 14.0) / 6.0) * 27)

    dirs = ["STRAIGHT", "RIGHT", "SLIGHT_RIGHT", "LEFT", "UTURN_LEFT", "ROUNDABOUT", "DEST"]
    dir_idx = int(t / 3.5) % len(dirs)
    dist_m = max(10, int(600 - ((t * 95) % 590)))

    cam_phase = t % 12.0
    if cam_phase < 7.0:
        cam_limit = 80 if cam_phase < 3.5 else 50
        cam_dist_m = max(20, int(500 - (cam_phase / 7.0) * 480))
        cam_section = cam_phase >= 3.5
    else:
        cam_limit = 0
        cam_dist_m = 0
        cam_section = False

    pkt = {
        "type": "telemetry",
        "seq": seq,
        "speed_kmh": speed,
        "dir": dirs[dir_idx],
        "dist_m": dist_m,
        "cam_limit": cam_limit,
        "cam_dist_m": cam_dist_m,
        "cam_section": cam_section,
    }
    if dist_m <= 280:
        pkt["lanes"] = [
            {"dirs": ["LEFT"], "rec": True},
            {"dirs": ["LEFT", "STRAIGHT"], "rec": True},
            {"dirs": ["STRAIGHT"], "rec": False},
            {"dirs": ["RIGHT"], "rec": False},
        ]
    return pkt


def run_sender(host: str, udp_port: int, tcp_port: int, hz: float, duration: float,
               inject_ooo: bool, use_http: bool, art_file: str | None = None) -> dict:
    tracks = build_tracks(art_file)
    udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    interval = 1.0 / max(1.0, hz)
    summary = {
        "udp_sent": 0,
        "ooo_injected": 0,
        "media_events": 0,
        "cache_hits": 0,
        "achieved_hz": 0.0,
    }

    proto = "HTTP POST" if use_http else "TCP NDJSON"
    print(f"=== Casper-S9-HUD Test Sender ===")
    print(f"Target   : {host} (UDP :{udp_port} | {proto} :{tcp_port})")
    print(f"Rate     : {hz:.1f} Hz | Duration: {duration:.1f}s | Inject OOO: {inject_ooo}")

    def try_media(label: str, track: dict, include_art: bool):
        nonlocal summary
        try:
            resp = send_media(host, tcp_port, track, include_art=include_art, use_http=use_http)
            summary["media_events"] += 1
            if not include_art and resp.get("from_cache"):
                summary["cache_hits"] += 1
            size_info = f"{len(track['png'])}B PNG" if include_art else "NO art_b64 (cache)"
            print(f"[MEDIA] {label}: id={track['track_id']} ({size_info}) -> {resp}")
        except Exception as exc:
            print(f"[MEDIA] {label} failed (non-blocking to UDP): {exc}")

    # Step 1: Send Track 1 WITH art_b64 once
    try_media("Track1 initial upload", tracks[0], include_art=True)

    start = time.monotonic()
    next_tick = start
    seq = 0
    sent_track2 = False
    sent_track1_cached = False

    while True:
        now = time.monotonic()
        elapsed = now - start
        if elapsed >= duration:
            break

        seq += 1
        pkt = telemetry_frame(seq, elapsed)
        udp.sendto(json.dumps(pkt, separators=(",", ":")).encode("utf-8"), (host, udp_port))
        summary["udp_sent"] += 1

        # Optional out-of-order stale packet (HUD must drop this!)
        if inject_ooo and seq > 10 and seq % 25 == 0:
            stale = dict(pkt, seq=seq - 5, speed_kmh=299, dir="SHARP_LEFT")
            udp.sendto(json.dumps(stale, separators=(",", ":")).encode("utf-8"), (host, udp_port))
            summary["ooo_injected"] += 1
            print(f"[OOO]   Injected stale seq={stale['seq']} (speed=299) after seq={seq} -> HUD must drop")

        # Mid-stream track switch WITH art_b64
        if not sent_track2 and elapsed >= duration * 0.35:
            sent_track2 = True
            try_media("Track2 initial upload", tracks[1], include_art=True)

        # Late-stream switch back to Track 1 WITHOUT art_b64 (verifies cache hit!)
        if not sent_track1_cached and elapsed >= duration * 0.70:
            sent_track1_cached = True
            try_media("Track1 cache-hit switch", tracks[0], include_art=False)

        if seq % max(1, int(hz)) == 0:
            print(
                f"[UDP]   seq={seq:4d} speed={pkt['speed_kmh']:3d} km/h "
                f"dir={pkt['dir']:<12s} dist={pkt['dist_m']:3d}m cam={pkt['cam_limit']}({pkt['cam_dist_m']}m)"
            )

        next_tick += interval
        sleep_s = next_tick - time.monotonic()
        if sleep_s > 0:
            time.sleep(sleep_s)

    total_elapsed = max(0.001, time.monotonic() - start)
    summary["achieved_hz"] = summary["udp_sent"] / total_elapsed
    udp.close()

    print("\n=== Summary ===")
    print(f"UDP sent     : {summary['udp_sent']} ({summary['achieved_hz']:.1f} Hz)")
    print(f"OOO injected : {summary['ooo_injected']}")
    print(f"Media sent   : {summary['media_events']} (cache hits: {summary['cache_hits']})")
    return summary


def run_self_test() -> int:
    """Spins up local mock UDP + TCP/HTTP listeners to verify sender & protocol contract."""
    print("=== Running Casper-S9-HUD sender self-test ===")

    for use_http in (False, True):
        received_udp = []
        dropped_ooo = 0
        last_seq = -1
        cache = {}
        stop_event = threading.Event()

        udp_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        udp_sock.bind(("127.0.0.1", 0))
        udp_sock.settimeout(0.2)
        udp_port = udp_sock.getsockname()[1]

        tcp_sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        tcp_sock.bind(("127.0.0.1", 0))
        tcp_sock.listen(8)
        tcp_sock.settimeout(0.2)
        tcp_port = tcp_sock.getsockname()[1]

        def udp_server():
            nonlocal last_seq, dropped_ooo
            while not stop_event.is_set():
                try:
                    data, _ = udp_sock.recvfrom(2048)
                except socket.timeout:
                    continue
                obj = json.loads(data.decode("utf-8"))
                assert obj["type"] == "telemetry"
                s = obj["seq"]
                if s <= last_seq:
                    dropped_ooo += 1
                    continue
                last_seq = s
                received_udp.append(obj)

        def tcp_server():
            while not stop_event.is_set():
                try:
                    conn, _ = tcp_sock.accept()
                except socket.timeout:
                    continue
                with conn:
                    conn.settimeout(2.0)
                    raw = b""
                    while True:
                        chunk = conn.recv(65536)
                        if not chunk:
                            break
                        raw += chunk
                        if use_http and b"\r\n\r\n" in raw:
                            head, body = raw.split(b"\r\n\r\n", 1)
                            cl = 0
                            for hline in head.decode("ascii").split("\r\n"):
                                if hline.lower().startswith("content-length:"):
                                    cl = int(hline.split(":", 1)[1].strip())
                            if len(body) >= cl:
                                obj = json.loads(body[:cl].decode("utf-8"))
                                break
                        elif not use_http and b"\n" in raw:
                            obj = json.loads(raw.split(b"\n", 1)[0].decode("utf-8"))
                            break
                    tid = obj["track_id"]
                    if obj.get("art_b64"):
                        png = base64.b64decode(obj["art_b64"])
                        assert png.startswith(b"\x89PNG"), "Invalid PNG artwork"
                        cache[tid] = png
                        from_cache = False
                    else:
                        from_cache = tid in cache
                    resp = json.dumps({
                        "ok": True,
                        "track_id": tid,
                        "art_cached": tid in cache,
                        "from_cache": from_cache,
                        "need_art": tid not in cache,
                    }).encode("utf-8")
                    if use_http:
                        conn.sendall(
                            b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                            + f"Content-Length: {len(resp)}\r\nConnection: close\r\n\r\n".encode("ascii")
                            + resp
                        )
                    else:
                        conn.sendall(resp + b"\n")

        t_udp = threading.Thread(target=udp_server, daemon=True)
        t_tcp = threading.Thread(target=tcp_server, daemon=True)
        t_udp.start()
        t_tcp.start()

        try:
            summary = run_sender(
                host="127.0.0.1",
                udp_port=udp_port,
                tcp_port=tcp_port,
                hz=20.0,
                duration=2.0,
                inject_ooo=True,
                use_http=use_http,
            )
            time.sleep(0.15)
        finally:
            stop_event.set()
            t_udp.join(timeout=1.0)
            t_tcp.join(timeout=1.0)
            udp_sock.close()
            tcp_sock.close()

        mode = "HTTP" if use_http else "TCP-NDJSON"
        assert summary["udp_sent"] >= 35, f"{mode}: expected >=35 UDP packets, got {summary['udp_sent']}"
        assert len(received_udp) >= 35, f"{mode}: mock receiver got {len(received_udp)}"
        assert summary["ooo_injected"] >= 1 and dropped_ooo == summary["ooo_injected"], (
            f"{mode}: OOO mismatch injected={summary['ooo_injected']} dropped={dropped_ooo}"
        )
        assert all(p["speed_kmh"] != 299 for p in received_udp), f"{mode}: stale OOO packet leaked!"
        assert summary["media_events"] == 3, f"{mode}: expected 3 media events, got {summary['media_events']}"
        assert summary["cache_hits"] == 1, f"{mode}: expected 1 cache hit, got {summary['cache_hits']}"
        print(f"[PASS] {mode} self-test verified: {len(received_udp)} valid UDP, {dropped_ooo} OOO dropped, 1 cache hit\n")

    print("=== ALL SELF-TESTS PASSED ===")
    return 0


def main():
    parser = argparse.ArgumentParser(description="Casper-S9-HUD UDP telemetry + TCP/HTTP album-art test sender")
    parser.add_argument("--host", default="127.0.0.1", help="Target Galaxy S9 IP address (default: 127.0.0.1)")
    parser.add_argument("--udp-port", type=int, default=50500, help="UDP telemetry port (default: 50500)")
    parser.add_argument("--tcp-port", type=int, default=50501, help="TCP/HTTP media port (default: 50501)")
    parser.add_argument("--hz", type=float, default=15.0, help="Telemetry send rate in Hz (default: 15.0)")
    parser.add_argument("--duration", type=float, default=20.0, help="Stream duration in seconds (default: 20.0)")
    parser.add_argument("--inject-ooo", action="store_true", help="Inject out-of-order stale seq packets")
    parser.add_argument("--http", action="store_true", help="Send media events via HTTP POST /media instead of NDJSON TCP")
    parser.add_argument("--art-file", default=None, help="Optional local PNG/JPEG path for Track 1 artwork")
    parser.add_argument("--self-test", action="store_true", help="Run loopback verification against mock receivers")
    args = parser.parse_args()

    if args.self_test:
        raise SystemExit(run_self_test())

    run_sender(
        host=args.host,
        udp_port=args.udp_port,
        tcp_port=args.tcp_port,
        hz=args.hz,
        duration=args.duration,
        inject_ooo=args.inject_ooo,
        use_http=args.http,
        art_file=args.art_file,
    )


if __name__ == "__main__":
    main()
