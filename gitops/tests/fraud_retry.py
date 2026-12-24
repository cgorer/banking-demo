"""fraud pod'larından biri bozukken havaleleri mesh'in kurtardığını gösterir (SPEC 22.3.8).

Kullanım: python3 gitops/tests/fraud_retry.py

Bozuk pod her çağrıya UNAVAILABLE döner. Aynı yük önce depodaki kuralla, sonra retry kapatılarak
gönderilir.
Tutar fraud sınırının üstündedir: havale fraud adımında reddedilir, para hareket etmez.
"""

import json
import sys
import time
import urllib.request
import uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime
from subprocess import DEVNULL, Popen

from resilience import CONTEXT, NAMESPACE, SENDER, get, kubectl, wait

TRANSFERS = 60
PORT = 18082
BROKEN = "fraud-broken"
RULE = "virtualservice.networking.istio.io/fraud"
# Temporal ilk tekrarından önce 1 sn bekler; bundan uzun süren havaleye Temporal karışmıştır.
TEMPORAL_WAIT = 1.0
# Kural değişince açık bağlantılar bir süre eskisiyle sürer; hemen ölçülürse iki kural karışır.
RULE_SETTLES = 60


def problems(without, with_retry):
    """Her sonuç (durum, süre) çiftidir. Boş liste, farkı retry'ın yarattığını gösterir."""
    found = []
    if not any(seconds > TEMPORAL_WAIT for _, seconds in without):
        found.append("retry kapalıyken hiçbir havale gecikmedi: bozuk pod'a çağrı gitmemiş")
    if failed := sum(status != "REJECTED" for status, _ in with_retry):
        found.append(f"retry açıkken {failed} havale fraud'dan cevap alamadı")
    if late := sum(seconds > TEMPORAL_WAIT for _, seconds in with_retry):
        found.append(f"retry açıkken {late} havaleyi yine Temporal denedi")
    return found


def broken_deployment():
    template = get("deployment", "fraud")["spec"]["template"]
    template["metadata"] = {"labels": {"app.kubernetes.io/name": "fraud", "test": BROKEN}}
    container = template["spec"]["containers"][0]
    changes = {
        "SPRING_DATASOURCE_URL": "jdbc:postgresql://127.0.0.1:1/fraud",
        "SPRING_FLYWAY_ENABLED": "false",
        "SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT": "250",
        "SPRING_DATASOURCE_HIKARI_INITIALIZATIONFAILTIMEOUT": "-1",
    }
    container["env"] = [e for e in container["env"] if e["name"] not in changes]
    container["env"] += [{"name": name, "value": value} for name, value in changes.items()]
    return {
        "apiVersion": "apps/v1",
        "kind": "Deployment",
        "metadata": {"name": BROKEN},
        "spec": {"selector": {"matchLabels": {"test": BROKEN}}, "template": template},
    }


def wait_for_settled_rule():
    fields = get(RULE, "--show-managed-fields")["metadata"]["managedFields"]
    changed = max(datetime.fromisoformat(field["time"]) for field in fields)
    left = RULE_SETTLES - (datetime.now(UTC) - changed).total_seconds()
    if left > 0:
        print(f"kural yeni değişmiş, {left:.0f} sn bekleniyor")
        time.sleep(left)


def set_retry(retries, reconcile):
    route = get(RULE)["spec"]["http"][0]
    patch = {
        # Flux test sürerken kuralı geri almasın.
        "metadata": {"annotations": {"kustomize.toolkit.fluxcd.io/reconcile": reconcile}},
        "spec": {"http": [{**route, "retries": retries}]},
    }
    kubectl("patch", RULE, "--type", "merge", "-p", json.dumps(patch))
    time.sleep(8)  # Kuralın iki waypoint'e de ulaşması.


def call(method, path, body=None, headers=None):
    request = urllib.request.Request(
        f"http://127.0.0.1:{PORT}{path}",
        method=method,
        data=json.dumps(body).encode() if body else None,
        headers={"Content-Type": "application/json", **(headers or {})},
    )
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)


def transfer(_):
    begin = time.monotonic()
    body = {
        "senderIban": SENDER,
        "receiverIban": "TR200006400000000000003001",
        "amount": "60000.00",
    }
    answer = call("POST", "/transfers", body, {"Idempotency-Key": str(uuid.uuid4())})
    path, status = f"/transfers/{answer['transferId']}", answer["status"]
    while status == "PENDING" and time.monotonic() - begin < 40:
        time.sleep(0.1)
        status = call("GET", path)["status"]
    return status, time.monotonic() - begin


def load(title):
    with ThreadPoolExecutor(15) as pool:
        results = list(pool.map(transfer, range(TRANSFERS)))
    seconds = sorted(s for _, s in results)
    late = sum(s > TEMPORAL_WAIT for s in seconds)
    print(f"{title}: {dict(Counter(status for status, _ in results))}, "
          f"Temporal'ın denediği {late}, p95 {seconds[int(TRANSFERS * 0.95)]:.1f} sn")  # fmt: skip
    return results


def reachable():
    try:
        return call("GET", "/actuator/health")
    except OSError as error:
        raise RuntimeError(error) from error


def main():
    retries = get(RULE)["spec"]["http"][0]["retries"]
    forward = Popen(
        ["kubectl", "--context", CONTEXT, "-n", NAMESPACE, "port-forward", "svc/transfer",
         f"{PORT}:8082"], stdout=DEVNULL, stderr=DEVNULL,
    )  # fmt: skip
    try:
        wait("transfer'e bağlantı", reachable, 20)
        kubectl("apply", "-f", "-", stdin=json.dumps(broken_deployment()))
        kubectl("rollout", "status", f"deployment/{BROKEN}", "--timeout=90s")
        wait_for_settled_rule()
        with_retry = load("retry açık  ")
        set_retry({"attempts": 0}, "disabled")
        without = load("retry kapalı")
    finally:
        set_retry(retries, "enabled")
        kubectl("delete", "deployment", BROKEN, "--ignore-not-found")
        forward.terminate()
    found = problems(without, with_retry)
    print("\n".join(f"HATA: {problem}" for problem in found) or "TAMAM: bozuk pod'u mesh gizledi")
    sys.exit(1 if found else 0)


if __name__ == "__main__":
    main()
