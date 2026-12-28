"""Set up this project on a new machine: check the tools, then build the dev app and the sample.

    uv run --no-project python scripts/setup.py

It is safe to run again. The project needs no .env file. Needs Python 3.11 or later.
"""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))

# (command, lowest main version or None, where to get it)
TOOLS = [
    ("git", None, "https://git-scm.com/downloads"),
    ("java", 17, "https://adoptium.net/temurin/releases/?version=17"),
    ("node", None, "https://nodejs.org/"),
    ("bash", None, "https://git-scm.com/downloads"),
]


def stop(problem: str, fix: str) -> None:
    sys.exit(f"\nStopped: {problem}\nTo fix it: {fix}. Then run this setup again.")


def main() -> None:
    if sys.version_info < (3, 11):
        stop("Python is older than 3.11", "run this file with uv")
    for command, lowest, url in TOOLS:
        if not shutil.which(command):
            stop(f"{command} is not installed", f"install it from {url}")
        if lowest:
            out = subprocess.run([command, "--version"], capture_output=True, text=True, check=False)
            found = re.search(r"\d+", out.stdout + out.stderr)
            if not found or int(found.group()) < lowest:
                stop(f"{command} is older than {lowest}", f"install it from {url}")
        print(f"ok  {command}")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not (sdk and Path(sdk).is_dir()) and not (ROOT / "local.properties").is_file():
        stop("the Android SDK is not found", "install Android Studio, and set ANDROID_HOME to the SDK folder")
    print("ok  Android SDK\n\nBuilding the dev app and the sample", flush=True)
    build = [GRADLE, ":ai-runtime:assembleDebug", ":sample:assembleDebug", "-Pdev", "--dependency-verification=strict"]
    if subprocess.run(build, cwd=ROOT, check=False).returncode != 0:
        stop("the build failed", "read the error above, and Troubleshooting in docs/DEVELOPMENT.md")
    print("\nDone. Install both on a phone: docs/DEVELOPMENT.md, Build.\nCheck the project: uv run --no-project python scripts/check.py")


if __name__ == "__main__":
    main()
