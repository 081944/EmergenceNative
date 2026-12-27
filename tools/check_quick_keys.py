"""Compile and run the quick keys' tests (tests/quickkeys) on the PC: bindings, and what reaches the game. No device."""
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import env  # noqa: E402

R = env.ROOT
out = R / "build/quickkeys-check"
out.mkdir(parents=True, exist_ok=True)
jdk = env.load()["jdk"] / "bin"
host = R / "host/android/src/org/emergencenative/host"
subprocess.run([str(jdk / "javac.exe"), "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-d", str(out),
                str(host / "QuickBinds.java"), str(host / "QuickChord.java"), str(R / "tests/quickkeys/QuickKeysTest.java")], check=True)
subprocess.run([str(jdk / "java.exe"), "-cp", str(out), "org.emergencenative.host.QuickKeysTest"], check=True)