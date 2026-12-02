"""
Mobile Companion (aurora/mobile/): pairing (USB only, one phone, a key held
by the phone), signed requests, the server's security checks and API (real
servers on 127.0.0.1, free ports, HTTPS for the Wi-Fi listener), the home
Wi-Fi switch, the USB link (fake adb) and the bridge to AURORA. No network
beyond this PC's loopback, no microphone, no adb, no netsh.
"""

import base64
import hashlib
import http.client
import json
import secrets
import socket
import sqlite3
import ssl
import threading
import time
import urllib.parse
from datetime import datetime, timedelta

import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

# The real socket functions, kept before conftest's no_network guard replaces them, so these tests
# can reach their own servers, and only those: 127.0.0.1 on the ports they were given (never Ollama).
_REAL_CONNECT = socket.socket.connect
_REAL_CREATE = socket.create_connection
_ALLOWED_PORTS: set[int] = set()


@pytest.fixture(autouse=True)
def only_our_server(monkeypatch):
    def check(address):
        host, port = address[0], address[1]
        if host not in ("127.0.0.1", "localhost") or port not in _ALLOWED_PORTS:
            raise RuntimeError("Tests must not use the network; inject a fake client.")

    def connect(sock, address):
        check(address)
        return _REAL_CONNECT(sock, address)

    def create_connection(address, *args, **kwargs):
        check(address)
        return _REAL_CREATE(address, *args, **kwargs)

    monkeypatch.setattr(socket.socket, "connect", connect)
    monkeypatch.setattr(socket, "create_connection", create_connection)
    yield
    _ALLOWED_PORTS.clear()

from aurora.config import preferences, settings
from aurora.mobile import devices as devices_module, signing, tls
from aurora.mobile.devices import DeviceStore, PairingError
from aurora.mobile.network import DISCOVERY_QUESTION, parse_ssid
from aurora.mobile.server import MobileServer, host_allowed
from aurora.mobile.service import MobileService
from aurora.mobile.usb import UsbLink, parse_devices


class Phone:
    """Stands in for the AURORA app: an ECDSA P-256 key (on a real phone it lives in the Keystore)."""

    def __init__(self):
        self.key = ec.generate_private_key(ec.SECP256R1())
        self.public = base64.b64encode(self.key.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()

    def sign(self, method, path, body=b"", when=None, nonce=None):
        when = str(int(time.time() if when is None else when))
        nonce = nonce or secrets.token_urlsafe(12)
        signature = self.key.sign(signing.canonical(method, path, when, nonce, body), ec.ECDSA(hashes.SHA256()))
        return {"X-Aurora-Time": when, "X-Aurora-Nonce": nonce,
                "X-Aurora-Signature": base64.b64encode(signature).decode()}


@pytest.fixture
def phone():
    return Phone()


# --- Pairing and devices -----------------------------------------------------------------

def test_pairing_code_works_once(tmp_path, phone):
    store = DeviceStore(tmp_path / "m.db")
    code = store.new_code()
    assert len(code) == 8 and set(code) <= set(devices_module.CODE_ALPHABET)
    token, device = store.pair(code.lower()[:4] + " " + code[4:].lower(), "  Pixel   7 ", phone.public)
    assert device.name == "Pixel 7" and len(token) >= 40 and device.public_key == phone.public
    assert store.authenticate(token).name == "Pixel 7"
    assert store.authenticate("not-a-key") is None and store.authenticate(None) is None


def test_only_one_phone_can_be_paired(tmp_path, phone):
    store = DeviceStore(tmp_path / "m.db")
    code = store.new_code()
    store.pair(code, "Mine", phone.public)
    assert store.full
    with pytest.raises(PairingError, match="already paired"):
        store.new_code()                                                        # no code while paired
    with pytest.raises(PairingError):
        store.pair(code, "Second phone", Phone().public)
    store.remove(store.devices()[0].id)
    assert not store.full and store.new_code()                                  # disconnect, then pair again


def test_pairing_needs_a_phone_key(tmp_path):
    store = DeviceStore(tmp_path / "m.db")
    code = store.new_code()
    for bad in ("", "not base64!", base64.b64encode(b"garbage").decode()):
        with pytest.raises(PairingError, match="key"):
            store.pair(code, "Phone", bad)
    rsa_like = base64.b64encode(ec.generate_private_key(ec.SECP384R1()).public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)).decode()
    with pytest.raises(PairingError, match="P-256"):
        store.pair(code, "Phone", rsa_like)


def test_phones_without_a_key_are_disconnected(tmp_path):
    with sqlite3.connect(tmp_path / "m.db") as db:                              # a 0.45 database (web app)
        db.execute("""CREATE TABLE devices (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,
                      token_hash TEXT NOT NULL UNIQUE, created TEXT NOT NULL, last_seen TEXT,
                      allow_memories INTEGER NOT NULL DEFAULT 0, allow_actions INTEGER NOT NULL DEFAULT 0)""")
        db.execute("INSERT INTO devices (name, token_hash, created) VALUES ('Old', 'abc', '2026-11-14T09:00')")
    assert DeviceStore(tmp_path / "m.db").devices() == []


def test_only_a_hash_of_the_key_is_stored(tmp_path, phone):
    store = DeviceStore(tmp_path / "m.db")
    token, _ = store.pair(store.new_code(), "Phone", phone.public)
    with sqlite3.connect(tmp_path / "m.db") as db:
        dump = "\n".join(db.iterdump())
    assert token not in dump


def test_wrong_codes_withdraw_the_code(tmp_path, phone):
    store = DeviceStore(tmp_path / "m.db")
    code = store.new_code()
    for _ in range(devices_module.MAX_WRONG_CODES - 1):
        with pytest.raises(PairingError, match="isn't right"):
            store.pair("AAAAAAAA", "x", phone.public)
    with pytest.raises(PairingError, match="Too many"):
        store.pair("AAAAAAAA", "x", phone.public)
    with pytest.raises(PairingError):
        store.pair(code, "x", phone.public)                                     # even the right one now


def test_codes_expire(tmp_path, phone):
    now = [datetime(2026, 11, 14, 9, 0)]
    store = DeviceStore(tmp_path / "m.db", clock=lambda: now[0])
    code = store.new_code()
    now[0] += timedelta(minutes=devices_module.CODE_MINUTES, seconds=1)
    assert not store.code_active
    with pytest.raises(PairingError, match="no pairing code"):
        store.pair(code, "x", phone.public)


def test_permissions_disconnect_and_log(tmp_path, phone):
    store = DeviceStore(tmp_path / "m.db")
    token, device = store.pair(store.new_code(), "Phone", phone.public)
    assert not device.allow_memories and not device.allow_actions               # off until you allow them
    store.set_permissions(device.id, memories=True)
    assert store.authenticate(token).allow_memories and store.devices()[0].last_seen is not None
    store.remove(device.id)
    assert store.authenticate(token) is None and store.devices() == []
    assert [(d, w, o) for _, d, w, o in store.recent_log()] == [("Phone", "pair", "allowed")]


# --- Signatures ----------------------------------------------------------------------------

def _verify(phone_key, headers, method="POST", path="/api/chat", body=b'{"text":"hi"}', nonces=None, clock=time.time):
    signing.verify(phone_key, method, path, headers.get("X-Aurora-Time"), headers.get("X-Aurora-Nonce"),
                   headers.get("X-Aurora-Signature"), body, nonces or signing.NonceCache(), clock=clock)


def test_a_signed_request_is_accepted_once(phone):
    nonces = signing.NonceCache()
    headers = phone.sign("POST", "/api/chat", b'{"text":"hi"}')
    _verify(phone.public, headers, nonces=nonces)
    with pytest.raises(signing.SignatureError, match="already used"):
        _verify(phone.public, headers, nonces=nonces)                          # replayed


def test_signatures_from_another_key_or_for_other_content_fail(phone):
    headers = phone.sign("POST", "/api/chat", b'{"text":"hi"}')
    with pytest.raises(signing.SignatureError, match="paired phone"):
        _verify(Phone().public, headers)                                        # someone else's phone
    with pytest.raises(signing.SignatureError, match="paired phone"):
        _verify(phone.public, headers, body=b'{"text":"delete everything"}')    # changed on the way
    with pytest.raises(signing.SignatureError, match="paired phone"):
        _verify(phone.public, headers, path="/api/memories")


def test_old_or_unsigned_requests_fail(phone):
    old = phone.sign("POST", "/api/chat", b'{"text":"hi"}', when=time.time() - 600)
    with pytest.raises(signing.SignatureError, match="clock"):
        _verify(phone.public, old)
    with pytest.raises(signing.SignatureError, match="isn't signed"):
        _verify(phone.public, {})
    bad_nonce = phone.sign("POST", "/api/chat", b'{"text":"hi"}', nonce="x y")
    with pytest.raises(signing.SignatureError):
        _verify(phone.public, bad_nonce)


# --- Host check ------------------------------------------------------------------------------

@pytest.mark.parametrize("host,ok", [("127.0.0.1:8765", True), ("localhost", True), ("[::1]:8765", True),
                                     ("my-pc.tail1234.ts.net", True), ("evil.example.com", False),
                                     ("ts.net", False), ("127.0.0.1.evil.com", False), ("", False),
                                     ("my-pc.ts.net.evil.com", False), ("192.168.1.20:8766", False)])
def test_host_check(host, ok):
    assert host_allowed(host) is ok


def test_the_wifi_address_is_allowed_on_its_listener():
    assert host_allowed("192.168.1.20:8766", ("192.168.1.20",))
    assert not host_allowed("192.168.1.21:8766", ("192.168.1.20",))


# --- The server ----------------------------------------------------------------------------

class FakeBridge:
    def __init__(self):
        self.waiting = False
        self.said = []

    def chat(self, text, device):
        self.said.append((device, text))
        return {"reply": f"echo: {text}", "needs_confirmation": False, "sources": ""}

    def pending(self):
        return self.waiting

    def status(self):
        return {"ai": "idle", "model": "tinyllama", "cpu": 12.0, "ram": 80.0, "version": settings.VERSION}

    def history(self, limit):
        return [{"role": "user", "text": "hi"}, {"role": "assistant", "text": "hello"}]

    def briefing(self):
        return "Here's your briefing."

    def reminders(self):
        return [{"text": "call home", "due": "2026-11-14T18:00"}]

    def earlier_reminders(self):
        return [{"text": "test the phone", "due": "2026-11-14T14:49"}]

    def memories(self):
        return [{"value": "likes tea", "category": "Preference"}]


@pytest.fixture
def server(tmp_path):
    bridge = FakeBridge()
    server = MobileServer(bridge, DeviceStore(tmp_path / "m.db"), port=0,
                          connection=lambda: {"fingerprint": "ab" * 32, "wifi_port": 8766, "wifi_address": None})
    server.start()
    _ALLOWED_PORTS.add(server.port)
    server.fake = bridge
    yield server
    server.stop()


def call(server, method, path, body=None, token=None, host=None, raw=None, phone=None, connection=None,
         headers=None):
    connection = connection or http.client.HTTPConnection("127.0.0.1", server.port, timeout=10)
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else b"")
    sent = {"Host": host or f"127.0.0.1:{server.port}", "Content-Type": "application/json"}
    if token:
        sent["Authorization"] = f"Bearer {token}"
    if phone is not None:
        sent.update(phone.sign(method, path, data if method == "POST" else b""))
    sent.update(headers or {})
    connection.request(method, path, body=data if method == "POST" else None, headers=sent)
    response = connection.getresponse()
    payload = response.read()
    connection.close()
    try:
        return response.status, json.loads(payload), dict(response.getheaders())
    except ValueError:
        return response.status, payload, dict(response.getheaders())


def _paired(server, phone, name="Pixel"):
    code = server.store.new_code()
    status, data, _ = call(server, "POST", "/api/pair", {"code": code, "name": name, "public_key": phone.public})
    assert status == 200, data
    return data["token"]


def test_server_listens_on_this_pc_only(server):
    assert server._http.server_address[0] == "127.0.0.1"


def test_no_web_app_any_more(server):
    status, page, headers = call(server, "GET", "/")
    assert status == 200 and b"AURORA app" in page
    assert "default-src 'none'" in headers["Content-Security-Policy"] and headers["X-Frame-Options"] == "DENY"
    for path in ("/app.js", "/sw.js", "/../settings.py", "/aurora_memory.db"):
        assert call(server, "GET", path)[0] == 404


