# SPDX-License-Identifier: MIT
"""Exercise the reference listener's key-file, early length check and nonce source."""
import hashlib
import hmac
import os
from pathlib import Path
import select
import socket
import struct
import subprocess
import sys
import tempfile


def hello(port, secret, client_nonce):
    header = struct.pack(">4sBBHII", b"PCE1", 1, 0, 1, 0, 32)
    data = header + client_nonce
    with socket.create_connection(("127.0.0.1", port), timeout=2) as connection:
        connection.sendall(data + hmac.digest(secret, data, hashlib.sha256))
        with connection.makefile("rb") as stream:
            reply = stream.read(260)
    assert len(reply) == 260 and reply[:16] == struct.pack(">4sBBHII", b"PCE1", 1, 1, 1, 0, 212)
    server_nonce = reply[20:52]
    session_key = hmac.digest(secret, b"PhotographerExtension/v1/session" + client_nonce + server_nonce, "sha256")
    assert hmac.compare_digest(reply[-32:], hmac.digest(session_key, reply[:-32], "sha256"))
    assert reply[16:20] == bytes(4)
    return server_nonce


def main():
    executable = sys.argv[1]
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp, "key")
        path.touch(mode=0o600)
        args = [executable, "--port", "0", "--key-file", str(path)]
        path.write_bytes(os.urandom(33))
        bad_key = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=3)
        assert bad_key.returncode != 0 and not bad_key.stdout, "invalid key accepted"
        key = os.urandom(32)
        path.write_bytes(key)
        with subprocess.Popen(args, stdout=subprocess.PIPE) as server:
            try:
                assert select.select([server.stdout], [], [], 5)[0], "no port announcement"
                prefix, port = server.stdout.readline().strip().split(b"=")
                assert prefix == b"PCE_PORT"
                port = int(port)
                with socket.create_connection(("127.0.0.1", port), timeout=2) as connection:
                    connection.sendall(struct.pack(">4sBBHII", b"PCE1", 1, 0, 1, 0, 4097))
                    assert connection.recv(1) == b"", "oversized header accepted"
                client_nonce = os.urandom(32)
                assert hello(port, key, client_nonce) != hello(port, key, client_nonce), "server nonce reused"
            finally:
                server.terminate()
                server.wait(timeout=3)
    print("Listener key-file, frame length and fresh authenticated handshakes passed.")


if __name__ == "__main__":
    main()
