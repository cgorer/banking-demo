"""gitops/ altındaki manifestleri derler ve şemalarına göre denetler (SPEC 22.4, AC-94).

Kullanım: python3 .github/scripts/validate_manifests.py
Gerekenler: kubectl, helm, yq, kubeconform ve internet.
Özel kaynakların şeması, depoda yazan chart ve manifest sürümlerinin CRD'lerinden çıkarılır. Chart'lar
depodaki değerlerle açılır; çıkan kaynaklar da denetlenir.
"""

import json
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

# SPEC 22.4'teki kurulum komutu ve FluxInstance'ın sürüm aralığı ile aynı olmalıdır.
KUBERNETES = "1.37.0"
FLUX = "2.10.2"
FLUX_OPERATOR = ["oci://ghcr.io/controlplaneio-fluxcd/charts/flux-operator", "--version", "0.65.0"]
# base/ altındaki kaynakların namespace'ini Flux verir; chart'ı açmak için biri yeter.
NAMESPACE = "testing"


def closed(schema):
    """Yanlış yazılan alan hata olsun diye serbest olmayan nesneleri başka alana kapatır."""
    schema = dict(schema)
    if "properties" in schema:
        schema["properties"] = {name: closed(s) for name, s in schema["properties"].items()}
        if not schema.get("x-kubernetes-preserve-unknown-fields"):
            schema.setdefault("additionalProperties", False)
    for key in ("items", "additionalProperties"):
        if isinstance(schema.get(key), dict):
            schema[key] = closed(schema[key])
    return schema


def missing_paths(documents, root):
    """Flux'un izleyeceği ama depoda bulunmayan klasörler."""
    paths = []
    for document in documents:
        spec = document.get("spec", {})
        path = spec.get("path") or spec.get("sync", {}).get("path")
        if document["kind"] in ("Kustomization", "FluxInstance") and path:
            if not (Path(root) / path / "kustomization.yaml").is_file():
                paths.append(path)
    return paths


def unlisted(folder, resources):
    """Klasörde duran ama kustomization.yaml'da adı geçmeyen, yani uygulanmayan dosyalar."""
    names = {file.name for file in folder.glob("*.yaml")} - {"kustomization.yaml"}
    return sorted(names - set(resources))


def run(*command, stdin=None):
    result = subprocess.run(command, input=stdin, capture_output=True, text=True)
    if result.returncode:
        sys.exit(f"{' '.join(command)}\n{result.stdout}{result.stderr}")
    return result.stdout


def parse(text):
    # İki ayrı yq vardır: GitHub makinesindeki mikefarah'ınki JSON'u ancak istenirse yazar.
    to_json = ["-o=json"] if "mikefarah" in run("yq", "--version") else []
    output, documents, position = run("yq", *to_json, ".", stdin=text), [], 0
    while output[position:].strip():
        position += len(output[position:]) - len(output[position:].lstrip())
        document, position = json.JSONDecoder().raw_decode(output, position)
        if document:
            documents.append(document)
    return documents


def chart_of(release, sources):
    """HelmRelease'in chart'ı, helm'in beklediği argümanlarla."""
    spec, namespace = release["spec"], release["metadata"]["namespace"]
    if "chartRef" in spec:
        source = sources[spec["chartRef"]["kind"], namespace, spec["chartRef"]["name"]]["spec"]
        return [source["url"], "--version", source["ref"]["tag"]]
    chart = spec["chart"]["spec"]
    source = sources[chart["sourceRef"]["kind"], namespace, chart["sourceRef"]["name"]]["spec"]
    return [chart["chart"], "--repo", source["url"], "--version", chart["version"]]


def template(name, chart, namespace, values):
    """Chart'ın kümede üreteceği kaynaklar."""
    command = ["helm", "template", name, *chart, "--namespace", namespace]
    command += ["--include-crds", "--kube-version", KUBERNETES, "--values", "-"]
    output = run(*command, stdin=json.dumps(values))
    # Helm 4, manifestlerden önce çektiği chart'ın adresini de yazar.
    return output[output.index("---\n") :]


def write_schemas(crds, folder):
    for crd in crds:
        spec = crd["spec"]
        for version in spec["versions"]:
            schema = closed(version["schema"]["openAPIV3Schema"])
            # CRD şemaları bu ikisini boş geçer; her kaynakta vardır.
            schema["properties"].update(apiVersion={"type": "string"}, kind={"type": "string"})
            schema["properties"]["metadata"] = {"type": "object"}
            name = f"{spec['names']['kind']}_{spec['group']}_{version['name']}.json".lower()
            (folder / name).write_text(json.dumps(schema))


def main():
    root = Path(__file__).parents[2]
    gitops = root / "gitops"
    manifests, errors = [(gitops / "flux/flux-instance.yaml").read_text()], []
    for file in sorted(gitops.rglob("kustomization.yaml")):
        manifests.append(run("kubectl", "kustomize", str(file.parent)))
        listed = parse(file.read_text())[0].get("resources", [])
        for name in unlisted(file.parent, listed):
            errors.append(f"{file.relative_to(root)} şu dosyayı içermiyor: {name}")
    documents = parse("\n---\n".join(manifests))
    errors += [f"Flux'un izlediği klasör yok: {path}" for path in missing_paths(documents, root)]

    def of(kind):
        return [document for document in documents if document["kind"] == kind]

    sources = {
        (kind, s["metadata"].get("namespace", NAMESPACE), s["metadata"]["name"]): s
        for kind in ("OCIRepository", "HelmRepository")
        for s in of(kind)
    }
    charts = [template("flux-operator", FLUX_OPERATOR, "flux-system", {})]
    for release in of("HelmRelease"):
        meta = release["metadata"]
        meta.setdefault("namespace", NAMESPACE)
        chart, values = chart_of(release, sources), release["spec"].get("values", {})
        charts.append(template(meta["name"], chart, meta["namespace"], values))
    url = f"https://github.com/fluxcd/flux2/releases/download/v{FLUX}/install.yaml"
    with urllib.request.urlopen(url, timeout=60) as response:
        flux = response.read().decode()

    rendered = [document for chart in charts for document in parse(chart)]
    everything = documents + rendered
    crds = [d for d in everything + parse(flux) if d["kind"] == "CustomResourceDefinition"]
    checked = [d for d in everything if d["kind"] != "CustomResourceDefinition"]
    with tempfile.TemporaryDirectory() as folder:
        write_schemas(crds, Path(folder))
        command = ["kubeconform", "-strict", "-summary", "-kubernetes-version", KUBERNETES]
        command += ["-schema-location", "default", "-schema-location"]
        command += [folder + "/{{.ResourceKind}}_{{.Group}}_{{.ResourceAPIVersion}}.json"]
        # YAML, JSON'un emoji için yazdığı ikili kaçışı okuyamaz; karakter olduğu gibi yazılır.
        stdin = "\n---\n".join(json.dumps(d, ensure_ascii=False) for d in checked)
        result = subprocess.run(command, input=stdin, text=True)
    for error in errors:
        print(error)
    sys.exit(1 if errors or result.returncode else 0)


if __name__ == "__main__":
    main()