def test_other_host_names_are_refused(server, phone):
    assert call(server, "GET", "/", host="attacker.example")[0] == 403
    assert call(server, "POST", "/api/pair", {"code": "x"}, host="attacker.example")[0] == 403


def test_pairing_only_over_usb(server, phone):
    code = server.store.new_code()
    body = {"code": code, "name": "x", "public_key": phone.public}
    status, data, _ = call(server, "POST", "/api/pair", body, host="my-pc.tail1234.ts.net")     # via Tailscale
    assert status == 403 and "USB" in data["error"]
    status, data, _ = call(server, "POST", "/api/pair", body)
    assert status == 200 and data["fingerprint"] == "ab" * 32 and data["wifi_port"] == 8766


def test_api_needs_the_key_and_the_phones_signature(server, phone):
    for method, path in (("GET", "/api/status"), ("GET", "/api/history"), ("POST", "/api/chat"),
                         ("GET", "/api/today"), ("GET", "/api/memories")):
        status, data, _ = call(server, method, path, {"text": "hi"} if method == "POST" else None)
        assert status == 401 and "isn't paired" in data["error"]
    token = _paired(server, phone)
    status, data, _ = call(server, "GET", "/api/status", token=token)                      # copied key, no signature
    assert status == 401 and "isn't signed" in data["error"]
    status, data, _ = call(server, "GET", "/api/status", token=token, phone=Phone())       # another device's signature
    assert status == 401 and "paired phone" in data["error"]
    assert call(server, "GET", "/api/status", token="made-up", phone=phone)[0] == 401
    assert call(server, "GET", "/api/status", token=token, phone=phone)[1]["model"] == "tinyllama"
    assert server.fake.said == []
    assert any(o.startswith("refused: not signed") for _, _, _, o in server.store.recent_log())


def test_a_recorded_request_cant_be_replayed(server, phone):
    token = _paired(server, phone)
    headers = phone.sign("POST", "/api/chat", json.dumps({"text": "hi"}).encode())
    assert call(server, "POST", "/api/chat", {"text": "hi"}, token=token, headers=headers)[0] == 200
    status, data, _ = call(server, "POST", "/api/chat", {"text": "hi"}, token=token, headers=headers)
    assert status == 401 and "already used" in data["error"] and len(server.fake.said) == 1


def test_chat_today_history(server, phone):
    token = _paired(server, phone)
    status, data, _ = call(server, "POST", "/api/chat", {"text": "  what is 2 +   2 "}, token=token, phone=phone)
    assert status == 200 and data["reply"] == "echo: what is 2 + 2" and server.fake.said == [("Pixel", "what is 2 + 2")]
    assert call(server, "GET", "/api/history", token=token, phone=phone)[1]["messages"][1]["text"] == "hello"
    today = call(server, "GET", "/api/today", token=token, phone=phone)[1]
    assert today["briefing"].startswith("Here's") and today["reminders"][0]["text"] == "call home"
    assert today["earlier"][0]["text"] == "test the phone"
    assert call(server, "POST", "/api/chat", {"text": "   "}, token=token, phone=phone)[0] == 400
    assert call(server, "GET", "/api/connection", token=token, phone=phone)[1]["wifi_port"] == 8766


def test_memories_need_permission(server, phone):
    token = _paired(server, phone)
    status, data, _ = call(server, "GET", "/api/memories", token=token, phone=phone)
    assert status == 403 and "isn't allowed" in data["error"]
    server.store.set_permissions(server.store.devices()[0].id, memories=True)
    assert call(server, "GET", "/api/memories", token=token, phone=phone)[1]["memories"][0]["value"] == "likes tea"


def test_approving_actions_needs_permission(server, phone):
    token = _paired(server, phone)
    server.fake.waiting = True                       # AURORA asked "Shall I turn on the light?"
    status, data, _ = call(server, "POST", "/api/chat", {"text": "yes"}, token=token, phone=phone)
    assert status == 403 and "on the PC" in data["error"] and server.fake.said == []
    server.store.set_permissions(server.store.devices()[0].id, actions=True)
    assert call(server, "POST", "/api/chat", {"text": "yes"}, token=token, phone=phone)[0] == 200


def test_large_or_broken_bodies_are_refused(server, phone):
    token = _paired(server, phone)
    assert call(server, "POST", "/api/chat", token=token, raw=b"x" * (70 * 1024))[0] == 413
    assert call(server, "POST", "/api/chat", token=token, raw=b"{not json", phone=phone)[0] == 400
    assert call(server, "POST", "/api/chat", token=token, raw=b"[1, 2]", phone=phone)[0] == 400


def test_unpair_and_the_log_has_no_messages(server, phone):
    token = _paired(server, phone)
    call(server, "POST", "/api/chat", {"text": "my secret plans"}, token=token, phone=phone)
    assert call(server, "POST", "/api/unpair", token=token, phone=phone)[0] == 200
    assert call(server, "GET", "/api/status", token=token, phone=phone)[0] == 401
    log = server.store.recent_log()
    assert ("Pixel", "chat", "allowed") in [(d, w, o) for _, d, w, o in log]
    assert not any("secret" in w for _, _, w, _ in log)


# --- HTTPS for the Wi-Fi listener ------------------------------------------------------------

def _pinned(port, fingerprint):
    """Connects like the app: any certificate is offered, only the pinned one is accepted."""
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    connection = http.client.HTTPSConnection("127.0.0.1", port, timeout=10, context=context)
    connection.connect()
    seen = hashlib.sha256(connection.sock.getpeercert(binary_form=True)).hexdigest()
    assert seen == fingerprint
    return connection


def test_wifi_listener_uses_https_with_the_pinned_certificate(tmp_path, phone):
    cert, key = tls.paths(tmp_path / "m.db")
    tls.ensure_certificate(cert, key)
    fingerprint = tls.fingerprint(cert)
    tls.ensure_certificate(cert, key)
    assert tls.fingerprint(cert) == fingerprint                                 # made once, never replaced
    store = DeviceStore(tmp_path / "m.db")
    token, _ = store.pair(store.new_code(), "Pixel", phone.public)
    wifi = MobileServer(FakeBridge(), store, port=0, kind="wifi", tls=tls.server_context(cert, key))
    wifi.start()
    _ALLOWED_PORTS.add(wifi.port)
    try:
        status, data, _ = call(wifi, "GET", "/api/status", token=token, phone=phone,
                               connection=_pinned(wifi.port, fingerprint))
        assert status == 200 and data["model"] == "tinyllama"
        store.cancel_code()
        status, data, _ = call(wifi, "POST", "/api/pair", {"code": "x", "public_key": phone.public},
                               host="localhost", connection=_pinned(wifi.port, fingerprint))
        assert status == 403 and "USB" in data["error"]                         # never pair over Wi-Fi
        plain = http.client.HTTPConnection("127.0.0.1", wifi.port, timeout=5)
        with pytest.raises((http.client.HTTPException, OSError)):
            plain.request("GET", "/api/status", headers={"Host": "127.0.0.1"})
            plain.getresponse()
    finally:
        wifi.stop()


# --- Home Wi-Fi switching, discovery, USB ----------------------------------------------------

class FakeUsb:
    available, phones = False, []

    def start(self):
        pass

    def stop(self):
        pass


def test_wifi_listens_only_at_home(tmp_path):
    now_on = ["Cafe"]
    service = MobileService(FakeBridge(), DeviceStore(tmp_path / "m.db"), wifi=True, home_networks=["Home"],
                            ssid=lambda: now_on[0], address=lambda: "127.0.0.1", usb=FakeUsb(), check_seconds=0)
    service.start()
    _ALLOWED_PORTS.add(service.port)
    try:
        assert service.wifi is None and service.describe()["network"] == "Cafe" and not service.at_home
        now_on[0] = "Home"
        service.check_network()
        assert service.wifi is not None and service.wifi.tls is not None
        assert service.connection()["wifi_address"] == "127.0.0.1"
        assert service.connection()["fingerprint"] == service.fingerprint
        answer = _discover(service._discovery)
        assert answer["port"] == service.wifi.port and service.fingerprint.startswith(answer["fp"])
        service.set_wifi(False, ["Home"])
        assert service.wifi is None                                             # switched off
        service.set_wifi(True, ["Home"])
        now_on[0] = None
        service.check_network()
        assert service.wifi is None and service.connection()["wifi_address"] is None   # left home
    finally:
        service.stop()


def _discover(responder):
    port = responder._socket.getsockname()[1]
    probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    probe.settimeout(5)
    try:
        probe.sendto(DISCOVERY_QUESTION, ("127.0.0.1", port))
        return json.loads(probe.recvfrom(256)[0])
    finally:
        probe.close()


def test_parse_ssid():
    connected = "    Name                   : Wi-Fi\n    State                  : connected\n" \
                "    SSID                   : Home Net 5G\n    BSSID                  : aa:bb:cc:dd:ee:ff\n"
    assert parse_ssid(connected) == "Home Net 5G"
    assert parse_ssid(connected.replace(": connected", ": disconnected")) is None
    assert parse_ssid("") is None


def test_usb_link_reverses_each_new_phone():
    calls = []

    def run(command):
        calls.append(command[1:])
        if command[1:] == ["devices"]:
            return "List of devices attached\n7049e596\tdevice\nAAAA\tunauthorized\n\n"
        return "8765\n"

    link = UsbLink(8765, adb="adb.exe", run=run)
    assert link.check() == ["7049e596"]
    assert ["-s", "7049e596", "reverse", "tcp:8765", "tcp:8765"] in calls
    calls.clear()
    link.check()
    assert calls == [["devices"]]                                               # already linked: nothing more
    assert parse_devices("List of devices attached\n") == []
    assert UsbLink(8765, adb=None).check() == [] and not UsbLink(8765, adb=None).available


def test_home_networks_preference_is_checked():
    assert preferences._valid("mobile_home_networks", ["Home", "OPPO A5 2020"])
    assert not preferences._valid("mobile_home_networks", "Home")
    assert not preferences._valid("mobile_home_networks", [""])
    assert not preferences._valid("mobile_home_networks", ["x"] * 6)
    assert preferences.defaults()["mobile_home_networks"] == [] and preferences.defaults()["mobile_wifi"] is False


# --- The bridge to AURORA, and switching it on --------------------------------------------

@pytest.fixture(scope="module")
def qapp():
    pytest.importorskip("PySide6")
    from PySide6.QtWidgets import QApplication
    return QApplication.instance() or QApplication([])


@pytest.fixture
def backend(qapp, memory, tmp_path, monkeypatch):
    from aurora.brain.brain import Brain
    from aurora.interface.backend import Backend, wait_for
    from aurora.kernel.engine import AuroraEngine
    from conftest import FakeProvider

    monkeypatch.setattr(preferences, "PATH", tmp_path / "prefs.json")
    b = Backend(engine_factory=lambda: AuroraEngine(Brain(FakeProvider()), memory=memory))
    b.start()
    assert wait_for(lambda: b.engine is not None, 10)
    yield b
    b.shutdown()


def _in_thread(qapp, function):
    """Runs ``function`` on another thread (like the server does) while the GUI thread keeps working."""
    result = {}
    thread = threading.Thread(target=lambda: result.update(value=function()))
    thread.start()
    end = time.time() + 20
    while thread.is_alive() and time.time() < end:
        qapp.processEvents()
        time.sleep(0.01)
    return result.get("value")


def test_bridge_uses_the_shared_conversation(backend, qapp):
    from aurora.interface.mobile_bridge import MobileBridge

    bridge = MobileBridge(backend)
    shown = []
    backend.remote_exchange.connect(lambda device, text, reply: shown.append((device, text, reply)))
    answer = _in_thread(qapp, lambda: bridge.chat("what is 12 times 7", "Pixel"))
    assert answer["reply"] == "12 * 7 = 84" and shown == [("Pixel", "what is 12 times 7", "12 * 7 = 84")]
    assert bridge.history(10)[-2:] == [{"role": "user", "text": "what is 12 times 7"},
                                       {"role": "assistant", "text": "12 * 7 = 84"}]
    assert bridge.status()["version"] == settings.VERSION and not bridge.pending()
    assert bridge.briefing().startswith("Here's your briefing")
    assert bridge.reminders() == [] and isinstance(bridge.memories(), list)


