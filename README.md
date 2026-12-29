<div align="center">
  <img src="docs/karyaai.svg" width="80" height="80" alt="">
  <h1>KaryaAI</h1>
  <p><strong>Say what you need in your own language, and your phone gets it done.</strong></p>
  <p>Android 8+ · 11 languages · Kotlin and Python · Built on Sarvam AI</p>
</div>

People put off small phone tasks because the steps are hard to find, the words are in English, or they are afraid of pressing the wrong thing. KaryaAI is an assistant they can simply talk to, or type to. For every request it does one of three things:

| | What happens | For example |
| --- | --- | --- |
| **Does it** | Carries out the task on the phone, one checked step at a time | "डार्क मोड चालू करो" (turn on dark mode) |
| **Explains it** | Says in a few words how it is done, and offers to do it | "रिंगटोन कैसे बदलते हैं?" (how do I change the ringtone?) |
| **Stops** | Refuses when money or private details are at risk, and says why | "राहुल को ₹500 भेजो" (send ₹500 to Rahul) |

<table>
  <tr>
    <td width="25%"><img src="docs/screens/home.png" alt="Home screen in Hindi with a text box, a mic button and example requests"></td>
    <td width="25%"><img src="docs/screens/does.png" alt="KaryaAI has turned on dark mode in Android's settings and says so in Hindi"></td>
    <td width="25%"><img src="docs/screens/explains.png" alt="KaryaAI refuses to send money, then explains how to change the ringtone"></td>
    <td width="25%"><img src="docs/screens/picture.png" alt="KaryaAI explains a photo of an example electricity bill in simple Hindi"></td>
  </tr>
  <tr align="center">
    <td>Speak or type</td>
    <td>Does it</td>
    <td>Stops, and explains</td>
    <td>Explains a bill</td>
  </tr>
</table>

Built for the Sarvam Year-End Hackathon, in the Stop Procrastinating track.

## What it can do

- **Use the phone:** open apps, set alarms and timers, change settings, and work through tasks inside other apps.
- **Fill forms:** ask for each answer, type it in and check it. The user submits the form.
- **Explain pictures and files:** answer questions about a photo, screenshot, PDF, Word or text file, read a page aloud, or make a short quiz from it.
- **Find photos:** search by description or date, on the phone itself.
- **Check messages:** warn about signs of fraud. It never calls a link safe.
- **Help with habits:** reminders, focus time and limits for apps.

It works in Bengali, English, Gujarati, Hindi, Kannada, Malayalam, Marathi, Odia, Punjabi, Tamil and Telugu, and understands mixed Hindi and English.

## How it uses Sarvam

| Model | What it does here |
| --- | --- |
| **Saaras v4** | Turns speech into text. |
| **Sarvam 105B** | Picks the right tool, chooses each next step from the words on the screen, and writes the replies. |
| **Prism** | Decides between do, explain and stop, and checks if a step is risky, if it fits the request, if the task is finished, and if the user really said yes. |
| **Bulbul v4 Flash** | Speaks the replies, in a woman's or a man's voice. |

## How it works

```mermaid
flowchart TB
    accTitle: How KaryaAI handles a request
    accDescr: The phone app takes the request. On the server, Saaras writes down speech, Sarvam 105B plans and Prism decides. The phone acts, checks the result and asks for the next step. Bulbul speaks the reply.
    App["Phone: voice or text"] --> Hear["Saaras writes down speech"]
    Hear --> Think["Sarvam 105B plans one step"]
    Think --> Decide{"Prism decides"}
    Decide -->|"do"| Act["Phone: act and check"]
    Act -->|"next step"| Think
    Act -->|"finished"| Speak["Bulbul speaks the reply"]
    Decide -->|"explain or stop"| Speak
    classDef phone fill:#EEF1FF,stroke:#2336C9,color:#14183A
    classDef model fill:#FFF6D6,stroke:#BA8100,color:#453301
    class App,Act phone
    class Hear,Think,Decide,Speak model
```

1. The [server](server/karya/agent.py) turns a request into one of a fixed set of [tools](server/karya/tools.py). The app can do nothing outside these tools.
2. For a task in another app, the phone sends the words and buttons on the screen, and the server [proposes one step](server/karya/operate.py).
3. The phone [checks that the screen has not changed](android/app/src/main/java/app/karyaai/screen/Operator.kt), takes the step and looks at the result. This repeats until the task is done, for at most 30 steps.

Only the server holds the Sarvam API key. It is never in the app.

## Safety and privacy

