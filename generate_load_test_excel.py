"""Generate MediLinkChain Load Test Excel report from actual load-results.json."""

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
    write_summary_sheet,
)

RESULTS_JSON = os.path.join(ROOT_DIR, "load-tests", "load-results.json")
OUT_XLSX = os.path.join(ROOT_DIR, "load-tests", "load_test_report.xlsx")


def build_load_report():
    if not os.path.exists(RESULTS_JSON):
        raise FileNotFoundError(
            f"Real load test results not found at {RESULTS_JSON}. Run node load-tests/baseline-load-test.js first."
        )

    with open(RESULTS_JSON, "r", encoding="utf-8") as f:
        data = json.load(f)

    lat = data.get("latencyMs", {})
    status_counts = data.get("statusCounts", {})
    sla_ok = data.get("slaPassed", False)

    stats_rows = [
        ("Target Endpoint", data.get("targetUrl", ""), "Non-destructive read-only HTTPS GET"),
        ("Virtual Users (VUs)", data.get("virtualUsers", 0), "Concurrent workers"),
        ("Configured Duration", f"{data.get('configuredDurationSec', 0)}s", f"Actual: {data.get('actualDurationSec', 0)}s"),
        ("Total Requests Sent", data.get("totalRequests", 0), "Actual observed HTTPS transactions"),
        ("Throughput (RPS)", f"{data.get('requestsPerSecond', 0)} req/s", "Observed requests per second"),
        ("Min / Avg / Max Latency", f"{lat.get('min', 0)} / {lat.get('avg', 0)} / {lat.get('max', 0)} ms", "End-to-end HTTPS round-trip latency"),
        ("P50 / P95 / P99 Latency", f"{lat.get('p50', 0)} / {lat.get('p95', 0)} / {lat.get('p99', 0)} ms", "Observed latency percentiles"),
        ("Server / Network Errors", data.get("serverOrNetworkErrors", 0), f"Error rate: {data.get('errorRatePercent', 0)}%"),
        ("Total Test Cases", 1, "Baseline load test SLA check"),
        ("Passed Test Cases", 1 if sla_ok else 0, "SLA requires errorRate < 5% and >0 requests"),
        ("Failed Test Cases", 0 if sla_ok else 1, "Zero synthetic data"),
        ("Skipped Test Cases", 0, "Executed in full"),
        ("Pass Percentage", "100.0%" if sla_ok else "0.0%", "SLA verification"),
        ("Generated At (UTC)", data.get("generatedAt", ""), "Actual test execution timestamp"),
    ]

    wb = Workbook()
    write_summary_sheet(wb.active, "MediLinkChain Baseline Load Test Report", stats_rows)

    ws_status = wb.create_sheet("HTTP Status Breakdown")
    headers = ["HTTP Code / Error", "Count", "SLA Interpretation", "Status"]
    for i, h in enumerate(headers, start=1):
        ws_status.cell(row=1, column=i, value=h)
    style_header_row(ws_status, 1, len(headers))

    row = 2
    for code, count in status_counts.items():
        is_err = str(code).startswith("ERR:") or (str(code).isdigit() and int(code) >= 500)
        verdict = "FAILED" if is_err else "PASSED"
        interp = "Network / 5xx error" if is_err else "Healthy HTTP response"
        vals = [str(code), count, interp, verdict]
        for col_i, val in enumerate(vals, start=1):
            c = ws_status.cell(row=row, column=col_i, value=val)
            c.border = CELL_BORDER
            if col_i == 4:
                apply_status_style(c, verdict)
        row += 1

    auto_fit_columns(ws_status, min_width=14, max_width=48)
    wb.save(OUT_XLSX)
    print(f"Saved Load Test Report -> {OUT_XLSX}")


if __name__ == "__main__":
    build_load_report()
