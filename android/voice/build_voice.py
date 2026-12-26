"""构建内置语音。用法：python build_voice.py --bank <bank.json> --out <资源目录>。"""
import argparse
import asyncio
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unicodedata
import zipfile

HOME = Path(__file__).resolve().parent
WORK = HOME.parent / "build" / "speechlab"
CACHE = WORK / "clips"
PACKS = HOME / "packs"
VOICES = {
    "zh-CN": ("zh-CN-XiaoxiaoNeural", "zh-CN-YunxiNeural"),
    "zh-HK": ("zh-HK-HiuMaanNeural", "zh-HK-WanLungNeural"),
    "en-US": ("en-US-EmmaMultilingualNeural", "en-US-AndrewMultilingualNeural"),
    "en-GB": ("en-GB-HollieNeural", "en-GB-OliverNeural"),
    "en-AU": ("en-AU-NatashaNeural", "en-AU-WilliamMultilingualNeural"),
}
RECIPE = "edge-7.3.1-v1-mp3-24k-40k"


def lines(text):
    """用法：传入多行话术 text。返回按网页顺序去掉空行的逐轮列表。"""
    return [s.strip() for s in text.splitlines() if s.strip()]


def token(voice, text):
    """用法：传入音色 voice 和朗读文字 text。返回包含合成配方的稳定缓存键。"""
    return hashlib.sha256(f"{RECIPE}\n{voice}\n{text}".encode()).hexdigest()[:32]


def plan(bank, partial):
    """用法：传入生成的网页题库 bank 和是否仅预制已就绪文稿 partial。返回逐题索引与去重的合成清单。"""
    scripts = {}
    for language in ("zh", "en"):
        scripts.update(json.loads((HOME / "scripts" / (language + ".json")).read_text(encoding="utf-8-sig")))
    todo = {voice: {} for pair in VOICES.values() for voice in pair}
    index = {}
    problems = []
    for q in bank["data"]["q"]:
        uid = q["uid"]
        original = lines(q["prompt"])
        script = scripts.get(uid, {})
        chinese = original if q["lang"] == "zh" else lines(q.get("cn", {}).get("prompt", ""))
        english = original if q["lang"] == "en" else script.get("en", [])
        cantonese = script.get("yue", [])
        if script.get("source") != original or any(
            not isinstance(x, list) or len(x) != len(original) or
            not all(isinstance(s, str) and s.strip() and len(s.splitlines()) == 1 for s in x)
            for x in (english, chinese, cantonese)
        ):
            problems.append(uid)
            continue
        turns = []
        for raw, zh, en, yue in zip(original, chinese, english, cantonese):
            row = {"source": raw, "zh": zh, "en": en, "yue": yue, "clips": {}}
            for locale, pair in VOICES.items():
                value = zh if locale == "zh-CN" else yue if locale == "zh-HK" else en
                for gender, voice in zip(("f", "m"), pair):
                    key = token(voice, value)
                    todo[voice][key] = value
                    row["clips"][locale + "-" + gender] = key
            turns.append(row)
        index[uid] = turns
    if problems and not partial:
        raise ValueError("Missing, stale or misaligned voice scripts. Update android/voice/scripts for: " + ", ".join(problems))
    return index, todo


def folded(text):
    """用法：传入原文或合成服务的边界文字 text，返回忽略空白、标点的比对字符串。"""
    return "".join(c for c in unicodedata.normalize("NFKC", text).lower() if c.isalnum())


def cut_times(batch, events):
    """用法：传入批次 batch 与句子边界 events。返回每轮起始秒数，无法严格对齐时拒绝猜测切点。"""
    if len(batch) == 1:
        return [0.0]
    cuts = [0.0]
    cursor = 0
    for _, text in batch:
        expected = folded(text)
        seen = ""
        while cursor < len(events) and seen != expected:
            seen += folded(events[cursor]["text"])
            cursor += 1
            if not expected.startswith(seen):
                raise ValueError("Boundary mismatch")
        if not seen or seen != expected:
            raise ValueError("Incomplete speech")
        if cursor < len(events):
            cuts.append(max(0, events[cursor]["offset"] / 1e7 - .065))
    if len(cuts) != len(batch) or any(b - a < .18 for a, b in zip(cuts, cuts[1:])):
        raise ValueError("Unaligned turns")
    return cuts


def encode(batch, audio, events):
    """用法：传入一批键值、MP3 原音和边界。无返回值。仅在全部切片完整解码后发布到临时缓存。"""
    cuts = cut_times(batch, events)
    with tempfile.TemporaryDirectory(dir=WORK) as folder:
        args = ["ffmpeg", "-v", "error", "-xerror", "-i", "pipe:0"]
        for i, (key, _) in enumerate(batch):
            args.extend(["-map", "0:a", "-ss", str(cuts[i])])
            if i + 1 < len(cuts):
                args.extend(["-t", str(cuts[i+1] - cuts[i])])
            args.extend(["-ac", "1", "-ar", "24000", "-c:a", "libmp3lame", "-b:a", "40k",
                         "-threads", "1", str(Path(folder) / (key + ".mp3"))])
        subprocess.run(args, input=audio, check=True, capture_output=True, timeout=60)
        files = [Path(folder) / (key + ".mp3") for key, _ in batch]
        if any(f.stat().st_size < 1000 for f in files):
            raise ValueError("Empty turn")
        for f in files:
            os.replace(f, CACHE / f.name)


