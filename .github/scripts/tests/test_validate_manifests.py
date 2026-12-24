import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parents[1]))

from validate_manifests import chart_of, closed, missing_paths, unlisted  # noqa: E402


class ValidateManifestsTest(unittest.TestCase):
    """SPEC 22.4, AC-94."""

    def test_unknown_field_is_rejected_at_every_level(self):
        schema = closed(
            {
                "type": "object",
                "properties": {
                    "spec": {"type": "array", "items": {"type": "object", "properties": {"a": {}}}}
                },
            }
        )
        self.assertIs(schema["additionalProperties"], False)
        self.assertIs(schema["properties"]["spec"]["items"]["additionalProperties"], False)

    def test_free_form_objects_stay_open(self):
        for free in [
            {"type": "object"},
            {"type": "object", "properties": {"a": {}}, "additionalProperties": {"type": "string"}},
            {
                "type": "object",
                "properties": {"a": {}},
                "x-kubernetes-preserve-unknown-fields": True,
            },
        ]:
            with self.subTest(free):
                self.assertEqual(closed(free), free)

    def test_field_named_properties_is_a_field(self):
        schema = {"type": "object", "properties": {"properties": {"type": "string"}}}
        self.assertEqual(closed(schema), {**schema, "additionalProperties": False})

    def test_flux_path_without_kustomization_is_reported(self):
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / "gitops/var").mkdir(parents=True)
            (Path(root) / "gitops/var/kustomization.yaml").touch()
            documents = [
                {"kind": "Kustomization", "spec": {"path": "./gitops/var"}},
                {"kind": "Kustomization", "spec": {"path": "./gitops/yok"}},
                {"kind": "FluxInstance", "spec": {"sync": {"path": "gitops/yok2"}}},
                {"kind": "Namespace"},
            ]
            self.assertEqual(missing_paths(documents, root), ["./gitops/yok", "gitops/yok2"])

    def test_chart_comes_from_oci_or_a_helm_repository(self):
        sources = {
            ("OCIRepository", "ns", "a"): {"spec": {"url": "oci://x/a", "ref": {"tag": "1.0"}}},
            ("HelmRepository", "ns", "b"): {"spec": {"url": "https://x/charts"}},
        }
        oci = {
            "metadata": {"namespace": "ns"},
            "spec": {"chartRef": {"kind": "OCIRepository", "name": "a"}},
        }
        source = {"kind": "HelmRepository", "name": "b"}
        repository = {
            "metadata": {"namespace": "ns"},
            "spec": {"chart": {"spec": {"chart": "b", "version": "2.0", "sourceRef": source}}},
        }
        self.assertEqual(chart_of(oci, sources), ["oci://x/a", "--version", "1.0"])
        self.assertEqual(
            chart_of(repository, sources), ["b", "--repo", "https://x/charts", "--version", "2.0"]
        )

    def test_file_left_out_of_kustomization_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            for name in ["kustomization.yaml", "a.yaml", "b.yaml"]:
                (Path(folder) / name).touch()
            self.assertEqual(unlisted(Path(folder), ["a.yaml"]), ["b.yaml"])


if __name__ == "__main__":
    unittest.main()
