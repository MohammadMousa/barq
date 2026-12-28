#!/usr/bin/env bash
# A compressed copy of the whole database (money, documents, everything) into backups/, newest kept.
#   scripts/backup.sh [keep]            keep = how many copies to keep (default 14)
#   scripts/backup.sh restore <file>    loads a copy into the running database (replaces what is there)
# Run it nightly from cron on the server, and copy backups/ somewhere else: a backup on the same disk is not a backup.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p backups

mysql_exec() { docker compose exec -T -e MYSQL_PWD="${DB_ROOT_PASSWORD:-root}" mysql "$@"; }

if [[ "${1:-}" == "restore" ]]; then
  file="${2:?give the backup file}"
  [[ -f "$file" ]] || { echo "no such file: $file" >&2; exit 1; }
  read -r -p "This replaces the database barq with $file. Type yes: " answer
  [[ "$answer" == "yes" ]] || { echo "cancelled"; exit 1; }
  docker compose stop barq
  gunzip -c "$file" | mysql_exec mysql -uroot barq
  docker compose start barq
  echo "restored $file"
  exit 0
fi

keep="${1:-14}"
[[ "$keep" =~ ^[0-9]+$ && "$keep" -ge 1 ]] || { echo "keep must be a whole number" >&2; exit 1; }
[[ -f .env ]] && { set -a; . ./.env; set +a; }
file="backups/barq-$(date +%Y%m%d-%H%M%S).sql.gz"
# One consistent snapshot without locking the tables, routines and events included.
mysql_exec mysqldump -uroot --single-transaction --routines --events --default-character-set=utf8mb4 barq | gzip -9 > "$file.partial"
[[ -s "$file.partial" ]] || { rm -f "$file.partial"; echo "backup failed: empty dump" >&2; exit 1; }
gzip -t "$file.partial"
mv "$file.partial" "$file"
ls -1t backups/barq-*.sql.gz | tail -n +"$((keep + 1))" | xargs -r rm --
echo "saved $file ($(du -h "$file" | cut -f1)); keeping the newest $keep"
