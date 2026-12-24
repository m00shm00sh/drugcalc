import json
import os
import pathlib
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

import pexpect


REPO_ROOT = pathlib.Path(__file__).resolve().parents[2]
DEFAULT_CMDCLIENT = REPO_ROOT / "cmdClient/build/install/cmdClient/bin/cmdClient"


def env(name):
    value = os.environ.get(name)
    if not value:
        raise RuntimeError(f"missing required E2E environment variable {name}")
    return value


class CliSession:
    """Drives the real cmdClient KREPL process through a pty with pexpect."""

    def __init__(self, label, cwd=None):
        self.label = label
        self.cwd = cwd or tempfile.mkdtemp(prefix=f"drugcalc-cli-{label}-")
        self.artifact_dir = pathlib.Path(os.environ.get("E2E_ARTIFACT_DIR", tempfile.gettempdir()))
        self.artifact_dir.mkdir(parents=True, exist_ok=True)
        self.transcript_path = self.artifact_dir / f"cli-{label}.log"
        self._log = self.transcript_path.open("w", encoding="utf-8")
        command = os.environ.get("E2E_CMDCLIENT_BIN", str(DEFAULT_CMDCLIENT))
        child_env = os.environ.copy()
        self.child = pexpect.spawn(
            command,
            cwd=self.cwd,
            env=child_env,
            encoding="utf-8",
            timeout=25,
            dimensions=(40, 240),
        )
        self._closed = False
        self.child.logfile_read = self._log
        self.child.logfile_send = self._log
        self.child.setecho(False)
        self.expect_prompt()

    def expect_prompt(self, timeout=25):
        self.child.expect(r"\$ ", timeout=timeout)

    def send(self, line, expect=None, timeout=25):
        self.child.sendline(line)
        if expect is not None:
            self.child.expect(expect, timeout=timeout)
        self.expect_prompt(timeout=timeout)

    def send_confirm(self, line, expect, confirm_pattern=r"confirm .+:", timeout=25):
        self.child.sendline(line)
        self.child.expect(confirm_pattern, timeout=timeout)
        self.child.sendline("y")
        self.child.expect(expect, timeout=timeout)
        self.expect_prompt(timeout=timeout)

    def send_expect_error(self, line, expect=None, timeout=25):
        self.child.sendline(line)
        self.child.expect(r":E\)|:E\)|\(E\)", timeout=timeout)
        if expect is not None:
            self.child.expect(expect, timeout=timeout)
        self.expect_prompt(timeout=timeout)

    def close(self):
        if self._closed:
            return
        self._closed = True
        try:
            if self.child.isalive():
                self.child.sendline("quit-all")
                self.child.expect(pexpect.EOF, timeout=15)
        except Exception:  # noqa: BLE001
            pass
        finally:
            self.child.close(force=True)
            self._log.flush()
            self._log.close()

    def config_path(self):
        return pathlib.Path(self.cwd) / "dc-client.json"


def server_url():
    return env("E2E_SERVER_URL")


def http_json(method, path, token=None, body=None, expect_status=200):
    url = server_url().rstrip("/") + path
    data = None
    headers = {"Accept": "application/json"}
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            status = response.status
            raw = response.read().decode("utf-8")
    except urllib.error.HTTPError as error:
        status = error.code
        raw = error.read().decode("utf-8")
        error.close()
    if expect_status is not None and status != expect_status:
        raise AssertionError(f"{method} {path}: expected {expect_status}, got {status}: {raw}")
    if raw.strip() == "":
        return status, None
    try:
        return status, json.loads(raw)
    except json.JSONDecodeError:
        return status, raw


def admin_token():
    return env("E2E_ADMIN_TOKEN")


def unique_name(prefix):
    return f"{prefix}-{int(time.time() * 1000)}-{os.urandom(2).hex()}"


def assert_eventually(check, message, timeout=10.0, interval=0.2):
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            value = check()
            if value:
                return value
        except Exception as error:  # noqa: BLE001
            last_error = error
        time.sleep(interval)
    raise AssertionError(f"{message}{': ' + str(last_error) if last_error else ''}")
