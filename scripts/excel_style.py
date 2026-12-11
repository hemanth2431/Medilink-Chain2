"""Shared openpyxl styling and test-report sheet builders for MediLinkChain QA & Security Excel reports."""

from openpyxl.styles import Alignment, Border, Font, PatternFill, Side
from openpyxl.utils import get_column_letter

THIN_SIDE = Side(style="thin", color="D0D7DE")
CELL_BORDER = Border(left=THIN_SIDE, right=THIN_SIDE, top=THIN_SIDE, bottom=THIN_SIDE)

HEADER_FILL = PatternFill(start_color="1F4E78", end_color="1F4E78", fill_type="solid")
HEADER_FONT = Font(name="Calibri", size=11, bold=True, color="FFFFFF")

TITLE_FILL = PatternFill(start_color="0F2C59", end_color="0F2C59", fill_type="solid")
TITLE_FONT = Font(name="Calibri", size=14, bold=True, color="FFFFFF")

STATUS_STYLES = {
    "PASSED": (
        PatternFill(start_color="C6EFCE", end_color="C6EFCE", fill_type="solid"),
        Font(name="Calibri", size=10, bold=True, color="006100"),
    ),
    "FAILED": (
        PatternFill(start_color="FFC7CE", end_color="FFC7CE", fill_type="solid"),
        Font(name="Calibri", size=10, bold=True, color="9C0006"),
    ),
    "SKIPPED": (
        PatternFill(start_color="FFEB9C", end_color="FFEB9C", fill_type="solid"),
        Font(name="Calibri", size=10, bold=True, color="9C6500"),
    ),
}

SEVERITY_STYLES = {
    "CRITICAL": STATUS_STYLES["FAILED"],
    "HIGH": (
        PatternFill(start_color="FCE4D6", end_color="FCE4D6", fill_type="solid"),
        Font(name="Calibri", size=10, bold=True, color="C65911"),
    ),
    "MEDIUM": STATUS_STYLES["SKIPPED"],
    "LOW": STATUS_STYLES["PASSED"],
    "INFO": (
        PatternFill(start_color="E8F4FD", end_color="E8F4FD", fill_type="solid"),
        Font(name="Calibri", size=10, bold=True, color="1F4E78"),
    ),
}

CASE_HEADERS = [
    "Test Case ID",
    "Module Name",
    "Test Scenario",
    "Expected Result",
    "Actual Result",
    "Execution Status",
    "Execution Time",
    "Failure Reason",
]


def style_header_row(ws, row_idx, col_count):
    ws.row_dimensions[row_idx].height = 24
    for col in range(1, col_count + 1):
        cell = ws.cell(row=row_idx, column=col)
        cell.fill = HEADER_FILL
        cell.font = HEADER_FONT
        cell.alignment = Alignment(horizontal="center", vertical="center", wrap_text=True)
        cell.border = CELL_BORDER


def apply_status_style(cell, status_text, style_map=None):
    lookup = (status_text or "").strip().upper()
    mapping = style_map or STATUS_STYLES
    if lookup in mapping:
        fill, font = mapping[lookup]
        cell.fill = fill
        cell.font = font
    cell.alignment = Alignment(horizontal="center", vertical="center")


def auto_fit_columns(ws, min_width=12, max_width=52):
    for col in ws.columns:
        col_letter = get_column_letter(col[0].column)
        longest = 0
        for cell in col:
            val = str(cell.value or "")
            for line in val.splitlines():
                longest = max(longest, len(line))
        ws.column_dimensions[col_letter].width = max(min_width, min(max_width, longest + 4))


