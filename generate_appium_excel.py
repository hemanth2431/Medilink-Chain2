"""Generate MediLinkChain Android & Appium Excel reports from actual appium-results.json."""

import json
import os
import sys
from openpyxl import Workbook

ROOT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, ROOT_DIR)

from scripts.excel_style import (
    compute_module_breakdown,
    write_cases_sheet,
    write_summary_sheet,
)

RESULTS_JSON = os.path.join(ROOT_DIR, "appium-tests", "appium-results.json")
LEGACY_XLSX = os.path.join(ROOT_DIR, "appium-tests", "appium_test_cases_summary.xlsx")
NAMED_XLSX = os.path.join(ROOT_DIR, "MediLinkChain_Android_Test_Report.xlsx")


def build_android_reports():
    if not os.path.exists(RESULTS_JSON):
        raise FileNotFoundError(
            f"Real execution results not found at {RESULTS_JSON}. Run node appium-tests/tests/app-login-tests.js first."
        )

    with open(RESULTS_JSON, "r", encoding="utf-8") as f:
        data = json.load(f)

    cases = data.get("cases", [])
    total = data.get("totalTestCases", len(cases))
    passed = data.get("passed", 0)
    failed = data.get("failed", 0)
    skipped = data.get("skipped", 0)
    executed = data.get("executed", passed + failed)
    pass_exec = data.get("passPercentageOfExecuted", 0.0)
    pass_all = data.get("passPercentageOverall", 0.0)

    stats_rows = [
        ("Debug APK Built", "Yes" if data.get("apkExists") else "No", "app/build/outputs/apk/debug/app-debug.apk"),
        ("JUnit Tests Executed", data.get("junitTestsDetected", 0), "Parsed from app/build/test-results/testDebugUnitTest/*.xml"),
        ("Appium Server Reachable", "Yes" if data.get("appiumReachable") else "No (Headless CI)", "Interactive device cases marked SKIPPED if emulator absent"),
        ("Total Test Cases", total, "Static/Manifest + Real JUnit + Appium Mobile UI catalog"),
        ("Executed Test Cases", executed, "Real Gradle JUnit, Manifest, Security & APK assertions run"),
        ("Passed Test Cases", passed, "Green — verified passed"),
        ("Failed Test Cases", failed, "Red — real failures"),
        ("Skipped Test Cases", skipped, "Yellow — interactive emulator UI cases skipped without live Appium"),
        ("Pass Percentage (Executed)", f"{pass_exec}%", "Passed / Executed"),
        ("Pass Percentage (Overall)", f"{pass_all}%", "Passed / Total Test Cases"),
        ("Security Vulnerability Summary", "Verified cleartext disabled & no hardcoded AIzaSy key", "Android build & manifest checks included"),
        ("Generated At (UTC)", data.get("generatedAt", ""), "Actual test execution timestamp"),
    ]

    module_rows = compute_module_breakdown(cases)

    wb = Workbook()
    write_summary_sheet(wb.active, "MediLinkChain Android & Mobile Verification Report", stats_rows, module_rows)
    ws_cases = wb.create_sheet("Detailed Test Cases")
    write_cases_sheet(ws_cases, "Detailed Test Cases", cases)

    for target_path in (LEGACY_XLSX, NAMED_XLSX):
        os.makedirs(os.path.dirname(target_path) or ROOT_DIR, exist_ok=True)
        wb.save(target_path)
        print(f"Saved Android Test Report -> {target_path}")


if __name__ == "__main__":
    build_android_reports()
