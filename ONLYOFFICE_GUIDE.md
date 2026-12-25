[ English ](ONLYOFFICE_GUIDE.md) | [ 繁體中文 ](ONLYOFFICE_GUIDE.zh-TW.md)

# OnlyOffice Online Editing Setup Guide

VBear-Docs can optionally integrate with **OnlyOffice Document Server** so signed-in users can edit Word / Excel / PowerPoint in the browser with multi-user co-editing. The feature is **disabled by default** and can only be enabled after a live connection test passes.

## 1. Behavior

| Item | Details |
|---|---|
| Editable formats | Word (`.docx` `.odt`), Excel (`.xlsx` `.ods` `.csv`), PowerPoint (`.pptx` `.odp`), PDF (`.pdf`, requires OnlyOffice 8.1+) — all checked by default and individually toggleable in Settings (latest version only, requires document `WRITE` permission) |
| View-only formats | Above Office formats plus `.doc` `.xls` `.ppt` ("View in OnlyOffice" button); PDF always uses the built-in PDF.js viewer (no "View in OnlyOffice" button — unchecking PDF hides all OnlyOffice buttons on PDFs) |
| Saving | **Explicit save**: a new version is created only when the user clicks Save or presses `Ctrl+S`. Repeated saves in the same open session merge into the same new version. **Closing without saving never creates a version** (with or without edits) |
| Co-editing | Strict mode (others see your changes after you save); an "Editing (N)" badge is shown on the file |
| Access | Signed-in non-`guest` users only; not available on public share links; disabled while impersonating or during backup/restore |
| Download policy | If global download is disabled (`file.download=false`), download / print / copy are disabled inside the editor too |
| Encrypted storage | Fully supported (decrypted on read, re-encrypted on save) |

## 2. Settings (Settings → Configuration → OnlyOffice Online Document Editing)

| Field | Description |
|---|---|
| Public URL | OnlyOffice address reachable from **users' browsers** |
| Internal Server URL (optional) | Address the **VBear backend** uses to reach OnlyOffice; blank reuses the public URL |
| VBear Callback URL (optional) | Address the **OnlyOffice server** uses to reach VBear; blank falls back to the general Base URL. **Must not be `localhost`** for a remote OnlyOffice (causes "Download failed") |
| JWT Secret (required) | Must match OnlyOffice `JWT_SECRET`; stored with AES-256-GCM, never returned in plaintext |
| Trust self-signed certificates | Enable when the backend connects to OnlyOffice over self-signed HTTPS |
| Editable file types | Toggle Word / Excel / PowerPoint / PDF individually (all checked by default); unchecked types hide "Edit Online" and are rejected by the backend |

Before enabling, a mandatory connection test runs (`/healthcheck` + HS256 JWT check). If a test fails, OnlyOffice automatically stays or switches to disabled and no OnlyOffice button appears anywhere.

## 3. Deployment Scenarios

### 3.1 Same-host Docker Compose (recommended)

```bash
# Edit JWT_SECRET of the onlyoffice service in docker-compose.yml first
docker compose --profile onlyoffice up -d
# PostgreSQL variant
docker compose -f docker-compose.postgres.yml --profile onlyoffice up -d
```

| Field | Suggested value |
|---|---|
| Public URL | `http://<host-ip>:8082` (or reverse proxy `https://your-domain/onlyoffice`) |
| Internal Server URL | `http://onlyoffice` |
| VBear Callback URL | `http://vbear-docs:8080` |
| JWT Secret | Same as `JWT_SECRET` in Compose |

> Allocate 2–4 GB RAM for OnlyOffice. The Compose template enables `ALLOW_PRIVATE_IP_ADDRESS=true` so container-to-container traffic is allowed.

### 3.2 External / separate-host OnlyOffice (including Portable edition)

The Portable edition does not bundle OnlyOffice; connect it to an external server:

- Public URL: `https://onlyoffice.example.com:8444`
- Internal Server URL: **leave blank**
- VBear Callback URL: **an IP/hostname of VBear that the OnlyOffice host can reach** (e.g. `http://10.0.0.20:8080`); open the firewall port
- Self-signed certificate: enable "Trust self-signed certificates" and open the OnlyOffice URL once in the browser to trust it
- OnlyOffice must be allowed to call private IPs (`ALLOW_PRIVATE_IP_ADDRESS=true`)

### 3.3 Reverse proxy (recommended; avoids Mixed Content and certificate issues)

When VBear is served over HTTPS, the OnlyOffice public URL must be HTTPS too. Nginx example:

```nginx
location /onlyoffice/ {
    proxy_pass http://127.0.0.1:8082/;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Host $host/onlyoffice;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

## 4. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| Missing CJK / locale fonts when editing PDF or Office files | Mount custom `.ttf`/`.otf`/`.ttc` fonts (e.g. Noto Sans CJK) into `./docs/onlyoffice/fonts:/usr/share/fonts/truetype/custom:ro` and restart the OnlyOffice container so it rebuilds its font cache |
| Editor shows "Download failed" | Callback URL is `localhost`, or OnlyOffice cannot reach VBear (firewall / network). Use an IP/hostname reachable from OnlyOffice and enable `ALLOW_PRIVATE_IP_ADDRESS=true` on OnlyOffice |
| Test reports SSL verification failure | Enable "Trust self-signed certificates" or use a trusted certificate |
| Test reports JWT secret mismatch (error 6) | Secret differs from OnlyOffice `JWT_SECRET`; re-enter it |
| Blank editor page with script-load error | Browser does not trust the self-signed certificate; open the OnlyOffice URL via the page button, trust it, then retry |
| Editor blocked on an HTTPS site | Public URL is `http://` (Mixed Content); use an HTTPS reverse proxy |
| No new version after Save | Verify the callback URL is reachable, the system is not in backup/restore, and check server logs |
