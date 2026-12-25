"""Check the shared vectors against the production Java helper using JDK 17."""
import base64
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
HELPER = HERE.parent / "platform-feature-center/src/main/java/com/bdp/feature/service/ScriptDigestHelper.java"


class JavaDigestTests(unittest.TestCase):
    def test_production_helper(self):
        vectors = json.loads((HERE / "digest_golden_vectors.json").read_text(encoding="utf-8"))
        harness = """
import com.bdp.feature.service.ScriptDigestHelper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class DigestCheck {
    public static void main(String[] args) {
        for (String arg : args) {
            String script = new String(Base64.getDecoder().decode(arg.substring(1)), StandardCharsets.UTF_8);
            System.out.println(ScriptDigestHelper.sha256Normalized(script));
        }
    }
}
"""
        with tempfile.TemporaryDirectory(dir=HERE) as out:
            source = Path(out) / "DigestCheck.java"
            source.write_text(harness, encoding="utf-8")
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", out, str(HELPER), str(source)], check=True)
            scripts = ["v" + base64.b64encode(v["script"].encode()).decode("ascii") for v in vectors]
            actual = subprocess.check_output(["java", "-cp", out, "DigestCheck", *scripts], text=True)
            self.assertEqual(actual.splitlines(), [v["sha256"] for v in vectors])


if __name__ == "__main__":
    unittest.main()
