"""Değişen dosyalardan testi çalışacak servisleri bulur (SPEC 20.2).

Kullanım: git diff --name-only --no-renames -z A B | python3 affected_services.py
          python3 affected_services.py --all
Çıktı, iş akışının matrisi için JSON listesidir.
"""

import json
import sys

SERVICES = ["account", "fast-gateway", "fraud", "notification", "transfer"]

# Hiçbir servisin testi bunlara bakmaz. Burada olmayan ve servis klasöründe de bulunmayan her dosya
# bütün servisleri çalıştırır: unutulan bir klasör fazla test demektir, eksik test değil.
WITHOUT_SERVICE_TESTS = {
    "Dockerfile",
    ".dockerignore",
    "compose.yaml",
    "e2e-tests",
    "debezium",
    "tasks",
    "kafka-ui",
    "redocly.yaml",
    ".gitignore",
}


def to_test(files):
    affected = set()
    for file in files:
        top = file.split("/")[0]
        if file.endswith(".md") or top in WITHOUT_SERVICE_TESTS:
            continue
        if top not in SERVICES:
            return SERVICES
        affected.add(top)
    return sorted(affected)


if __name__ == "__main__":
    if sys.argv[1:] == ["--all"]:
        services = SERVICES
    else:
        names = sys.stdin.buffer.read().decode(errors="surrogateescape").split("\0")
        services = to_test([name for name in names if name])
    print(json.dumps(services))
