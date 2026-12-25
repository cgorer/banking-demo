import unittest

from vault_secrets import external_secret, is_ready, unreachable

STORE = {
    "apiVersion": "external-secrets.io/v1",
    "kind": "SecretStore",
    "metadata": {"name": "vault", "resourceVersion": "7"},
    "spec": {"provider": {"vault": {"server": "https://vault.testing:8200", "path": "secret"}}},
}


class VaultSecretsTest(unittest.TestCase):
    def test_external_secret_reads_the_given_path(self):
        spec = external_secret("a", "monitoring/a")["spec"]
        self.assertEqual(spec["data"][0]["remoteRef"], {"key": "monitoring/a", "property": "value"})
        self.assertEqual(spec["secretStoreRef"], {"kind": "SecretStore", "name": "vault"})

    def test_unreachable_copy_leaves_the_real_store_alone(self):
        copy = unreachable(STORE, "b")
        self.assertEqual(copy["metadata"], {"name": "b", "namespace": "monitoring"})
        self.assertNotEqual(copy["spec"], STORE["spec"])
        self.assertTrue(STORE["spec"]["provider"]["vault"]["server"].endswith(":8200"))

    def test_resource_without_a_status_is_not_ready(self):
        self.assertFalse(is_ready({}))

    def test_ready_condition_decides(self):
        for status, expected in (("True", True), ("False", False)):
            resource = {"status": {"conditions": [{"type": "Ready", "status": status}]}}
            self.assertEqual(is_ready(resource), expected)


if __name__ == "__main__":
    unittest.main()
