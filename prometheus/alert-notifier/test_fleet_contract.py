"""gsm_safe against the fleet contract fleet-contracts/sms-text-sanitizer.json.

The same file, byte for byte, is committed in ticketing-system and InnRewards,
and every Java SmsTextSanitizer runs it too. See CLAUDE.md, "Copied code is
pinned by a shared contract".

Run: python3 -m unittest discover -s prometheus/alert-notifier -v
"""

import hashlib
import json
import os
import unittest

import alert_notifier as an

# SHA-256 of the contract (CR bytes removed). Equal in every repo that holds it.
CONTRACT_SHA256 = "14f01b4b7265ed8292655135a082cb7d782bb6f40313cd74a893785659a1644f"
CONTRACT = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                        "..", "..", "fleet-contracts", "sms-text-sanitizer.json")


class SmsTextSanitizerFleetContractTest(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        with open(CONTRACT, "rb") as f:
            cls.raw = f.read()
        cls.contract = json.loads(cls.raw.decode("utf-8"))

    def test_the_contract_is_the_version_this_repo_pinned(self):
        self.assertEqual("sms-text-sanitizer", self.contract["family"])
        self.assertEqual(
            CONTRACT_SHA256, hashlib.sha256(self.raw.replace(b"\r", b"")).hexdigest(),
            "fleet-contracts/sms-text-sanitizer.json changed. Make every copy pass it, then record "
            "the new hash here AND in every other copy's test, with the same file in both repos.")

    def test_every_case(self):
        for case in self.contract["cases"]:
            with self.subTest(case["id"]):
                self.assertEqual(case["expect"], an.gsm_safe(case["input"]))


if __name__ == "__main__":
    unittest.main()
