"""Değişen dosyalardan testi çalışacak ve imajı derlenecek servisleri bulur (SPEC 20.2).

Kullanım: git diff --name-only --no-renames -z A B | python3 affected_services.py
          python3 affected_services.py --all
Çıktı GITHUB_OUTPUT biçimindedir; değerler iş akışının kullanacağı JSON listeleridir.
"""

import json
import sys

SERVICES = ["account", "fast-gateway", "fraud", "notification", "stock", "transfer"]
# Kod değil, yalnızca imaj: Kafka Connect'e bağlanan Debezium eklentisi (SPEC 22.3.5).
PLUGIN = "debezium-plugin"
IMAGES = sorted([*SERVICES, PLUGIN])

# Hiçbir servis bunlara bakmaz. Hiçbir listede olmayan dosya bütün servisleri çalıştırır:
# unutulan bir klasör fazla test demektir, eksik test değil.
UNRELATED = {"e2e-tests", "debezium", "gitops", "tasks", "kafka-ui", "redocly.yaml", ".gitignore"}
ONLY_IMAGES = {"Dockerfile", ".dockerignore", "compose.yaml"}


def to_test(files):
    return _affected(files, UNRELATED | ONLY_IMAGES, SERVICES)


def to_build(files):
    plugin = {PLUGIN} if any(file.startswith(f"gitops/{PLUGIN}/") for file in files) else set()
    return sorted(plugin.union(_affected(files, UNRELATED, IMAGES)))


def _affected(files, ignored, everything):
    affected = set()
    for file in files:
        top = file.split("/")[0]
        if file.endswith(".md") or top in ignored:
            continue
        if top not in SERVICES:
            return everything
        affected.add(top)
    return sorted(affected)


if __name__ == "__main__":
    if sys.argv[1:] == ["--all"]:
        tests, images = SERVICES, IMAGES
    else:
        names = sys.stdin.buffer.read().decode(errors="surrogateescape").split("\0")
        changed = [name for name in names if name]
        tests, images = to_test(changed), to_build(changed)
    print(f"services={json.dumps(tests)}")
    print(f"images={json.dumps(images)}")
