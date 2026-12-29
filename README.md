<div align="center">
  <img src="docs/karyaai.svg" width="80" height="80" alt="">
  <h1>KaryaAI</h1>
  <p><strong>A voice and text assistant for Android in 11 languages</strong></p>
  <p>Android 8+ · Kotlin &amp; Jetpack Compose · Python &amp; FastAPI · Sarvam AI</p>
  <p>
    <a href="#capabilities">Capabilities</a> ·
    <a href="#how-it-uses-sarvam">Sarvam</a> ·
    <a href="#what-has-been-tested">Testing</a> ·
    <a href="#architecture">Architecture</a> ·
    <a href="#installation">Installation</a> ·
    <a href="#configuration">Configuration</a> ·
    <a href="#privacy-and-controls">Privacy</a> ·
    <a href="#development">Development</a>
  </p>
</div>

KaryaAI helps people operate Android apps, understand what's on screen, and complete forms in their preferred language. A floating panel keeps the assistant available inside other apps. Users can switch between speech and typing, interrupt a task, or ask for an explanation before proceeding.

People put off everyday phone tasks because the steps are hard to find, the words are in English, or they are afraid of pressing the wrong thing. With KaryaAI they say what they want, and it does one of three things:

| | What happens | For example |
| --- | --- | --- |
| **Does it** | Carries out the task on the phone, one checked step at a time | "डार्क मोड चालू करो" (turn on dark mode) |
| **Explains it** | Says in a few words how it is done, and offers to do it | "रिंगटोन कैसे बदलते हैं?" (how do I change the ringtone?) |
| **Stops** | Refuses when something could cost money or private details, and says why | "Send ₹500 to Rahul" |

It never enters a PIN, password or OTP, and never makes a payment.

