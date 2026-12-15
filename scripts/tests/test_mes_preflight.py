"""Offline tests for configuration generation and validation."""
import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("preflight", Path(__file__).resolve().parents[1] / "mes-preflight.py")
app = importlib.util.module_from_spec(spec)
spec.loader.exec_module(app)


class PreflightTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        (root / ".env.example").write_bytes((app.ROOT / ".env.example").read_bytes())
        (root / "application-druid.example.yml").write_text("template")
        paths = patch.multiple(app, ROOT=root, RESOURCES=root, DRUID=root / "application-druid.yml",
                               ENV=root / ".env")
        paths.start()
        self.addCleanup(paths.stop)

    def test_fresh_and_repeat(self):
        with patch.object(app, "docker", side_effect=['{"name":"demo"}', '']):
            app.initialize()
            before = app.ENV.read_bytes()
            self.assertNotIn(b"change_me_", before)
            app.DRUID.write_text("custom")
            app.initialize()
            self.assertEqual(app.ENV.read_bytes(), before)
            self.assertEqual(app.DRUID.read_text(), "custom")

    def test_existing_volume_keeps_files_absent(self):
        with patch.object(app, "docker", side_effect=['{"name":"custom"}', 'custom_mysql']) as docker:
            with self.assertRaisesRegex(ValueError, "custom"):
                app.initialize()
            self.assertIn("label=com.docker.compose.project=custom", docker.call_args[0])
            self.assertFalse(app.ENV.exists())

    def test_invalid_algorithm_duplicate_and_placeholder(self):
        port = [{"published": "8080"}]
        services = {"frontend": {"environment": {"MES_LB_ALGORITHM": "invalid"}, "ports": port},
                    "mysql-master": {"environment": {"MYSQL_ROOT_PASSWORD": "change_me_root",
                                                      "MYSQL_REPLICATION_PASSWORD": "test"}, "ports": port}}
        with self.assertRaises(ValueError) as error:
            app.check(services, {("frontend", 8080)})
        for key in ("MES_LB_ALGORITHM", "MYSQL_ROOT_PASSWORD", "8080"):
            self.assertIn(key, str(error.exception))


if __name__ == "__main__":
    unittest.main()
