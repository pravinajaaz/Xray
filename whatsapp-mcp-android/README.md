# WA MCP Bridge: WhatsApp → Claude, from your Android phone

An Android app that runs an **MCP server on your phone** so the Claude app
(mobile, web or desktop) can read your WhatsApp chats and, if you allow it, reply.

```
WhatsApp ──notifications──▶ WA MCP Bridge app ──▶ MCP server on 127.0.0.1:8765
                                                        ▲
                       tunnel (cloudflared / ngrok) ────┘
                                                        ▲
                              Claude custom connector ──┘  https://<tunnel>/mcp/<secret>
```

## How it reads WhatsApp (and what it can't do)

WhatsApp has no API for personal accounts. This app uses Android's official
**notification listener**: every WhatsApp notification is parsed and stored in
a local SQLite database on the phone. It does not log in to WhatsApp as a second
device, so your account is not at risk of a ban.

What follows from that:

- It knows only messages that **arrived as notifications after you set it up**.
  It has no older history, nothing from muted chats, and nothing you read on
  another device before the phone notified you.
- Replies use the notification's own **Reply** button, so Claude can reply only
  to chats that have shown a notification since the app last started. It can't
  start new conversations.
- Media shows as `[media: image/jpeg]` or WhatsApp's caption text ("📷 Photo").
- WhatsApp Business (`com.whatsapp.w4b`) is supported as well.

## Past messages (chat history)

Notifications only carry new messages. To give Claude a chat's older history, use
WhatsApp's own export: open the chat → **⋮ → More → Export chat → Without media**,
then pick **Import into WA MCP Bridge** in the share menu. Or save the export
file and use **Import exported chat file** in the app. Do it once per chat
(WhatsApp exports up to about 40,000 recent messages). Re-importing is safe,
because messages already stored are skipped. Imported history is not deleted
by the 30-day clean-up.

## Full history from your WhatsApp backup (all chats at once)

If your WhatsApp backup is end-to-end encrypted with a **64-digit key**, the app
can decrypt the backup file on the phone and import every chat in one go.

1. WhatsApp → Settings → Chats → Chat backup → **End-to-end encrypted backup**
   → Turn on → **Use 64-digit encryption key instead**. Write the key down and
   keep it private. (Password-protected backups can't be decrypted. Only the
   64-digit key option works.)
2. In WhatsApp tap **Back up** and wait for it to finish.
3. In WA MCP Bridge, paste the key under **Full history** → **Save key**. It is
   stored encrypted with the Android Keystore.
4. Tap **Import WhatsApp backup** and pick
   `Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15`.
   Allow contacts when asked, so private chats show names instead of numbers.