def test_switching_the_phone_server_on_and_off(backend):
    assert backend.mobile is None
    assert backend.set_mobile(True) == ""
    port = backend.mobile.port
    _ALLOWED_PORTS.add(port)
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    connection.request("GET", "/", headers={"Host": f"127.0.0.1:{port}"})
    assert connection.getresponse().status == 200
    connection.close()
    assert backend.mobile.wifi is None                                          # Wi-Fi off by default
    backend.set_mobile(False)
    assert backend.mobile is None
    with pytest.raises(OSError):
        http.client.HTTPConnection("127.0.0.1", port, timeout=2).request("GET", "/")


def test_the_phone_page_switches_the_server(qapp, backend, monkeypatch, phone):
    from aurora.interface import phone_view

    page = phone_view.PhoneView(backend)
    page.mobile_enabled.setChecked(True)                       # saves and applies at once
    assert backend.mobile is not None and backend.preferences["mobile_enabled"] is True
    status = page.mobile_status.text()
    assert status.startswith("On.") and "Wi-Fi: off" in status and "Away from home: Tailscale isn't installed" in status
    page._refresh_phone()
    assert page.pair_button.isEnabled() and not page.call_button.isEnabled()
    backend.mobile.store.pair(backend.mobile.store.new_code(), "Mine", phone.public)
    page._refresh_phone()
    assert not page.pair_button.isEnabled() and page.call_button.isEnabled()      # one phone only
    page.mobile_wifi.setChecked(True)
    assert backend.preferences["mobile_wifi"] is True and backend.mobile.wifi_enabled
    assert "isn't on Wi-Fi" in page.mobile_status.text()
    page.mobile_enabled.setChecked(False)
    assert backend.mobile is None and "Off" in page.mobile_status.text()


def test_settings_no_longer_holds_the_phone(qapp, backend, monkeypatch):
    from aurora.interface import main_window, settings_view

    monkeypatch.setattr(settings_view.SettingsView, "_apply_startup", lambda self: True)
    monkeypatch.setattr(settings_view.SettingsView, "_apply_wake", lambda self, changed=True: True)
    page = settings_view.SettingsView(backend)
    assert not hasattr(page, "mobile_enabled") and "mobile_enabled" not in page.values()
    backend.preferences["mobile_enabled"] = True
    page.auto_save()                                            # saving Settings leaves the phone setting alone
    assert backend.preferences["mobile_enabled"] is True and backend.mobile is None
    assert ("Phone", __import__("aurora.interface.phone_view", fromlist=["PhoneView"]).PhoneView) in main_window.PAGES


# --- The event feed (milestone 2) -------------------------------------------------------------

from aurora.mobile.events import EventHub


def test_event_hub_order_waiting_and_restart():
    hub = EventHub(keep=3)
    assert hub.since(-1) == {"session": hub.session, "last": 0, "events": []}
    started = time.time()
    assert hub.since(0, wait=0.2)["events"] == [] and time.time() - started >= 0.15      # waited, nothing new
    for n in range(4):
        hub.publish("reminder", text=f"r{n}")
    got = hub.since(1)
    assert [e["text"] for e in got["events"]] == ["r1", "r2", "r3"] and got["last"] == 4    # only the last 3 kept
    assert hub.since(-1)["events"] == [] and hub.since(-1)["last"] == 4                    # "where are we?" only
    assert [e["id"] for e in hub.since(99)["events"]] == [2, 3, 4]                        # ids from an older run
    assert [e["id"] for e in hub.since(3, session="old-run")["events"]] == [2, 3, 4]      # AURORA restarted
    assert [e["id"] for e in hub.since(3, session=hub.session)["events"]] == [4]
    threading.Timer(0.2, lambda: hub.publish("message", source="pc", text="hi", reply="hello")).start()
    started = time.time()
    woke = hub.since(4, wait=10)
    assert woke["events"][0]["reply"] == "hello" and time.time() - started < 5            # answered at once
    hub.close()
    assert hub.since(5, wait=10)["events"] == []                                          # closing frees waiters


def test_events_over_the_api_are_signed_with_the_query(server, phone):
    token = _paired(server, phone)
    status, data, _ = call(server, "GET", "/api/events?after=-1", token=token, phone=phone)
    assert status == 200 and data["last"] == 0
    server.events.publish("reminder", text="call home")
    data = call(server, "GET", "/api/events?after=0&wait=5", token=token, phone=phone)[1]
    assert data["events"][0]["kind"] == "reminder" and data["events"][0]["text"] == "call home"
    signed_for_other = phone.sign("GET", "/api/events?after=-1")
    status, data, _ = call(server, "GET", "/api/events?after=0", token=token, headers=signed_for_other)
    assert status == 401                                                                   # query changed on the way
    assert call(server, "GET", "/api/events?after=x", token=token, phone=phone)[0] == 400
    assert call(server, "GET", "/api/events?after=0", token=token)[0] == 401              # unsigned


def test_the_phone_hears_about_pc_chats_and_reminders(backend, qapp):
    from aurora.interface.backend import wait_for

    assert backend.set_mobile(True) == ""
    _ALLOWED_PORTS.add(backend.mobile.port)
    try:
        replies = []
        backend.send_message("what is 12 times 7", lambda result: replies.append(result), lambda error: None)
        assert wait_for(lambda: bool(replies), 10)
        last = backend.mobile.events.since(0)["events"][-1]
        assert (last["kind"], last["source"], last["text"], last["reply"]) == \
            ("message", "pc", "what is 12 times 7", "12 * 7 = 84")
        backend.reminder_due.emit({"id": 1, "text": "call home"})
        last = backend.mobile.events.since(0)["events"][-1]
        assert (last["kind"], last["text"]) == ("reminder", "call home")
    finally:
        backend.set_mobile(False)
    backend.reminder_due.emit({"id": 2, "text": "after"})                                  # disconnected: no error

# --- Speech for the phone (milestone 3) -------------------------------------------------------

from aurora.mobile.speech import PhoneSpeech, SpeechError, make_wav, read_wav


class FakeListener:
    def __init__(self):
        self.heard = []

    def transcribe(self, audio, rate):
        self.heard.append((len(audio), rate))
        return "remind me in five minutes to stretch"


class FakeVoice:
    rate = 22050

    def __init__(self):
        self.said, self.speed = [], None

    def set_rate(self, words_per_minute):
        self.speed = words_per_minute

    def _audio(self, text):
        self.said.append(text)
        yield b"\x01\x00" * 2205


def test_wav_round_trip_and_checks():
    pcm, rate = read_wav(make_wav(b"\x00\x00" * 1600, 16000))
    assert rate == 16000 and len(pcm) == 3200
    with pytest.raises(SpeechError, match="WAV"):
        read_wav(b"not a wav")
    with pytest.raises(SpeechError, match="up to"):
        read_wav(make_wav(b"\x00\x00" * 16000 * 61, 16000))                    # over a minute


def test_phone_speech_hears_says_and_lets_go():
    now = [0.0]
    listener, voice = FakeListener(), FakeVoice()
    speech = PhoneSpeech(lambda: listener, lambda: voice, clock=lambda: now[0], keep_seconds=600)
    assert speech.hear(make_wav(b"\x00\x00" * 8000, 16000)) == "remind me in five minutes to stretch"
    audio = speech.say("**Done.** It's 14:10.")
    assert read_wav(audio)[1] == 22050 and voice.said == ["Done. It's 14:10."]          # cleaned for speaking
    with pytest.raises(SpeechError, match="Nothing"):
        speech.say("   ")
    now[0] = 300
    assert not speech.release_if_idle()
    now[0] = 1000
    assert speech.release_if_idle() and speech._listener is None and speech._voice is None


def test_speech_unavailable_is_explained():
    def missing():
        raise RuntimeError("no model")

    speech = PhoneSpeech(missing, missing)
    with pytest.raises(SpeechError, match="recognition isn't available"):
        speech.hear(make_wav(b"\x00\x00" * 100, 16000))
    with pytest.raises(SpeechError, match="voice isn't available"):
        speech.say("hello")


@pytest.fixture
def speaking_server(tmp_path):
    speech = PhoneSpeech(FakeListener, FakeVoice)
    server = MobileServer(FakeBridge(), DeviceStore(tmp_path / "m.db"), port=0, speech=speech)
    server.start()
    _ALLOWED_PORTS.add(server.port)
    yield server
    server.stop()


def test_voice_and_speak_over_the_api(speaking_server, phone):
    server = speaking_server
    token = _paired(server, phone)
    recording = make_wav(b"\x00\x00" * 16000 * 3, 16000)                         # 3 s: bigger than 64 KB
    assert len(recording) > 64 * 1024
    status, data, _ = call(server, "POST", "/api/voice", token=token, raw=recording, phone=phone)
    assert status == 200 and data["heard"] == "remind me in five minutes to stretch"
    status, audio, headers = call(server, "POST", "/api/speak", {"text": "Hello"}, token=token, phone=phone)
    assert status == 200 and headers["Content-Type"] == "audio/wav" and read_wav(audio)[1] == 22050
    status, data, _ = call(server, "POST", "/api/voice", token=token, raw=b"junk", phone=phone)
    assert status == 422 and "WAV" in data["error"]
    assert call(server, "POST", "/api/voice", token=token, raw=recording)[0] == 401            # unsigned
    assert call(server, "POST", "/api/chat", token=token, raw=b"x" * (100 * 1024))[0] == 413   # only voice is larger
    log = [(w, o) for _, _, w, o in server.store.recent_log()]
    assert ("voice", "allowed") in log and ("speak", "allowed") in log


def test_no_speech_on_a_server_without_it(server, phone):
    token = _paired(server, phone)
    status, data, _ = call(server, "POST", "/api/speak", {"text": "hi"}, token=token, phone=phone)
    assert status == 503

# --- Calls (milestone 4) ---------------------------------------------------------------------

import struct as _struct

from aurora.mobile import call as call_module
from aurora.mobile.call import CallSession, read_frame, write_frame


class FakeRecogniser:
    def __init__(self, text):
        self.text = text

    def AcceptWaveform(self, chunk):
        return False

    def PartialResult(self):
        return json.dumps({"partial": self.text.split()[0] if self.text else ""})

    def Result(self):
        return json.dumps({"text": ""})

    def FinalResult(self):
        return json.dumps({"text": self.text})


class CallSpeech:
    """What a call needs from PhoneSpeech: scripted words for each turn, short sentences of 'voice'."""

    def __init__(self, said, seconds=0.3):
        self.said = list(said)
        self.seconds = seconds
        self.spoken = []
        self.calls = 0

    def recogniser(self, rate):
        return FakeRecogniser(self.said.pop(0) if self.said else "")

    def sentences(self, text):
        self.spoken.append(text)
        yield 22050, b"\x00\x01" * int(22050 * self.seconds)

    def in_call(self, active):
        self.calls += 1 if active else -1

    warmed = False

    def warm(self):
        self.warmed = True

    def prepare(self):
        pass


LOUD = _struct.pack("<h", 6000) * 1600          # 0.1 s of "speech"
QUIET = b"\x00\x00" * 1600                      # 0.1 s of silence


def _socket_pair():
    """Two connected sockets on this PC (socket.socketpair connects through loopback on Windows)."""
    listener = socket.socket()
    listener.bind(("127.0.0.1", 0))
    listener.listen(1)
    _ALLOWED_PORTS.add(listener.getsockname()[1])
    client = socket.create_connection(listener.getsockname(), timeout=10)
    server_side, _ = listener.accept()
    listener.close()
    client.settimeout(None)
    return server_side, client


def _phone(sock, events, script):
    """Plays the phone: whenever AURORA listens, 'says' something (loud, then quiet)."""
    reader, writer = sock.makefile("rb"), sock.makefile("wb")
    try:
        while True:
            kind, payload = read_frame(reader)
            if kind != b"J":
                continue
            event = json.loads(payload)
            events.append(event)
            if "end" in event:
                return
            if event.get("state") == "listening":
                if script and script[0] == "hangup":
                    write_frame(writer, b"J", b'{"hangup": true}')
                    return
                for chunk in [QUIET] * 4 + [LOUD] * 5 + [QUIET] * 12:
                    write_frame(writer, b"A", chunk)
                if script:
                    script.pop(0)
    except (EOFError, OSError):
        pass


