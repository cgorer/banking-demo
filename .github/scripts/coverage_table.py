"""JaCoCo sonuçlarından PR yorumundaki tabloyu üretir (SPEC 20.4).

Kullanım: python3 coverage_table.py '["account"]' SONUÇ_KLASÖRÜ [MAIN_KLASÖRÜ MAIN_COMMIT]
Klasörlerde servis başına bir <servis>.csv bulunur.
"""

import csv
import json
import sys
from pathlib import Path

from affected_services import SERVICES


def read(folder):
    """Servis başına kapsanan ve toplam satır ile dal sayısı."""
    return {file.stem: _counts(file) for file in sorted(Path(folder).glob("*.csv"))}


def _counts(file):
    with file.open(newline="") as lines:
        rows = list(csv.DictReader(lines))

    def total(kind):
        covered = sum(int(row[f"{kind}_COVERED"]) for row in rows)
        return covered, covered + sum(int(row[f"{kind}_MISSED"]) for row in rows)

    return {"line": total("LINE"), "branch": total("BRANCH")}


def table(tested, current, main, main_commit):
    """tested: bu PR'da testi çalıştırılan servisler; sonucu yoksa testi düşmüştür."""
    compared = f" (son tam çalışma `{main_commit[:7]}` ile karşılaştırma)" if main_commit else ""
    lines = [
        f"**Coverage**{compared}",
        "",
        "| Servis | Satır | Değişim | Dal | Değişim |",
        "|---|---|---|---|---|",
    ]
    shown = [service for service in tested if service in current]
    for service in shown:
        cells = [service]
        for kind in ("line", "branch"):
            now = _percent(current[service][kind])
            before = _percent(main[service][kind]) if service in main else None
            cells += [_number(now), _change(now, before)]
        lines.append(f"| {' | '.join(cells)} |")

    notes = []
    if not main_commit:
        notes.append("Değişim hesaplanamadı: karşılaştırılacak bir sonuç yok.")
    else:
        notes.append(_list("Karşılaştırılan sonuçta olmayan servisler", [s for s in shown if s not in main]))
    failed = [service for service in tested if service not in current]
    notes.append(_list("Sonucu alınamayan servisler (testi düştü)", failed))
    notes.append(_list("Testi çalışmayan servisler", [s for s in SERVICES if s not in tested]))
    for note in filter(None, notes):
        lines += ["", note]
    return "\n".join(lines)


def _list(title, services):
    return f"{title}: {', '.join(services)}" if services else None


def _percent(counts):
    covered, total = counts
    return 100 * covered / total if total else None


def _number(percent):
    return "—" if percent is None else f"%{percent:.1f}".replace(".", ",")


def _change(now, before):
    if now is None or before is None:
        return "—"
    change = f"{now - before:+.1f}"
    if change in ("+0.0", "-0.0"):
        return "0,0"
    arrow = "🟢 ▲" if change.startswith("+") else "🔴 ▼"
    return f"{arrow} {change}".replace(".", ",").replace("-", "−")


if __name__ == "__main__":
    services, folder, *baseline = sys.argv[1:]
    main_folder, commit = baseline or (None, None)
    main_result = read(main_folder) if main_folder else {}
    print(table(json.loads(services), read(folder), main_result, commit))
