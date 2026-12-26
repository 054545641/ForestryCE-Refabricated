"""Check the CI export using a small Gradle User Home fixture."""
from hashlib import sha256
import importlib.util
from pathlib import Path
import tempfile
import unittest


spec = importlib.util.spec_from_file_location("ci_cache", Path(__file__).with_name("ci-gradle-cache.py"))
cache = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cache)


class GradleCacheTest(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.source = root / "caches/modules-2"
        self.target = root / "seed/modules-2"
        self.verification = root / "verification-metadata.xml"
        components = []
        for group in ("net.fabricmc", "maven.modrinth", "mezz.jei", "net.mezzdev.config", "com.mojang", "net.minecraft"):
            components.append(f'<component group="{group}" name="example" version="1">'
                              f'<artifact name="example.jar"><sha256 value="{sha256(b"valid").hexdigest()}"/>'
                              '</artifact></component>')
            self.write(f"files-2.1/{group}/example/1/hash/example.jar")
            self.write(f"metadata-2.107/descriptors/{group}/example/1/hash/descriptor.bin")
        self.verification.write_text('<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">'
                                     '<components>' + ''.join(components) + '</components></verification-metadata>')

    def write(self, relative, content=b"valid"):
        path = self.source / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)

    def test_export_only_verified_files_and_resolution_metadata(self):
        for name in ("files-2.1/net.fabricmc/example/2/hash/example.jar", "modules-2.lock", "gc.properties",
                     "metadata-2.107/module-metadata.bin", "metadata-2.107/other.bin", "unknown/secret",
                     "../fabric-loom/minecraft-client.jar", "../build-cache-1/result"):
            self.write(name)
        cache.export_cache(self.source, self.target, self.verification)
        self.assertEqual({p.relative_to(self.target).as_posix() for p in self.target.rglob("*") if p.is_file()}, {
            "files-2.1/net.fabricmc/example/1/hash/example.jar",
            "metadata-2.107/descriptors/net.fabricmc/example/1/hash/descriptor.bin",
            "metadata-2.107/module-metadata.bin",
        })

    def test_changed_dependency_rejected(self):
        self.write("files-2.1/net.fabricmc/example/1/hash/example.jar", b"changed")
        with self.assertRaisesRegex(ValueError, "checksum mismatch"):
            cache.export_cache(self.source, self.target, self.verification)
        self.assertFalse(self.target.exists())

    def test_metadata_alone_cannot_seed_an_empty_cache(self):
        self.write("metadata-2.107/module-artifact.bin")
        (self.source / "files-2.1/net.fabricmc/example/1/hash/example.jar").unlink()
        with self.assertRaisesRegex(ValueError, "No verified dependencies"):
            cache.export_cache(self.source, self.target, self.verification)
        self.assertFalse(self.target.exists())


if __name__ == "__main__":
    unittest.main()
