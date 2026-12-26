"""只读核对 APK 语音、网页题库、逐轮文稿、音色包和场景文件。

用法：python android/verify-voice.py [--apk 文件] [--decode | --no-decode]
默认检查调试包，使用 Python 3.10+ 标准库；本机有 FFmpeg 时自动做全量解码。
脚本不调用构建、联网合成或设备接口。通过返回 0，校验失败返回 1。
"""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from functools import partial
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

# 复用构建器的朗读规则、音色和缓存键。不调用生成入口，不在源码目录写入字节码。
sys.dont_write_bytecode = True
from voice import build_voice


ROOT = Path(__file__).resolve().parent
DEFAULT_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
NOISE = ROOT / "app/src/main/assets/noise"
SCENES = {
    "city", "mall", "cafe", "metro", "school", "home", "rain", "crowd", "park",
    "shore", "office", "construction", "car", "market", "kitchen", "station", "fan",
}
LOCALES = {"zh-CN": "zh", "zh-HK": "yue", "en-US": "en", "en-GB": "en", "en-AU": "en"}
BATCH_SIZE = 16


def unique_object(pairs):
    """用法：用作 JSON 解码器的对象回调。参数 pairs 为键值对序列，返回字典，遇到重复键即报错。"""
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate JSON key")
    return result


def check_names(label, actual, expected):
    """用法：传入检查项 label、实际名称序列 actual 和目标集合 expected。无返回值，报告重复、缺失或多余的条目。"""
    counts = Counter(list(actual))
    missing = expected - counts.keys()
    extra = counts.keys() - expected
    duplicates = {name for name, count in counts.items() if count > 1}
    issues = []
    for kind, names in (("missing", missing), ("unexpected", extra), ("duplicate", duplicates)):
        if names:
            issues.append(f"{kind} ({len(names)}): " + ", ".join(sorted(names)[:4]))
    if issues:
        raise ValueError(label + " - " + "; ".join(issues))


def read_questions(apk):
    """用法：传入已打开的安装包 apk。返回与网页内置题库逐字节一致的题目列表，拒绝携带个人记录的页面。"""
    html = (ROOT.parent / "AI玩具对话题库.html").read_bytes()
    blocks = re.findall(rb'<script id="seed" type="application/json">(.*?)</script>', html, re.S)
    if len(blocks) != 1 or apk.read("assets/bank.json") != blocks[0]:
        raise ValueError("APK bank does not match the single HTML seed")
    seed = json.loads(blocks[0].decode("utf-8"), object_pairs_hook=unique_object)
    data = seed["data"]
    if "saved" in seed or data["r"] != [] or data["env"] != {} or not data["q"]:
        raise ValueError("Expected a non-empty source bank without user data")
    return data["q"]


def verify_index(questions, index):
    """用法：传入网页题目 questions 与 APK 语音索引 index。逐轮重算十个音色键，返回每个音色的有效文件集合。"""
    if not isinstance(index, dict):
        raise ValueError("Invalid voice index")
    ids = [q["uid"] for q in questions]
    if len(ids) != len(set(ids)):
        raise ValueError("Duplicate question ID in the HTML bank")
    check_names("Voice index IDs", index, set(ids))
    check_names("Voice locales", build_voice.VOICES, set(LOCALES))
    voices = [voice for pair in build_voice.VOICES.values() for voice in pair]
    if len(set(voices)) != 10 or any(len(pair) != 2 for pair in build_voice.VOICES.values()):
        raise ValueError("Expected two different voices per locale")
    files = {voice: set() for voice in voices}
    scripts = {}
    for lang in ("zh", "en"):
        path = ROOT / "voice/scripts" / (lang + ".json")
        entries = json.loads(path.read_text(encoding="utf-8-sig"), object_pairs_hook=unique_object)
        if not isinstance(entries, dict):
            raise ValueError("Invalid script file: " + path.name)
        # 已删除题目的残留文稿只提醒清理。仍在题库中的文稿必须放在正确语种下。
        unused = entries.keys() - index.keys()
        if unused:
            print(f"Warning: {len(unused)} inactive scripts in {path.name}: " + ", ".join(sorted(unused)[:4]))
        check_names(path.name, entries.keys() - unused, {q["uid"] for q in questions if q["lang"] == lang})
        scripts[lang] = entries

    turns = Counter()
    for q in questions:
        uid, lang = q["uid"], q["lang"]
        script = scripts[lang][uid]
        source = build_voice.lines(q["prompt"])
        rows = index[uid]
        if not source or not isinstance(rows, list) or len(rows) != len(source) or script.get("source") != source:
            raise ValueError("Stale source or turn count: " + uid)
        texts = {
            "zh": source if lang == "zh" else build_voice.lines(q.get("cn", {}).get("prompt", "")),
            "en": source if lang == "en" else script.get("en"),
            "yue": script.get("yue"),
        }
        for key, lines in texts.items():
            if not isinstance(lines, list) or len(lines) != len(source) or not all(
                isinstance(s, str) and s.strip() and len(s.splitlines()) == 1 for s in lines
            ):
                raise ValueError(f"Missing or misaligned {key} text: {uid}")
        for i, row in enumerate(rows):
            clips = {}
            for locale, key in LOCALES.items():
                for gender, voice in zip(("f", "m"), build_voice.VOICES[locale]):
                    token = build_voice.token(voice, texts[key][i])
                    clips[f"{locale}-{gender}"] = token
                    files[voice].add(token + ".mp3")
            if row != {"source": source[i], "clips": clips, **{k: v[i] for k, v in texts.items()}}:
                raise ValueError(f"Stale text or voice mapping: {uid}, turn {i + 1}")
        turns[lang] += len(rows)
    print(f"Verified {len(index)} questions and {sum(turns.values())} turns "
          f"(zh: {turns['zh']}, en: {turns['en']}), {len(LOCALES)} locales and {len(files)} voices.", flush=True)
    return files