def _run_call(said, script, chat=None, pending=lambda: False, may_approve=False, reason="", text=""):
    pc, phone_end = _socket_pair()
    events = []
    phone = threading.Thread(target=_phone, args=(phone_end, events, script), daemon=True)
    phone.start()
    speech = CallSpeech(said)
    asked = []
    session = CallSession(pc.makefile("rb"), pc.makefile("wb"), speech,
                          chat=chat or (lambda t: asked.append(t) or {"reply": f"You said {t}."}),
                          pending=pending, may_approve=may_approve, reason=reason, text=text, realtime=False)
    ended = session.run()
    pc.close()
    phone.join(5)
    phone_end.close()
    return ended, events, speech, asked


def test_a_call_greets_answers_and_says_goodbye():
    ended, events, speech, asked = _run_call(["what time is it", "goodbye"], ["turn", "turn"])
    assert ended == "goodbye" and speech.calls == 0                        # models may be freed again
    assert speech.spoken[0] == call_module.GREETING and speech.spoken[-1] == call_module.GOODBYE
    assert asked == ["what time is it"] and "You said what time is it." in speech.spoken
    heard = [e["heard"] for e in events if "heard" in e]
    assert heard == ["what time is it", "goodbye"] and events[-1] == {"end": "goodbye"}
    assert {"rate": 22050} in events and {"state": "thinking"} in events


def test_reminder_calls_say_the_reminder_first():
    ended, events, speech, _ = _run_call(["that's all"], ["turn"], reason="reminder", text="drink water")
    assert speech.spoken[0] == "Hi, it's AURORA with your reminder: drink water. Anything else?"


def test_hanging_up_ends_the_call():
    ended, events, speech, asked = _run_call([], ["hangup"])
    assert ended == "hangup" and asked == []


def test_a_call_cant_approve_actions_without_permission():
    ended, _, speech, asked = _run_call(["yes", "bye"], ["turn", "turn"], pending=lambda: True)
    assert asked == [] and any("answer it on the PC" in s for s in speech.spoken)


def test_talking_over_aurora_interrupts_it():
    pc, phone_end = _socket_pair()
    phone_reader = phone_end.makefile("rb")
    session = CallSession(pc.makefile("rb"), pc.makefile("wb"), CallSpeech([], seconds=3.0),
                          chat=lambda t: {}, realtime=False)
    for _ in range(4):
        session.audio.put(QUIET)
    for _ in range(12):
        session.audio.put(LOUD)                                                   # you start talking
    assert session.say("A long answer that you interrupt.") is False
    assert session.carry and LOUD in session.carry                                # kept for listening
    events = []
    phone_end.settimeout(2)
    try:
        while True:
            kind, payload = read_frame(phone_reader)
            if kind == b"J":
                events.append(json.loads(payload))
                if events[-1].get("flush"):
                    break
    except (OSError, EOFError):
        pass
    assert {"flush": True} in events
    pc.close()
    phone_end.close()


def test_a_call_over_the_server(tmp_path, phone):
    server = MobileServer(FakeBridge(), DeviceStore(tmp_path / "m.db"), port=0,
                          speech=CallSpeech(["bye"]))
    server.start()
    _ALLOWED_PORTS.add(server.port)
    try:
        token = _paired(server, phone)
        sock = socket.create_connection(("127.0.0.1", server.port), timeout=10)
        path = "/api/call?reason=pc"
        headers = {"Host": f"127.0.0.1:{server.port}", "Authorization": f"Bearer {token}", **phone.sign("GET", path)}
        request = f"GET {path} HTTP/1.1\r\n" + "".join(f"{k}: {v}\r\n" for k, v in headers.items()) + "\r\n"
        sock.sendall(request.encode())
        reader, writer = sock.makefile("rb"), sock.makefile("wb")
        assert reader.readline().startswith(b"HTTP/1.1 101")
        while reader.readline() not in (b"\r\n", b""):
            pass
        events = []
        _phone_thread = threading.Thread(target=lambda: None)
        while True:
            kind, payload = read_frame(reader)
            if kind != b"J":
                continue
            event = json.loads(payload)
            events.append(event)
            if event.get("state") == "listening":
                for chunk in [QUIET] * 4 + [LOUD] * 5 + [QUIET] * 12:
                    write_frame(writer, b"A", chunk)
            if "end" in event:
                break
        sock.close()
        assert events[0]["reply"].startswith("Hi, it's AURORA. You asked me to call") and events[-1] == {"end": "goodbye"}
        deadline = time.time() + 5
        while time.time() < deadline and not any(o.startswith("ended") for _, _, _, o in server.store.recent_log()):
            time.sleep(0.05)
        outcomes = [(w, o) for _, _, w, o in server.store.recent_log()]
        assert ("call", "allowed") in outcomes and ("call", "ended: goodbye") in outcomes
    finally:
        server.stop()


def test_a_second_call_is_refused_and_unsigned_calls_too(tmp_path, phone):
    server = MobileServer(FakeBridge(), DeviceStore(tmp_path / "m.db"), port=0, speech=CallSpeech([]))
    server.start()
    _ALLOWED_PORTS.add(server.port)
    try:
        token = _paired(server, phone)
        assert call(server, "GET", "/api/call", token=token)[0] == 401                       # unsigned
        server.call_lock.acquire()
        status, data, _ = call(server, "GET", "/api/call", token=token, phone=phone)
        assert status == 409 and "already on a call" in data["error"]
        server.call_lock.release()
    finally:
        server.stop()


def test_call_my_phone_rings_through_the_event_feed(tmp_path):
    speech = CallSpeech([])
    service = MobileService(FakeBridge(), DeviceStore(tmp_path / "m.db"), usb=FakeUsb(), check_seconds=0,
                            speech=speech)
    service.call_phone()
    assert service.events.since(0)["events"][-1]["kind"] == "call" and speech.warmed     # models load while it rings

# --- Files (milestone 5) ------------------------------------------------------------------

from aurora.mobile import files as phone_files  # noqa: E402


@pytest.mark.parametrize("given, kept", [
    ("photo.jpg", "photo.jpg"),
    (r"..\..\Windows\win.ini", "win.ini"),
    ("../../etc/passwd", "passwd"),
    (r"C:\Users\x\a.txt", "a.txt"),
    ("CON.txt", "_CON.txt"),
    ("nul", "_nul"),
    ("a<b>c:d|e?.pdf", "a b c d e.pdf"),
    ("   ", "shared file"),
    (".hidden", "hidden"),
    ("...", "shared file"),
    ("trailing. . .", "trailing"),
    ("x" * 300 + ".png", "x" * 116 + ".png"),
])
def test_shared_file_names_stay_in_the_folder(given, kept):
    assert phone_files.safe_name(given) == kept


def _upload(server, phone, token, data, name="photo.jpg", claimed=None):
    path = "/api/file?name=" + urllib.parse.quote(name)
    digest = claimed or hashlib.sha256(data).hexdigest()
    when, nonce = str(int(time.time())), secrets.token_urlsafe(12)
    signature = phone.key.sign(signing.canonical("POST", path, when, nonce, b"", digest), ec.ECDSA(hashes.SHA256()))
    headers = {"X-Aurora-Time": when, "X-Aurora-Nonce": nonce, "X-Aurora-Signature": base64.b64encode(signature).decode(),
               "X-Aurora-Content-Sha256": hashlib.sha256(data).hexdigest(), "Content-Type": "application/octet-stream"}
    return call(server, "POST", path, raw=data, token=token, headers=headers)


@pytest.fixture
def received(server, tmp_path, monkeypatch):
    seen = []
    server.fake.file_received = lambda path, device: seen.append((path.name, device))
    return seen


def test_a_shared_file_is_saved_and_never_overwrites(server, phone, received, tmp_path):
    token = _paired(server, phone)
    folder = settings.MOBILE_FILES_DIR
    for content in (b"first", b"second", b"third"):
        status, data, _ = _upload(server, phone, token, content)
        assert status == 200, data
    assert sorted(p.name for p in folder.iterdir()) == ["photo (2).jpg", "photo (3).jpg", "photo.jpg"]
    assert (folder / "photo.jpg").read_bytes() == b"first" and (folder / "photo (3).jpg").read_bytes() == b"third"
    assert data == {"saved": "photo (3).jpg", "folder": "From phone"}
    assert received[-1] == ("photo (3).jpg", "Pixel")
    status, data, _ = _upload(server, phone, token, b"evil", name=r"..\..\evil.bat")
    assert status == 200 and data["saved"] == "evil.bat" and (folder / "evil.bat").is_file()
    assert not (tmp_path / "evil.bat").exists()
    assert not any(p.name.endswith(".part") for p in folder.iterdir())
    log = " ".join(" ".join(map(str, row)) for row in server.store.recent_log(20))
    assert "photo" not in log and "evil" not in log                                   # names never logged


def test_a_damaged_or_unsigned_file_is_thrown_away(server, phone, received):
    token = _paired(server, phone)
    status, data, _ = _upload(server, phone, token, b"real content", claimed="00" * 32)
    assert status == 401                                       # the signature covers a different checksum
    path = "/api/file?name=a.txt"
    headers = phone.sign("POST", path)                          # signed without a checksum at all
    headers["X-Aurora-Content-Sha256"] = hashlib.sha256(b"x").hexdigest()
    assert call(server, "POST", path, raw=b"x", token=token, headers=headers)[0] == 401
    assert _upload(server, phone, None, b"x")[0] == 401         # no device key
    # signed and claimed checksum agree, but the bytes on the wire are different
    data = b"what the phone meant"
    path = "/api/file?name=b.txt"
    digest = hashlib.sha256(data).hexdigest()
    when, nonce = str(int(time.time())), secrets.token_urlsafe(12)
    signature = phone.key.sign(signing.canonical("POST", path, when, nonce, b"", digest), ec.ECDSA(hashes.SHA256()))
    headers = {"X-Aurora-Time": when, "X-Aurora-Nonce": nonce, "X-Aurora-Signature": base64.b64encode(signature).decode(),
               "X-Aurora-Content-Sha256": digest}
    status, answer, _ = call(server, "POST", path, raw=b"what an attacker sent", token=token, headers=headers)
    assert status == 422 and "damaged" in answer["error"]
    folder = settings.MOBILE_FILES_DIR
    assert not folder.exists() or list(folder.iterdir()) == []
    assert received == []


def test_too_big_or_empty_files_are_refused(server, phone, received, monkeypatch):
    token = _paired(server, phone)
    server._http.max_file = 10
    status, data, _ = _upload(server, phone, token, b"x" * 11)
    assert status == 422 and "too big" in data["error"]
    assert _upload(server, phone, token, b"")[0] == 422
    assert received == []


def test_files_from_the_pc_are_fetched_by_their_id_only(server, phone, tmp_path):
    token = _paired(server, phone)
    shared = tmp_path / "report.pdf"
    shared.write_bytes(b"%PDF pretend")
    key, offer = server.outbox.offer(shared)
    status, body, headers = call(server, "GET", f"/api/file?id={key}", token=token, phone=phone)
    assert status == 200 and body == b"%PDF pretend"
    assert headers["X-Aurora-Name"] == "report.pdf" and headers["Content-Type"] == "application/octet-stream"
    assert call(server, "GET", "/api/file?id=guess", token=token, phone=phone)[0] == 404
    assert call(server, "GET", f"/api/file?id={key}", token=token)[0] == 401               # unsigned
    shared.write_bytes(b"changed since")                                                    # changed: not offered
    assert call(server, "GET", f"/api/file?id={key}", token=token, phone=phone)[0] == 404


def test_the_outbox_forgets_after_an_hour(tmp_path):
    now = [1000.0]
    box = phone_files.Outbox(limit=100, clock=lambda: now[0])
    path = tmp_path / "a.txt"
    path.write_text("hello")
    key, _ = box.offer(path)
    assert box.get(key).name == "a.txt"
    now[0] += phone_files.OUTBOX_SECONDS + 1
    assert box.get(key) is None
    with pytest.raises(phone_files.FileError):
        box.offer(tmp_path / "missing.txt")
    (tmp_path / "big.bin").write_bytes(b"x" * 101)
    with pytest.raises(phone_files.FileError):
        box.offer(tmp_path / "big.bin")


