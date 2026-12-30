"""Synthetic evidence checks. Never open a service connection."""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import report as r


def sample(seq):
    return {
        "seq": seq,
        "epoch": r.FIRST + 60 * seq,
        "issues": [],
        "release": "r64-177674c68d",
        "pid": 36448,
        "health": "UP",
        "draftsUnchanged": True,
        "tasks": [
            {"id": k, "table": v, "state": "ACTIVE", "version": 1}
            for k, v in r.TASKS.items()
        ],
    }


class Coverage(unittest.TestCase):
    def setUp(self):
        self.slots = sorted(r.SLOTS)
        self.rows = [
            (
                t * 1000,
                "SUCCESS",
                1,
                1,
                1,
                "qa64-metrics",
                t * 1000 + 6,
                t * 1000 + 10,
                "dispatch-" + str(t),
            )
            for t in self.slots
        ]
        self.output = {"ticks": [t // 300 for t in self.slots], "invalid": []}

    def assess(self):
        return r.reconcile(self.rows, self.output, r.SLOTS)

    def test_success(self):
        result = self.assess()
        self.assertEqual(
            (48, 48, 48, 10),
            tuple(result[t] for t in ["success", "attempts", "outputs", "p95FinishMs"]),
        )
        self.assertFalse(result["badOrSlow"])
        self.assertEqual(
            {}, r.validate_samples([sample(i) for i in range(241)], r.END + 60)
        )

    def test_perfect_count_can_conceal_duplicate_and_hole(self):
        self.rows[1] = self.rows[0]
        result = self.assess()
        self.assertEqual(result["duplicates"], 1)
        self.assertEqual(result["missing"], [self.slots[1]])

    def test_success_without_matching_output(self):
        self.output["ticks"].pop()
        self.output["invalid"].append(self.slots[3] // 300)
        self.output["ticks"].append(r.END // 300)
        result = self.assess()
        self.assertEqual(result["missingOutputs"], [self.slots[-1]])
        self.assertEqual(result["invalidOutputs"], [self.slots[3] // 300])
        self.assertEqual(result["unexpectedOutputs"], [r.END])

    def test_retry_worker_clock_and_terminal_failure(self):
        for i, (idx, value) in enumerate(
            [
                (3, 2),
                (5, "another"),
                (6, None),
                (1, "LOST"),
                (7, 1000 * self.slots[4] + 60000),
                (2, 2),
                (8, None),
            ]
        ):
            row = list(self.rows[i])
            row[idx] = value
            self.rows[i] = tuple(row)
        self.assertEqual(self.assess()["badOrSlow"], [s * 1000 for s in self.slots[:7]])

    def test_missing_sample_and_midrun_change(self):
        samples = [sample(0), sample(2)]
        samples[1].update(
            pid=1, draftsUnchanged=False, tasks=[], issues=["worker heartbeat"]
        )
        problems = r.validate_samples(samples, r.FIRST + 140)
        self.assertEqual(
            problems,
            {
                "missing sample": 1,
                "sample order": 1,
                "worker heartbeat": 1,
                "release": 1,
                "health or drafts": 1,
                "task identity": 1,
            },
        )

    def test_inflight_not_yet_due(self):
        self.assertFalse(r.validate_samples([sample(0)], r.FIRST + 61))
        self.assertFalse(
            r.reconcile([], {"ticks": [], "invalid": []}, set())["missing"]
        )


if __name__ == "__main__":
    unittest.main()
