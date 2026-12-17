"""Check the ELF segments of the actual libraries shipped in an APK."""
import struct
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as apk:
    tested = set()
    for path in apk.namelist():
        if not path.startswith("lib/") or not path.endswith(".so"):
            continue
        data = apk.read(path)
        assert data[:4] == b"\x7fELF" and data[5] == 1, path
        abi = path.split("/")[1]
        tested.add(abi)
        wide = data[4] == 2
        offset = struct.unpack_from("<Q" if wide else "<I", data, 32 if wide else 28)[0]
        stride, count = struct.unpack_from("<HH", data, 54 if wide else 42)
        alignments = []
        for i in range(count):
            values = struct.unpack_from("<IIQQQQQQ" if wide else "<IIIIIIII", data, offset + stride*i)
            if values[0] == 1:
                alignments.append(values[-1])
        print(path, min(alignments))
        if abi in {"x86_64", "arm64-v8a"} and min(alignments) < 16384:
            raise SystemExit("Unaligned ELF segment in " + path)
    if tested and not {"x86_64", "arm64-v8a", "armeabi-v7a"} <= tested:
        raise SystemExit("Missing required ABI")