def check_mp3(name, data, rate):
    """用法：传入文件名 name、完整字节 data 和目标码率 rate（kbps）。无返回值，检查各帧边界及声明的总长度。"""
    # 生成器输出 24 kHz 单声道 MPEG-2 Layer III，每帧 576 个采样点。跳过可选的 ID3v2 标签。
    pos = 0
    if data.startswith(b"ID3"):
        if len(data) < 10 or any(b >= 128 for b in data[6:10]):
            raise ValueError("Invalid ID3 header: " + name)
        pos = 10 + sum(b << (7 * i) for i, b in enumerate(reversed(data[6:10])))
    # FFmpeg 可能用码率较高的第一帧存放 Info，后面的音频帧仍须全部符合目标码率。
    declared = None
    if data[pos+13:pos+17] in (b"Info", b"Xing"):
        flags = int.from_bytes(data[pos+17:pos+21], "big")
        if flags & 1:
            declared = int.from_bytes(data[pos+21:pos+25], "big")
        if flags & 2:
            offset = pos + (25 if flags & 1 else 21)
            if int.from_bytes(data[offset:offset+4], "big") != len(data) - pos:
                raise ValueError("Incorrect MP3 byte count: " + name)
        if data[pos:pos+3] != b"\xff\xf3\x84" or data[pos+3] >> 6 != 3:
            raise ValueError("Invalid MP3 metadata frame: " + name)
        pos += 3 * 64

    frames = 0
    bitrate = {40: 5, 64: 8}[rate]
    while pos + 4 <= len(data):
        header = data[pos:pos+4]
        if (header[:2] != b"\xff\xf3" or header[2] >> 4 != bitrate
                or header[2] & 12 != 4 or header[3] >> 6 != 3):
            raise ValueError(f"Invalid {rate} kbps mono MP3 header at byte {pos}: {name}")
        pos += 3 * rate + ((header[2] >> 1) & 1)
        frames += 1
    if len(data) < 1000 or not frames or pos != len(data) or declared not in (None, frames):
        raise ValueError("Incomplete MP3 stream: " + name)


