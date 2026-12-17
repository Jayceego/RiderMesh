"""Run actual Java congestion/relay logic without Android SDK."""
import subprocess
from pathlib import Path
import tempfile
root = Path(__file__).resolve().parents[1]
src = root/'android/app/src/main/java/com/ridermesh/lab'
with tempfile.TemporaryDirectory() as tmp:
    subprocess.run(['java','com.sun.tools.javac.Main','-source','17','-target','17','-d',tmp,
        str(src/'transport/LinkPolicy.java'),str(root/'shared/relay/RelayCore.java'),
        str(root/'tests/LinkRelayCheck.java')],check=True)
    subprocess.run(['java','-cp',tmp,'LinkRelayCheck'],check=True)
