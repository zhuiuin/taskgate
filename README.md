# 任务闸门（TaskGate）

> 基于 [JackVermaak/morning-lock](https://github.com/JackVermaak/morning-lock)（MIT）改造的 Android 应用。
> 原版：早上给一段自由时间，然后锁机，直到你**手动勾选**完任务清单。
> 这个改版：任务必须**提交证据（文字/图片）并由 AI 判定通过**才算完成；全部通过才解锁。

## 它怎么工作

1. 你每天在设置里写好**任务清单**（每行一个），例如：
   - 背 30 个单词（提交打卡截图）
   - 完成 1 节英语听力（提交笔记照片）
   - 复习昨天的错题（提交草稿照片）
2. 当天第一次解锁手机（在你设定的起始小时之后）开始今天的会话：先给 `自由时间`（可设 0 分钟 = 立即锁定），之后**除白名单外的所有 App 都会被拦截**。
3. 你打开任何被锁的 App，都会弹出锁屏页：显示「今日任务」和每项的状态（⏳ 待完成 / ❌ 未通过 / ✅ 已通过）。
4. 点某个任务的「提交证据」→ 写一句说明、选一张截图或照片 → 点「提交给 AI 审核」。
5. App 把任务 + 说明 + 图片发给你在设置里填的 **OpenAI 兼容接口**，模型返回 `{"pass": true/false, "reason": "..."}`。
6. 通过的任务标 ✅；全部任务通过后，今天自动解锁。没通过可以补说明、换图再交。

## 和原版的区别

| | Morning Lock 原版 | 任务闸门（本改版） |
|---|---|---|
| 任务完成方式 | 手动勾选 Checkbox | 提交证据 → AI 判定（无 API Key 时自动退回手动勾选） |
| 解锁条件 | 勾完所有任务 | 所有任务都拿到 `pass: true` |
| 网络权限 | 无 | 新增 `INTERNET`（仅用于调用 AI 接口） |
| 界面语言 | 英文 | 中文 |
| 新增文件 | — | `AiJudge.kt`（调接口）、`SubmitActivity.kt`（提交证据页） |
| 修改文件 | — | `LockState.kt`、`LockActivity.kt`、`MainActivity.kt`、`AndroidManifest.xml`、`strings.xml` |

拦截机制完全沿用原版：`GuardService` 是 AccessibilityService，只监听「前台是哪个 App」，
命中黑名单就拉起 `LockActivity` 盖住它。没有改这部分逻辑。

## 怎么编译

本仓库没有提交编译产物，两种方式任选：

**方式 A：GitHub Actions（不用装任何东西）**
1. 把本目录推到你的 GitHub 仓库（fork 或新建都行）。
2. 仓库的 Actions 会自动跑 `.github/workflows/build.yml`：`./gradlew assembleDebug lintDebug`。
3. 跑完后在该次运行的 Artifacts 里下载 `taskgate-debug-apk`，解压得到 `app-debug.apk`。

**方式 B：Android Studio**
1. 用 Android Studio（Koala 或更新）打开本目录。
2. 等 Gradle 同步完，直接 Run 到手机，或 Build → Build APK(s)。

要求：JDK 17，compileSdk 35，minSdk 26（Android 8.0+）。
没有新增任何第三方依赖（用平台自带的 `HttpURLConnection` + `org.json`）。

## 怎么用（手机上的步骤）

1. 安装 APK，打开「任务闸门」。
2. 开启无障碍：点「去开启守卫」→ 找到「任务闸门 · 拦截守卫」打开。
   - 如果提示「受限设置」：应用信息 → 右上角 ⋮ → 允许受限设置。
3. 允许后台运行（点「允许后台运行」，否则系统可能杀掉守卫）。
4. 设置：
   - **起始小时**：0 表示每天第一次解锁就开始；填 5 表示 05:00 之后才计时。
   - **自由时间**：想「一打开手机就必须做任务」就填 **0**。
   - **每日任务清单**：每行一个任务，写清楚要交什么证据。
   - **AI 验收**：填接口地址 / API Key / 模型名 → 点「测试 AI 连接」。
   - **锁定时允许打开的 App**：把背单词 App、词典、Anki 之类加进白名单，否则它们也会被拦。
5. 点「保存」，再点「立即测试」验证一遍（30 秒后开始锁定）。

## AI 接口怎么填

任何 **OpenAI 兼容的 `/chat/completions`** 接口都行，模型要支持图片输入。常见组合（以服务商文档为准）：

| 服务 | Base URL | 模型名示例 |
|---|---|---|
| DeepSeek（自带 Key 首选） | `https://api.deepseek.com` | `deepseek-flash`（支持图片理解；`deepseek-v4-pro` 不支持图片） |
| 智谱开放平台（GLM-4V-Flash 免费） | `https://open.bigmodel.cn/api/paas/v4` | `glm-4v-flash` |
| Google AI Studio（Gemini 免费层） | `https://generativelanguage.googleapis.com/v1beta/openai/` | 以 AI Studio 当前免费模型为准（如 `gemini-2.5-flash`） |
| OpenAI | `https://api.openai.com/v1` | `gpt-4o-mini` |
| 阿里云百炼（DashScope 兼容模式） | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `qwen-vl-plus` |
| OpenRouter | `https://openrouter.ai/api/v1` | `google/gemini-2.5-flash` |

**想 0 元用**：选上面前两行——到对应平台注册/登录一次，拿一个 API Key 填进来即可，不需要绑卡（免费层有速率和每日次数上限，每天判几张图完全够）。
本 App 每天只调 3~5 次，任何免费层都撑得住。注意免费层的数据通常会被平台用于改进模型，别提交敏感照片。

- 智谱的 `bigmodel.cn` 接口要的是纯 base64 字符串，其他多数兼容接口要 `data:image/jpeg;base64,...` 的 data URL；`AiJudge.kt` 已按域名自动切换。
- DeepSeek 的思考模式默认开启（effort=high），判个作业不需要它：`AiJudge.kt` 对 `deepseek.com` 的请求会自动带 `thinking: {type: disabled}`，只对其他服务商不发这个字段。默认接口和默认模型已设为 `https://api.deepseek.com` + `deepseek-flash`。
- DeepSeek 费用参考（2026-12 官方价）：`deepseek-flash` 输入 1 元/百万 tokens（空闲时段，高峰 2 元）、输出 4 元/百万（高峰 8 元）；单次判定约 1~1.5k tokens（一张图最多 1024 tokens），**一次判定约 0.2~0.4 分钱**，一天 3 个任务不到 2 分钱。

### 用本机 Ollama 模型（免费、数据不出局域网）

Ollama 自带 OpenAI 兼容接口，可以直接当后端：

1. **需要一个能看图的模型**：纯文本模型没法判截图/照片。12GB 显存可跑 `qwen2.5vl:7b`、`llama3.2-vision:11b`、`gemma3:12b` 这类（以 `ollama pull` 能拉到的为准）；拉完用 `ollama show <模型名>` 确认 capabilities 里有 `vision`。
2. **让 Ollama 监听局域网**：默认只绑 `127.0.0.1`，手机连不上。设系统环境变量 `OLLAMA_HOST=0.0.0.0:11434` 后重启 Ollama；Windows 防火墙放行 TCP 11434 入站。
3. **手机和电脑连同一个 Wi-Fi**，手机浏览器打开 `http://<电脑IP>:11434` 能看到 `Ollama is running` 就通了。
4. 设置页填：Base URL `http://<电脑IP>:11434/v1`，模型名填 `ollama list` 里的名字，**API Key 留空即可**（本 App 对 localhost/局域网地址不强制要 Key，也不会发 Authorization 头）。

注意：电脑 IP 可能变，变了要改设置；首次调用要等模型加载（读超时已放宽到 120 秒）；本地小模型的识图/OCR 精度不如云端大模型，证据照片尽量拍清楚。

- 代码会自动在 Base URL 后面拼 `/chat/completions`（如果你已经填到 `/chat/completions` 结尾也不会重复拼）。
- 图片以 `data:image/jpeg;base64,...` 的 data URL 形式放在 `image_url` 里。
- 验收提示词在 `AiJudge.kt` 的 `SYSTEM_PROMPT`：要求模型只看证据、证据不相关或不足就不通过、只输出 JSON。
- 不填 API Key 或关掉「用 AI 验收」时，界面自动退回原版的手动勾选模式。

## 已知限制（如实说）

- **AI 只能看证据，不能读心**：没有图片/文字证据就没法判，所以任务要写成「能交出东西」的形式。
- **防不住决心很强的人**：强杀、清数据、卸载、改设置都能绕过（原版就这样）。想更稳，可在系统里给「设置」加应用锁。
- **国产 ROM 必须手动放行**：自启动、后台无限制、省电策略都要给「任务闸门」开白名单，否则守卫会被杀。
- **API Key 明文存在应用私有 SharedPreferences 里**（`ai_api_key`），只适合自己用的手机；不要装到共享设备上。
- **未在本机编译验证**：本目录是改完的源码，需要走上面的 GitHub Actions 或 Android Studio 出 APK；第一次跑如果有编译报错，把报错贴回来即可修。
- 原版的「锁定时省电 / 黑白屏」需要一次 adb 授权，和改版无关，不授权也不影响锁定。

## 许可与致谢

MIT，见 [LICENSE](LICENSE)。原始版权归 Jack Vermaak（morning-lock）所有；
本改版沿用同一许可，新增的 AI 验收逻辑同样以 MIT 发布。
