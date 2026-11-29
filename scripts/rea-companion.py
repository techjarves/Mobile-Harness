#!/usr/bin/env python3
"""Serve static REA inspections to Mobile Harness on macOS or Linux."""
import argparse
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path, PurePosixPath
import re
import secrets
import shutil
import signal
import ssl
import stat
import subprocess
import tempfile
import threading
import time
import zipfile

MAX_INPUT = 256 * 1024 * 1024
MAX_OUTPUT = 8 * 1024 * 1024
TIMEOUT = 120
MODES = {
    "inventory": ("Artifact inventory", "inspect-artifact", ()),
    "android": ("Android APK", "inspect-android-package", ()),
    "javascript": ("JavaScript or Electron", "analyze-javascript-application",
                   ("--max-semantic-nodes", "10000", "--analysis-timeout-ms", "90000")),
    "macho": ("Mach-O metadata", "inspect-macho", ()),
    "managed": (".NET assembly", "inspect-managed-artifact", ()),
    "pe": ("Windows PE resources", "inspect-pe-resources", ()),
    "go": ("Go build metadata", "inspect-go-binary", ()),
    "rust": ("Rust dependency metadata", "inspect-rust-binary", ()),
    "wasm": ("WebAssembly", "inspect-wasm-artifact", ()),
    "sqlite": ("SQLite schema", "inspect-sqlite-database", ()),
    "firmware": ("Firmware region inventory", "inspect-firmware-regions", ()),
    "pcap": ("Packet capture summary", "inspect-pcap-capture", ()),
    "har": ("Browser network recording", "inspect-web-network-capture", ("har",)),
    "saz": ("Fiddler network recording", "inspect-web-network-capture", ("saz",)),
    "qlog": ("QUIC network recording", "inspect-web-network-capture", ("qlog",)),
}
PROVIDERS = {"android": "REA_JADX_MCP_JAR", "wasm": "REA_WABT_BIN_DIRECTORY",
             "firmware": "REA_BINWALK_COMMAND", "pcap": "REA_TSHARK_COMMAND"}


def extract_application(archive, destination):
    with zipfile.ZipFile(archive) as source:
        entries = source.infolist()
        if len(entries) > 12_000 or sum(entry.file_size for entry in entries) > MAX_INPUT:
            raise ValueError("The extracted application exceeds the size or file-count limit.")
        for entry in entries:
            relative = PurePosixPath(entry.filename)
            if (relative.is_absolute() or ".." in relative.parts or not relative.parts
                    or "\\" in entry.filename or stat.S_ISLNK(entry.external_attr >> 16)):
                raise ValueError("The ZIP contains an unsafe path or symbolic link.")
            output = destination.joinpath(*relative.parts)
            if entry.is_dir():
                output.mkdir(parents=True, exist_ok=True)
            else:
                output.parent.mkdir(parents=True, exist_ok=True)
                with source.open(entry) as incoming, output.open("xb") as outgoing:
                    shutil.copyfileobj(incoming, outgoing, 64 * 1024)


def run_rea(executable, env, mode, target, scratch):
    _, command, flags = MODES[mode]
    output = scratch / "evidence.json"
    with output.open("wb") as stdout, (scratch / "errors.log").open("wb") as stderr:
        process = subprocess.Popen(
            [executable, command, str(target), *flags, "--format", "json", "--full-output"],
            cwd=scratch, env=env, stdin=subprocess.DEVNULL, stdout=stdout, stderr=stderr,
            start_new_session=True,
        )
        try:
            deadline = time.monotonic() + TIMEOUT
            while process.poll() is None:
                if time.monotonic() >= deadline:
                    raise ValueError("REA exceeded the two-minute analysis limit.")
                if stdout.tell() + stderr.tell() > MAX_OUTPUT:
                    raise ValueError("REA exceeded the evidence size limit.")
                time.sleep(0.05)
        finally:
            if process.poll() is None:
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                process.wait()
        if stdout.tell() + stderr.tell() > MAX_OUTPUT:
            raise ValueError("REA exceeded the evidence size limit.")
    try:
        evidence = json.loads(output.read_bytes())
    except (ValueError, UnicodeError) as error:
        raise ValueError("REA returned no JSON evidence. Check the companion's provider setup.") from error
    if process.returncode or not isinstance(evidence, dict) or evidence.get("ok") is False:
        detail = evidence.get("error", {}) if isinstance(evidence, dict) else {}
        message = detail.get("message") if isinstance(detail, dict) else None
        raise ValueError(str(message or "REA could not analyze this target.")[:400])
    return evidence


