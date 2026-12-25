"""testing'den gönderilen iki servisli izin Grafana'da ve service graph'ta göründüğünü gösterir (SPEC 22.3.9).

Kullanım: python3 gitops/tests/traces.py

İz, mesh'teki geçici bir pod'dan Tempo'ya gönderilir; sonuç Grafana'nın veri kaynaklarından okunur.
"""

import base64
import json
import secrets
import sys
import time
import urllib.parse
import urllib.request
from subprocess import DEVNULL, Popen

from resilience import CONTEXT, kubectl, wait

CLIENT, SERVER = "trace-check-client", "trace-check-server"
TEMPO = "tempo.monitoring"
CURL = "docker.io/curlimages/curl:8.17.0"
PORT = 13000
EDGE = f'sum(traces_service_graph_request_total{{client="{CLIENT}",server="{SERVER}"}})'


def trace(trace_id, now):
    """CLIENT'ın SERVER'ı çağırdığı iz, OTLP/JSON olarak."""
    client_span, server_span = secrets.token_hex(8), secrets.token_hex(8)

    def spans(service, span):
        name = {"key": "service.name", "value": {"stringValue": service}}
        times = {"startTimeUnixNano": str(now - 50_000_000), "endTimeUnixNano": str(now)}
        span = {"traceId": trace_id, "name": "check", **times, **span}
        return {"resource": {"attributes": [name]}, "scopeSpans": [{"spans": [span]}]}

    return {
        "resourceSpans": [
            spans(CLIENT, {"spanId": client_span, "kind": 3}),
            spans(SERVER, {"spanId": server_span, "parentSpanId": client_span, "kind": 2}),
        ]
    }


def services(found):
    """Tempo'nun döndüğü izdeki servis adları."""
    return {
        attribute["value"]["stringValue"]
        for resource in found.get("trace", {}).get("resourceSpans", [])
        for attribute in resource["resource"]["attributes"]
        if attribute["key"] == "service.name"
    }


def count(answer):
    """Prometheus cevabındaki tek sayı; seri yoksa 0."""
    result = answer["data"]["result"]
    return float(result[0]["value"][1]) if result else 0.0


def send(body):
    """OTLP/HTTP'den gönderir; gRPC portunun da HTTP/2 konuştuğuna bakar."""
    script = (
        f"curl -sS -m 10 -o /dev/null -w 'http=%{{http_code}}\\n' -H 'Content-Type: application/json'"
        f" --data-binary @- http://{TEMPO}:4318/v1/traces;"
        f" curl -sS -m 10 -o /dev/null -w 'grpc=%{{http_version}}\\n' --http2-prior-knowledge"
        f" http://{TEMPO}:4317/"
    )
    output = kubectl(
        "run", f"trace-check-{secrets.token_hex(3)}", "--rm", "-i", "--quiet", "--restart=Never",
        f"--image={CURL}", "--command", "--", "sh", "-c", script, stdin=json.dumps(body),
    )  # fmt: skip
    if "http=200" not in output or "grpc=2" not in output:
        sys.exit(f"HATA: Tempo izi almadı: {output.strip()}")


def grafana(path):
    secret = json.loads(
        kubectl("get", "secret", "monitoring-grafana", "-n", "monitoring", "-o", "json")
    )["data"]
    user, password = (base64.b64decode(secret[k]).decode() for k in ("admin-user", "admin-password"))
    token = base64.b64encode(f"{user}:{password}".encode()).decode()
    request = urllib.request.Request(
        f"http://127.0.0.1:{PORT}{path}", headers={"Authorization": f"Basic {token}"}
    )
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return json.load(response)
    except OSError as error:
        raise RuntimeError(error) from error


def edges():
    query = urllib.parse.urlencode({"query": EDGE})
    return count(grafana(f"/api/datasources/proxy/uid/prometheus/api/v1/query?{query}"))


def main():
    forward = Popen(
        ["kubectl", "--context", CONTEXT, "-n", "monitoring", "port-forward",
         "svc/monitoring-grafana", f"{PORT}:80"], stdout=DEVNULL, stderr=DEVNULL,
    )  # fmt: skip
    try:
        wait("Grafana'ya bağlantı", lambda: grafana("/api/health"), 20)
        tempo = wait("Tempo veri kaynağı", lambda: grafana("/api/datasources/uid/tempo"), 20)
        if tempo["jsonData"].get("serviceMap", {}).get("datasourceUid") != "prometheus":
            sys.exit("HATA: Tempo veri kaynağının service graph'ı Prometheus'a bağlı değil")
        before, trace_id = edges(), secrets.token_hex(16)
        send(trace(trace_id, time.time_ns()))
        path = f"/api/datasources/proxy/uid/tempo/api/v2/traces/{trace_id}"
        wait("izin açılması", lambda: services(grafana(path)) == {CLIENT, SERVER}, 60)
        print(f"iz açıldı: {trace_id}")
        # Tempo yeniden başlarsa sayaç sıfırlanır; bu yüzden artış değil değişim aranır.
        wait("service graph'ta iki düğüm", lambda: edges() not in (0.0, before), 120)
    finally:
        forward.terminate()
    print("TAMAM: iz Grafana'da, iki servis service graph'ta")


if __name__ == "__main__":
    main()
