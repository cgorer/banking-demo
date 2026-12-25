"""Vault'taki sırların monitoring'e Secret olarak geldiğini gösterir (SPEC 22.3.11).

Kullanım: python3 gitops/tests/vault_secrets.py

Vault'a deneme değerleri yazar, liderini siler; bitince denemenin bıraktığı her şeyi kaldırır.
"""

import base64
import json
import secrets
import subprocess
import sys

from resilience import CONTEXT, wait
from resilience import kubectl as testing

STORE = "vault"
REFRESH = "5s"


def monitoring(*arguments, stdin=None, check=True):
    return testing("--namespace", "monitoring", *arguments, stdin=stdin, check=check)


def external_secret(name, path, store=STORE):
    return {
        "apiVersion": "external-secrets.io/v1",
        "kind": "ExternalSecret",
        "metadata": {"name": name, "namespace": "monitoring"},
        "spec": {
            "refreshInterval": REFRESH,
            "secretStoreRef": {"kind": "SecretStore", "name": store},
            "data": [{"secretKey": "value", "remoteRef": {"key": path, "property": "value"}}],
        },
    }


def unreachable(store, name):
    """Aynı bağlantının, kimsenin dinlemediği porta bakan kopyası."""
    spec = json.loads(json.dumps(store["spec"]))
    spec["provider"]["vault"]["server"] = "https://vault.testing:8299"
    return {
        "apiVersion": store["apiVersion"],
        "kind": store["kind"],
        "metadata": {"name": name, "namespace": "monitoring"},
        "spec": spec,
    }


def is_ready(resource):
    conditions = resource.get("status", {}).get("conditions", [])
    return any(c["type"] == "Ready" and c["status"] == "True" for c in conditions)


def vault(command):
    """Komutu root token'la çalıştırır; token komut satırına ve çıktıya yazılmaz."""
    keys = json.loads(testing("get", "secret", "vault-unseal-keys", "-o", "json"))["data"]
    token = base64.b64decode(keys["vault-root"]).decode()
    script = f"read -r VAULT_TOKEN; export VAULT_TOKEN; {command}"
    testing("exec", "-i", "svc/vault", "-c", "vault", "--", "sh", "-c",
            f"export VAULT_ADDR=https://127.0.0.1:8200 VAULT_CACERT=/vault/tls/ca.crt; {script}",
            stdin=f"{token}\n")  # fmt: skip


def apply(resource):
    monitoring("apply", "-f", "-", stdin=json.dumps(resource))


def resource(kind, name):
    found = monitoring("get", kind, name, "-o", "json", "--ignore-not-found")
    return json.loads(found) if found else None


def value(name):
    secret = resource("secret", name)
    return secret and base64.b64decode(secret["data"]["value"]).decode()


def leader():
    pods = json.loads(testing("get", "pods", "-l", "vault-active=true", "-o", "json"))["items"]
    return pods[0]["metadata"]["name"] if pods else None


def is_failing(name):
    found = resource("externalsecret", name)
    return bool(found.get("status", {}).get("conditions")) and not is_ready(found)


def main():
    name = f"deneme-{secrets.token_hex(3)}"
    allowed, forbidden = f"secret/monitoring/{name}", f"secret/testing/{name}"
    found, store = [], None
    try:
        store = resource("secretstore", STORE)
        if not store or not is_ready(store):
            raise RuntimeError("Vault bağlantısı hazır değil")
        vault(f"vault kv put {allowed} value=ilk && vault kv put {forbidden} value=yasak")
        apply(external_secret(name, f"monitoring/{name}"))
        apply(external_secret(f"{name}-yasak", f"testing/{name}"))
        wait("değerin Secret'a gelmesi", lambda: value(name) == "ilk", 30)
        vault(f"vault kv put {allowed} value=ikinci")
        wait("değişen değerin gelmesi", lambda: value(name) == "ikinci", 30)
        wait("yasak yolun reddedilmesi", lambda: is_failing(f"{name}-yasak"), 30)
        if value(f"{name}-yasak"):
            found.append("izin verilmeyen yol okunabildi")

        old = leader()
        testing("delete", "pod", old, "--wait=false")
        wait("yeni lider", lambda: leader() not in (None, old), 60)
        wait("yeni liderle yazma", lambda: vault(f"vault kv put {allowed} value=lider") or True, 60)
        wait("lider değişince eşitleme", lambda: value(name) == "lider", 60)

        apply(unreachable(store, name))
        apply(external_secret(name, f"monitoring/{name}", store=name))
        wait("erişilemeyen Vault'un fark edilmesi", lambda: is_failing(name), 60)
        if value(name) != "lider":
            found.append("Vault'a ulaşılamayınca Secret kayboldu")
    except RuntimeError as error:
        found.append(str(error))
    finally:
        for kind, target in (
            ("externalsecret", name), ("externalsecret", f"{name}-yasak"), ("secretstore", name),
        ):  # fmt: skip
            monitoring("delete", kind, target, "--ignore-not-found", check=False)
        if store:
            vault(f"vault kv metadata delete {allowed}; vault kv metadata delete {forbidden}")
    print("\n".join(f"HATA: {problem}" for problem in found) or "TAMAM: sırlar Vault'tan geliyor")
    sys.exit(1 if found else 0)


if __name__ == "__main__":
    main()
