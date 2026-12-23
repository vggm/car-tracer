"""DTC catalog (SAE J2012 generic titles, Spanish) and /averias text."""
import json
import sqlite3
from pathlib import Path

from app import fmt

# One catalogue for the server and the tablet: the Android build copies this file into the app.
CATALOG_FILE = Path(__file__).with_name("dtc_catalog.json")
CATALOG: dict[str, str] = {
    code: entry["desc"]
    for code, entry in json.loads(CATALOG_FILE.read_text(encoding="utf-8"))["codes"].items()
}


def describe(code: str) -> str:
    desc = CATALOG.get(code)
    if code.startswith("P1"):
        return f"{desc} (código de Peugeot)" if desc else "Código de Peugeot sin descripción en el catálogo"
    return desc or "Código sin descripción en el catálogo"


def latest_dtc(conn: sqlite3.Connection) -> tuple[int, list[str], list[str]] | None:
    row = conn.execute(
        "SELECT ts, data FROM records WHERE type='dtc' ORDER BY ts DESC LIMIT 1"
    ).fetchone()
    if row is None:
        return None
    d = json.loads(row[1])
    return row[0], list(d.get("active") or []), list(d.get("pending") or [])


def group_codes(
    active: list[str], pending: list[str]
) -> tuple[list[tuple[str, bool]], list[str]]:
    """Split into (confirmed as (code, recurring), watching). Deduped, order kept."""
    act = list(dict.fromkeys(active))
    pend = list(dict.fromkeys(pending))
    pend_set, act_set = set(pend), set(act)
    confirmed = [(c, c in pend_set) for c in act]
    watching = [c for c in pend if c not in act_set]
    return confirmed, watching


def format_codes(
    codes: list[str], mark_new: set[str] = frozenset(), suffix: str = ""
) -> list[str]:
    return [
        f"• {'🆕 ' if c in mark_new else ''}{c} · {describe(c)}{suffix}" for c in codes
    ]


def format_averias(conn: sqlite3.Connection, now_ms: int, tz: str) -> str:
    latest = latest_dtc(conn)
    if latest is None:
        return "Todavía no se han leído las averías."
    ts, active, pending = latest
    when = fmt.when(ts, now_ms, tz)
    confirmed, watching = group_codes(active, pending)
    if not confirmed and not watching:
        return f"✅ Sin averías · leídas {when}"
    lines = [f"⚠️ Averías · leídas {when}"]
    if confirmed:
        lines += ["", f"🔴 Confirmadas ({len(confirmed)})"]
        for code, recurring in confirmed:
            lines += format_codes([code], suffix=" · sigue fallando" if recurring else "")
    if watching:
        lines += ["", f"🟡 En observación ({len(watching)})", *format_codes(watching)]
    return "\n".join(lines)