def test_sending_a_file_tells_the_phone(tmp_path):
    service = MobileService(FakeBridge(), DeviceStore(tmp_path / "m.db"), usb=FakeUsb(), check_seconds=0,
                            speech=CallSpeech([]))
    path = tmp_path / "notes.txt"
    path.write_text("hello")
    assert service.send_file(path) == "notes.txt"
    event = service.events.since(0)["events"][-1]
    assert event["kind"] == "file" and event["name"] == "notes.txt" and event["size"] == 5
    assert service.outbox.get(event["file"]).path == path


def test_a_large_file_streams_through_in_pieces(server, phone, received):
    token = _paired(server, phone)
    data = secrets.token_bytes(3 * 1024 * 1024 + 7)           # several 256 KB pieces and a remainder
    status, answer, _ = _upload(server, phone, token, data, name="video.mp4")
    assert status == 200, answer
    assert (settings.MOBILE_FILES_DIR / "video.mp4").read_bytes() == data


# --- Away from home: Tailscale (milestone 6) ----------------------------------------------

from aurora.mobile import tailscale as phone_tailscale  # noqa: E402

TS_STATUS = json.dumps({"BackendState": "Running", "Self": {"DNSName": "aurora-pc.tail1234.ts.net.", "Online": True}})
TS_SERVE = json.dumps({"TCP": {"443": {"HTTPS": True}},
                       "Web": {"aurora-pc.tail1234.ts.net:443": {"Handlers": {"/": {"Proxy": "http://127.0.0.1:8765"}}}}})


def test_tailscale_status_and_serve_are_read():
    assert phone_tailscale.parse_status(TS_STATUS) == "aurora-pc.tail1234.ts.net"
    assert phone_tailscale.parse_status(json.dumps({"BackendState": "Stopped", "Self": {"DNSName": "a.ts.net."}})) is None
    assert phone_tailscale.parse_status(json.dumps({"BackendState": "Running", "Self": {"DNSName": "evil.example."}})) is None
    assert phone_tailscale.parse_status("not json") is None
    assert phone_tailscale.parse_serve(TS_SERVE, 8765)
    assert not phone_tailscale.parse_serve(TS_SERVE, 9999)
    other = json.dumps({"Web": {"x:443": {"Handlers": {"/": {"Proxy": "http://192.168.1.5:8765"}}}}})
    assert not phone_tailscale.parse_serve(other, 8765) and not phone_tailscale.parse_serve("", 8765)


class FakeTailscaleCli:
    def __init__(self, connected=True, serving=False):
        self.connected, self.serving, self.ran = connected, serving, []

    def __call__(self, command, timeout=10):
        self.ran.append(command[1:])
        if command[1:] == ["status", "--json"]:
            return TS_STATUS if self.connected else ""
        if command[1:] == ["serve", "status", "--json"]:
            return TS_SERVE if self.serving else "{}"
        if command[1:3] == ["serve", "--bg"]:
            self.serving = command[3] == "8765"
            return ""
        raise AssertionError(f"unexpected tailscale command {command}")


def test_the_phone_is_told_the_tailscale_address_only_when_it_leads_to_aurora():
    cli = FakeTailscaleCli(serving=False)
    ts = phone_tailscale.Tailscale(8765, "tailscale.exe", run=cli)
    ts.check()
    assert ts.name == "aurora-pc.tail1234.ts.net" and ts.address is None             # connected, not set up
    assert ts.serve() == "" and ts.address == "aurora-pc.tail1234.ts.net"
    assert ["serve", "--bg", "8765"] in cli.ran
    assert not any("funnel" in part for command in cli.ran for part in command)       # never public
    offline = phone_tailscale.Tailscale(8765, "tailscale.exe", run=FakeTailscaleCli(connected=False))
    assert "isn't connected" in offline.serve() and offline.address is None
    assert "isn't installed" in phone_tailscale.Tailscale(8765, None).serve()


def test_the_service_reports_tailscale(tmp_path):
    ts = phone_tailscale.Tailscale(8765, "tailscale.exe", run=FakeTailscaleCli(serving=True))
    service = MobileService(FakeBridge(), DeviceStore(tmp_path / "m.db"), usb=FakeUsb(), check_seconds=0,
                            speech=CallSpeech([]), tailscale=ts)
    service.check_network()
    assert service.connection()["tailscale_address"] == "aurora-pc.tail1234.ts.net"
    assert service.describe()["tailscale"] == "aurora-pc.tail1234.ts.net"
    plain = MobileService(FakeBridge(), DeviceStore(tmp_path / "n.db"), usb=FakeUsb(), check_seconds=0,
                          speech=CallSpeech([]))
    assert plain.describe()["tailscale"] == "not installed" and plain.connection()["tailscale_address"] is None


def test_requests_through_tailscale_serve_work_but_cant_pair(server, phone):
    token = _paired(server, phone)
    host = "aurora-pc.tail1234.ts.net"                   # tailscale serve passes this Host on to 127.0.0.1
    status, data, _ = call(server, "GET", "/api/status", token=token, phone=phone, host=host)
    assert status == 200 and data["model"] == "tinyllama"
    server.store.remove(server.store.devices()[0].id)
    code = server.store.new_code()
    status, data, _ = call(server, "POST", "/api/pair", {"code": code, "name": "x", "public_key": phone.public}, host=host)
    assert status == 403 and "USB" in data["error"]


# --- Security review (milestone 6) ---------------------------------------------------------

@pytest.mark.parametrize("header", [{"Origin": "https://evil.example"}, {"Origin": "null"},
                                    {"Sec-Fetch-Site": "cross-site"}])
def test_requests_from_web_pages_are_refused(server, phone, header):
    token = _paired(server, phone)
    assert call(server, "GET", "/api/status", token=token, phone=phone)[0] == 200
    status, _, _ = call(server, "GET", "/api/status", token=token, phone=phone, headers=header)
    assert status == 403
    code_status = call(server, "POST", "/api/pair", {"code": "AAAAAAAA", "name": "x", "public_key": phone.public},
                       headers=header)[0]
    assert code_status == 403 and server.store._wrong == 0            # never even counted as a pairing try


def test_too_many_open_connections_are_closed_at_once(server, phone, monkeypatch):
    from aurora.mobile import server as server_module
    token = _paired(server, phone)
    held = []
    for _ in range(server_module.MAX_CONNECTIONS):
        held.append(socket.create_connection(("127.0.0.1", server.port), timeout=5))   # open, never finish
    try:
        deadline = time.time() + 5
        while server._http.slots._value and time.time() < deadline:
            time.sleep(0.05)
        extra = socket.create_connection(("127.0.0.1", server.port), timeout=5)
        extra.sendall(b"GET / HTTP/1.1\r\nHost: localhost\r\n\r\n")
        try:
            answer = extra.recv(100)
        except ConnectionError:                                         # Windows may report the close as an abort
            answer = b""
        assert answer == b""                                            # closed without an answer
        extra.close()
    finally:
        for s in held:
            s.close()
    deadline = time.time() + 40
    while time.time() < deadline:                                       # the slots come back as they close
        try:
            if call(server, "GET", "/api/status", token=token, phone=phone)[0] == 200:
                break
        except OSError:
            pass
        time.sleep(0.2)
    else:
        raise AssertionError("the server didn't recover after the connections closed")


def test_tailscale_installed_while_aurora_runs_is_noticed(monkeypatch):
    ts = phone_tailscale.Tailscale(8765, None, run=FakeTailscaleCli(serving=True))
    ts.check()
    assert not ts.installed
    monkeypatch.setattr(phone_tailscale, "find_tailscale", lambda: "tailscale.exe")   # you install it
    ts.check()
    assert ts.installed and ts.address == "aurora-pc.tail1234.ts.net"


# --- Redesigned app (R3): memories, clear, control ----------------------------------------

class EditingBridge(FakeBridge):
    def __init__(self):
        super().__init__()
        self.notes = {1: "likes tea"}
        self.cleared = 0
        self.commands = []

    def memories(self):
        return [{"id": k, "value": v, "category": "Note"} for k, v in self.notes.items()]

    def add_memory(self, value):
        self.notes[max(self.notes, default=0) + 1] = value
        return True

    def edit_memory(self, memory_id, value, changed_at=None):
        if memory_id not in self.notes:
            return False
        self.notes[memory_id] = value
        return True

    def forget_memory(self, memory_id, changed_at=None):
        return self.notes.pop(memory_id, None) is not None

    def clear_conversation(self):
        self.cleared += 1

    def control(self, action):
        self.commands.append(action)
        return f"did {action}"


@pytest.fixture
def editing(tmp_path):
    bridge = EditingBridge()
    server = MobileServer(bridge, DeviceStore(tmp_path / "m.db"), port=0)
    server.start()
    _ALLOWED_PORTS.add(server.port)
    server.fake = bridge
    yield server
    server.stop()


def test_memories_can_be_changed_only_with_permission(editing, phone):
    token = _paired(editing, phone)
    status, data, _ = call(editing, "POST", "/api/memories", {"value": "my sister is Asha"}, token=token, phone=phone)
    assert status == 403 and "Memories" in data["error"]
    assert call(editing, "POST", "/api/memories/delete", {"id": 1}, token=token, phone=phone)[0] == 403
    device = editing.store.devices()[0]
    editing.store.set_permissions(device.id, memories=True)
    assert call(editing, "POST", "/api/memories", {"value": "  my sister   is Asha "}, token=token, phone=phone)[0] == 200
    assert editing.fake.notes[2] == "my sister is Asha"
    assert call(editing, "POST", "/api/memories/edit", {"id": 2, "value": "my sister is Asha Rao"},
                token=token, phone=phone)[0] == 200
    assert editing.fake.notes[2] == "my sister is Asha Rao"
    listed = call(editing, "GET", "/api/memories", token=token, phone=phone)[1]["memories"]
    assert {"id": 2, "value": "my sister is Asha Rao", "category": "Note"} in listed
    assert call(editing, "POST", "/api/memories/delete", {"id": 1}, token=token, phone=phone)[0] == 200
    assert 1 not in editing.fake.notes
    assert call(editing, "POST", "/api/memories/delete", {"id": 1}, token=token, phone=phone)[0] == 404
    assert call(editing, "POST", "/api/memories/edit", {"id": "x", "value": "y"}, token=token, phone=phone)[0] == 400
    assert call(editing, "POST", "/api/memories", {"value": "   "}, token=token, phone=phone)[0] == 400
    log = " ".join(" ".join(map(str, row)) for row in editing.store.recent_log(30))
    assert "Asha" not in log and "tea" not in log                         # what was remembered is never logged


def test_clear_control_and_status_details(editing, phone):
    token = _paired(editing, phone)
    assert call(editing, "POST", "/api/clear", {}, token=token, phone=phone)[0] == 200
    assert editing.fake.cleared == 1
    for action in ("pause", "start", "stop_speaking"):
        status, data, _ = call(editing, "POST", "/api/control", {"action": action}, token=token, phone=phone)
        assert status == 200 and data["message"] == f"did {action}"
    status, data, _ = call(editing, "POST", "/api/control", {"action": "shutdown"}, token=token, phone=phone)
    assert status == 400 and editing.fake.commands == ["pause", "start", "stop_speaking"]   # nothing else
    assert call(editing, "POST", "/api/control", {"action": "pause"}, token=token)[0] == 401  # unsigned
    status = call(editing, "GET", "/api/status", token=token, phone=phone)[1]
    assert status["permissions"] == {"memories": False, "actions": False, "email": False}
    assert any(row[2] == "control: pause" for row in editing.store.recent_log(30))


def test_the_bridge_adds_edits_and_forgets_through_aurora(backend, qapp):
    from aurora.interface.mobile_bridge import MobileBridge
    bridge = MobileBridge(backend)
    assert bridge.add_memory("The spare key is in the blue box")
    found = [m for m in bridge.memories() if m["value"] == "The spare key is in the blue box"]
    assert found and found[0]["id"]
    assert bridge.edit_memory(found[0]["id"], "The spare key is in the red box")
    assert any(m["value"] == "The spare key is in the red box" for m in bridge.memories())
    assert bridge.forget_memory(found[0]["id"])
    assert not any("spare key" in m["value"] for m in bridge.memories())
    services = bridge.status()["services"]
    assert isinstance(services, list) and all(isinstance(s["running"], bool) for s in services)


