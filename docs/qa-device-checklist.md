# Real-Device Smoke Matrix & 5-Person Usability Test Kit

Use this printable checklist before tagging each major release.

---

## Part 1: 4-Device Hardware Smoke Matrix (~20 min per phone)

| Test Case | Pixel / Stock (Android 14/15) | Samsung (One UI) | Xiaomi / Redmi (HyperOS) | Budget Phone (2–3 GB RAM, Android 8–11) |
|---|:---:|:---:|:---:|:---:|
| 1. Cold start `< 600 ms` (`adb shell am start -W io.skyhand.android/io.opensky.android.MainActivity`) | [ ] | [ ] | [ ] | [ ] |
| 2. Restricted Settings App Info unlock & Accessibility enable | [ ] | [ ] | [ ] | [ ] |
| 3. Overlay pill appears, drags smoothly, clamps on screen rotation | [ ] | [ ] | [ ] | [ ] |
| 4. Local fast-path: `"scroll down"`, `"open calculator"`, `"show numbers"` → `"click 1"` | [ ] | [ ] | [ ] | [ ] |
| 5. Cloud or Ollama vision task: `"open YouTube and search lo-fi"` | [ ] | [ ] | [ ] | [ ] |
| 6. Payment button triggers Approval sheet; spoken `"Allow"` is refused; physical tap works after 400 ms | [ ] | [ ] | [ ] | [ ] |
| 7. Double-press Volume Down mid-task stops execution immediately | [ ] | [ ] | [ ] | [ ] |
| 8. Lock screen / banking app triggers Privacy Shield pause | [ ] | [ ] | [ ] | [ ] |
| 9. 30-min idle session uses `<= 3%` battery (wake/Wi-Fi locks release after 3 min idle) | [ ] | [ ] | [ ] | [ ] |
| 10. Google Accessibility Scanner + TalkBack walkthrough reports **0 issues** | [ ] | [ ] | [ ] | [ ] |

---

## Part 2: 5-Person Usability Test & SUS Worksheet (Target: `< 3 min` first command, SUS `>= 75`)

### Moderator Script (Do Not Coach!)
1. Hand the participant the phone with Skyhand installed (not yet opened) and start a stopwatch.
2. Say: *"Please set up this app and use it to scroll down or number the buttons on screen. Think aloud if anything feels confusing."*
3. Record **Time to First Successful Command** (Target: **< 3 minutes**).
4. Ask them to trigger Practice #3 (*Pay now* safety check) or an AI command.
5. Have them rate the 10 standard **System Usability Scale (SUS)** statements from **1 (Strongly Disagree)** to **5 (Strongly Agree)**:

1. I think that I would like to use this app frequently.
2. I found the app unnecessarily complex.
3. I thought the app was easy to use.
4. I think that I would need the support of a technical person to be able to use this app.
5. I found the various functions in this app were well integrated.
6. I thought there was too much inconsistency in this app.
7. I would imagine that most people would learn to use this app very quickly.
8. I found the app very cumbersome to use.
9. I felt very confident using the app.
10. I needed to learn a lot of things before I could get going with this app.

**SUS Scoring Formula**:
- For odd items (1, 3, 5, 7, 9): add `(score - 1)`.
- For even items (2, 4, 6, 8, 10): add `(5 - score)`.
- Multiply the sum by **`2.5`** → score out of 100 (**75+ = Good/Excellent, 8+ UX bar passed**).
