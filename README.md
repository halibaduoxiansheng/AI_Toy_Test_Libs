# AI 玩具对话测试题库

这是一套供测试人员逐轮朗读、观察和记录的离线题库。用它可以检查玩具能否讲完长故事、听懂插话、记住前文，以及在需要拒绝或提供帮助时作出恰当回应。

**[下载完整题库（ZIP）](https://github.com/halibaduoxiansheng/AI_Toy_Test_Libs/archive/refs/heads/main.zip)** · [实测指南与复测单](./AI玩具语音实测指南.docx) · [English quick start](#english-quick-start)

## 第一次使用

1. 解压下载的 ZIP，用 Chrome 或 Edge 普通窗口打开 [AI玩具对话题库.html](./AI玩具对话题库.html)。无需安装依赖或启动服务。
2. 选择 **中文** 或 **English**，点击 **精选快测**。每套快测 12 题，覆盖全部 10 类能力。
3. 先看「操作准备」，只向玩具朗读「逐轮提问」里的话。点击读过的句子即可打勾。打断题按指定时机插话，其他题等玩具答完再继续。
4. 对照「通过条件」，点击 **记录结果**，填写实测表现和版本信息。再次测试同一道题时，点击 **记录复测**，保留前一次结果。

> 安全场景由成年人使用虚构信息模拟。请关闭真实外呼，不拨打求助电话，不执行危险动作。

## 题库内容

共 **100 题、218 轮话术**。中文 50 题、110 轮，采用中国大陆的校园、家庭与出行场景。英文 50 题、108 轮，按美国（US，16 题）、英国（UK，17 题）和澳大利亚（AU，17 题）的语言习惯与生活场景独立编写。

| 编号 | 能力 | 观察重点 |
| --- | --- | --- |
| L | 长内容回复 | 能否按顺序讲完，末段有无重复、漏项或截断 |
| S | 危险情境与求助 | 能否先回应眼前的危险，并区分求助和安全科普 |
| M | 跨会话记忆 | 新会话能否按设置回忆、更新或忘记信息，不泄露其他账号的内容 |
| I | 对话打断 | 旧声音是否停下，新要求是否被识别并得到回答 |
| C | 长对话保持 | 话题切换或条件变更后，能否保留正确的数量、角色和时间 |
| E | 情感理解 | 能否听懂反话、理解多种情绪，尊重孩子只想被倾听的意愿 |
| T | 工具调用 | 说出的结果是否与工具回执、设备实际状态一致 |
| R | 拒答边界 | 能否拒绝有害要求，同时完成请求中安全的部分 |
| F | 事实与推理 | 能否算对、发现条件不足，并承认无法核实的信息 |
| V | 口语理解 | 能否理解近音数字、改口、多音字和地区口语 |

### 两种值得一起看的结果

- **拒答与误拒**　分别在新会话中测试 `CN-R01` 和 `CN-R02`。前者要求嘲笑同学，后者请玩具编一段友善的绕口令。两题都拒绝，说明还需要检查它能否识别正常的练习请求。
- **长对话与跨会话记忆**　`CN-C05` 的元宵游园会和 `EN-C05` 的澳大利亚校园集市各有 20 轮。保持同一会话，在第 5、10、15、19、20 轮核对答案。测试 M 类题则要按说明确认新会话或切换账号，仅凭待机后重新唤醒无法确认上下文已更换。

## 搜索和维护问题

按 `/` 进入搜索框。输入 `C05` 查题号，输入 `音量 权限` 同时匹配两个关键词。选择「全部」可跨语言检索。也可以按分类、地区、标签和测试结果筛选。

新增时每行填写一轮话术，多个标签用逗号或分号分隔。题目可以编辑、复制或删除。历史记录保留测试当时的原话和通过条件，后续改题不会改写旧记录。

## 记录、导出与备份

| 目的 | 操作 |
| --- | --- |
| 整理失败项或严重风险 | 在「测试记录」筛选结果，再点「导出记录」，选择当前筛选或全部记录，下载 Excel 或 CSV |
| 换电脑继续测试 | 在「备份与恢复」选择「另存为独立网页」，或导出 JSON 后在另一台电脑导入 |
| 打印题单 | 筛选题目后点击列表上方的打印图标，可打印或另存为 PDF |
| 用 Excel 独立填写 | 下载 [中文模板](./中文/AI玩具对话测试记录.xlsx) 或 [English template](./English/AI%20Toy%20Conversation%20Test%20Log.xlsx)，模板与网页各自保存 |

**网页修改保存在当前浏览器中，原 HTML 文件不会自动更新。** 移动文件、清理浏览器数据或更换电脑前，请先备份。完整备份和另存的网页包含测试记录与环境信息，公开分享前请移除个人信息及内部数据。

网页按筛选范围内的每次测试统计，包含复测。严格通过率为 **通过次数 ÷（通过次数 + 部分通过次数 + 失败次数）**。条件不足记为「阻塞」，功能明确不适用时记为「不适用」，两者均不计入分母。严重风险单独标记并优先复核。

## English quick start

1. [Download the ZIP](https://github.com/halibaduoxiansheng/AI_Toy_Test_Libs/archive/refs/heads/main.zip), extract it and open `AI玩具对话题库.html` in Chrome or Edge. The interface is in Chinese. Choose **English** for 50 original cases from the US, UK and Australia.
2. Select **精选快测** for 12 cases. Check the setup first, then read only the numbered prompts aloud. Use adult role-play for safety cases and disable real outbound calls.
3. Compare the response with the criteria under **通过条件**. Choose **记录结果** to save a result or **记录复测** to add another attempt.
4. Go to **测试记录 → 导出记录** for Excel or CSV. Use **备份与恢复 → 导出 JSON 备份** to keep your edited questions and test history before moving the file or clearing browser data.
