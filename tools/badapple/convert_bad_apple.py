#!/usr/bin/env python3
"""Convert a Bad Apple!! video + audio track into the assets the map player uses.

Outputs (paths relative to the repository root):
  app/src/main/assets/bad_apple/frames.bapl    packed 1-bit frames, gzip (format below; not named
                                               *.gz because AGP would gunzip and rename it)
  app/src/main/res/raw/bad_apple_audio.m4a     the audio track, stream-copied (no re-encode)

Frame file format (big endian, then gzip):
  magic    4 bytes  "BAPL"
  version  u8       1
  width    u16
  height   u16
  frames   u32
  fps_num  u32
  fps_den  u32
  onset_us i64      media time of the first audible audio sample of the shipped audio file,
                    as ffmpeg decodes it (the on-device test compares the platform decoder to it)
  then `frames` frames, each height rows of ceil(width/8) bytes, MSB first, bit = 1 for a dark pixel.

The video and audio must come from the same source so their timelines line up
(both start at media time 0). Usage:
  tools/badapple/convert_bad_apple.py VIDEO AUDIO [--width 64 --height 48]
"""
import argparse
import gzip
import json
import struct
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
FRAMES_OUT = REPO / "app/src/main/assets/bad_apple/frames.bapl"
AUDIO_OUT = REPO / "app/src/main/res/raw/bad_apple_audio.m4a"
THRESHOLD = 128  # gray level below which a pixel counts as dark
ONSET_LEVEL = 0.01  # fraction of full scale that counts as audible


def probe(path, stream, entries):
    out = subprocess.run(
        ["ffprobe", "-v", "error", "-select_streams", stream, "-show_entries", entries, "-of", "json", str(path)],
        check=True, capture_output=True, text=True,
    ).stdout
    return json.loads(out)["streams"][0]


def video_fps(path):
    stream = probe(path, "v:0", "stream=r_frame_rate,avg_frame_rate,start_time")
    num, den = (int(x) for x in stream["r_frame_rate"].split("/"))
    if stream["avg_frame_rate"] != stream["r_frame_rate"]:
        sys.exit(f"{path}: not constant frame rate ({stream['avg_frame_rate']} vs {stream['r_frame_rate']})")
    if float(stream.get("start_time", 0) or 0) != 0:
        sys.exit(f"{path}: video does not start at media time 0")
    return num, den


def check_audio_start(path):
    stream = probe(path, "a:0", "stream=start_time")
    if float(stream.get("start_time", 0) or 0) != 0:
        sys.exit(f"{path}: audio does not start at media time 0")


def check_constant_frame_rate(path, fps_num, fps_den):
    """Every frame's timestamp must be exactly its index divided by the frame rate."""
    out = subprocess.run(
        ["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "frame=pts_time",
         "-of", "csv=p=0", str(path)],
        check=True, capture_output=True, text=True,
    ).stdout.split()
    for index, pts in enumerate(out):
        expected = index * fps_den / fps_num
        if abs(float(pts.strip(",")) - expected) > 0.0005:
            sys.exit(f"{path}: frame {index} at {pts} s, expected {expected:.6f} s")
    return len(out)


def audio_onset_us(path):
    """Media time of the first sample louder than ONSET_LEVEL, decoded by ffmpeg."""
    rate = 44100
    pcm = subprocess.run(
        ["ffmpeg", "-v", "error", "-i", str(path), "-map", "0:a:0", "-ac", "1", "-ar", str(rate), "-f", "s16le", "-"],
        check=True, capture_output=True,
    ).stdout
    limit = int(32767 * ONSET_LEVEL)
    for i in range(0, len(pcm) // 2):
        (sample,) = struct.unpack_from("<h", pcm, i * 2)
        if abs(sample) > limit:
            return i * 1_000_000 // rate
    sys.exit(f"{path}: audio is silent")


def frames(path, width, height):
    raw = subprocess.run(
        ["ffmpeg", "-v", "error", "-i", str(path), "-map", "0:v:0", "-vf", f"scale={width}:{height}:flags=area",
         "-pix_fmt", "gray", "-vsync", "passthrough", "-f", "rawvideo", "-"],
        check=True, capture_output=True,
    ).stdout
    size = width * height
    if len(raw) % size:
        sys.exit("unexpected raw video length")
    row_bytes = (width + 7) // 8
    for f in range(len(raw) // size):
        frame = raw[f * size:(f + 1) * size]
        packed = bytearray(row_bytes * height)
        for y in range(height):
            for x in range(width):
                if frame[y * width + x] < THRESHOLD:
                    packed[y * row_bytes + x // 8] |= 0x80 >> (x % 8)
        yield bytes(packed)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("video")
    parser.add_argument("audio")
    parser.add_argument("--width", type=int, default=64)
    parser.add_argument("--height", type=int, default=48)
    args = parser.parse_args()

    fps_num, fps_den = video_fps(args.video)
    check_audio_start(args.audio)
    frame_count = check_constant_frame_rate(args.video, fps_num, fps_den)
    packed = list(frames(args.video, args.width, args.height))
    if len(packed) != frame_count:
        sys.exit(f"decoded {len(packed)} frames, probed {frame_count}")

    AUDIO_OUT.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        ["ffmpeg", "-v", "error", "-y", "-i", str(args.audio), "-map", "0:a:0", "-c", "copy",
         "-map_metadata", "-1", "-movflags", "+faststart", str(AUDIO_OUT)],
        check=True,
    )
    check_audio_start(AUDIO_OUT)
    onset = audio_onset_us(AUDIO_OUT)  # measured on the file that ships

    header = b"BAPL" + struct.pack(">BHHIIIq", 1, args.width, args.height, len(packed), fps_num, fps_den, onset)
    FRAMES_OUT.parent.mkdir(parents=True, exist_ok=True)
    with gzip.GzipFile(FRAMES_OUT, "wb", compresslevel=9, mtime=0) as out:
        out.write(header)
        for frame in packed:
            out.write(frame)

    print(f"{len(packed)} frames {args.width}x{args.height} @ {fps_num}/{fps_den} fps, "
          f"audio onset {onset} us -> {FRAMES_OUT.relative_to(REPO)} ({FRAMES_OUT.stat().st_size} bytes), "
          f"{AUDIO_OUT.relative_to(REPO)} ({AUDIO_OUT.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