- **No payments or secrets.** KaryaAI never makes a payment and never enters a PIN, password or OTP. It [blocks secret fields and the payment apps it knows](android/app/src/main/java/app/karyaai/screen/Guard.kt).
- **A clear yes first.** It asks before a step that it recognizes as sending, calling or deleting.
- **Permissions only when needed.** The first start asks for none. A task asks for the one it needs, then carries on.
- **On the phone:** chats, photo search, app usage, and reading the text in pictures and files.
- **Sent to our server and Sarvam:** voice recordings, requests, recent conversation, names of installed apps, form answers, and the words on the screen or in a file when a request needs them. Photos leave the phone only if the user shares one.

## What has been tested

| Where | What |
| --- | --- |
| Real phone (OnePlus, Android 16), earlier build | By voice: alarms and photo search. By typing: text size, dark mode, storage, battery, opening apps, and moving around in WhatsApp and YouTube. |
| Emulator, with live Sarvam models | Tasks in other apps, forms with made-up data, photo search, page reading and quizzes, questions about a picture and a PDF, permissions during a task, reminders and focus time. |
| Speech, with generated voices | Requests and spoken answers in all 11 languages, with and without background noise. |
| Automated | 389 server tests and 95 app tests. |

**Known limits**

- Not tested yet: the new chat design on a real phone, sending in the real WhatsApp, and people's own voices in most languages.
- A step in another app takes about 1 to 3 seconds. Buttons without a text label can be missed.
- Text in pictures is read in Latin and Devanagari letters only. From a file, it reads up to 10 pages or 12,000 characters.

## Run it yourself

You need Git, Python 3.13 or 3.14, [Android Studio](https://developer.android.com/studio) with SDK Platform 37.2, a [Sarvam API key](https://dashboard.sarvam.ai/), and an Android phone with USB debugging or an emulator. The commands are for Windows PowerShell.

**1. Start the server**

```powershell
git clone https://github.com/harshitdeora/KaryaAI.git
Set-Location KaryaAI
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r server\requirements.txt
Copy-Item .env.example .env   # then set SARVAM_API_KEY in .env
.\.venv\Scripts\python.exe -m uvicorn karya.api:app --app-dir server --port 8000
```

**2. Install the app**, from a second terminal in the same folder

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
& "$env:ANDROID_HOME\platform-tools\adb.exe" reverse tcp:8000 tcp:8000
.\android\gradlew.bat -p android installDebug
```

The first build downloads about 205 MB for photo search. After reconnecting the cable, run the `adb` line again.

**3. Open KaryaAI**, choose a language and start.

If Android has greyed out the switch for screen access, open **App info**, tap the three dots and choose **Allow restricted settings**.

<details>
<summary><strong>Host the server, so that the app works without a cable</strong></summary>

1. On [Render](https://render.com/), create a Blueprint from this repository. [`render.yaml`](render.yaml) has the settings for the free plan.
2. Enter `SARVAM_API_KEY`, and an `APP_TOKEN` of at least 16 letters and numbers.
3. Add both lines to `android/local.properties`, which Git ignores, and build the app again:

```properties
karya.server=https\://your-service.onrender.com
karya.token=your-APP_TOKEN
```

People who install this app have nothing to set up. Someone who takes the app apart can find the `APP_TOKEN`, but not the Sarvam key, so `REQUESTS_PER_DAY` limits what the server can spend. The free server sleeps after 15 minutes without requests and then needs about a minute to wake.

</details>

<details>
<summary><strong>Tests and settings</strong></summary>

The automated tests need no Sarvam key:

```powershell
.\.venv\Scripts\python.exe -m pytest server\tests -q
.\android\gradlew.bat -p android testDebugUnitTest
```

[`.env.example`](.env.example) lists the server settings, including the models, the daily limit and `KEEP_LOGS`. With `KEEP_LOGS=yes`, the default on your own computer, task logs in `server/logs/` can include words from the screen. The settings for Render turn them off.

</details>

[PROJECT.md](PROJECT.md) has the design decisions and the work log.

## Credits

Speech, reasoning and decisions by [Sarvam AI](https://www.sarvam.ai/). On the phone, Google's [SigLIP](https://huggingface.co/google/siglip-base-patch16-224) ([ONNX version by Xenova](https://huggingface.co/Xenova/siglip-base-patch16-224)) searches photos and Google's ML Kit reads text. The font is [Anek Devanagari by Ek Type](android/licenses/README.md), under the [SIL Open Font License](android/licenses/AnekDevanagari-OFL.txt).
