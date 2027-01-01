"""DanceTV offline song converter. Python 3.10+."""
import argparse
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib
from dataclasses import dataclass
from pathlib import Path

CHUNK = 1024 * 1024


@dataclass
class Entry:
    path: str
    record: bytes
    offset: int
    size: int
    packed: int
    owner: str

    def copy(self, src, out, unpack=False):
        src.seek(self.offset)
        left = self.packed or self.size
        stream = zlib.decompressobj() if unpack and self.packed else None
        remaining = self.size
        while left:
            buf = src.read(min(CHUNK, left))
            if not buf:
                raise ValueError("Unexpected EOF in " + self.path)
            left -= len(buf)
            if stream is None:
                out.write(buf)
                continue
            while buf:
                data = stream.decompress(buf, min(CHUNK, remaining + 1))
                remaining -= len(data)
                if remaining < 0:
                    raise ValueError("Invalid compressed size")
                out.write(data)
                buf = stream.unconsumed_tail
        if stream and (remaining or not stream.eof):
            raise ValueError("Incomplete compressed entry")

    def read(self, src):
        import io
        if max(self.size, self.packed) > 16 * CHUNK:
            raise ValueError("Metadata too large")
        out = io.BytesIO()
        self.copy(src, out, True)
        return out.getvalue()


def index(src):
    src.seek(0)
    total = os.fstat(src.fileno()).st_size
    header = list(struct.unpack(">12I", src.read(48)))
    base, count = header[3:5]
    if header[:2] != [0x50EC12BA, 5] or not 0 < count <= 100000 or not 48 <= base <= min(total, 64*CHUNK):
        raise ValueError("Unsupported IPK header")
    entries = []
    for _ in range(count):
        record = src.read(28)
        _, size, packed, _, pos = struct.unpack(">IIIQQ", record)
        names = []
        for _ in range(2):
            prefix = src.read(4)
            length, = struct.unpack(">I", prefix)
            if length > 4096 or src.tell() + length > base:
                raise ValueError("Bad path length")
            raw = src.read(length)
            names.append(raw.decode("utf8").rstrip("\x00"))
            record += prefix + raw
        record += src.read(8)
        path = (names[1].rstrip("/\\") + "/" + names[0]).replace("\\", "/").lower().lstrip("/")
        if src.tell() > base or base + pos + (packed or size) > total:
            raise ValueError("Invalid entry bounds: " + path)
        match = re.search(r"(?:^|/)maps/([^/]+)/", path) or re.fullmatch(r"(?:dtv/)?camera_pose/([^/]+)\.json", path)
        entries.append(Entry(path, record, base+pos, size, packed, match[1] if match else ""))
    return header, entries


def find_encoder(explicit=None):
    if explicit:
        return str(Path(explicit).resolve(strict=True))
    root = Path(sys.executable if getattr(sys, "frozen", False) else __file__).resolve().parent
    if (root / "ffmpeg.exe").is_file():
        return str(root / "ffmpeg.exe")
    if shutil.which("ffmpeg"):
        return shutil.which("ffmpeg")
    if not getattr(sys, "frozen", False):
        try:
            import imageio_ffmpeg
            return imageio_ffmpeg.get_ffmpeg_exe()
        except ImportError:
            pass
    raise ValueError("Choose FFmpeg with libx264 / 请选择 FFmpeg 程序")


def encode(src, entry, folder, cap, ffmpeg, log):
    video = folder / "input.webm"
    mp4 = folder / "video.mp4"
    with video.open("wb") as out:
        entry.copy(src, out, True)
    with video.open("rb") as inp:
        if inp.read(4) != b"\x1aE\xdf\xa3":
            raise ValueError("Expected WebM video")
    args = [find_encoder(ffmpeg), "-nostdin", "-hide_banner", "-xerror", "-protocol_whitelist",
            "file,pipe", "-f", "matroska", "-i", str(video), "-map", "0:v:0", "-an"]
    if cap:
        args += ["-vf", f"scale=-2:min(ih\\,{cap})"]
    args += ["-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-maxrate", "8000k",
             "-bufsize", "16000k", "-pix_fmt", "yuv420p", "-movflags", "+faststart",
             "-progress", "pipe:1", "-nostats", str(mp4)]
    height = last = 0
    tail = []
    with subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                          text=True, encoding="utf8", errors="replace") as proc:
        for line in proc.stdout:
            tail = tail[-8:] + [line.strip()]
            m = re.search(r"Video: h264.*?\b\d{2,5}x(\d{2,5})\b", line)
            if m:
                height = int(m[1])
            if line.startswith("out_time_us=") and line[12:].strip().isdigit():
                sec = int(line[12:]) // 1000000
                if sec >= last+10:
                    log(f"  H.264 · {sec}s")
                    last = sec
        if proc.wait() or not height:
            raise ValueError("FFmpeg: " + " ".join(tail)[-500:])
    return mp4, height


