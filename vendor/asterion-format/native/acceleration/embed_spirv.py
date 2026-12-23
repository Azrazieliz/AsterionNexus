"""Future build utility: turn the compiled owned compute shader into C words.

This script is authored only in the code-only phase and is not executed here.
"""
import pathlib
import struct
import sys

source, destination = map(pathlib.Path, sys.argv[1:3])
extra = list(map(pathlib.Path, sys.argv[3:]))
if len(extra) not in (0, 4):
    raise SystemExit('Provide all four cooperative variants or none')
raw = source.read_bytes()
if len(raw) % 4 or len(raw) < 20:
    raise SystemExit("Invalid SPIR-V word stream")
words = struct.unpack("<" + "I" * (len(raw) // 4), raw)
if words[0] != 0x07230203:
    raise SystemExit("Invalid SPIR-V magic")
with destination.open("w", encoding="ascii") as output:
    output.write("#pragma once\n#include <cstdint>\nalignas(4) static const uint32_t asterion_tensor_spv[] = {\n")
    for start in range(0, len(words), 8):
        output.write(",".join(hex(word) + "u" for word in words[start:start + 8]) + ",\n")
    output.write("};\n")
    if extra:
        output.write("#define ASTERION_HAVE_COOPERATIVE_SPIRV 1\n")
        for name, shader in zip(("nn", "nt", "tn", "padded"), extra):
            data = shader.read_bytes()
            if len(data) < 20 or len(data) % 4 or data[:4] != b"\x03\x02\x23\x07":
                raise SystemExit("Invalid cooperative SPIR-V: " + name)
            values = struct.unpack("<" + "I" * (len(data) // 4), data)
            output.write("alignas(4) static const uint32_t asterion_coop_" + name + "_spv[] = {\n")
            for start in range(0, len(values), 8):
                output.write(",".join(hex(word) + "u" for word in values[start:start + 8]) + ",\n")
            output.write("};\n")

# Driver identity includes the compiled shader and every numerical source that
# determines native ABI/semantics. A changed lowering invalidates qualification.
import hashlib
import os
root = pathlib.Path(__file__).resolve().parents[1]
digest = hashlib.sha256()
fixture_mode = os.environ.get("ASTERION_PHONE_QUALIFICATION_FIXTURES", "0")
if fixture_mode not in ("0", "1"):
    raise SystemExit("Invalid fixture build mode")
digest.update(b"ASTERION\0native-fixture-build\0" + fixture_mode.encode("ascii"))
header_identity = os.environ.get("ASTERION_VULKAN_HEADER_DIGEST")
if header_identity is not None:
    if len(header_identity) != 64 or any(c not in "0123456789abcdef" for c in header_identity):
        raise SystemExit("Invalid Vulkan header identity")
    digest.update(b"ASTERION\0vulkan-headers\0" + bytes.fromhex(header_identity))
for relative in ("Cargo.toml", "Cargo.lock", "android/build.sh", "android/package_qairt.py", "android/src/org/asterion/runtime/NativeAcceleration.java", "android/AndroidManifest.xml", "acceleration/asterion_accel.h", "acceleration/visible_memory.h", "acceleration/driver.cpp", "acceleration/qnn.cpp",
                 "acceleration/shaders/tensor.comp", "acceleration/shaders/cooperative.comp", "acceleration/embed_spirv.py", "src/native_acceleration.rs", "src/native_acceleration_wave.rs", "src/native_acceleration_reverse_wave.rs", "src/native_acceleration_qualification.rs",
                 "src/android.rs", "src/native_acceleration_android.rs", "src/native_acceleration_phone_fixtures.rs",
                 "src/owned_inference.rs", "src/owned_backward.rs", "src/owned_training.rs", "src/owned_training_streamed.rs", "src/owned_training_paged.rs", "src/owned_training_operator_tiles.rs", "src/owned_training_split_tiles.rs", "src/owned_inference_paged.rs", "src/owned_training_paged_objective.rs", "src/native_acquisition_storage.rs", "src/native_kernels.rs", "src/native_session.rs", "src/native_memory.rs", "src/neutral/container.rs"):
    data = (root / relative).read_bytes()
    digest.update(relative.encode("utf8") + b"\0" + len(data).to_bytes(8,"little") + data)
digest.update(raw)
for shader in extra:
    data = shader.read_bytes()
    digest.update(len(data).to_bytes(8, 'little') + data)
value = digest.hexdigest()
(destination.parent / "driver_fingerprint.h").write_text(
    '#pragma once\n#define ASTERION_ACCELERATION_CODE_DIGEST "' + value + '"\n', encoding="ascii")
(destination.parent / "driver_fingerprint.txt").write_text(value, encoding="ascii")
