"""离线验证语音构建的增删改规则。用法：python android/voice/test_build_voice.py。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import build_voice as builder


class VoiceBuildTest(unittest.TestCase):
    """在独立目录使用合成占位字节验证索引和音色包变更，不修改项目的真实题库或录音。"""

    def setUp(self):
        """用法：每例前无参执行。无返回值。替换生成路径，并禁止测试请求在线语音。"""
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.out = self.root / "out"
        self.cache = self.root / "clips"
        self.cache.mkdir()
        (self.root / "scripts").mkdir()
        (self.root / "scripts/en.json").write_text("{}", encoding="utf8")
        paths = patch.multiple(builder, HOME=self.root, WORK=self.root, CACHE=self.cache, PACKS=self.root / "packs")
        paths.start()
        self.addCleanup(paths.stop)
        self.scripts = {}
        self.questions = []

    def plan(self):
        """用法：无参写入隔离文稿。返回模拟题库的逐轮索引及合成任务，禁止部分构建。"""
        (self.root / "scripts/zh.json").write_text(json.dumps(self.scripts), encoding="utf8")
        return builder.plan({"data": {"q": self.questions}}, False)

    def publish(self):
        """用法：无参执行离线发布，核对语音包及生成物无已失效音频。返回本次需要生成的唯一键集合。"""
        index, todo = self.plan()
        expected = set()
        for voice, entries in todo.items():
            for key in entries:
                name = key + ".mp3"
                (self.cache / name).write_bytes(key.encode() * 40)
                expected.add(name)
        builder.publish(index, todo, self.out)
        for voice, entries in todo.items():
            with ZipFile(builder.PACKS / (voice + ".zip")) as archive:
                self.assertEqual(set(archive.namelist()), {key + ".mp3" for key in entries})
        self.assertEqual(expected, {p.name for p in self.out.glob("*.mp3")})
        self.assertEqual(index, json.loads((self.out / "index.json").read_text(encoding="utf8")))
        return expected

    def test_add_edit_remove_and_shared_clips(self):
        """用法：无参模拟新增、重用、改译文、改原话和删除。无返回值。只重建对应语种的片段。"""
        for uid in ("a", "b"):
            self.questions.append({"uid": uid, "lang": "zh", "prompt": "早上好"})
            self.scripts[uid] = {"source": ["早上好"], "en": ["Good morning"], "yue": ["早晨"]}
            self.assertEqual(len(self.publish()), 10)
        initial = self.publish()
        self.scripts["b"]["yue"] = ["早唞"]
        revised = self.publish()
        self.assertEqual(len(revised - initial), 2)
        self.questions[1]["prompt"] = "晚安"
        with self.assertRaisesRegex(ValueError, "stale"):
            self.plan()
        self.scripts["b"].update(source=["晚安"], en=["Good night"])
        both = self.publish()
        self.assertEqual(len(both), 20)
        self.questions.pop(0)
        self.assertEqual(self.publish(), both - initial)
        self.questions.clear()
        self.assertFalse(self.publish())

    def test_cached_pack_is_authoritative(self):
        """用法：无参模拟干净构建和同名缓存冲突。无返回值，验证本机缓存按随项目发布的音色包修复。"""
        self.questions = [{"uid": "a", "lang": "zh", "prompt": "谢谢"}]
        self.scripts["a"] = {"source": ["谢谢"], "en": ["Thank you"], "yue": ["唔該"]}
        self.publish()
        _, todo = self.plan()
        for item in self.cache.glob("*.mp3"):
            item.unlink()
        builder.prepare(todo)
        item = next(self.cache.glob("*.mp3"))
        original = item.read_bytes()
        item.write_bytes(b"corrupt")
        builder.prepare(todo)
        self.assertEqual(original, item.read_bytes())


if __name__ == "__main__":
    unittest.main()
