"""Generate MediLinkChain_Complete_Test_Summary.xlsx aggregating real results across Web, Android, Load, and Security suites."""

import json
import os
import sys
from openpyxl import Workbook

ROOT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, ROOT_DIR)

from scripts.excel_style import (
    CELL_BORDER,
    apply_status_style,
    auto_fit_columns,
    style_header_row,
    write_cases_sheet,
    write_summary_sheet,
)

SELENIUM_JSON = os.path.join(ROOT_DIR, "selenium-tests", "selenium-results.json")
APPIUM_JSON = os.path.join(ROOT_DIR, "appium-tests", "appium-results.json")
LOAD_JSON = os.path.join(ROOT_DIR, "load-tests", "load-results.json")
DAST_JSON = os.path.join(ROOT_DIR, "Vulnerability Test Results", "dast-results.json")
MASTER_XLSX = os.path.join(ROOT_DIR, "MediLinkChain_Complete_Test_Summary.xlsx")


def load_json(path):
    if not os.path.exists(path):
        return {}
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def build_master_summary():
    sel = load_json(SELENIUM_JSON)
    app = load_json(APPIUM_JSON)
    load = load_json(LOAD_JSON)
    dast = load_json(DAST_JSON)

    sel_cases = sel.get("cases", [])
    app_cases = app.get("cases", [])
    dast_cases = dast.get("checks", [])

    # Convert baseline load SLA into an explicit test case row so every suite is represented uniformly
    load_cases = []
    if load:
        sla_ok = load.get("slaPassed", False)
        lat = load.get("latencyMs", {})
        load_cases.append({
            "id": "LOAD_001",
            "module": "Baseline Performance & Load Testing",
            "scenario": f"{load.get('virtualUsers', 0)} VUs for {load.get('actualDurationSec', 0)}s against HTTPS Auth Health",
            "expected": "Error rate < 5.0% under sustained concurrent load",
            "actual": f"{load.get('totalRequests', 0)} reqs | {load.get('requestsPerSecond', 0)} req/s | avg={lat.get('avg', 0)}ms | err={load.get('errorRatePercent', 0)}%",
            "status": "PASSED" if sla_ok else "FAILED",
            "durationMs": round(load.get("actualDurationSec", 0) * 1000),
            "failureReason": "" if sla_ok else f"Error rate {load.get('errorRatePercent', 0)}% exceeded SLA",
        })

    combined_cases = sel_cases + app_cases + load_cases + dast_cases
    total = len(combined_cases)
    passed = sum(1 for c in combined_cases if c.get("status") == "PASSED")
    failed = sum(1 for c in combined_cases if c.get("status") == "FAILED")
    skipped = sum(1 for c in combined_cases if c.get("status") == "SKIPPED")
    executed = passed + failed
    pass_exec = round((passed / executed) * 100, 2) if executed else 0.0
    pass_all = round((passed / total) * 100, 2) if total else 0.0

    crit_dast = dast.get("criticalFailures", 0)
    sec_summary = (
        f"DAST: {dast.get('passed', 0)}/{dast.get('totalChecks', 0)} passed, Critical DAST failures: {crit_dast}. "
        "Full SAST/Trivy/Gitleaks detail in MediLinkChain_Security_Test_Report.xlsx"
    )

    stats_rows = [
        ("Total Test Cases", total, "All Web/API, Android/JUnit/Appium, Load, and DAST cases"),
        ("Executed Test Cases", executed, "Cases actually executed against real targets"),
        ("Passed Test Cases", passed, "Green — verified real passes"),
        ("Failed Test Cases", failed, "Red — real failures"),
        ("Skipped Test Cases", skipped, "Yellow — external Web UI / Appium emulator unavailable"),
        ("Pass Percentage (Executed)", f"{pass_exec}%", "Passed / Executed"),
        ("Pass Percentage (Overall)", f"{pass_all}%", "Passed / Total Test Cases"),
        ("Security Vulnerability Summary", sec_summary, "Non-destructive DAST + SAST assessment"),
        ("Web Test Report", "MediLinkChain_Web_Test_Report.xlsx", sel.get("webServerNote", "")),
        ("Android Test Report", "MediLinkChain_Android_Test_Report.xlsx", f"JUnit cases={app.get('junitTestsDetected', 0)}"),
        ("Security Test Report", "MediLinkChain_Security_Test_Report.xlsx", dast.get("targetBaseUrl", "")),
    ]

    wb = Workbook()
    write_summary_sheet(wb.active, "MediLinkChain Complete QA & Security Test Summary", stats_rows)

    ws_suites = wb.create_sheet("Suite Breakdown")
    headers = [
        "Suite Name",
        "Total Test Cases",
        "Passed Test Cases",
        "Failed Test Cases",
        "Skipped Test Cases",
        "Pass Percentage (Executed)",
        "Status",
    ]
    for i, h in enumerate(headers, start=1):
        ws_suites.cell(row=1, column=i, value=h)
    style_header_row(ws_suites, 1, len(headers))

    suite_rows = [
        ("Web & API (Selenium)", sel_cases),
        ("Android & Appium (JUnit + APK)", app_cases),
        ("Baseline Load Testing", load_cases),
        ("Security DAST Probes", dast_cases),
    ]
    for r_i, (name, items) in enumerate(suite_rows, start=2):
        p = sum(1 for x in items if x.get("status") == "PASSED")
        fl = sum(1 for x in items if x.get("status") == "FAILED")
        sk = sum(1 for x in items if x.get("status") == "SKIPPED")
        ex = p + fl
        pct = f"{round((p / ex) * 100, 2) if ex else 0.0}%"
        verdict = "FAILED" if fl > 0 else ("PASSED" if ex > 0 else "SKIPPED")
        vals = [name, len(items), p, fl, sk, pct, verdict]
        for c_i, v in enumerate(vals, start=1):
            c = ws_suites.cell(row=r_i, column=c_i, value=v)
            c.border = CELL_BORDER
            if c_i == 7:
                apply_status_style(c, verdict)
    auto_fit_columns(ws_suites, min_width=14, max_width=48)

    ws_all = wb.create_sheet("All Executed & Skipped Cases")
    write_cases_sheet(ws_all, "All Executed & Skipped Cases", combined_cases)

    wb.save(MASTER_XLSX)
    print(f"Saved Master Complete Test Summary -> {MASTER_XLSX}")


if __name__ == "__main__":
    build_master_summary()
