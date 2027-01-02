#!/usr/bin/env python3
"""Measure actual renderer projection against independently calculated linear
premultiplied sRGB interpolation of verified public CC0 pixels.

This is radiometric sampling qualification, not learned synthesis or art
quality. All output and source access stay local.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import numpy as np
from PIL import Image
from study_nexus_artwork_coherence import SOURCES, ROOT


def transfer(a):
    x = a / 255.0
    return np.where(x <= .04045, x / 12.92, ((x + .055) / 1.055) ** 2.4)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--public-root", type=Path, required=True)
    parser.add_argument("--compiler-classpath", required=True)
    parser.add_argument("--runtime-classpath", required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="nexus-linear-transfer-") as directory:
        out = Path(directory)
        classes = out / "classes"
        subprocess.run(["java", "-Xmx260m", "-cp", args.compiler_classpath,
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                        "-classpath", args.runtime_classpath, "-d", str(classes),
                        str(ROOT / "app/src/main/java/com/asterion/nexus/NexusCanvasProjection.kt"),
                        str(ROOT / "scripts/study_nexus_canvas_linear_transfer_fixture.kt")], check=True)
        for source in SOURCES:
            file = args.public_root / source["file"]
            assert hashlib.sha256(file.read_bytes()).hexdigest() == source["sha256"]
            with Image.open(file) as original:
                pixels = np.array(original.convert("RGBA"))
            h, w, _ = pixels.shape
            raw = out / "source.rgba"
            raw.write_bytes(pixels.tobytes())
            subprocess.run(["java", "-Xmx180m", "-XX:ActiveProcessorCount=2", "-cp",
                            f"{classes}:{args.runtime_classpath}", "com.asterion.nexus.NexusCanvasLinearTransferStudy",
                            str(raw), str(w), str(h), str(out)], check=True)
            data = pixels.astype(np.float64)
            data[:, :, :3] = transfer(data[:, :, :3]) * (data[:, :, 3:4] / 255)
            data[:, :, 3] /= 255
            x = np.clip((np.arange(2 * w) + .5) / 2 - .5, 0, w - 1)
            lo = x.astype(int)
            hi = np.minimum(lo + 1, w - 1)
            dx = (x - lo)[:, None]
            model = np.memmap(out / "linear.rgba", dtype=np.uint8, mode="r", shape=(2*h, 2*w, 4))
            legacy = np.memmap(out / "encoded.rgba", dtype=np.uint8, mode="r", shape=(2*h, 2*w, 4))
            errors = np.zeros(2); changed = 0; visible = 0; exact = 0
            for y in range(2*h):
                sy = np.clip((y + .5) / 2 - .5, 0, h - 1)
                a = int(sy); b = min(a+1, h-1); dy = sy-a
                ref = ((1-dx)*data[a,lo]+dx*data[a,hi])*(1-dy)+((1-dx)*data[b,lo]+dx*data[b,hi])*dy
                assert np.array_equal(model[y,:,3],legacy[y,:,3])
                for i, projected in enumerate((legacy[y],model[y])):
                    actual = transfer(projected[:,:3].astype(float))*(projected[:,3:4]/255.0)
                    errors[i] += np.sum((actual-ref[:,:3])**2)
                visible += np.count_nonzero(model[y,:,3])
                changed += np.count_nonzero(np.any(model[y]!=legacy[y],axis=1))
                # Source-coordinate clamping can return exact byte samples;
                # no inference is allowed to change them.
                if sy == a:
                    at = x == lo
                    assert np.array_equal(model[y,at],pixels[a,lo[at]])
                    exact += np.count_nonzero(at)
            assert errors[1] < errors[0] and changed > 0
            print(json.dumps({"source": source, "projectedPixels": 4*w*h, "visiblePixels": int(visible),
                              "changedSamples": int(changed), "exactSourceCoordinateSamples": int(exact),
                              "encodedPremultLinearSquaredError": errors[0], "linearPremultLinearSquaredError": errors[1],
                              "errorReduction": 1-errors[1]/errors[0], "alphaByteChanges": 0}))
            del model, legacy
            assert raw.read_bytes() == pixels.tobytes()


if __name__ == "__main__":
    main()
