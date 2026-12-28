"""Write static FP32 LiteRT graphs. Precision on a device depends on the compiler."""
import os
from pathlib import Path
import subprocess
import tempfile

from artcnn import ROOT, SHADER, layers


def jar(group, name, version):
    home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    folder = home / "caches/modules-2/files-2.1" / group / name / version
    for file in folder.glob(f"*/{name}-{version}.jar"):
        return str(file)
    raise FileNotFoundError(f"Missing {group}:{name}:{version} in {home}")


def main():
    out = ROOT / "build/npu-probe"
    out.mkdir(parents=True, exist_ok=True)
    jars = os.environ.get("NPU_SCHEMA_CP") or os.pathsep.join([
        jar("org.tensorflow", "tensorflow-lite-metadata", "0.2.0"),
        jar("com.google.flatbuffers", "flatbuffers-java", "1.12.0"),
    ])
    weights = b"".join(a.astype("<f4").tobytes() for pair in layers() for a in pair)
    license_text = SHADER.read_text().split("//!DESC")[0]
    with tempfile.TemporaryDirectory() as classes:
        subprocess.run(["javac", "-cp", jars, "-d", classes, Path(__file__).with_name("Export.java")],
                       check=True)
        for w, h in [(192, 108), (640, 360), (1280, 720), (1920, 1080)]:
            model = out / f"artcnn-{w}x{h}.tflite"
            subprocess.run(["java", "-cp", classes + os.pathsep + jars, "Export",
                            str(w), str(h), license_text, model], input=weights, check=True)
            print(model, model.stat().st_size)


if __name__ == "__main__":
    main()