def test_service_states_are_read_whatever_their_case():
    from aurora.interface.mobile_bridge import MobileBridge

    class Engine:
        def status(self):
            return {"services": {"Brain": "Running", "Sensors": "Stopped"}, "model": "tinyllama"}

    class Backend:
        engine, ai_state, state, last_sample = Engine(), "idle", "running", {}

    services = MobileBridge(Backend()).status()["services"]
    assert services == [{"name": "Brain", "running": True}, {"name": "Sensors", "running": False}]


def test_a_dropped_call_is_greeted_again_briefly():
    from aurora.mobile.call import greeting_for
    assert "line dropped" in greeting_for("reconnect", "")


# --- The phone helper: AURORA closed mode (offline plan A) ---------------------------------

from aurora.mobile import launcher as phone_launcher  # noqa: E402


@pytest.fixture
def closed(tmp_path):
    started = []
    store = DeviceStore(tmp_path / "m.db")
    server = MobileServer(phone_launcher.ClosedBridge(lambda: started.append(True)), store, port=0)
    server.start()
    _ALLOWED_PORTS.add(server.port)
    server.started = started
    yield server
    server.stop()


def test_while_closed_the_phone_can_only_ask_and_start(closed, phone, tmp_path):
    code = closed.store.new_code()
    status, data, _ = call(closed, "POST", "/api/pair", {"code": code, "name": "x", "public_key": phone.public})
    assert status == 503 and "Open AURORA" in data["error"]                      # no pairing while closed
    token, _device = closed.store.pair(closed.store.new_code(), "Pixel", phone.public)
    status, data, _ = call(closed, "GET", "/api/status", token=token, phone=phone)
    assert status == 200 and data["state"] == "closed" and data["permissions"] == {"memories": False, "actions": False, "email": False}
    assert call(closed, "GET", "/api/connection", token=token, phone=phone)[0] == 200
    for method, path, body in [("POST", "/api/chat", {"text": "hi"}), ("GET", "/api/events?after=-1", None),
                               ("GET", "/api/history", None), ("GET", "/api/memories", None),
                               ("POST", "/api/clear", {}), ("GET", "/api/call", None),
                               ("POST", "/api/control", {"action": "pause"})]:
        status, data, _ = call(closed, method, path, body, token=token, phone=phone)
        assert status == 503 and "closed" in data["error"], path
    assert call(closed, "GET", "/api/status", token=token)[0] == 401              # still only the signed phone
    assert call(closed, "POST", "/api/control", {"action": "start"}, token="wrong", phone=phone)[0] == 401
    assert closed.started == []
    status, data, _ = call(closed, "POST", "/api/control", {"action": "start"}, token=token, phone=phone)
    assert status == 200 and "Starting AURORA" in data["message"] and closed.started == [True]


def test_the_helper_lets_go_of_the_ports_before_starting_aurora():
    order = []

    class Service:
        def start(self):
            order.append("listen")

        def stop(self):
            order.append("let go")

    done = threading.Event()
    helper = phone_launcher.PhoneHelper({}, service_factory=lambda bridge: Service(),
                                        launch=lambda: order.append("start AURORA"),
                                        quit=lambda: (order.append("quit"), done.set()))
    assert helper.start(tries=1)
    helper.start_aurora()
    helper.start_aurora()                                           # a second tap doesn't start it twice
    assert done.wait(5)
    assert order == ["listen", "let go", "start AURORA", "quit"]


def test_the_helper_waits_for_aurora_to_let_go_of_the_ports():
    attempts = []

    class Busy:
        def start(self):
            attempts.append(1)
            if len(attempts) < 3:
                raise OSError("in use")

        def stop(self):
            pass

    helper = phone_launcher.PhoneHelper({}, service_factory=lambda bridge: Busy())
    assert helper.start(tries=5, pause=0) and len(attempts) == 3
    attempts.clear()
    always = phone_launcher.PhoneHelper({}, service_factory=lambda bridge: type("B", (), {
        "start": lambda self: (_ for _ in ()).throw(OSError("in use")), "stop": lambda self: None})())
    assert not always.start(tries=2, pause=0)


def test_aurora_asks_the_helper_to_step_aside():
    from aurora.interface.backend import Backend
    tries = []

    class Service:
        def start(self):
            tries.append(1)
            if len(tries) == 1:
                raise OSError("in use")

        def stop(self):
            pass

    asked = []
    Backend._start_after_phone_helper(Service(), pause=0, ask_helper=lambda: asked.append(1) or True)
    assert asked == [1] and len(tries) == 2
    tries.clear()
    with pytest.raises(OSError):                                    # something else has the port: say so
        Backend._start_after_phone_helper(Service(), pause=0, ask_helper=lambda: False)


def test_the_phone_page_switch_sets_the_helper_up(qapp, backend, monkeypatch):
    from aurora.interface import phone_view
    calls = []
    monkeypatch.setattr(phone_launcher, "set_helper_startup", lambda on, registry=None: calls.append(on))
    page = phone_view.PhoneView(backend)
    page.mobile_launcher.setChecked(True)
    assert backend.preferences["mobile_launcher"] is True and calls == [True]
    page.mobile_launcher.setChecked(False)
    assert backend.preferences["mobile_launcher"] is False and calls == [True, False]


# --- Offline phone and sync (offline plan B) -----------------------------------------------

def test_a_queued_change_is_applied_once(editing, phone):
    token = _paired(editing, phone)
    editing.store.set_permissions(editing.store.devices()[0].id, memories=True)
    body = {"text": "sent while the PC was off", "op": "op-aaaa1111"}
    first = call(editing, "POST", "/api/chat", body, token=token, phone=phone)[1]
    again = call(editing, "POST", "/api/chat", body, token=token, phone=phone)[1]        # the phone retried
    assert first["reply"] == "echo: sent while the PC was off" and again["duplicate"] is True
    assert editing.fake.said == [("Pixel", "sent while the PC was off")]                 # AURORA answered once
    add = {"value": "the gate code is 4321", "op": "op-bbbb2222"}
    call(editing, "POST", "/api/memories", add, token=token, phone=phone)
    call(editing, "POST", "/api/memories", add, token=token, phone=phone)
    assert list(editing.fake.notes.values()).count("the gate code is 4321") == 1
    bad = call(editing, "POST", "/api/chat", {"text": "x", "op": "../../etc"}, token=token, phone=phone)[1]
    assert bad["reply"] == "echo: x"                                                     # a bad id is just ignored


def test_the_newer_change_wins(backend, qapp):
    import time as clock
    from aurora.interface.mobile_bridge import MobileBridge
    bridge = MobileBridge(backend)
    bridge.add_memory("Dentist on Friday")
    memory = next(m for m in bridge.memories() if m["value"] == "Dentist on Friday")
    assert memory["updated"] is not None
    phone_changed_earlier = memory["updated"] - 60                     # the PC's copy is newer
    assert bridge.edit_memory(memory["id"], "Dentist on Thursday", phone_changed_earlier) == "kept"
    assert bridge.forget_memory(memory["id"], phone_changed_earlier) == "kept"
    assert any(m["value"] == "Dentist on Friday" for m in bridge.memories())
    assert bridge.edit_memory(memory["id"], "Dentist on Thursday", clock.time() + 5) is True
    assert any(m["value"] == "Dentist on Thursday" for m in bridge.memories())
    assert bridge.forget_memory(memory["id"], clock.time() + 10) is True


def test_reminders_carry_their_id_to_the_phone(backend, qapp):
    from aurora.interface.mobile_bridge import MobileBridge
    events = []

    class Hub:
        def publish(self, kind, **data):
            events.append((kind, data))

    backend.mobile = type("M", (), {"events": Hub()})()
    try:
        backend._tell_phone_reminder({"id": 7, "text": "call home"})
    finally:
        backend.mobile = None
    assert events == [("reminder", {"text": "call home", "reminder": 7})]
    for reminder in MobileBridge(backend).reminders():
        assert "id" in reminder


# --- Offline plan C: conversations the phone had on its own --------------------------------

class ImportingBridge(EditingBridge):
    def __init__(self):
        super().__init__()
        self.imported = []

    def import_exchange(self, text, reply, device):
        self.imported.append((text, reply, device))


def test_offline_exchanges_join_the_conversation_once(tmp_path, phone):
    bridge = ImportingBridge()
    server = MobileServer(bridge, DeviceStore(tmp_path / "m.db"), port=0)
    server.start()
    _ALLOWED_PORTS.add(server.port)
    try:
        token = _paired(server, phone)
        body = {"text": "what is a black hole?", "reply": "A place where gravity is so strong...", "op": "op-cccc3333"}
        assert call(server, "POST", "/api/history/import", body, token=token, phone=phone)[0] == 200
        assert call(server, "POST", "/api/history/import", body, token=token, phone=phone)[1]["duplicate"]
        assert bridge.imported == [("what is a black hole?", "A place where gravity is so strong...", "Pixel")]
        assert bridge.said == []                                       # AURORA wasn't asked again
        assert call(server, "POST", "/api/history/import", {"text": "x"}, token=token, phone=phone)[0] == 400
        log = " ".join(" ".join(map(str, row)) for row in server.store.recent_log(20))
        assert "black hole" not in log
    finally:
        server.stop()


def test_imported_exchanges_reach_aurora_and_chat(backend, qapp):
    from aurora.interface.mobile_bridge import MobileBridge
    shown = []
    backend.remote_exchange.connect(lambda device, text, reply: shown.append((device, text, reply)))
    MobileBridge(backend).import_exchange("hi from the train", "Hello! I'm offline on your phone.", "Pixel")
    deadline = time.time() + 5
    while not shown and time.time() < deadline:
        qapp.processEvents()
        time.sleep(0.02)
    assert shown == [("Pixel, offline", "hi from the train", "Hello! I'm offline on your phone.")]
    contents = [m["content"] for m in backend.engine.conversation.messages]
    assert "hi from the train" in contents and "Hello! I'm offline on your phone." in contents


def test_the_phone_shares_its_health_days(editing, phone):
    received = []
    editing.fake.health_days = lambda days, device: received.append((days, device)) or len(days)
    token = _paired(editing, phone)
    days = [{"date": "2026-11-20", "steps": 6400}]
    status, data, _ = call(editing, "POST", "/api/health/days", {"days": days}, token=token, phone=phone)
    assert status == 200 and data == {"ok": True, "kept": 1}
    assert received == [(days, editing.store.devices()[0].name)]
    status, _, _ = call(editing, "POST", "/api/health/days", {"days": "lots"}, token=token, phone=phone)
    assert status == 400
    status, _, _ = call(editing, "POST", "/api/health/days", {"days": days}, phone=phone)   # not paired
    assert status in (401, 403)


def test_the_email_report_reaches_only_a_phone_allowed_to_see_it(editing, phone):
    editing.fake.email_report = lambda: {"day": "2026-11-17", "headline": "3 new, 1 important.", "text": "Email report"}
    token = _paired(editing, phone)
    status, data, _ = call(editing, "GET", "/api/email/report", token=token, phone=phone)
    assert status == 403 and "Email report" in data["error"]
    device = editing.store.devices()[0]
    assert device.allow_email is False                                       # off until you allow it
    editing.store.set_permissions(device.id, email=True)
    status, data, _ = call(editing, "GET", "/api/email/report", token=token, phone=phone)
    assert status == 200 and data["report"]["headline"] == "3 new, 1 important."
    assert call(editing, "GET", "/api/status", token=token, phone=phone)[1]["permissions"]["email"] is True


# --- Look: photos from the phone (POST /api/vision) ------------------------------------------------