def make_handler(executable, token, version, available, env):
    jobs = threading.BoundedSemaphore(1)

    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(35)
            super().setup()

        def log_message(self, _format, *args):
            pass

        def reply(self, status, payload):
            body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def authorized(self):
            actual = self.headers.get("Authorization", "").encode()
            if hmac.compare_digest(actual, ("Bearer " + token).encode()):
                return True
            self.reply(401, {"error": "Check the REA pairing token."})
            return False

        def do_GET(self):
            if not self.authorized():
                return
            if self.path != "/v1/capabilities":
                self.reply(404, {"error": "Unknown REA endpoint."})
                return
            self.reply(200, {
                "protocol": 1, "reaVersion": version, "maxInputBytes": MAX_INPUT,
                "modes": [{"id": mode, "label": MODES[mode][0]} for mode in available],
            })

        def do_POST(self):
            if not self.authorized():
                return
            mode = self.path.removeprefix("/v1/analyze/")
            if self.path == mode or mode not in available:
                self.reply(404, {"error": "This analysis is unavailable on the paired companion."})
                return
            try:
                size = int(self.headers.get("Content-Length", ""))
                if not 0 < size <= MAX_INPUT:
                    raise ValueError()
            except ValueError:
                self.reply(413, {"error": "Choose a non-empty file under 256 MiB."})
                return
            if not jobs.acquire(blocking=False):
                self.reply(429, {"error": "The REA companion is already analyzing a target."})
                return
            try:
                self.inspect(mode, size)
            except (BrokenPipeError, ConnectionResetError):
                pass
            except (ValueError, OSError, zipfile.BadZipFile) as error:
                message = str(error) if isinstance(error, ValueError) else "The companion could not read or process the target."
                self.reply(422, {"error": message})
            finally:
                jobs.release()

        def inspect(self, mode, size):
            with tempfile.TemporaryDirectory(prefix="mh-rea-") as directory:
                scratch = Path(directory)
                suffix = self.headers.get("X-Artifact-Extension", "").lower()
                suffix = suffix if re.fullmatch(r"[a-z0-9]{1,16}", suffix) else "bin"
                target = scratch / ("artifact." + suffix)
                digest = hashlib.sha256()
                deadline = time.monotonic() + TIMEOUT
                with target.open("wb") as staged:
                    while size:
                        if time.monotonic() >= deadline:
                            raise ValueError("The upload exceeded the two-minute limit.")
                        chunk = self.rfile.read1(min(size, 64 * 1024))
                        if not chunk:
                            raise ValueError("Upload ended before the file was complete.")
                        staged.write(chunk)
                        digest.update(chunk)
                        size -= len(chunk)
                if mode == "javascript" and suffix in {"zip", "js", "mjs", "cjs", "jsx", "ts", "tsx"}:
                    application = scratch / "application"
                    application.mkdir()
                    if suffix == "zip":
                        extract_application(target, application)
                    else:
                        target.rename(application / target.name)
                    target = application
                evidence = run_rea(executable, env, mode, target, scratch)
                self.reply(200, {
                    "mode": mode, "reaVersion": version,
                    "uploadSha256": digest.hexdigest(), "evidence": evidence,
                })

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--rea", default="rea", help="Path to the trusted REA executable")
    parser.add_argument("--cert", help="TLS certificate chain in PEM format")
    parser.add_argument("--key", help="TLS private key in PEM format")
    args = parser.parse_args()
    if bool(args.cert) != bool(args.key) or (args.host != "127.0.0.1" and not args.cert):
        parser.error("Non-loopback listeners require both --cert and --key.")
    executable = shutil.which(args.rea)
    if not executable:
        parser.error("Install REA or pass its executable via --rea.")
    executable = os.path.abspath(executable)
    token = os.environ.get("MH_REA_TOKEN") or secrets.token_urlsafe(24)
    if len(token) < 24 or not re.fullmatch(r"[A-Za-z0-9_-]+", token):
        parser.error("MH_REA_TOKEN must contain at least 24 letters, digits, hyphens or underscores.")
    env = {key: value for key, value in os.environ.items()
           if key in {"HOME", "PATH", "JAVA_HOME", "LANG", "LC_ALL", "TMPDIR"} or key.startswith("REA_")}
    version = subprocess.check_output([executable, "--version"], env=env, text=True, timeout=10).strip()
    help_text = subprocess.check_output([executable, "--help"], env=env, text=True, timeout=10)
    commands = set(re.findall(r"^\s{2}(\S+)\s{2,}", help_text, flags=re.MULTILINE))
    available = [mode for mode, (_, command, _) in MODES.items()
                 if command in commands and (mode not in PROVIDERS or env.get(PROVIDERS[mode]))]
    with ThreadingHTTPServer((args.host, args.port), make_handler(executable, token, version, available, env)) as server:
        if args.cert:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(args.cert, args.key)
            server.socket = tls.wrap_socket(server.socket, server_side=True)
        scheme = "https" if args.cert else "http"
        print(f"REA {version} companion on {scheme}://{args.host}:{server.server_port}", flush=True)
        if not os.environ.get("MH_REA_TOKEN"):
            print(f"Pairing token: {token}", flush=True)
        print("Available analyses:", ", ".join(available), flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