async def synth(voice, batch, sem):
    """用法：传入音色、待生成批次和并发限流器。无返回值，边界异常时拆分重试，不发布残缺片段。"""
    import edge_tts
    async with sem:
        for attempt in range(4):
            try:
                data = io.BytesIO()
                events = []
                job = edge_tts.Communicate("\n\n".join(text for _, text in batch), voice=voice,
                                           connect_timeout=12, receive_timeout=45)
                async for item in job.stream():
                    if item["type"] == "audio":
                        data.write(item["data"])
                    elif item["type"] == "SentenceBoundary":
                        events.append(item)
                if data.tell() < 1000:
                    raise ValueError("Empty response")
                await asyncio.to_thread(encode, batch, data.getvalue(), events)
                return
            except (ValueError, subprocess.CalledProcessError):
                if len(batch) == 1:
                    raise
                break
            except Exception as exc:
                if attempt == 3:
                    raise
                print("Retry", voice, type(exc).__name__, attempt + 1, flush=True)
                await asyncio.sleep(4 * (attempt + 1))
    middle = len(batch) // 2
    await synth(voice, batch[:middle], sem)
    await synth(voice, batch[middle:], sem)


async def generate(todo):
    """用法：传入每个声线的缺失条目 todo。无返回值。限制每个请求的长度，控制网络及本地并发。"""
    import edge_tts
    if edge_tts.__version__ != "7.3.1":
        raise RuntimeError("Install edge-tts==7.3.1")
    sem = asyncio.Semaphore(5)
    jobs = []
    for voice, items in todo.items():
        batch = []
        size = 0
        for key, value in items.items():
            if batch and (len(batch) >= 16 or size + len(value) > (450 if voice.startswith("zh") else 970)):
                jobs.append((voice, batch))
                size = 0
                batch = []
            batch.append((key, value))
            size += len(value)
        if batch:
            jobs.append((voice, batch))
    print("Generating", sum(len(items) for items in todo.values()), "clips in", len(jobs), "batches", flush=True)
    failures = 0
    for pos, result in enumerate(asyncio.as_completed([synth(v, b, sem) for v, b in jobs]), 1):
        try:
            await result
        except Exception as exc:
            print("Batch failed:", type(exc).__name__, str(exc)[:95], flush=True)
            failures += 1
        if pos % 10 == 0 or pos == len(jobs):
            print("Batches processed:", pos, "/", len(jobs), flush=True)
    if failures:
        raise RuntimeError(f"Failed batches: {failures}. Resolve issues and rebuild.")


def prepare(todo):
    """用法：接收完整生成清单 todo，复用已发布的音频包与本地缓存。无返回值，只联网生成缺失的内置话术。"""
    pending = {}
    for voice, entries in todo.items():
        pack = PACKS / (voice + ".zip")
        if pack.exists():
            with zipfile.ZipFile(pack) as z:
                for key in entries:
                    name = key + ".mp3"
                    if name in z.NameToInfo:
                        clip = z.read(name)
                        if len(clip) < 1000:
                            raise ValueError("Invalid clip: " + key)
                        # 同名文件以已发布音色包为准，修复中断写入或拉取新音频后遗留的旧缓存。
                        cached = CACHE / name
                        if not cached.is_file() or cached.read_bytes() != clip:
                            cached.write_bytes(clip)
        pending[voice] = {key: text for key, text in entries.items() if not (CACHE / (key + ".mp3")).is_file()}
    if any(pending.values()):
        sys.path.insert(0, str(WORK / "deps"))
        try:
            import edge_tts
        except ImportError:
            subprocess.run([sys.executable, "-m", "pip", "install", "--target", str(WORK / "deps"),
                            "--disable-pip-version-check", "edge-tts==7.3.1"], check=True)
        asyncio.run(generate(pending))


def publish(index, todo, output):
    """用法：传入逐题索引 index、所需清单 todo 与独立输出目录 output。无返回值，只打包活跃内容并清除失效生成物。"""
    PACKS.mkdir(exist_ok=True)
    output.mkdir(parents=True, exist_ok=True)
    active = set()
    for voice, entries in todo.items():
        names = sorted(k + ".mp3" for k in entries)
        pack = PACKS / (voice + ".zip")
        identical = False
        if pack.exists():
            with zipfile.ZipFile(pack) as z:
                identical = z.namelist() == names
        if not identical:
            temp = WORK / (pack.name + ".tmp")
            with zipfile.ZipFile(temp, "w") as z:
                for name in names:
                    z.writestr(zipfile.ZipInfo(name), (CACHE / name).read_bytes())
            os.replace(temp, pack)
        for name in names:
            active.add(name)
            shutil.copyfile(CACHE / name, output / name)
    for old in output.glob("*.mp3"):
        if old.name not in active:
            old.unlink()
    (output / "index.json").write_text(json.dumps(index, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print("Packaged", len(index), "questions and", len(active), "unique voice clips")


def main():
    """用法：命令行指定 --bank 和 --out；--partial 仅用于编写期间预制缓存。无返回值，任何错误以非零状态中止构建。"""
    args = argparse.ArgumentParser()
    args.add_argument("--bank", type=Path, required=True)
    args.add_argument("--out", type=Path, required=True)
    args.add_argument("--partial", action="store_true")
    opts = args.parse_args()
    CACHE.mkdir(parents=True, exist_ok=True)
    index, todo = plan(json.loads(opts.bank.read_text(encoding="utf-8")), opts.partial)
    prepare(todo)
    if not opts.partial:
        publish(index, todo, opts.out)


if __name__ == "__main__":
    main()
