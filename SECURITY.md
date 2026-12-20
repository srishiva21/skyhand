# Security Policy

## Supported Versions

| Version | Supported |
|---|---|
| `1.2.x` | ✅ Yes |
| `< 1.2.0` | ❌ Upgrade to `1.2.0+` |

## Reporting a Vulnerability

**Never open a public GitHub issue for security vulnerabilities or exposed credentials.**

Please report vulnerabilities privately via **GitHub Security Advisories** (`Security → Advisories → Report a vulnerability` on this repository). Include:
1. Affected version, Android OS version, and device model
2. Exact reproduction steps or proof-of-concept screen payload
3. Expected vs. actual security boundary behavior

We acknowledge reports within **48 hours** and aim to ship verified fixes within **7 days**.

## Security Architecture References

- [Threat Model](docs/threat-model.md) — Prompt-injection defenses, Privacy Shield, Keystore binding, and residual risks
- [Privacy Policy](PRIVACY.md) — Data boundaries across Offline, Self-Hosted Ollama, and Cloud AI modes