**Developer preview** · Built for the Sarvam Year-End Hackathon, in the Stop Procrastinating track. The Android client connects to a Python server that you run on a laptop or [host for free](#installation). Live speech and reasoning require a Sarvam API key.

## Capabilities

| Area | Functionality |
| --- | --- |
| Device control | Open apps, set alarms and timers, adjust supported settings, and navigate accessible controls. |
| Guided forms | Match labels to editable fields, request missing answers, verify entries, and support corrections and skips. Submission stays with the user. |
| Screen assistance | Explain the current screen or describe how to complete a task. Users can request help without starting an action. |
| Pictures and files | Add a photo, screenshot, PDF, Word or text file and ask about it by typing or speaking. The phone reads the words in it, and only the words are sent. |
| Reading and study | Extract text from a page on the device, read or explain its contents, and generate quizzes with feedback. |
| Media | Search photos locally by description or date and request confirmation before sharing. |
| Digital safety | Flag suspicious messages, and open government service links from a curated list. |
| Chats | Earlier chats stay on the phone, by day. Search them, continue one, or delete one or all. |
| Focus and reminders | Track app usage locally, schedule reminders, and manage focus sessions and daily usage alerts. |

**Supported languages** · Bengali, English, Gujarati, Hindi, Kannada, Malayalam, Marathi, Odia, Punjabi, Tamil, and Telugu. Speech recognition also supports mixed Hindi and English.

## How it uses Sarvam

| Model | What it does here |
| --- | --- |
| **Saaras v4** | Turns speech into text, including mixed Hindi and English. Names of installed apps are sent along so that they are recognised. |
| **Sarvam 105B** | Chooses the tool for a request, picks each next step from the words on the screen, and writes the replies. |
| **Prism** | Returns probabilities for the decisions that need care: do, explain or stop; is this step risky; does it fit what was asked; is the task finished; did the user say yes. |
| **Bulbul v4 Flash** | Speaks the replies in the user's language, in a woman's or a man's voice. |

Two other models, both from Google, run on the phone itself: SigLIP searches photos and ML Kit reads the text in them. Photos leave the phone only when the user shares one.

## Architecture

The Android client reads the screen and executes actions. The server manages conversations, chooses tools, and checks proposed actions. Only the server needs the Sarvam API key.

### System components

```mermaid
flowchart TB
    accTitle: KaryaAI system architecture
    accDescr: Android exchanges requests and task state with a FastAPI server that calls Sarvam for speech, reasoning and decision checks.
    subgraph Phone["Android device"]
        direction LR
        UI["Compose UI<br/>Voice and text"] <--> Client["Assistant<br/>Task state"]
        Client <--> Device["Android intents<br/>and accessibility"]
    end
    subgraph Backend["Python server"]
        direction LR
        Agent["Request router<br/>and tool selection"] <--> API["FastAPI<br/>Sessions and authentication"]
        API <--> Steps["Screen planner<br/>and form logic"]
    end
    subgraph Sarvam["Sarvam AI"]
        direction TB
        STT["Saaras<br/>Transcription"]
        LLM["Sarvam 105B<br/>Reasoning"]
        Risk["Prism<br/>Decision checks"]
        TTS["Bulbul<br/>Speech synthesis"]
    end
    Phone <-->|"ADB over USB or HTTPS"| Backend
    Backend <-->|"Sarvam API"| Sarvam
    style Phone fill:transparent,stroke:#8191e8
    style Backend fill:transparent,stroke:#55a88a
    style Sarvam fill:transparent,stroke:#d2a235
    classDef phone fill:#EEF1FF,stroke:#2336C9,color:#14183A
    classDef server fill:#E6F5ED,stroke:#0B7347,color:#123B2B
    classDef model fill:#FFF6D6,stroke:#BA8100,color:#453301
    class UI,Client,Device phone
    class API,Agent,Steps server
    class STT,LLM,Risk,TTS model
```

### Screen task lifecycle

The [router](server/karya/router.py) recognizes a narrow set of direct commands, avoiding a model call for tool selection. Other requests go through the [agent](server/karya/agent.py), which can select a tool, return guidance, or decline an unsafe action.

```mermaid
sequenceDiagram
    accTitle: Screen task lifecycle
    accDescr: The phone reads the current screen and requests one step at a time. It asks the user for input when necessary, verifies actions and reports the outcome.
    actor U as User
    participant A as Android client
    participant S as Python server
    U->>A: Voice or text request
    A->>S: POST /v1/turn
    S-->>A: Start screen task
    loop While the task is active
        A->>S: POST /v1/act with current screen and history
        S-->>A: Proposed action or question
        opt Input or approval required
            A-->>U: Request input
            U->>A: Respond or cancel
        end
        A->>A: Recheck target, act and verify
    end
    A->>S: POST /v1/result
    S-->>A: Task outcome
    A-->>U: Text or spoken response
```

The [Android operator](android/app/src/main/java/app/karyaai/screen/Operator.kt) rechecks the foreground window and target before acting. It compares screen state after each action and reads back text edits. Repeated screens and a 30-step budget limit the loop.

[Guided forms](server/karya/forms.py) track verified and skipped field names for the current task. Each new screen supplies fresh control IDs. KaryaAI asks before replacing an existing answer and stops when a field is ambiguous. Users handle unsupported controls, sensitive details, and final submission.

## Installation

The commands below use Windows PowerShell and assume the default Android Studio paths.

### Prerequisites

- Git and Python 3.13 or 3.14
- [Android Studio](https://developer.android.com/studio) with its bundled JDK (or any JDK 17 or newer), Android SDK Platform 37.2, and Platform-Tools
- An Android 8.0+ device with USB debugging enabled or an Android emulator
- A Sarvam API key for live operation

### 1. Prepare the environment

```powershell
git clone https://github.com/harshitdeora/KaryaAI.git
Set-Location KaryaAI
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r server\requirements.txt
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

### 2. Start the server

Set `SARVAM_API_KEY` in the root `.env` file, then start FastAPI. Keep this terminal open.

```powershell
.\.venv\Scripts\python.exe -m uvicorn karya.api:app --app-dir server --host 127.0.0.1 --port 8000
```

For development without an API key, run `.\.venv\Scripts\python.exe server\tests\fake_server.py` in place of Uvicorn. The test server provides scripted responses to typed requests.

### 3. Install the Android client

Connect the device, unlock it, and approve the USB debugging prompt. For an emulator, start the virtual device through Device Manager. Open a second PowerShell terminal at the repository root.

```powershell
Invoke-RestMethod http://127.0.0.1:8000/health
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path += ";$env:ANDROID_HOME\platform-tools"
adb.exe devices
```

Confirm that the health check returns `ok = True` and one target is listed as `device`. The health check verifies server availability. It does not check the Sarvam credentials.

```powershell
adb.exe reverse tcp:8000 tcp:8000
.\android\gradlew.bat -p android installDebug
```

The [first build](android/app/build.gradle.kts) downloads and verifies about **205 MB** of photo-search assets in addition to Gradle dependencies. The build produces separate APKs for `arm64-v8a`, `armeabi-v7a`, and `x86_64`.

### 4. Open the app

Choose a language and start. KaryaAI asks for a permission only when a task needs it, and goes on with the task once you allow it. All permissions are also under **Settings → Permissions**. Cross-app tasks and the floating assistant require **See the screen** under **Android Settings → Accessibility → KaryaAI**. Voice input requires microphone access. Photo search, usage tracking, notifications, and system setting changes have separate permissions.

After reconnecting USB, repeat `adb.exe reverse tcp:8000 tcp:8000` while the server is running. Reinstallation is only necessary when the Android build changes.

<details>
<summary><strong>Optional · Connect without a cable</strong></summary>

Stop the local server before the first pairing so it can load the generated token. Install the Cloudflare tunnel client once and run the [sharing script](server/share.ps1) from the repository root.

```powershell
winget install Cloudflare.cloudflared
.\server\share.ps1
```

The script generates `APP_TOKEN` if needed, checks authentication, and opens a temporary HTTPS tunnel. In **Settings → Connect without a cable**, scan the QR code. Keep the laptop awake and the script running. Scan the new code when the address changes.

Keep the QR code private. Anyone with the address and token can consume your Sarvam credits. Press **Ctrl+C** to close the tunnel. To return to USB, clear **Server address** in **Settings → For testers** and keep **Server password** matched to `APP_TOKEN`.

</details>

<details>
<summary><strong>Optional · Host the server on Render</strong></summary>

[`render.yaml`](render.yaml) describes the server for [Render](https://render.com/)'s free plan, so that no laptop has to stay on.

1. In Render, create a Blueprint from this repository, or a Python web service with the same settings.
2. Enter `SARVAM_API_KEY` and `APP_TOKEN` in Render. Use the same `APP_TOKEN` as in your `.env`, with at least 16 letters and numbers.
3. When `/health` answers, build an app that connects to it by itself. Add the address and the `APP_TOKEN` to `android/local.properties`, which Git ignores, and build again:

```properties
karya.server=https\://your-service.onrender.com
karya.token=your-APP_TOKEN
```

People who install this app have nothing to set up, and its settings show no server. Without these two lines the app connects to `http://127.0.0.1:8000`, or to a server whose QR code you scan in **Settings → Connect without a cable** (`.\.venv\Scripts\python.exe server\qr.py https://your-service.onrender.com`).

Anyone who takes such an app apart can find the `APP_TOKEN` in it, although never the Sarvam key. `REQUESTS_PER_DAY` therefore limits what the server spends in a day.

The free server sleeps after 15 minutes without requests and takes about a minute to wake. A scheduled request to `/health` keeps it awake and uses no Sarvam credits, but it does use the 750 free hours that all services in a Render workspace share. A restart clears the current conversations. The Blueprint sets `KEEP_LOGS=no`.

</details>

## Configuration

[`.env.example`](.env.example) lists the server settings. [config.py](server/karya/config.py) loads them at startup. Restart the server after making changes.

| Variable | Default or requirement |
| --- | --- |
| `SARVAM_API_KEY` | Required for the live server. Keep it out of the APK and version control. |
| `APP_TOKEN` | Required for remote access. When set, all `/v1` requests need `X-Karya-Token`, including USB requests. |
| `REQUESTS_PER_DAY` | `4000` for everyone together. One address may use a quarter of it. The count starts again after a restart. |
| `KEEP_LOGS` | `yes`. Set to `no` on a hosted server to keep no task logs and leave users' words out of the server output. |
| `WIKIPEDIA_CONTACT` | Optional contact for Wikipedia claim lookup. A blank value disables lookup. |
| `STT_MODEL` · `STT_MODE` | `saaras:v4` · `codemix` |
| `CHAT_MODEL` | `sarvam-105b-conversations` for conversation and tool selection |
| `OPERATE_MODEL` · `CHAT_REASONING_EFFORT` | `sarvam-105b` · `low` |
| `DECISION_MODEL` | `sarvam-prism` for intent and risk checks |
| `TTS_MODEL` | `bulbul:v4-flash` with a `bulbul:v3` fallback for some [voice and language combinations](server/karya/voices.py) |

<details>
<summary><strong>HTTP API reference</strong></summary>

The [FastAPI server](server/karya/api.py) uses `http://127.0.0.1:8000` by default. Sessions are held in memory with a 30-minute idle timeout. Interactive API docs are disabled.

| Endpoint | Purpose |
| --- | --- |
| `GET /health` | Server availability |
| `POST /v1/turn` | Voice or text request |
| `POST /v1/confirm` · `POST /v1/result` | Action confirmation and outcome |
| `POST /v1/act` | Next step from the current screen and recent history |
| `POST /v1/answer` · `POST /v1/interrupt` | User input during a task |
| `POST /v1/check` · `POST /v1/page` | Message checks and page assistance |
| `POST /v1/ask` | A question about the words of a picture or file |
| `POST /v1/study` · `POST /v1/study/answer` | Quiz generation and assessment |
| `POST /v1/speak` · `GET /v1/speech/{clip}` | Speech generation and retrieval |

</details>

## Privacy and controls

| Location | Data handling |
| --- | --- |
| Android device | The phone stores chats with small copies of the pictures in them, indexes photos, and tracks app usage locally. ML Kit extracts text from pictures, scanned files and photographed pages on the device. Chats can be deleted one by one or all at once. |
| Server and Sarvam | Processing can include audio, typed requests, conversation history, form answers, visible screen text, and the text of pages, pictures and files. Voice requests can include up to 41 app names to improve recognition. |
| Server storage | [Task logs](server/karya/runlog.py) in `server/logs/` can include screen text and model responses. Guided form step logs omit prompts, raw responses, and answers. Creating a new daily log folder triggers cleanup of folders older than three days. `KEEP_LOGS=no` turns task logs off. Speech clips are cached separately under `.cache/` by default. |
| Optional Wikipedia lookup | When enabled, the server sends search terms and the configured contact to Wikipedia. |

- **User approval.** KaryaAI requests confirmation for actions it identifies as sending, calling, or deleting. Detection can miss context. Review the target and content before approving.
- **Sensitive screens.** [Android safeguards](android/app/src/main/java/app/karyaai/screen/Guard.kt) block recognized payment apps and secret fields. Android permission dialogs require the user's own decision.
- **Access duration.** **Switch off for payments** disables screen access for recognized payment apps. **Only while I am using it** also disables access after two idle minutes or when the phone locks. Android requires manual reactivation.
- **Voice controls.** Tap the assistant to interrupt a running task. Disable **Keep listening during and after a task** in Settings to limit automatic listening.

## What has been tested

| Where | What |
| --- | --- |
| Real phone (OnePlus, Android 16) | By voice: setting an alarm and searching photos. By typing: text size, dark mode, storage, battery, opening apps, and moving around in WhatsApp and YouTube. |
| Emulator, with the live Sarvam models | Tasks in other apps, guided forms with made-up data, photo search with 38 photos, page reading and study questions, questions about a picture and a PDF, asking for permissions during a task, reminders and focus time. |
| Speech, with generated voices | Requests and spoken answers in all 11 languages, with and without background noise. |
| Hosted server on Render | Password check, a typed request in English and one in Hindi, and the spoken reply, from a laptop. |

Not tested yet: sending in the real WhatsApp, voice-guided forms on a real phone, the hosted server from a phone, and people's own voices in most languages.

## Development

| Component | Source |
| --- | --- |
| Conversation and UI | [Assistant.kt](android/app/src/main/java/app/karyaai/Assistant.kt) · [Compose screens](android/app/src/main/java/app/karyaai/ui) · [Voice](android/app/src/main/java/app/karyaai/voice) |
| Screen interaction | [ScreenReader.kt](android/app/src/main/java/app/karyaai/screen/ScreenReader.kt) · [Operator.kt](android/app/src/main/java/app/karyaai/screen/Operator.kt) · [Phone tools](android/app/src/main/java/app/karyaai/phone) |
| Client and server | [KaryaApi.kt](android/app/src/main/java/app/karyaai/net/KaryaApi.kt) · [api.py](server/karya/api.py) · [Sarvam integration](server/karya/sarvam.py) |
| Planning and validation | [Tool definitions](server/karya/tools.py) · [Screen planner](server/karya/operate.py) · [Form logic](server/karya/forms.py) |

### Build and test

Run these checks from the repository root with the Android environment variables set. The automated tests run without a live Sarvam key.

```powershell
.\.venv\Scripts\python.exe -m pytest server\tests -q
.\android\gradlew.bat -p android testDebugUnitTest assembleDebug
```

The [server tests](server/tests) cover routing, API contracts, and action validation. The [Android tests](android/app/src/test/java/app/karyaai/RulesTest.kt) cover screen matching, form progress, and action safeguards. The separate [model evaluations](server/evals/run.py) can consume Sarvam credits.

### Validation and limitations

- A step in another app takes about 1 to 3 seconds, because each one is checked before it happens.
- Image-only controls, custom widgets, and manufacturer restrictions can hide information or require a manual action.
- Speech and translation quality vary by language. Text in pictures and scanned files is recognized in Latin and Devanagari letters only, and at most 10 pages or 12,000 characters of a file are read. KaryaAI reads the words in a picture; it cannot say what the picture shows.
- The release build uses a debug signing key. Configure production signing before distribution.

See [project notes](PROJECT.md) for device coverage and design decisions. When reporting a bug, include the device model, Android version, language, and expected and observed behavior. Remove credentials, personal data, and private screen content.

## Troubleshooting

| Symptom | Resolution |
| --- | --- |
| Server unreachable | Check `/health`, confirm the server is running, and repeat `adb.exe reverse tcp:8000 tcp:8000`. For a tunnel, scan the current QR code. |
| `JAVA_HOME is set to an invalid directory` | Android Studio is installed somewhere else. Set `JAVA_HOME` to its `jbr` folder, or to any JDK 17 or newer. |
| Hosted server slow to answer | A free server that was asleep needs about a minute. Open its `/health` page first. |
| Device missing or `unauthorized` | Check the cable and approve USB debugging on the unlocked phone. Some Xiaomi devices also require **Install via USB**. |
| Screen access unavailable | Check **Accessibility → Downloaded apps** or **Installed apps**. If Android restricts access, review **App info → Allow restricted settings** for your own trusted build. |
| Field cannot be identified | Bring the label and answer box into view. Select the box or complete it manually if the app cannot expose the field. |
| No voice response | Check microphone access, media volume, and the live server. Enable **Speak every reply** for typed requests. |
| HTTP `401` or `403` | Check `APP_TOKEN` and **Settings → For testers → Server password**. Restart the server after configuration changes. |

## Credits

KaryaAI uses [Sarvam AI](https://www.sarvam.ai/) for speech, reasoning, and decision checks. Local photo search uses Google's [SigLIP](https://huggingface.co/google/siglip-base-patch16-224) with [Xenova's ONNX conversion](https://huggingface.co/Xenova/siglip-base-patch16-224). [Anek Devanagari by Ek Type](android/licenses/README.md) is included under the [SIL Open Font License](android/licenses/AnekDevanagari-OFL.txt).
