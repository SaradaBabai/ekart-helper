# ⚡ Ekart Fast Helper + 🤖 Jarvis Voice & Screen AI

Android Accessibility assistant built for **Ekart field riders**, featuring dual-mode delivery automation, a real-time **Telugu & English Gemini Live Voice Agent ("Jarvis")**, live cross-app screen control, auto-scroll payment & date calculations, visual highlight pointers, and built-in GitHub OTA updates.

> **Latest Release:** **v2.37** (Build 39)
> - 📥 **Direct APK Download:** [EkartFastHelper.apk (v2.37)](https://raw.githubusercontent.com/SaradaBabai/ekart-helper/v2.37/EkartFastHelper.apk)
> - 🔄 **OTA Manifest:** [`update.json`](https://api.github.com/repos/SaradaBabai/ekart-helper/contents/update.json)

---

## ✨ Key Features

- **⚡ Mode 1 — Start Delivery:** Fast automatic processing across single or multiple runsheets, remembering completed customers so orders are never reopened unnecessarily.
- **📅 Mode 2 — Request for Reschedule:** Dedicated reschedule flow with automatic date selection, error skipping, and Down+Up verification sweeps.
- **🎯 Smart Filters:**
  - **Area / Address Filter** with local phonetic typo tolerance + optional Gemini AI fuzzy matching.
  - **Runsheet ID Filter** (`#sheetId`) + **Retry Skipped** + **1-Tap Service Sleep/Wake**.
- **🤖 Jarvis Live Voice & Screen AI (`gemini-live-1`):**
  - Speak naturally in **Telugu, Tenglish, or English** like a live phone call (`Start Gemini Live Talk` or Floating HUD `🎙` button).
  - Say **"Jarvis"** hands-free anytime (`Jarvis Wake Word` standby) or hold the **Power Button** (`Default Digital Assistant`) / tap the **Quick Settings Tile** (`Jarvis AI`).
  - **Full-Device Screen Control:** Read any open app screen, open installed apps (`Ekart`, `WhatsApp`, `PhonePe`, `Maps`, `Phone`, etc.), tap targets, type text, scroll, and navigate.
  - **Auto-Scroll Payment Calculator & Visual Highlighter:** Scroll through transaction/COD lists, calculate date-wise totals without double-counting overlaps, extract Transaction IDs/UTRs, and draw non-touchable **Cyan / Gold / Purple highlight boxes** right over matching amounts & IDs.
  - **Persistent AI Memory:** Remember rider preferences, names, and rules across sessions.
- **🔄 Built-in OTA Self-Updater:** Checks this repository from **Settings → Check for Updates**.

---

## 📱 How to Install & Set Up

1. **Download & Install APK:**
   - Download [`EkartFastHelper.apk`](https://raw.githubusercontent.com/SaradaBabai/ekart-helper/v2.37/EkartFastHelper.apk) on your Android phone (Android 8.0+ / API 26+).
   - Allow **"Install unknown apps"** if prompted.
   - *(Note on Google Play Protect)*: For sideloaded APKs, Play Protect may show *"App scan recommended"*. Tap **Scan app** or **More details → Install without scanning**.
2. **Enable Accessibility Service:**
   - Open **Ekart Fast Helper → Cockpit → Accessibility** and turn ON **Ekart Fast Helper Service**.
   - On **Xiaomi / POCO / HyperOS / MIUI**: also enable **Autostart**, set **Battery saver** to **No restrictions** (`Battery Guard`), and lock the app in Recents so the system does not pause Accessibility in the background.
3. **Add Your Own Free Gemini API Key (for Jarvis AI):**
   - Get a free API key from [Google AI Studio](https://aistudio.google.com/apikey).
   - Go to **Settings → Smart AI Vault (Gemini Key) → Change ▾**, paste your key, tap **Save & Hide Key**, and verify with **Test Key**.
4. **Summon Jarvis Anytime:**
   - **AI Voice Tab:** Tap **Start Gemini Live Talk** (grant Microphone permission), or turn ON **🤖 "Jarvis" Wake Word** to summon it by saying `"Jarvis"`.
   - **Power Button / Assist:** Tap **Power Btn** in AI Voice tab and set **Ekart Fast Helper** as your Default Digital Assistant.
   - **Floating HUD:** Tap `🎙` right over Ekart or other apps to toggle Live Talk without switching screens.

---

## 🛠️ Build from Source (Windows PowerShell + Android SDK)

Requires **JDK 8+** and Android SDK (`platforms/android-34` + `build-tools`):

```powershell
.\build_apk.ps1
```

This compiles resources with `aapt2`, Java 8 sources with `javac`, dexes with `d8`, aligns with `zipalign`, signs with a local `debug.keystore` (auto-generated locally, git-ignored), and outputs `apk\EkartFastHelper.apk`.

---

## 📄 License

[MIT License](LICENSE)
