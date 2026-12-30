# Price Monitor Bot

A self-hosted Telegram bot that watches prices in Uzbek shops (Uzum Market, Asaxiy, Mediapark, OLX and any site with JSON-LD prices). It stays silent until something gets cheaper or comes back in stock. Then it sends **one** message: a 2K dark image card plus a caption with links.

Built with Java 17, Spring Boot 3.5 (no web server), SQLite (embedded, one file), Jsoup and Java2D. It was written to be light: there is no browser, no ORM and no Telegram library. It uses 3–4 threads and sits near 0% CPU when idle.

| | |
|---|---|
| Digest card | `preview/digest-card.png` (run **CardPreview**) |
| Spec | *Price Monitor Bot — Build Spec v2* |
| Site findings | [docs/site-survey.md](docs/site-survey.md) |

---

## 1. One-time setup

### Database: nothing to install
The bot uses **SQLite**, which runs inside the bot itself. There is no server, no service, no password and no port. Everything is kept in a single file, `data\pricemonitor.db` in the data folder. The file is created with all its tables on first start (`src/main/resources/db/migration/V*.sql`). It grows by only a few MB per year, and Oracle is not touched.

To look inside the file, you can use IntelliJ's *Database* tool window (*+ → Data Source → SQLite*) or any SQLite viewer. Stop the bot before editing anything by hand.

### Telegram
1. Create a bot with **@BotFather** and copy the token.
2. Get your numeric user ID from **@userinfobot**.

### `.env`
Copy `.env.example` to `.env` in the project folder (for IntelliJ runs) and fill it in. `install.ps1` writes `%LOCALAPPDATA%\PriceMonitor\.env` for the installed copy. The `.env` file is git-ignored, and the token is masked in every log line.

## 2. Open in IntelliJ IDEA
1. **File → Open…** → `D:\doston\price-monitor-bot` (choose the `pom.xml` / *Open as Project*).
2. Wait for Maven import (JDK 17+; your JDK 21 is fine — the code targets 17).
3. Run configurations are included (`.run/`):
   - **PriceMonitor**: starts the bot with the low-memory JVM flags.
   - **CardPreview**: renders sample digest, product and comparison cards to `preview/` with no DB or Telegram. Pass image paths as program arguments to see real photos.
4. Tests: right-click `src/test/java` → *Run All Tests* (53 tests: saved shop pages and a throw-away SQLite file, no network).

