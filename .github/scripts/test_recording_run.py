"""Check the named monolith recording used by CI."""
import json
import os
import pathlib
import re
import sys


def test_ac_rep_35_finalized_sample_recording():
    log = pathlib.Path(os.environ["RUNNER_TEMP"], "monolith-recording.log").read_text()
    runs = {(run_id, pathlib.Path(root.strip()) / "runs" / run_id)
            for run_id, root in re.findall(r"Topolith recording run-id=(\S+) directory=([^\r\n]+)", log)}
    for name, expected in [("MonolithPaymentTest", True), ("MonolithLoopbackPaymentTest", False)]:
        test_class = "io.github.rey5137.topolith.samples.hosts.monolith." + name
        files = [(run_id, directory / (test_class + ".jsonl")) for run_id, directory in runs
                 if (directory / (test_class + ".jsonl")).is_file()]
        assert len(files) == 1, (name, files)
        run_id, file = files[0]
        rows = [json.loads(line) for line in file.read_text().splitlines()]
        assert len(rows) >= 2, file
        assert rows[0] == {"type": "header", "format-version": 2,
                           "run-id": run_id, "test-class": test_class}, file
        assert rows[-1]["type"] == "audit", file
        assert rows[-1]["status"] == "complete", file
        assert any(row["type"] == "call" for row in rows) == expected, file
        assert expected or len(rows) == 2, file
        if expected:
            pathlib.Path(os.environ["RUNNER_TEMP"], "recording-run-id").write_text(run_id)
            pathlib.Path(os.environ["RUNNER_TEMP"], "recording-root").write_text(str(file.parent.parent.parent))
            for method in ["ac_evt_17_payment_event_marks_user_order_paid",
                           "ac_test_05_user_route_charges_payment_when_user_is_internal"]:
                invocation = test_class + "#" + method
                assert any(row["type"] == "call" and row["test"] == invocation
                           and row["caller"] == "user" and row["callee"] == "payment"
                           and row["contract"] == "io.github.rey5137.topolith.samples.payment.api.PaymentApi"
                           and row["method"] == "charge" and row["count"] > 0 for row in rows), invocation
    print("Monolith v2 recording checks passed")


def check_report():
    report = json.loads(pathlib.Path("samples/hosts/monolith/target/topolith/report/payment.json").read_text())
    assert report["recording"]["coverage"] == "verified"
    invocation = ("io.github.rey5137.topolith.samples.hosts.monolith.MonolithPaymentTest#"
                  "ac_test_05_user_route_charges_payment_when_user_is_internal")
    expected = {"test": invocation, "caller": "user", "callee": "payment",
                "contract": "io.github.rey5137.topolith.samples.payment.api.PaymentApi", "method": "charge"}
    assert any(finding["kind"] == "MEASURED_CALL_VOLUME"
               and all(finding["evidence"].get(key) == value for key, value in expected.items())
               for finding in report["findings"])
    print("Monolith report tuple and coverage checks passed")


if __name__ == "__main__":
    if sys.argv[1:] == ["report"]:
        check_report()
    else:
        test_ac_rep_35_finalized_sample_recording()