def write_summary_sheet(ws, title, stats_rows, module_rows=None):
    ws.title = "Summary"
    ws.merge_cells("A1:G1")
    tcell = ws["A1"]
    tcell.value = title
    tcell.fill = TITLE_FILL
    tcell.font = TITLE_FONT
    tcell.alignment = Alignment(horizontal="center", vertical="center")
    ws.row_dimensions[1].height = 30

    ws["A3"] = "Metric"
    ws["B3"] = "Value"
    ws["C3"] = "Notes"
    style_header_row(ws, 3, 3)

    row_num = 4
    for metric, val, note in stats_rows:
        c1 = ws.cell(row=row_num, column=1, value=metric)
        c2 = ws.cell(row=row_num, column=2, value=val)
        c3 = ws.cell(row=row_num, column=3, value=note)
        for c in (c1, c2, c3):
            c.border = CELL_BORDER
            c.alignment = Alignment(vertical="center", wrap_text=True)
        c1.font = Font(name="Calibri", size=10, bold=True)
        row_num += 1

    if module_rows:
        row_num += 1
        headers = [
            "Module Name",
            "Total Test Cases",
            "Passed Test Cases",
            "Failed Test Cases",
            "Skipped Test Cases",
            "Pass Percentage (Executed)",
            "Pass Percentage (Overall)",
        ]
        for idx, h in enumerate(headers, start=1):
            ws.cell(row=row_num, column=idx, value=h)
        style_header_row(ws, row_num, len(headers))
        row_num += 1
        for m in module_rows:
            vals = [
                m["module"],
                m["total"],
                m["passed"],
                m["failed"],
                m["skipped"],
                f"{m['pass_pct_executed']}%",
                f"{m['pass_pct_overall']}%",
            ]
            for idx, v in enumerate(vals, start=1):
                c = ws.cell(row=row_num, column=idx, value=v)
                c.border = CELL_BORDER
                c.alignment = Alignment(
                    horizontal="left" if idx == 1 else "center", vertical="center"
                )
            row_num += 1

    ws.freeze_panes = "A4"
    auto_fit_columns(ws, min_width=14, max_width=56)


def write_cases_sheet(ws, sheet_name, cases):
    ws.title = sheet_name
    for idx, h in enumerate(CASE_HEADERS, start=1):
        ws.cell(row=1, column=idx, value=h)
    style_header_row(ws, 1, len(CASE_HEADERS))

    for r_offset, tc in enumerate(cases, start=2):
        dur_ms = tc.get("durationMs", 0)
        dur_str = f"{dur_ms} ms" if dur_ms is not None else "0 ms"
        row_vals = [
            tc.get("id", ""),
            tc.get("module", ""),
            tc.get("scenario", ""),
            tc.get("expected", ""),
            tc.get("actual", ""),
            tc.get("status", "SKIPPED"),
            dur_str,
            tc.get("failureReason", ""),
        ]
        for c_idx, val in enumerate(row_vals, start=1):
            cell = ws.cell(row=r_offset, column=c_idx, value=val)
            cell.border = CELL_BORDER
            cell.alignment = Alignment(vertical="center", wrap_text=True)
            if c_idx == 6:
                apply_status_style(cell, str(val))

    ws.freeze_panes = "A2"
    ws.auto_filter.ref = f"A1:H{max(1, len(cases) + 1)}"
    auto_fit_columns(ws, min_width=12, max_width=50)


def compute_module_breakdown(cases):
    buckets = {}
    order = []
    for c in cases:
        mod = c.get("module", "General")
        if mod not in buckets:
            buckets[mod] = {"total": 0, "passed": 0, "failed": 0, "skipped": 0}
            order.append(mod)
        b = buckets[mod]
        b["total"] += 1
        st = (c.get("status") or "").upper()
        if st == "PASSED":
            b["passed"] += 1
        elif st == "FAILED":
            b["failed"] += 1
        else:
            b["skipped"] += 1

    rows = []
    for mod in order:
        b = buckets[mod]
        executed = b["passed"] + b["failed"]
        rows.append(
            {
                "module": mod,
                "total": b["total"],
                "passed": b["passed"],
                "failed": b["failed"],
                "skipped": b["skipped"],
                "pass_pct_executed": round((b["passed"] / executed) * 100, 2) if executed else 0.0,
                "pass_pct_overall": round((b["passed"] / b["total"]) * 100, 2) if b["total"] else 0.0,
            }
        )
    return rows