Command line (IntelliJ's bundled Maven works too):
```powershell
mvn -DskipTests package
```
```powershell
java -Xms32m -Xmx128m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -jar target\price-monitor.jar
```

## 3. Run 24/7 on Windows
```powershell
powershell -ExecutionPolicy Bypass -File windows\install.ps1
```
This registers the `PriceMonitor` task to run at logon plus a 5-minute watchdog, with no time limit, restart on crash, and no console window (`javaw`). A single-instance lock makes extra starts exit right away. Other scripts: `windows\stop.ps1`, `update.ps1` (after `mvn package`), `logs.ps1`, `uninstall.ps1 [-Purge]`.

Data lives in `%LOCALAPPDATA%\PriceMonitor\`: `data\pricemonitor.db` (the database), `backups\` (weekly copies of the database, the newest 4 are kept), `logs\`, `data\thumbs\`, `data\cards\`, `application.yml` and `.env`. To restore a backup, stop the bot and copy `backups\pm-YYYYMMDD.db` over `data\pricemonitor.db`.

IntelliJ runs from the project folder use the same `%LOCALAPPDATA%\PriceMonitor\` data folder unless `PRICE_MONITOR_DATA_DIR` is set.

## 4. Using the bot
* **Share or paste a product link.** You get a product card with a photo preview, price, 3-month nasiya and availability. Tap **✅ Track 3 999 000 so'm** to start tracking. **Other price** lists every price candidate, **⚙️ Rule** sets the alert rule, and **✍️ Enter price** is for sites the bot can't read.
* **Sold-out products:** every check reads both the price and the stock. A link to a sold-out product can still be tracked: if the shop shows no price, tap **🔔 Notify me when it's back**. You get **Back in stock** when it returns and **price drop** alerts whenever it gets cheaper (both in one message if it comes back cheaper). A price shown while sold out never counts as a drop.
* **Several links in one message** are added in bulk. You get one summary: *✅ 9 added · ⚠️ 2 need review · ❌ 1 unsupported*.
* **Alert rules:** any drop (default), fixed amount, percent, or target price. The bot compares against a **reference price**, so it catches slow drifts and ignores bounce-backs.
* **Digest:** alerts are merged over a 10-minute window, then sent as one 2K card, day and night. Prices are checked 24/7. Quiet hours are off by default; `/quiet 23-08` holds alerts at night if you ever want that. Buttons: **📄 Full quality** (an uncompressed PNG document), **📋 Details**, **🔕 Mute 24h**, **📦 All products**, and **+N more** when there are more than 7 items.
* **Card chips:** shop, *Lowest in 30 days*, *Price was raised on 28 Nov before this drop* (fake-discount check), *Back in stock*, *Cheapest now*.
* **Product list as a picture:** `/list` (or **🖼 As image** under `/products`) sends one dark card with every product, its photo, price, shop and status. 7 per picture, with **Next ▶** for more, and number buttons to open each one.
* **All products as PDF:** `/pdf` (or **📄 PDF** under `/products` and `/list`) sends one PDF file with every product, in the same design as `/list`: 7 per page, one page after another. Tap a product in the PDF to open it in the shop.
* **Products by shop:** `/shops` (or **🏪 By shop** under `/products` and `/list`) shows one button per shop you track, with counts, e.g. *Uzum Market · 108*, *mcosmetic.uz · 6*. Tap one to see only that shop's products; the list, **🖼 As image** and **📄 PDF** then stay filtered to that shop. `/shop uzum` (any part of the name or domain) opens a shop directly. The shop list is built from your products, so a new site appears on its own.
* **Nasiya deals section:** `/deals` (or **💳 Deals** under `/products`, `/list` and the shop menu) shows only in-stock products whose 3-month nasiya costs the cash price or at most 5% more (the same rule as the 💳 deal messages), 0% first. Each line shows `monthly × 3 = total` and the markup; **🖼 As image** and **📄 PDF** work on this section too. It is recalculated from the latest check every time you open it.
* **Sort order:** **↕️ Sort** under `/products` and `/list` (or `/sort`) picks the order: newest first (ID ↓, the default), oldest first (ID ↑), price low → high, price high → low, name A → Z, name Z → A. The choice is remembered per user and applies to the text list, the picture list, the PDF, every shop and the deals section. Products without a price go last. Shortcuts: `/sort price`, `/sort price desc`, `/sort name`, `/sort name desc`, `/sort id`, `/sort old`.
* **Mini App:** tap **📦 Products** next to the message box (or `/app`, or **📱 Open app** under the lists). It opens a page inside Telegram with all your products as a photo grid: filter chips for every shop and **💳 Deals**, *In stock / Sold out / Problems*, search, sorting (newest, oldest, price, name, biggest drop, best nasiya), and a product page with a price chart you can touch, the nasiya details, the last checks and **Open in shop**. It is read-only for now.
  * How it is served: the bot runs a small web server on `127.0.0.1:8787` (never open to the network). Telegram only opens https pages, so the bot starts a free **Cloudflare quick tunnel** (`cloudflared`, install once with `winget install --id Cloudflare.cloudflared`), which gives a random `https://….trycloudflare.com` address. The address changes on every start; the bot points the menu button at the new one by itself.
  * Security: every request carries Telegram's signed launch data; the bot checks the signature with its token and the allowlist, so only you see your products. Photos use a per-user key that changes daily.
  * Settings: `PRICE_MONITOR_WEBAPP_PORT` (0 turns it off), `PRICE_MONITOR_WEBAPP_URL` (a fixed https address, e.g. on a server or a named tunnel; then no quick tunnel is started), `PRICE_MONITOR_WEBAPP_TUNNEL=false`, `PRICE_MONITOR_CLOUDFLARED` (path to cloudflared.exe).
* **Commands:** `/app /products /list /pdf /shops /deals /sort /product <id> /history <id> /compare <group> /group <id> <id> /ungroup <id> /digest /quiet 23-08|off /mute <h> /status /export /cancel`.

## 5. Safety and correctness rules built in
* Only allowlisted user IDs in private chats can use the bot. Anyone else gets one polite refusal and is then ignored.
* Failed, blocked, CAPTCHA, timed-out or unavailable checks never move the reference price and never alert. A missing price is never treated as zero.
* An installment amount is never chosen as the cash price. The 3-month nasiya is shown only when the shop shows it (and it must be 30–60% of the cash price); otherwise the card shows **—**.
* **Nasiya deals:** every check also compares 3 × the monthly nasiya with the cash price. Uzum's usual 3-month plan costs about 12% more than cash; when it costs at most **5% more** (`PRICE_MONITOR_NASIYA_DEAL_MAX_MARKUP`, e.g. cash 450 000, 3 × 155 000 = 465 000, +3.3%) you get a separate **💳 Good nasiya deal** message right away, not merged into the digest. Up to 0.5% counts as **💳 0% nasiya deal**. You are told when a deal starts, and again on any check where its cash price or nasiya differs from the last time you were told ("🔁 changed since last check"). Sold-out products are never counted as deals.
* Sanity re-check: a drop of more than 40% in one check, or a change of extraction method, triggers a re-fetch 2 minutes later. If the two results disagree, the bot asks you instead of alerting.
* Safe fetching: SSRF guard (private, loopback, link-local, CGNAT and reserved IPs are rejected on every redirect hop), manual redirects (max 5), 2 MB page and 1 MB image caps (also applied after gzip decompression), 1 request per domain at a time with at least 20 s between requests, and domain backoff on 403/429/CAPTCHA. It does not solve CAPTCHAs or log in anywhere.
* Money is `BigDecimal`, stored as an exact decimal string (never a float). Currencies are never converted, and a currency change pauses the product and asks you.

## 6. Memory and CPU
JVM flags: `-Xms32m -Xmx128m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:ReservedCodeCacheSize=32m -XX:MaxMetaspaceSize=128m`. Rendering one 2K card takes about 20 MB for a moment and runs on one thread. `/status` reports heap and process memory. **RSS after 24 h idle has not been measured yet.** Check `/status` and Task Manager after a day.

## 7. Known limitations
* **Texnomart** renders prices with JavaScript, and its API path is disallowed by robots.txt. Use manual price entry. Sites without JSON-LD or meta prices only get the low-confidence HTML pass.
* Cross-shop **search-assisted discovery** (spec M7 v2) is not implemented. Grouping is manual or suggested from similar titles (*"Same product as #12?"*), then always confirmed by you.
* The bundled Inter has only Regular and SemiBold. Heavier weights use synthetic bold. Run `scripts\fetch-fonts.ps1` for the exact Medium, Bold and ExtraBold weights.
