import threading
import time
import unittest
import urllib.error
import urllib.request

import cli_support as support
from cli_support import CliSession, http_json, server_url, unique_name


class CliFailureTests(unittest.TestCase):
    def test_connect_failure_is_reported_and_prompt_recovers(self):
        session = CliSession("connect-failure")
        try:
            session.send_expect_error("connect http://127.0.0.1:1", expect="ConnectException")
            session.send("levels")
        finally:
            session.close()

    def test_calc_timeout_is_reported_as_error_without_quitting(self):
        session = CliSession("calc-timeout")
        try:
            session.send(f"connect {server_url()}", expect="connect: OK")
            session.send("calc")
            session.send(
                'add cb=anavar d=100 s=PT24H t=PT72H fn="every day"',
                expect=r"add \[0\]",
            )
            session.send_expect_error("eval", expect="408|timeout|Request Timeout")
            session.send("listvars")
        finally:
            session.close()

    def test_commit_aborts_after_three_consecutive_rate_limit_exhaustions(self):
        """A single pending item hits the default 3-consecutive-429 abort target."""
        freq = unique_name("e2e-cli-ratelimit")
        stop = threading.Event()

        def hammer():
            url = server_url().rstrip("/") + "/api/data/compounds"
            while not stop.is_set():
                try:
                    urllib.request.urlopen(url, timeout=1).close()
                except urllib.error.HTTPError as error:
                    error.close()
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(0.01)

        session = CliSession("rate-limit-abort")
        workers = []
        try:
            session.send(f"connect {server_url()}", expect="connect: OK")
            session.send(
                f"login {support.env('E2E_ADMIN_USER')} {support.env('E2E_ADMIN_PASS')}",
                expect="login ok",
            )
            workers = [threading.Thread(target=hammer, daemon=True) for _ in range(3)]
            for worker in workers:
                worker.start()
            time.sleep(0.2)
            session.send("data")
            session.send("frequencies")
            session.send(f"new {freq} PT24H", expect=f"new frequency {freq}")
            session.send("save")
            session.send("quit")
            session.send(
                "commit",
                expect=r"commit: partial new frequency\(ies\); applied 0, remaining 1 .*3 consecutive",
                timeout=15,
            )
        finally:
            stop.set()
            for worker in workers:
                worker.join(timeout=2)
            session.close()

        time.sleep(1.1)
        status, _ = http_json("GET", f"/api/data/frequencies/{freq}", expect_status=None)
        self.assertEqual(status, 404, "rate-limited commit must remain all-or-nothing")


if __name__ == "__main__":
    unittest.main()
