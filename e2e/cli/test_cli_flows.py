import json
import os
import pathlib
import re
import stat
import tempfile
import unittest

import cli_support as support
from cli_support import CliSession, admin_token, http_json, server_url, unique_name


class CliFlowTests(unittest.TestCase):
    def test_calc_eval_render_and_config_persistence(self):
        """Smoke: real cmdClient connects, computes, renders HTML, and exits cleanly."""
        session = CliSession("calc-flow")
        try:
            session.send(f"connect {server_url()}", expect="connect: OK")
            session.send("calc")
            session.send("setvar tick PT12H", expect=r"set tickDuration")
            session.send(
                'add cb=anavar d=100 s=PT24H t=PT72H fn="every day"',
                expect=r"add \[0\]",
            )
            session.send("show", expect=r"\[0\]:.*anavar")
            # show prints a single line containing both the compound and frequency
            self.assertIn("every day", session.child.before + session.child.after)
            session.send("eval", expect=r"eval: 1 items:")
            session.send("result", expect=r"\+\d+(?:\.\d+)?d\|[\d. -]+")
            with tempfile.TemporaryDirectory(prefix="drugcalc-cli-render-") as tmp:
                plot_path = pathlib.Path(tmp) / "plot.html"
                session.send(f"render {plot_path}", expect="saved ")
                self.assertTrue(plot_path.is_file(), "render did not write plot HTML")
                html = plot_path.read_text(encoding="utf-8")
                self.assertIn("<html", html.lower())
                self.assertIn("<div", html.lower())
                self.assertIn("plotly", html.lower())
                self.assertGreater(len(html), 500)
            session.send("quit")
            session.close()
        finally:
            session.close()

        config = session.config_path()
        self.assertTrue(config.is_file(), "dc-client.json was not written on exit")
        mode = stat.S_IMODE(config.stat().st_mode)
        self.assertEqual(mode, 0o600)
        persisted = json.loads(config.read_text(encoding="utf-8"))
        self.assertEqual(len(persisted["forCalc"]["reqCycles"]), 1)
        self.assertEqual(persisted["forCalc"]["reqCycles"][0]["compoundOrBlend"], "anavar")

    def test_data_sections_commit_in_dependency_order(self):
        """Smoke: data editor writes pending entries and commits frequencies -> compounds -> blends."""
        freq = unique_name("e2e-cli-freq")
        compound = unique_name("e2e-cli-comp")
        blend = unique_name("e2e-cli-blend")
        session = CliSession("data-commit")
        try:
            session.send(f"connect {server_url()}", expect="connect: OK")
            session.send(
                f"login {support.env('E2E_ADMIN_USER')} {support.env('E2E_ADMIN_PASS')}",
                expect="login ok",
            )
            session.send("data")
            session.send("frequencies")
            session.send(f"new {freq} PT24H", expect=f"new frequency {freq}")
            session.send("save")
            session.send("quit")

            session.send("compounds")
            session.send(f"new {compound} halfLife=PT6H", expect=r"new compound .*" + re.escape(compound))
            session.send("save")
            session.send("quit")

            session.send("blends")
            session.send(
                f"new {blend} {compound}=10 anavar=20",
                expect=f"new blend {blend}",
            )
            session.send("save")
            session.send("quit")

            session.send("list-local", expect=re.escape(freq))
            session.send("commit", expect=r"commit: new data")
            session.close()
        finally:
            session.close()

        token = admin_token()
        status, freq_value = http_json("GET", f"/api/data/frequencies/{freq}", token=token)
        self.assertEqual(status, 200)
        self.assertEqual(freq_value["values"], ["PT24H"])

        status, compound_value = http_json(
            "GET",
            f"/api/data/compounds/{compound}/-",
            token=token,
        )
        self.assertEqual(status, 200)
        self.assertEqual(compound_value["halfLife"], "PT6H")

        status, blend_value = http_json("GET", f"/api/data/blends/{blend}", token=token)
        self.assertEqual(status, 200)
        self.assertEqual(
            blend_value["components"],
            {f"{compound}=": 10.0, "anavar=": 20.0},
        )


if __name__ == "__main__":
    unittest.main()
