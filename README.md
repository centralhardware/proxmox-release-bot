# proxmox-release-bot

Polls the [Proxmox forum Announcements feed](https://forum.proxmox.com/forums/announcements.7/index.rss) and posts each
stable product release (no betas or RCs) to that product's topic in a Telegram forum chat.
Point updates between releases (e.g. pve-manager 9.3.1) are deliberately not posted: each Proxmox product is many
separately versioned packages, so no single package changelog describes them.

On its first start it marks everything already in the feed as seen, so it posts only releases that come out after that.

## Config (environment)

| Variable | |
|---|---|
| `BOT_TOKEN` | Telegram bot token (required) |
| `CHAT_ID` | Forum chat id, e.g. `-1001364815085` (required) |
| `TOPIC_PVE` | Topic id for Proxmox Virtual Environment |
| `TOPIC_PBS` | Topic id for Proxmox Backup Server |
| `TOPIC_PMG` | Topic id for Proxmox Mail Gateway |
| `TOPIC_PDM` | Topic id for Proxmox Datacenter Manager |
| `TOPIC_POM` | Topic id for Proxmox Offline Mirror |
| `TLDR_URL` | Optional claude-tldr service (e.g. `http://10.168.0.55:8789`) for a one-line TL;DR of the release |
| `POLL_CRON` | [krontab](https://github.com/InsanusMokrassar/krontab) schedule (sec min hour day month), default `0 /5 * * *` |
| `DB_FILE` | SQLite file of handled posts, `/data/bot.db` in the image: bind-mount a host folder on `/data` |

A product with no topic set is skipped.

## License

AGPL-3.0, see [LICENSE](LICENSE).