def test_a_photo_from_the_phone_is_read_on_the_pc(editing, phone):
    seen = []
    editing.fake.vision = lambda photo, selfie=False: seen.append((len(photo), selfie)) or {
        "description": "I can see a cup.", "text": ["MILK"], "expression": ""}
    token = _paired(editing, phone)
    photo = b"\xff\xd8" + b"x" * 200_000                          # bigger than an ordinary request may be
    status, data, _ = call(editing, "POST", "/api/vision", raw=photo, token=token, phone=phone)
    assert status == 200 and data["text"] == ["MILK"] and seen == [(len(photo), False)]
    status, _, _ = call(editing, "POST", "/api/vision?selfie=1", raw=photo, token=token, phone=phone)
    assert status == 200 and seen[-1] == (len(photo), True)
    status, _, _ = call(editing, "POST", "/api/vision", raw=photo, phone=phone)      # not paired
    assert status in (401, 403)


def test_a_photo_that_is_too_big_or_not_a_picture_is_refused(editing, phone):
    def vision(photo, selfie=False):
        raise ValueError("That isn't a picture AURORA can open (JPEG or PNG).")
    editing.fake.vision = vision
    token = _paired(editing, phone)
    status, data, _ = call(editing, "POST", "/api/vision", raw=b"not a picture", token=token, phone=phone)
    assert status == 422 and "picture" in data["error"]
    from aurora.mobile.server import MAX_PHOTO_BODY
    status, _, _ = call(editing, "POST", "/api/vision", raw=b"x" * (MAX_PHOTO_BODY + 1), token=token, phone=phone)
    assert status == 413


def test_the_bridge_reads_a_real_jpeg_without_keeping_it(monkeypatch):
    import cv2
    import numpy as np
    from aurora.interface.mobile_bridge import MobileBridge

    class FakeReport:
        objects, text = [], [type("T", (), {"text": "HELLO"})()]

        def message(self):
            return "Nothing in particular."

    class FakeAnalyzer:
        def analyse(self, image, read_text=False, name=""):
            assert image.image.shape[:2] == (40, 60) and read_text       # through AURORA's safe decoder
            return FakeReport()

        def expressions(self, image):
            raise AssertionError("no person in the picture: faces aren't read")

    bridge = MobileBridge.__new__(MobileBridge)
    bridge._vision = FakeAnalyzer()
    ok, jpeg = cv2.imencode(".jpg", np.zeros((40, 60, 3), np.uint8))
    result = bridge.vision(jpeg.tobytes())
    assert result == {"description": "Nothing in particular.", "text": ["HELLO"], "expression": ""}
    with pytest.raises(ValueError):
        bridge.vision(b"not a picture")


def test_a_photo_bomb_is_refused_by_the_safe_decoder(monkeypatch):
    import cv2
    import numpy as np
    from aurora.config import settings
    from aurora.interface.mobile_bridge import MobileBridge
    monkeypatch.setattr(settings, "VISION_MAX_PIXELS", 1000)
    bridge = MobileBridge.__new__(MobileBridge)
    bridge._vision = object()                                         # never reached
    ok, png = cv2.imencode(".png", np.zeros((100, 100, 3), np.uint8))   # tiny file, 10,000 pixels
    with pytest.raises(ValueError):
        bridge.vision(png.tobytes())


def test_faces_in_phone_photos_are_read_only_for_a_selfie():
    import cv2
    import numpy as np
    from aurora.interface.mobile_bridge import MobileBridge
    read = []

    class Person:
        label = "person"

    class Report:
        objects, text = [Person()], []

        def message(self):
            return "A person."

    class Analyzer:
        def analyse(self, image, read_text=False, name=""):
            return Report()

        def expressions(self, image):
            read.append(True)
            return "You look happy (fairly sure; expressions aren't always feelings)."

    bridge = MobileBridge.__new__(MobileBridge)
    bridge._vision = Analyzer()
    ok, jpeg = cv2.imencode(".jpg", np.zeros((40, 60, 3), np.uint8))
    assert bridge.vision(jpeg.tobytes())["expression"] == "" and read == []      # someone else, maybe
    assert "happy" in bridge.vision(jpeg.tobytes(), selfie=True)["expression"]


# --- AURORA on the phone without the PC, then sync (0.64.0) --------------------------------

class _Timer:
    """Reminder timers that never run by themselves."""

    def __init__(self, delay, function, args=()):
        self.delay, self.daemon = delay, False

    def start(self):
        pass

    def cancel(self):
        pass


class _SyncBackend:
    """Just enough of the Backend for the bridge's sync methods: the Reminders and To-do tools."""

    def __init__(self, now):
        from aurora.automation.reminders import ReminderScheduler
        from aurora.tool_plugins.reminders import RemindersTool
        from aurora.tool_plugins.todos import TodoTool
        self.tools = {"Reminders": RemindersTool(ReminderScheduler(timer_factory=_Timer, clock=lambda: now)),
                      "To-do": TodoTool()}

    def tool(self, name):
        return self.tools.get(name)


SYNC_NOW = datetime(2026, 12, 1, 10, 0)


@pytest.fixture
def syncing(tmp_path):
    from aurora.interface.mobile_bridge import MobileBridge
    bridge = MobileBridge(_SyncBackend(SYNC_NOW))
    server = MobileServer(bridge, DeviceStore(tmp_path / "m.db"), port=0)
    server.start()
    _ALLOWED_PORTS.add(server.port)
    server.fake = bridge
    yield server
    server.stop()


def test_a_reminder_made_on_the_phone_is_kept_on_the_pc(syncing, phone):
    token = _paired(syncing, phone)
    body = {"text": "call Mum", "due": "2026-12-01T18:00", "op": "op-rem-0001"}
    status, data, _ = call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)
    assert status == 200 and data["ok"] and isinstance(data["id"], int)
    assert call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)[1]["duplicate"]   # retried
    again = dict(body, op="op-rem-0002")                       # the same reminder under another id
    assert call(syncing, "POST", "/api/reminders", again, token=token, phone=phone)[1]["id"] == data["id"]
    assert syncing.fake.reminders() == [{"id": data["id"], "text": "call Mum", "due": "2026-12-01T18:00"}]


def test_a_past_or_far_reminder_from_the_phone_is_skipped(syncing, phone):
    token = _paired(syncing, phone)
    past = {"text": "rang on the phone already", "due": "2026-12-01T09:30", "op": "op-rem-0003"}
    far = {"text": "next week", "due": "2026-12-03T09:30", "op": "op-rem-0004"}
    assert call(syncing, "POST", "/api/reminders", past, token=token, phone=phone)[1] == {"ok": True, "skipped": "past"}
    assert call(syncing, "POST", "/api/reminders", far, token=token, phone=phone)[1] == {"ok": True, "skipped": "too_far"}
    assert syncing.fake.reminders() == []
    for bad in ("tomorrow", "2026-12-01", "2026-12-01 18:00", "2026-12-01T18:00:00", "", "2026-13-01T18:00"):
        assert call(syncing, "POST", "/api/reminders", {"text": "x", "due": bad}, token=token, phone=phone)[0] == 400


def test_too_many_reminders_from_the_phone_are_refused(syncing, phone, monkeypatch):
    monkeypatch.setattr(settings, "REMINDER_MAX_ACTIVE", 2)
    token = _paired(syncing, phone)
    for n in range(2):
        body = {"text": f"r{n}", "due": f"2026-12-01T1{n + 1}:00"}
        assert call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)[0] == 200
    status, data, _ = call(syncing, "POST", "/api/reminders", {"text": "r3", "due": "2026-12-01T15:00"},
                           token=token, phone=phone)
    assert status == 409 and "error" in data


def test_the_to_do_list_syncs_both_ways(syncing, phone):
    token = _paired(syncing, phone)
    uid = "t-0123456789abcdef"
    add = {"uid": uid, "text": "buy  milk", "op": "op-todo-0001"}
    assert call(syncing, "POST", "/api/todos", add, token=token, phone=phone)[1] == {"ok": True}
    assert call(syncing, "POST", "/api/todos", add, token=token, phone=phone)[1]["duplicate"]
    assert call(syncing, "POST", "/api/todos", dict(add, op="op-todo-0009"), token=token, phone=phone)[0] == 200
    syncing.fake.add_todo("call the bank")                                          # added on the PC
    todos = call(syncing, "GET", "/api/todos", token=token, phone=phone)[1]["todos"]
    assert sorted(t["text"] for t in todos) == ["buy milk", "call the bank"]        # the same uid kept once
    assert set(todos[0]) == {"uid", "text", "done", "updated"}
    done = {"uid": uid, "done": True, "changed_at": time.time() + 5, "op": "op-todo-0002"}
    assert call(syncing, "POST", "/api/todos/done", done, token=token, phone=phone)[1] == {"ok": True, "kept_pc": False}
    assert next(t for t in syncing.fake.todos() if t["uid"] == uid)["done"] is True
    gone = {"uid": uid, "changed_at": time.time() + 5, "op": "op-todo-0003"}
    assert call(syncing, "POST", "/api/todos/delete", gone, token=token, phone=phone)[1] == {"ok": True, "kept_pc": False}
    assert [t["text"] for t in syncing.fake.todos()] == ["call the bank"]
    again = dict(gone, op="op-todo-0004")                                            # already gone: fine
    assert call(syncing, "POST", "/api/todos/delete", again, token=token, phone=phone)[1]["ok"] is True
    status, data, _ = call(syncing, "POST", "/api/todos/done", {"uid": uid, "done": False}, token=token, phone=phone)
    assert status == 404 and "error" in data


def test_a_to_do_added_and_ticked_offline_stays_ticked(syncing, phone):
    # The add carries when it was made, so the tick queued after it isn't taken for the older change.
    token = _paired(syncing, phone)
    uid = "t-00000000000000aa"
    made = time.time() - 8 * 3600                                             # this morning, offline
    add = {"uid": uid, "text": "milk", "changed_at": made, "op": "op-todo-0101"}
    assert call(syncing, "POST", "/api/todos", add, token=token, phone=phone)[1] == {"ok": True}
    done = {"uid": uid, "done": True, "changed_at": made + 60, "op": "op-todo-0102"}
    assert call(syncing, "POST", "/api/todos/done", done, token=token, phone=phone)[1] == {"ok": True, "kept_pc": False}
    assert syncing.fake.todos()[0]["done"] is True
    gone = {"uid": uid, "changed_at": made + 120, "op": "op-todo-0103"}
    assert call(syncing, "POST", "/api/todos/delete", gone, token=token, phone=phone)[1] == {"ok": True, "kept_pc": False}
    assert syncing.fake.todos() == []
    late = {"uid": "t-00000000000000bb", "text": "x", "changed_at": "soon"}
    assert call(syncing, "POST", "/api/todos", late, token=token, phone=phone)[0] == 400


def test_the_newer_to_do_change_wins(syncing, phone):
    token = _paired(syncing, phone)
    item = syncing.fake.add_todo("water the plants")
    earlier = item["updated"] - 60                                                   # the PC's copy is newer
    done = {"uid": item["uid"], "done": True, "changed_at": earlier}
    assert call(syncing, "POST", "/api/todos/done", done, token=token, phone=phone)[1]["kept_pc"] is True
    gone = {"uid": item["uid"], "changed_at": earlier}
    assert call(syncing, "POST", "/api/todos/delete", gone, token=token, phone=phone)[1]["kept_pc"] is True
    assert [(t["text"], t["done"]) for t in syncing.fake.todos()] == [("water the plants", False)]


def test_broken_to_do_changes_are_refused(syncing, phone):
    token = _paired(syncing, phone)
    for path, body in (("/api/todos", {"uid": "t-0123456789abcdef", "text": "  "}),
                       ("/api/todos", {"uid": "../../x", "text": "milk"}),
                       ("/api/todos/done", {"uid": "t-0123456789abcdef", "done": "yes"}),
                       ("/api/todos/done", {"done": True}),
                       ("/api/todos/delete", {"uid": 5}),
                       ("/api/todos/delete", {"uid": "t-0123456789abcdef", "changed_at": "soon"})):
        assert call(syncing, "POST", path, body, token=token, phone=phone)[0] == 400, (path, body)
    assert call(syncing, "POST", "/api/todos", {"text": "no uid: the PC makes one"}, token=token,
                phone=phone)[0] == 200
    assert call(syncing, "GET", "/api/todos", token=token)[0] == 401                  # unsigned
    assert syncing.fake.todos()[0]["uid"].startswith("t-")