To refresh, back up in WhatsApp again and repeat step 4. Re-importing only adds
what's new. The decrypted copy of the database exists only during the import
and is deleted straight after. Decryption follows the format documented by the
open-source [wa-crypt-tools](https://github.com/ElDavoo/wa-crypt-tools) and is
unit-tested against a backup made by that tool.

## MCP tools

| Tool | What it does |
|---|---|
| `whatsapp_status` | Notification access, stored message count, repliable chats |
| `list_chats` | Chats, most recent first, with the last message |
| `get_messages` | Messages of one chat (by `chat_id` or name), with paging |
| `get_recent_messages` | Everything from the last N hours, across all chats |
| `search_messages` | Text or sender search |
| `send_message` | Reply in a chat (**off by default**; switch it on in the app) |
| `mark_as_read` | Taps the notification's "Mark as read" |

The server speaks MCP Streamable HTTP (protocol versions 2025-06-18,
2025-03-26 and 2024-11-05). It is stateless and returns plain JSON.

## Setup

### 1. Install the app

Get `app-debug.apk` from the latest run of the **Build WA MCP Bridge APK**
workflow on GitHub (Actions tab → the run → *Artifacts* → `wa-mcp-bridge-apk`,
then unzip). Or build it yourself: `cd whatsapp-mcp-android && ./gradlew assembleDebug`.

Install it on the phone. Android will ask you to allow installs from your
browser or file manager.

### 2. Grant access in the app

1. Open **WA MCP Bridge** → **Grant notification access** → switch it on.
   On Android 13+, if the switch is greyed out: Settings → Apps →
   WA MCP Bridge → ⋮ → **Allow restricted settings**, then try again.
2. Tap **Let it run in the background** and allow it.
3. Tap **Start server**. A "WhatsApp MCP server running" notification stays visible.

Make sure WhatsApp notifications are on (WhatsApp → Settings → Notifications,
and Android's notification settings for WhatsApp). Turn on "Show preview".

### 3. Expose the server with a tunnel

Claude connects to custom connectors **from Anthropic's servers**, not from
your phone, so the server needs a public HTTPS address. The app listens only on
`127.0.0.1:8765`, so nothing on your Wi-Fi can reach it unless you switch that
on. A tunnel app on the same phone forwards public HTTPS traffic to it.

**Option A: Cloudflare Tunnel in Termux (free)**

Install [Termux from F-Droid](https://f-droid.org/packages/com.termux/), then:

```sh
pkg update && pkg install cloudflared
cloudflared tunnel --url http://127.0.0.1:8765
```

It prints an address like `https://random-words.trycloudflare.com`. That quick
address **changes every time** cloudflared restarts. For a fixed address, set up
a named tunnel on a domain you own in Cloudflare (`cloudflared tunnel login`,
`cloudflared tunnel create wa`, `cloudflared tunnel route dns wa wa.example.com`,
`cloudflared tunnel run --url http://127.0.0.1:8765 wa`).

**Option B: ngrok (free static domain)**

Make an ngrok account, claim your free static domain in the ngrok dashboard,
put ngrok's linux-arm64 binary in Termux, and run
`ngrok http 8765 --url=https://your-name.ngrok-free.app`. Its address stays the same.

In Termux, run `termux-wake-lock` (or use the notification's "Acquire wakelock"
button) and exempt Termux from battery optimisation, or Android will freeze
the tunnel when the screen is off.

### 4. Add the connector in Claude

1. Paste the tunnel's `https://…` address into the app under
   **3. Public URL for Claude**. The app shows the full connector URL:
   `https://<tunnel>/mcp/<secret>`. Tap **Copy connector URL**.
2. In Claude, open **Settings → Connectors → Add custom connector**. Give it a
   name (e.g. "WhatsApp"), paste the URL, leave the OAuth fields empty and save.
   (Adding connectors may require doing this once on claude.ai in a browser;
   they then appear in the Claude mobile app too.)
3. In a chat, turn the connector on from the tools menu and ask something like:
   *"What did I miss on WhatsApp in the last 3 hours?"*

## Security

- **The secret URL is the password.** Anyone with it can read your stored
  messages. Don't share it. **New secret URL** in the app replaces it (update
  the connector in Claude afterwards).
- The server answers only on `/mcp/<secret>`. Every other path returns 404,
  except `/health`, which returns `ok` so you can test the tunnel.
- Sending is **off** until you turn on **Allow Claude to send replies**. The
  server also tells Claude to confirm the text with you before sending.
- Messages stay on the phone. They leave it only when Claude calls a tool, and
  then only the results go to Claude. Messages older than 30 days are deleted
  when the server starts. **Delete stored messages** clears everything.
- The keystore in `app/debug.keystore` is a public debug key, committed so
  every CI build installs over the previous one. If you distribute the app,
  sign it with your own key.
- Mind other people's privacy: the chats you expose include their messages.

## Testing the server

From Termux on the phone (replace `<secret>`):

```sh
curl -s http://127.0.0.1:8765/health
curl -s http://127.0.0.1:8765/mcp/<secret> \
  -H 'content-type: application/json' -H 'accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_chats","arguments":{}}}'
```

Or with the MCP Inspector from a computer: `npx @modelcontextprotocol/inspector`,
transport "Streamable HTTP", URL `https://<tunnel>/mcp/<secret>`.

## Troubleshooting

| Problem | Fix |
|---|---|
| `notification_access: false` | Re-grant notification access. Some phones (Xiaomi, Oppo, Vivo, Samsung) also need "Autostart" or "Unrestricted battery" for the app |
| No new messages stored | Notifications from WhatsApp are off, muted, or hidden on the lock screen with no preview |
| `send_message` says the chat isn't repliable | Wait for a new message from that chat; reply actions are lost when the app restarts |
| cloudflared: `Failed to initialize DNS local resolver ... i/o timeout` | Android has no `/etc/resolv.conf` for cloudflared to read. Run `pkg install proot resolv-conf`, then start it with `termux-chroot cloudflared tunnel --url http://127.0.0.1:8765` |
| Claude can't connect | Check `https://<tunnel>/health` in a browser; the quick Cloudflare address changes on every restart |

## Project layout

```
app/src/main/java/com/xray/wamcp/
  WaNotificationListener.kt  parses WhatsApp notifications (MessagingStyle)
  MessageStore.kt            SQLite store of messages
  ReplyRegistry.kt           reply / mark-read actions per chat (in memory)
  McpHttpServer.kt           MCP Streamable HTTP server (NanoHTTPD)
  McpTools.kt                tool definitions and handlers
  McpService.kt              foreground service that keeps the server alive
  MainActivity.kt            setup screen
  BootReceiver.kt            restarts the server after reboot
```
