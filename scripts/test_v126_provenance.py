"""Synthetic only. No MySQL process, credentials, network, or repository data."""
import copy
import csv
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import unittest
import uuid
from pathlib import Path

from cryptography.fernet import Fernet

TOOL = Path(__file__).resolve().with_name("v126_provenance.py")


def snapshot(version):
    data = [["v126-snapshot/1", str(uuid.uuid4()), f"2026-12-{version-120:02} 12:00:00",
             "0" * 64, version, 0, 3, "-2011953517" if version >= 126 else None, 56, 247]]
    for i, state in enumerate(["catalog"] * 56 + ["pending"] * 150 + ["approved"] * 48 + ["rejected"] * 49):
        table = "product" if state == "catalog" else "pending_product_application"
        pk = str(110000 + i)
        qty = "1.000" if i == 55 or version >= 126 else None
        data.append([table, pk, hashlib.sha256(pk.encode()).hexdigest(),
                     "before" if i == 55 or version == 125 else "after", state, "1", "1", qty])
    return data + [["end-v126-snapshot/1", data[0][2]]]


class ProvenanceTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.vault = Path(folder.name)
        self.env = dict(os.environ, SPD_V126_AUDIT_KEY=Fernet.generate_key().decode(),
                        SPD_V126_REVIEW_KEY=Fernet.generate_key().decode())
        self.before, self.after = snapshot(125), snapshot(126)

    def cmd(self, mode, data, *extra, fail=False):
        body = copy.deepcopy(data)
        body[0][1] = str(uuid.uuid4())
        p = subprocess.run([sys.executable, "-B", str(TOOL), mode, "--vault",
                            str(self.vault), *extra], capture_output=True, env=self.env,
                           input=b"".join(json.dumps(v).encode() + b"\n" for v in body))
        self.assertEqual(p.returncode, 2 if fail else 0, p.stderr)
        self.assertNotIn(b"110000", p.stderr + p.stdout)
        return json.loads(p.stdout) if p.stdout else {}

    def test_live_cycle_without_assuming_one_is_evidence(self):
        self.assertTrue(self.cmd("capture", self.before)["scope_matches_302"])
        self.assertTrue(self.cmd("recheck", self.before)["preflight_unchanged"])
        self.assertEqual(self.cmd("verify", self.after)["verified_cells"], 302)
        self.assertEqual(self.cmd("report", self.after)["states"], {"migration_default_unconfirmed": 302})
        report = next(self.vault.glob("review-*.csv"))
        with report.open() as f:
            rows = list(csv.DictReader(f))
        self.assertEqual(len(rows), 302)  # the 303rd row already had 1; excluded
        self.assertFalse(any("110000" == v for r in rows for v in r.values()))
        self.cmd("attest", self.after, "--ref", rows[0]["cell_ref"],
                 "--evidence-sha256", hashlib.sha256(b"synthetic approval").hexdigest())
        self.assertEqual(self.cmd("report", self.after)["states"]["signoff_digest_recorded_unverified"], 1)
        self.assertNotIn("explicitly_confirmed", self.cmd("report", self.after)["states"])
        self.after[1][3] = "later"
        statuses = self.cmd("report", self.after)["states"]
        self.assertEqual(statuses["changed_since_migration_review_required"], 1)
        self.assertNotIn("signoff_digest_recorded_unverified", statuses)
        self.after[1][2] = "f" * 64
        self.assertEqual(self.cmd("report", self.after)["states"]["identity_unconfirmed"], 1)

    def test_drift_and_tampering(self):
        self.cmd("capture", self.before)
        self.cmd("capture", self.before, fail=True)
        self.before[1][3] = "later"
        self.cmd("recheck", self.before, fail=True)
        for i, j, bad in [(0, 3, "9" * 64), (0, 5, 1), (0, 7, "0"),
                          (1, 4, "deleted"), (1, 7, None), (56, 6, "2"), (56, 3, "later")]:
            changed = copy.deepcopy(self.after)
            changed[i][j] = bad
            self.cmd("verify", changed, fail=True)
        self.cmd("verify", self.after[:-1], fail=True)
        sealed = self.vault / "before.v126"
        token = sealed.read_bytes()
        self.assertNotIn(b"purchase_package_qty", token)
        sealed.write_bytes(token[:-12] + b"tamper")
        self.cmd("verify", self.after, fail=True)

    def test_historical_window_cannot_be_recreated_from_a_later_snapshot(self):
        self.cmd("capture", self.after, fail=True)
        missing = copy.deepcopy(self.before)
        missing[0][6] = 2
        self.cmd("capture", missing, fail=True)
        self.assertFalse(list(self.vault.iterdir()))
        self.cmd("capture", self.before)
        later = copy.deepcopy(self.after)
        later[0][4] = 140
        self.cmd("verify", later, fail=True)
        self.assertFalse((self.vault / "verified.v126").exists())

    def test_other_fields_and_nonpositive_values_are_not_approved(self):
        self.before[1][5:7] = ["0", "-1"]
        got = self.cmd("capture", self.before, fail=True)
        self.assertEqual(got["non_null"], 2)
        self.assertEqual(got["fields"], dict(min_purchase_qty=1, conversion_rate=1,
                                             purchase_package_qty=302))
        self.cmd("verify", self.after, fail=True)

    def test_refuses_missing_evidence_and_repository_output(self):
        self.cmd("report", self.after, fail=True)
        original = self.vault
        self.vault = original / "OneDrive - synthetic"
        self.vault.mkdir()
        self.cmd("capture", self.before, fail=True)
        self.assertFalse(list(self.vault.iterdir()))
        self.vault = TOOL.parent
        self.cmd("capture", self.before, fail=True)


if __name__ == "__main__":
    unittest.main()
