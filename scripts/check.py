"""Run every check that needs no phone, in order, and say which one failed.

    uv run --no-project python scripts/check.py

CI runs this same file. Needs Python 3.11 or later, JDK 17 or later, the Android SDK, Node.js and Bash.
Exit code 0 when every check passes, 1 when one fails.
"""
import os
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
APK = "ai-runtime/build/outputs/apk/release/ai-runtime-release-unsigned.apk"

# The checks, in order: (what it checks, the command). The guide needs the SDK archive of the step before it.
CHECKS = [
    ("Structure", [sys.executable, "scripts/structure.py"]),
    ("Architecture model", ["node", "docs/architecture/check.mjs"]),
    ("Unit tests, SDK archive, sample and release build", [
        GRADLE, "--parallel", ":sdk:testDebugUnitTest", ":sdk-testing:testDebugUnitTest", ":ai-runtime:testDebugUnitTest",
        "sdkZip", ":sample:assembleDebug", ":ai-runtime:assembleRelease", "--dependency-verification=strict"]),
    ("Release APK", ["bash", "scripts/check-apk.sh", APK]),
    ("Client app from the guide", [sys.executable, "scripts/check_guide.py"]),
    ("Build of that client app", [GRADLE, "-p", "var/guide", ":app:testDebugUnitTest", ":app:assembleDebug"]),
]


def passes(command: list) -> bool:
    try:
        return subprocess.run(command, cwd=ROOT, check=False).returncode == 0
    except FileNotFoundError:
        print(f"   {command[0]} is not found. Run scripts/setup.py first.")
        return False


def main() -> int:
    failed = []
    for what, command in CHECKS:
        print(f"\n== {what}", flush=True)
        if not passes(command):
            failed.append(what)
    print(f"\nFailed: {', '.join(failed)}. The output above each one shows why." if failed else f"\nAll {len(CHECKS)} checks passed.")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
