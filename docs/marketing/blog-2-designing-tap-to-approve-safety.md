# Designing an AI Phone Agent That Can’t Pay Without Your Finger

Giving an LLM vision and touch access to your phone creates an obvious security problem: **everything on the screen is untrusted input.** A webpage, email, or chat message can embed text telling the model to transfer money, delete an account, or run a terminal command—and obfuscate keywords with zero-width spaces (`P\u200Bay`) or right-to-left overrides (`\u202E`).

In **Skyhand**, we treat prompt injection as an **inevitable input hazard** and enforce deterministic brakes below the model layer:

## 1. Strip-Then-Classify Across 15 Languages, Reveal in UI
Before any action executes, `CostClassifier` strips zero-width and bidirectional control characters to match destructive verbs (`pay`, `delete`, `send`, `run`, `move`, `agree`) across 15 languages—while `ApprovalOverlay` **reveals** those hidden codepoints literally as `<U+200B>` or `<U+202E>` so spoofed text stands out immediately.

## 2. Separate Surface, 400 ms Click-Jack Guard, Finger-Tap Mandate
`ApprovalOverlay` runs on its own `WindowManager` surface separate from the Dynamic Island bar:
- **400 ms click-jacking guard**: Taps during the first 400 ms after appearance are ignored so a timed popup can't steal an in-flight thumb tap.
- **Physical tap required**: While low-risk `"Send"` prompts allow verbal `"Allow"`, `pay`, `delete`, `run`, `unknown`, and blind coordinate clicks **refuse voice approval**—only a real finger tap succeeds.
- **24-second fail-closed timer**: Silence always defaults to **Don’t allow**.

## 3. Privacy Shield & Hardware Emergency Stop
When you lock your phone or open a banking app, password manager (Bitwarden, 1Password, KeePass), or 2FA authenticator, **Privacy Shield** automatically drops screen frames and mutes outbound Live audio. And at any moment, touching the screen pauses active automation—or double-pressing **Volume Down** kills the task in hardware.
