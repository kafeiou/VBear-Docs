[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# VBear-Docs Desktop System-Tray Pending Workflow Client (`vbear-tray.jar`)

A zero-dependency **JDK 21+** Windows desktop system-tray helper that monitors pending VBear-Docs workflows for an employee (both own workflows and deduplicated active incoming delegations) and provides a user-extensible right-click menu.

## Features

- **Calm Idle vs. Animated Waving VBear Icon**:
  - **0 pending**: Static full-bleed calm VBear icon (borderless soft rounded light backing).
  - **> 0 pending** (own or delegated): Front-facing VBear waving its entire arm & paw in a smooth 4-frame loop (clear on both dark and light Windows taskbars; no border, no red dot overlay). Set `animate.waving=false` in `config.properties` (or `--no-animate`) for a static waving bear.
  - **Server unreachable**: Dimmed grayscale VBear with `?` badge; silently retries without blocking popups.
- **Hover Tooltip (Self + Delegations)**: Hover over the tray icon to see your own pending count and each active delegator's deduplicated pending count (automatically summarized within the Windows 127-character tooltip limit).
- **Non-Spam Balloon Notifications**: Pops once on startup when pending count > 0, and thereafter only when own or any delegator's pending count increases. Double-click the icon or click the balloon to open `<server.url>/#/workflow`.
- **User-Editable Hot-Reloading `menu.txt`**: Flat UTF-8 text file (Notepad BOM tolerated, no submenus, no separators). Edit and save `menu.txt` at any time — changes take effect immediately on the next right-click without restarting.
- **Admin-Free Windows Auto-Start**: Toggle **Start on Windows Login** directly from the right-click menu (`HKCU\Software\Microsoft\Windows\CurrentVersion\Run`).
- **Single-Instance Guard**: Prevents duplicate tray icons when launched twice for the same employee ID.

## Server Prerequisite (Intranet CIDR Allowlist)

Before deploying to intranet PCs without user login:
1. Sign in to VBear-Docs as an administrator and open **Settings → Configuration**.
2. Locate **Desktop Tray Client (Intranet Pending Count Access)**, enable the toggle, enter your trusted intranet CIDRs (e.g. `127.0.0.1/32, ::1/128, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16`), and click **Save**.
3. For security, VBear-Docs strictly checks the real TCP source IP (`X-Forwarded-For` is never trusted), rejects `0.0.0.0/0` and `::/0`, and omits email addresses in unauthenticated responses.

## Quick Start (JDK 21+)

1. Edit `config.properties` and set `server.url` to your VBear-Docs URL (e.g. `http://192.168.1.10:8080`).
2. Launch without a black console window:

```bat
javaw -jar vbear-tray.jar --user E12345 --interval 60
```

Or double-click `start.bat` (if `--user` and `username` in `config.properties` are omitted, the client automatically uses the Windows login username `%USERNAME%`).

### Command-Line Options

| Option | Default | Description |
| --- | --- | --- |
| `--user, -u <id>` | `config.properties` → `%USERNAME%` | Employee ID (VBear username). A single positional arg is also accepted. |
| `--interval, -i <sec>` | `60` (min `15`) | Polling interval in seconds. |
| `--url <url>` | `config.properties` | VBear-Docs base URL (`http://` or `https://`). |
| `--config, -c <path>` | `./config.properties` | Path to `config.properties`. |
| `--menu, -m <path>` | `./menu.txt` | Path to custom right-click links file. |
| `--lang <code\|auto>` | `auto` | UI language (`auto`, `zh_TW`, `zh_CN`, `en`, `ja`, `vi`). |
| `--no-animate` | `false` | Disable waving animation and show static waving VBear. |

## Customizing Right-Click Links (`menu.txt`)

Edit `menu.txt` in the same folder using Notepad (UTF-8):

```text
# Lines starting with # are comments; blank lines are ignored.
# Format: Display Name=URL (splits on the FIRST '=', supports {username})
Company Portal=https://intranet.company.local
HR Leave System=https://hr.company.local/?emp={username}
```

- Only `http://` and `https://` URLs are allowed; invalid lines are safely ignored.
- Changes are picked up automatically on startup and on the next right-click.

> **Windows 10/11 Tip**: To keep VBear always visible instead of hidden under the `^` overflow arrow, open **Settings → Personalization → Taskbar → Other system tray icons** and toggle **OpenJDK Platform binary** ON.
