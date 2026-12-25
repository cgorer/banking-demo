"""Pod loglarının Loki'ye aktığını ve izlerle iki yönlü bağlandığını gösterir (SPEC 22.3.10).

Kullanım: python3 gitops/tests/logs.py

testing'de iz kimliği taşıyan bir satır yazan pod açılır ve silinir; satır sonra da Grafana'nın
Loki veri kaynağından okunur.
"""

import json
import re
import secrets
import sys
import time
import urllib.parse
from subprocess import DEVNULL, Popen

from resilience import CONTEXT, NAMESPACE, kubectl, wait
from traces import CURL, PORT, grafana

# Loglar servis adıyla aranır; Kafka, PostgreSQL ve Temporal'ınki operatörlerinin verdiği addır.
SOURCES = {
    "account", "fast-gateway", "fraud", "notification", "stock", "transfer",
    "kafka", "postgresql", "temporal",
}  # fmt: skip
LABELS = {"namespace", "pod", "container", "service_name"}


def unexpected_labels(labels):
    """Loki'nin kendi eklediği __ ile başlayan adlar sayılmaz."""
    return {label for label in labels if not label.startswith("__")} - LABELS


def linked_trace(loki, line):
    """Loki veri kaynağının bu satırdan Tempo'ya verdiği iz kimliği."""
    for field in loki["jsonData"].get("derivedFields", []):
        if field.get("datasourceUid") == "tempo" and (found := re.search(field["matcherRegex"], line)):
            return found.group(1)
    return None


def query(path, **parameters):
    return grafana(
        f"/api/datasources/proxy/uid/loki/loki/api/v1/{path}?{urllib.parse.urlencode(parameters)}"
    )["data"]


def lines(selector):
    start = time.time_ns() - 3600 * 10**9
    streams = query("query_range", query=selector, start=start, limit=10)["result"]
    return [(stream["stream"], line) for stream in streams for _, line in stream["values"]]


def write_and_delete_pod(line):
    pod = f"log-check-{secrets.token_hex(3)}"
    kubectl("run", pod, "--restart=Never", f"--image={CURL}", "--command", "--",
            "sh", "-c", f"echo '{line}'; sleep 60")  # fmt: skip
    try:
        wait("deneme pod'unun logu", lambda: line in kubectl("logs", pod), 60)
        found = wait("satırın Loki'ye gelmesi", lambda: lines(f'{{pod="{pod}"}}'), 60)
    finally:
        kubectl("delete", "pod", pod, "--grace-period=1", "--ignore-not-found")
    return pod, found


def main():
    forward = Popen(
        ["kubectl", "--context", CONTEXT, "-n", "monitoring", "port-forward",
         "svc/monitoring-grafana", f"{PORT}:80"], stdout=DEVNULL, stderr=DEVNULL,
    )  # fmt: skip
    found = []
    try:
        wait("Grafana'ya bağlantı", lambda: grafana("/api/health"), 20)
        loki = wait("Loki veri kaynağı", lambda: grafana("/api/datasources/uid/loki"), 20)
        tempo = grafana("/api/datasources/uid/tempo")
        trace_id = secrets.token_hex(16)
        pod, _ = write_and_delete_pod(f"INFO [{trace_id}-{secrets.token_hex(8)}] deneme satiri")
        kept = lines(f'{{pod="{pod}"}}')
        if not kept:
            found.append("silinen pod'un logu okunamıyor")
        elif linked_trace(loki, kept[0][1]) != trace_id:
            found.append("log satırı Tempo'daki izine bağlanmıyor")
        if tempo["jsonData"].get("tracesToLogsV2", {}).get("datasourceUid") != "loki":
            found.append("iz, Loki'deki loglarına bağlanmıyor")
        since = time.time_ns() - 24 * 3600 * 10**9
        testing = f'{{namespace="{NAMESPACE}"}}'
        names = set(query("label/service_name/values", query=testing, start=since))
        if missing := SOURCES - names:
            found.append(f"logu gelmeyenler: {', '.join(sorted(missing))}")
        if extra := unexpected_labels(query("labels", start=since)):
            found.append(f"beklenmeyen etiketler: {', '.join(sorted(extra))}")
    finally:
        forward.terminate()
    print("\n".join(f"HATA: {problem}" for problem in found) or "TAMAM: loglar izlere bağlı")
    sys.exit(1 if found else 0)


if __name__ == "__main__":
    main()