def repack(src, header, items, video, mp4, dest):
    fields = header.copy()
    fields[3] = 48 + sum(len(e.record) for e in items)
    fields[4] = fields[11] = len(items)
    with dest.open("xb") as out:
        out.write(struct.pack(">12I", *fields))
        pos = 0
        for e in items:
            record = bytearray(e.record)
            length = e.packed or e.size
            if e is video:
                length = mp4.stat().st_size
                struct.pack_into(">II", record, 4, length, 0)
            struct.pack_into(">Q", record, 20, pos)
            out.write(record)
            pos += length
        for e in items:
            if e is video:
                with mp4.open("rb") as inp:
                    shutil.copyfileobj(inp, out, CHUNK)
            else:
                e.copy(src, out)
    with dest.open("rb") as test:
        _, data = index(test)
        if len(data) != len(items) or dest.stat().st_size != fields[3]+pos:
            raise ValueError("DTV verification failed")
        test.seek(data[items.index(video)].offset+4)
        if test.read(4) != b"ftyp":
            raise ValueError("Invalid MP4")


def convert(path, root=None, version=None, cap=None, ffmpeg=None, only=None, log=print):
    path = Path(path)
    if path.suffix.lower() != ".ipk":
        raise ValueError("Only .ipk input is supported")
    errors = 0
    with path.open("rb") as src:
        header, entries = index(src)
        songs = [e for e in entries if e.owner and e.path.endswith("/songdesc.tpl.ckd")
                 and (not only or only.lower() == e.owner)]
        if not songs:
            raise ValueError("No matching song / 未找到歌曲")
        for desc in songs:
            code = desc.owner
            try:
                if not re.fullmatch(r"[a-z0-9_-]{1,128}", code):
                    raise ValueError("Unsupported map name")
                group = [e for e in entries if e.owner == code]
                items = [e for e in entries if not e.owner or e.owner == code]
                videos = [e for e in group if "/videoscoach/" in e.path and e.path.endswith(".webm")]
                if len(videos) != 1 or not any("/audio/" in e.path and e.path.endswith(".ogg") for e in group):
                    raise ValueError("Expected one coach video and main OGG")
                if not any(e.path.endswith("musictrack.tpl.ckd") for e in group):
                    raise ValueError("Missing music timeline")
                v = version
                if not v:
                    m = re.match(r"^(\d{1,6})_", path.stem) or re.fullmatch(r"(\d{1,6})", path.parent.name)
                    if not m:
                        m = re.search(r'"OriginalJDVersion"\s*:\s*"?(\d+)', desc.read(src).decode("utf8","ignore"))
                    v = m[1] if m else ""
                if not re.fullmatch(r"[0-9]{1,6}", str(v)):
                    raise ValueError("Specify version / 请指定数字版本号")
                camera = any(e.size and e.path.endswith((".gesture", ".gesture.ckd", f"camera_pose/{code}.json")) for e in group)
                name = f"{v}_{code}"
                platform = re.search(r"itf_cooked/([^/]+)/", desc.path)
                log(f"{platform[1] if platform else '?'} · {name} · {videos[0].size:,} B" + (" · camera" if camera else ""))
                if not root:
                    continue
                songs_dir = Path(root).resolve() / "songs"
                songs_dir.mkdir(parents=True, exist_ok=True)
                with tempfile.TemporaryDirectory() as temp:
                    mp4, height = encode(src, videos[0], Path(temp), cap, ffmpeg, log)
                    suffix = f"_{height}" if height in (720,1080) else ""
                    dest = songs_dir / (name + ("_c" if camera else "") + suffix + ".dtv")
                    if dest.exists():
                        raise FileExistsError(dest)
                    with tempfile.TemporaryDirectory(dir=songs_dir) as stage:
                        part = Path(stage) / "output.part"
                        repack(src, header, items, videos[0], mp4, part)
                        if os.name == "nt":
                            part.rename(dest)
                        else:
                            os.link(part, dest)
                log("OK · " + str(dest))
            except Exception as exc:
                errors += 1
                log(f"ERROR · {code} · {exc}")
    return errors


def main():
    if len(sys.argv) == 1:
        from window import launch
        launch(convert)
        return 0
    parser = argparse.ArgumentParser(description="Inspect or convert local IPKs to DanceTV DTV")
    parser.add_argument("input", nargs="+", type=Path)
    parser.add_argument("-o", "--library", help="Library root. Omit for read-only inspection.")
    parser.add_argument("--version", help="Override numeric song version")
    parser.add_argument("--height", type=int, choices=(720,1080), help="Maximum height")
    parser.add_argument("--ffmpeg")
    parser.add_argument("--map", help="Select a single map ID")
    opts = parser.parse_args()
    errors = 0
    for path in opts.input:
        try:
            errors += convert(path, opts.library, opts.version, opts.height, opts.ffmpeg, opts.map)
        except Exception as exc:
            print(f"ERROR · {path} · {exc}")
            errors += 1
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(main())
