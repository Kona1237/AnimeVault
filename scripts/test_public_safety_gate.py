import unittest

from public_safety_gate import inspect


class PublicPolicy(unittest.TestCase):
    def categories(self, data="", path="sample.kt"):
        return {key for key, _ in inspect(path, data.encode())}

    def test_network_limits(self):
        for prefix, low, high, category in [(100, 64, 127, "tailscale"), (172, 16, 31, "lan")]:
            for n in (low-1, low, high, high+1):
                self.assertEqual(category in self.categories(f"{prefix}.{n}.1.1"), low <= n <= high)
        for parts in [(192,168,0,1), (10,0,0,1)]:
            self.assertIn("lan", self.categories(".".join(map(str, parts))))
        self.assertIn("tailscale", self.categories("host." + "ts.net"))

    def test_files(self):
        for path in (".env", ".env.local", "local.properties", "a.jks", "a.keystore",
                     "a.pem", "a.key", "a.p12", "secrets/a", "a.sqlite", "a.db", "a.jsonl"):
            self.assertIn("forbidden", self.categories(path="nested/"+path))
        self.assertIn("size", self.categories("a"*10_000_001))

    def test_examples(self):
        for name in (".env.example", "local.properties.example"):
            self.assertFalse(self.categories("NAME=<YOUR_VALUE>", name))
            self.assertIn("placeholder", self.categories("NAME=live", name))

    def test_privacy(self):
        for code, value in [("email", "person@"+"domain.org"), ("home", "/Users/"+"person"),
                            ("machine", "mac-mini"+"-sample"), ("personal", "Author: "+"Jane Example")]:
            self.assertIn(code, self.categories(value))
        self.assertFalse(self.categories("icon@2x.png this@Main.test /Users/example/x /users/@me/list"))

if __name__ == "__main__":
    unittest.main()