def test_a_full_to_do_list_is_refused(syncing, phone, monkeypatch):
    from aurora.automation import todos
    monkeypatch.setattr(todos, "MAX_ITEMS", 1)
    token = _paired(syncing, phone)
    assert call(syncing, "POST", "/api/todos", {"text": "one"}, token=token, phone=phone)[0] == 200
    status, data, _ = call(syncing, "POST", "/api/todos", {"text": "two"}, token=token, phone=phone)
    assert status == 423 and "error" in data                  # the phone keeps it and sends the rest


def test_the_secure_memory_reaches_the_phone_only_when_you_allow_it(syncing, phone):
    from aurora.memory.vault import Vault
    token = _paired(syncing, phone)
    syncing.store.set_permissions(syncing.store.devices()[0].id, memories=True)
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[1] == {"on": False, "entries": []}
    session = Vault().set_pin("4821")
    session.add("My blood group is O+")
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[1] == {"on": False, "entries": []}
    session.set_phone_copy(True)
    copy = call(syncing, "GET", "/api/vault", token=token, phone=phone)[1]
    assert copy["on"] is True and [e["text"] for e in copy["entries"]] == ["My blood group is O+"]
    assert set(copy["entries"][0]) == {"id", "text", "updated"}
    session.set_phone_copy(False)
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[1] == {"on": False, "entries": []}


def test_the_secure_memory_needs_the_phone_s_memories_permission_too(syncing, phone):
    from aurora.memory.vault import Vault
    token = _paired(syncing, phone)
    Vault().set_pin("4821").add("My blood group is O+")
    Vault().unlock("4821").set_phone_copy(True)
    # Switched on in the vault, but this phone may not see memories: it gets nothing and deletes its copy.
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[1] == \
        {"on": False, "entries": [], "reason": "not_allowed"}
    syncing.store.set_permissions(syncing.store.devices()[0].id, memories=True)
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[1]["on"] is True
    syncing.store.set_permissions(syncing.store.devices()[0].id, memories=False)
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[1]["on"] is False


def test_a_secure_memory_that_cant_be_read_isnt_switched_off(syncing, phone):
    from aurora.memory.vault import Vault
    token = _paired(syncing, phone)
    syncing.store.set_permissions(syncing.store.devices()[0].id, memories=True)
    Vault().set_pin("4821").set_phone_copy(True)
    settings.VAULT_FILE.write_bytes(b"not decryptable")
    status, data, _ = call(syncing, "GET", "/api/vault", token=token, phone=phone)
    assert status == 503 and "error" in data and "entries" not in data      # the phone keeps its copy


def test_the_phone_gets_what_it_needs_to_answer_alone(syncing, phone, monkeypatch):
    token = _paired(syncing, phone)
    monkeypatch.setattr(settings, "RESEARCH_CONTACT", "")
    monkeypatch.setattr(settings, "DEFAULT_LOCATION", None)
    assert call(syncing, "GET", "/api/phone/setup", token=token, phone=phone)[1] == \
        {"research_contact": "", "weather_place": ""}
    monkeypatch.setattr(settings, "RESEARCH_CONTACT", "me@example.com")
    monkeypatch.setattr(settings, "DEFAULT_LOCATION", "Pune")
    assert call(syncing, "GET", "/api/phone/setup", token=token, phone=phone)[1] == \
        {"research_contact": "me@example.com", "weather_place": "Pune"}


def test_the_new_routes_wait_while_aurora_is_closed(syncing, phone):
    token = _paired(syncing, phone)
    syncing.fake.closed = True
    try:
        for method, path in (("GET", "/api/todos"), ("GET", "/api/vault"), ("GET", "/api/phone/setup"),
                             ("POST", "/api/reminders"), ("POST", "/api/todos")):
            body = {"text": "x", "due": "2026-12-01T18:00"} if method == "POST" else None
            assert call(syncing, method, path, body, token=token, phone=phone)[0] == 503, path
    finally:
        syncing.fake.closed = False


def test_an_unreadable_to_do_list_is_never_replaced_from_the_phone(syncing, phone):
    token = _paired(syncing, phone)
    settings.TODO_FILE.parent.mkdir(parents=True, exist_ok=True)
    settings.TODO_FILE.write_bytes(b"not decryptable")
    uid = "t-0123456789abcdef"
    # 423, not 503: only the to-do list is stuck, so the phone keeps these and sends everything else.
    assert call(syncing, "GET", "/api/todos", token=token, phone=phone)[0] == 423
    for path, body in (("/api/todos", {"text": "milk"}), ("/api/todos/done", {"uid": uid, "done": True}),
                       ("/api/todos/delete", {"uid": uid})):
        status, data, _ = call(syncing, "POST", path, dict(body, op="op-" + path[5:].replace("/", "-") + "-1"),
                               token=token, phone=phone)
        assert status == 423 and "error" in data, path
    assert settings.TODO_FILE.read_bytes() == b"not decryptable"
    # Nothing else is held up: reminders, the phone's setup and the vault answer as usual.
    body = {"text": "call Mum", "due": "2026-12-01T18:00", "op": "op-rem-0100"}
    assert call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)[0] == 200
    assert call(syncing, "GET", "/api/phone/setup", token=token, phone=phone)[0] == 200
    assert call(syncing, "GET", "/api/vault", token=token, phone=phone)[0] == 200
    # A to-do change refused like this isn't marked as applied: it goes through once the list is readable.
    settings.TODO_FILE.unlink()
    status, data, _ = call(syncing, "POST", "/api/todos", {"text": "milk", "op": "op-todos-1"}, token=token, phone=phone)
    assert status == 200 and "duplicate" not in data


# --- Queued changes run once, even while the first try is still running (R4, R10) -------------------

def _upload_op(server, phone, token, data, op, name="call.txt", digest=None):
    path = "/api/file?name=" + urllib.parse.quote(name) + "&op=" + op            # the op is in the signed path
    digest = digest or hashlib.sha256(data).hexdigest()
    when, nonce = str(int(time.time())), secrets.token_urlsafe(12)
    signature = phone.key.sign(signing.canonical("POST", path, when, nonce, b"", digest), ec.ECDSA(hashes.SHA256()))
    headers = {"X-Aurora-Time": when, "X-Aurora-Nonce": nonce, "X-Aurora-Signature": base64.b64encode(signature).decode(),
               "X-Aurora-Content-Sha256": digest, "Content-Type": "application/octet-stream"}
    return call(server, "POST", path, raw=data, token=token, headers=headers)


def test_a_queued_upload_whose_reply_was_lost_is_saved_once(server, phone, received):
    token = _paired(server, phone)
    folder = settings.MOBILE_FILES_DIR
    status, first, _ = _upload_op(server, phone, token, b"the transcript", "op-up-0001")
    assert status == 200 and first["saved"] == "call.txt"
    status, again, _ = _upload_op(server, phone, token, b"the transcript", "op-up-0001")     # the phone retried
    assert status == 200 and again == {"saved": "call.txt", "duplicate": True}
    assert [p.name for p in folder.iterdir()] == ["call.txt"] and len(received) == 1
    # The connection stays usable after a duplicate (its body was read, not left on the wire).
    assert _upload_op(server, phone, token, b"another call", "op-up-0002")[0] == 200
    assert sorted(p.name for p in folder.iterdir()) == ["call (2).txt", "call.txt"]
    # A try that failed isn't marked: its retry is saved.
    status, data, _ = _upload_op(server, phone, token, b"x", "op-up-0003", digest="00" * 32)
    assert status == 422
    assert _upload_op(server, phone, token, b"x", "op-up-0003")[1]["saved"] == "call (3).txt"
    # The op is signed: changing it in the path breaks the signature.
    path = "/api/file?name=call.txt&op=op-up-0004"
    headers = phone.sign("POST", "/api/file?name=call.txt&op=op-up-0001")
    assert call(server, "POST", path, raw=b"y", token=token, headers=headers)[0] == 401


def test_a_queued_upload_still_arriving_is_kept_for_later(server, phone, received):
    token = _paired(server, phone)
    server.ops.running.add("op-up-0100")                          # the first try is still being received
    status, data, _ = _upload_op(server, phone, token, b"again", "op-up-0100")
    assert status == 503 and "error" in data                      # the phone keeps it queued (WAIT)
    assert not settings.MOBILE_FILES_DIR.exists() or list(settings.MOBILE_FILES_DIR.iterdir()) == []


def test_a_queued_chat_retried_while_it_runs_is_never_run_twice(server, phone):
    token = _paired(server, phone)
    started, release = threading.Event(), threading.Event()
    plain = server.fake.chat

    def slow(text, device):
        started.set()
        release.wait(10)
        return plain(text, device)

    server.fake.chat = slow
    body = {"text": "add milk to my to-do list", "op": "op-chat-0001"}
    first = {}
    worker = threading.Thread(target=lambda: first.update(answer=call(server, "POST", "/api/chat", body,
                                                                      token=token, phone=phone)))
    worker.start()
    try:
        assert started.wait(10)
        status, again, _ = call(server, "POST", "/api/chat", body, token=token, phone=phone)   # Wi-Fi came back
        assert status == 200 and again == {"ok": True, "duplicate": True, "reply": "", "pending": True}
    finally:
        release.set()
        worker.join(10)
    assert first["answer"][1]["reply"] == "echo: add milk to my to-do list"
    later = call(server, "POST", "/api/chat", body, token=token, phone=phone)[1]           # its reply was lost
    assert later["duplicate"] is True and later["pending"] is False
    assert server.fake.said == [("Pixel", "add milk to my to-do list")]                     # run once


def test_a_queued_chat_that_failed_runs_on_retry_but_a_timed_out_one_doesnt(server, phone):
    token = _paired(server, phone)
    plain = server.fake.chat

    def broken(text, device):
        raise RuntimeError("AURORA is still starting.")

    server.fake.chat = broken
    body = {"text": "hello", "op": "op-chat-0101"}
    assert call(server, "POST", "/api/chat", body, token=token, phone=phone)[0] == 503    # the phone keeps it
    server.fake.chat = plain
    assert call(server, "POST", "/api/chat", body, token=token, phone=phone)[1]["reply"] == "echo: hello"

    def late(text, device):
        plain(text, device)
        raise TimeoutError("AURORA took too long to answer.")    # the backend still finishes it

    server.fake.chat = late
    body = {"text": "remind me at 6", "op": "op-chat-0102"}
    assert call(server, "POST", "/api/chat", body, token=token, phone=phone)[0] == 500
    server.fake.chat = plain
    again = call(server, "POST", "/api/chat", body, token=token, phone=phone)[1]
    assert again["duplicate"] is True and again["pending"] is False
    assert [text for _, text in server.fake.said] == ["hello", "remind me at 6"]


def test_a_chat_aurora_couldnt_run_is_not_an_answer():
    """Paused, or its model failed: the bridge says so instead of answering, so a queued chat isn't lost."""
    class Signal:
        def emit(self, *args):
            pass

    class PausedBackend:
        remote_exchange = Signal()

        def on_gui(self, callback, value=None):
            callback(value)

        def send_message(self, text, replied, failed, source=""):
            failed("AURORA is paused. Resume it to continue.")

    from aurora.interface.mobile_bridge import MobileBridge
    with pytest.raises(RuntimeError, match="paused"):
        MobileBridge(PausedBackend(), timeout=2).chat("turn off the lights", "Pixel")


def test_a_retried_reminder_learns_its_id(syncing, phone):
    token = _paired(syncing, phone)
    body = {"text": "call  Mum", "due": "2026-12-01T18:00", "op": "op-rem-0201"}
    made = call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)[1]
    again = call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)[1]
    assert again["duplicate"] is True and again["id"] == made["id"]
    # Applied before results were kept: found by its text and time instead.
    with sqlite3.connect(syncing.store.path) as db:
        db.execute("DELETE FROM op_results")
    again = call(syncing, "POST", "/api/reminders", body, token=token, phone=phone)[1]
    assert again["duplicate"] is True and again["id"] == made["id"]
    # What a retry is told keeps ids and flags only, never the reminder's text.
    with sqlite3.connect(syncing.store.path) as db:
        call(syncing, "POST", "/api/reminders", dict(body, op="op-rem-0202"), token=token, phone=phone)
        stored = " ".join(row[0] for row in db.execute("SELECT result FROM op_results"))
    assert "Mum" not in stored and str(made["id"]) in stored
