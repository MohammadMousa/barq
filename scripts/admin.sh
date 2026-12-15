#!/usr/bin/env bash
# Administrator tasks until the dashboard exists. Signs in with the administrator in .env.
#   scripts/admin.sh drivers [PENDING|APPROVED|SUSPENDED|REJECTED]
#   scripts/admin.sh approve|suspend|reject <driverId>
#   scripts/admin.sh wallet <driverId>
#   scripts/admin.sh settle <driverId> <amount> [note]
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; . ./.env; set +a
API="${BARQ_API:-http://localhost:8083}"

token=$(python3 -I -c 'import json,os; print(json.dumps({"username":os.environ["BARQ_BOOTSTRAP_ADMIN_USERNAME"],"password":os.environ["BARQ_BOOTSTRAP_ADMIN_PASSWORD"]}))' \
  | curl -sS --fail-with-body "$API/api/auth/login" -H 'Content-Type: application/json' -d @- \
  | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["token"])')

call() { curl -sS --fail-with-body "$API$1" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' "${@:2}"; echo; }
trap 'curl -s -o /dev/null -X POST "$API/api/auth/logout" -H "Authorization: Bearer $token"' EXIT

id() { [[ "${1:-}" =~ ^[0-9]+$ ]] || { echo "driver id needed" >&2; exit 1; }; }

case "${1:-}" in
  drivers) call "/api/admin/drivers${2:+?status=$2}" ;;
  approve|suspend|reject)
    id "${2:-}"
    status=$([[ $1 == approve ]] && echo APPROVED || { [[ $1 == suspend ]] && echo SUSPENDED || echo REJECTED; })
    call "/api/admin/drivers/$2/status" -d "{\"status\":\"$status\"}" ;;
  wallet) id "${2:-}"; call "/api/admin/drivers/$2/wallet" ;;
  settle)
    id "${2:-}"
    body=$(python3 -I -c 'import json,sys,uuid; print(json.dumps({"amount":float(sys.argv[1]),"note":sys.argv[2],"idempotencyKey":str(uuid.uuid4())}))' "${3:?amount needed}" "${4:-}")
    call "/api/admin/drivers/$2/settlements" -d "$body" ;;
  *) sed -n '2,7p' "$0" ;;
esac
