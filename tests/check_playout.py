"""Standalone, no-Android-SDK regression test. Requires Java 17+ with jdk.compiler."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parent.parent
audio = root/'android/app/src/main/java/com/ridermesh/lab/audio'
with tempfile.TemporaryDirectory() as tmp:
    subprocess.run(['java','com.sun.tools.javac.Main','-source','17','-target','17',
                    '-d',tmp,str(audio/'PlayoutPolicy.java'),str(audio/'NativeOpusBridge.java'),
                    str(root/'tests/PlayoutPolicyCheck.java')],check=True)
    subprocess.run(['java','-cp',tmp,'com.ridermesh.lab.audio.PlayoutPolicyCheck'],check=True)