def verify_files(apk, files):
    """用法：传入安装包 apk 和按音色归类的有效文件 files。逐一比对原包、APK、固定场景及帧结构，返回待解码的资源路径。"""
    names = {"assets/noise/" + scene + ".mp3" for scene in SCENES}
    check_names("Scene sources", [p.stem for p in NOISE.glob("*.mp3")], SCENES)
    check_names("Voice packs", [p.stem for p in build_voice.PACKS.glob("*.zip")], set(files))
    for entries in files.values():
        names.update("assets/voice/" + name for name in entries)
    assets = [n for n in apk.namelist() if n == "assets/bank.json" or n.startswith(("assets/noise/", "assets/voice/"))]
    check_names("APK voice assets", assets, names | {"assets/bank.json", "assets/voice/index.json"})
    for voice, entries in files.items():
        with zipfile.ZipFile(build_voice.PACKS / (voice + ".zip")) as pack:
            check_names(voice, pack.namelist(), entries)
            for name in sorted(entries):
                data = apk.read("assets/voice/" + name)
                if data != pack.read(name):
                    raise ValueError(f"APK differs from {voice}.zip: {name}")
                check_mp3(name, data, 40)
    for scene in sorted(SCENES):
        name = scene + ".mp3"
        data = apk.read("assets/noise/" + name)
        if data != (NOISE / name).read_bytes():
            raise ValueError("APK differs from scene source: " + name)
        check_mp3(name, data, 64)
    print(f"Verified {len(names) - len(SCENES)} unique clips and {len(SCENES)} background tracks.", flush=True)
    return sorted(names)


def decode_batch(apk, ffmpeg, batch):
    """用法：传入安装包 apk、ffmpeg 路径和当前批次 batch。无返回值，解码失败时拆分检查并定位损坏的资源。"""
    # 每个 MP3 都有单独的输入与输出流，不能拼接后只验证整批非空。临时文件仅使用受控数字名称。
    with tempfile.TemporaryDirectory(prefix="toy-voice-") as folder:
        cmd = [ffmpeg, "-nostdin", "-v", "error", "-xerror", "-abort_on", "empty_output_stream", "-filter_threads", "1"]
        for i, name in enumerate(batch):
            path = Path(folder) / f"{i}.mp3"
            path.write_bytes(apk.read(name))
            cmd.extend(["-threads", "1", "-err_detect", "explode", "-f", "mp3", "-i", path.name])
        for i in range(len(batch)):
            cmd.extend(["-map", f"{i}:a:0"])
        cmd.extend(["-threads", "1", "-f", "null", "-"])
        result = subprocess.run(cmd, cwd=folder, capture_output=True, timeout=120)
    if result.returncode or result.stderr.strip():
        if len(batch) > 1:
            for name in batch:
                decode_batch(apk, ffmpeg, [name])
        detail = result.stderr.decode("utf-8", "replace").strip()[:500]
        raise ValueError(f"FFmpeg failed for {batch[0]} through {batch[-1]}: {detail}")


def decode_all(apk, names, ffmpeg):
    """用法：传入安装包 apk、资源列表 names 与 ffmpeg 路径。无返回值，限制并发解码批次，任一批次出错即停止。"""
    batches = [names[i:i+BATCH_SIZE] for i in range(0, len(names), BATCH_SIZE)]
    with ThreadPoolExecutor(max_workers=min(3, os.cpu_count() or 1)) as pool:
        try:
            for _ in pool.map(partial(decode_batch, apk, ffmpeg), batches):
                pass
        except BaseException:
            pool.shutdown(wait=True, cancel_futures=True)
            raise
    print(f"FFmpeg decoded all {len(names)} audio streams.")


def main():
    """用法：从命令行读取可选参数 --apk 和解码开关。无返回值；任何文件、映射或解码错误均由入口统一报告。"""
    parser = argparse.ArgumentParser(description="Verify the APK against the HTML bank, scripts, voice packs and scenes.")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK, help="APK path (default: app-debug.apk)")
    parser.add_argument("--decode", action=argparse.BooleanOptionalAction, default=None,
                        help="Require or disable full FFmpeg decoding (default: auto)")
    args = parser.parse_args()
    ffmpeg = shutil.which("ffmpeg") if args.decode is not False else None
    if args.decode and not ffmpeg:
        raise ValueError("Full decoding requested but ffmpeg is not on PATH")
    with zipfile.ZipFile(args.apk) as apk:
        questions = read_questions(apk)
        index = json.loads(apk.read("assets/voice/index.json"), object_pairs_hook=unique_object)
        files = verify_index(questions, index)
        names = verify_files(apk, files)
        if ffmpeg:
            decode_all(apk, names, ffmpeg)
        else:
            reason = "disabled" if args.decode is False else "ffmpeg not found"
            print(f"Full decoding skipped ({reason}). MP3 frames and packaged bytes were checked.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, AttributeError, zipfile.BadZipFile, subprocess.SubprocessError) as exc:
        print("Voice verification failed:", exc, file=sys.stderr)
        sys.exit(1)
