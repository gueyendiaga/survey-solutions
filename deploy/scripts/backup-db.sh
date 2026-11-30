#!/bin/sh
# Sauvegarde de la base Analytics (rapports PDF inclus). À planifier via cron, ex. chaque nuit :
#   0 2 * * * /opt/survey-analytics/deploy/scripts/backup-db.sh /var/backups/survey-analytics
set -eu

DEST="${1:?Usage : backup-db.sh <dossier de sauvegarde> [jours de rétention]}"
KEEP_DAYS="${2:-14}"
cd "$(dirname "$0")/../.."
mkdir -p "$DEST"
FILE="$DEST/analytics-$(date -u +%Y%m%d-%H%M%S).dump"

docker compose -f docker-compose.prod.yml --env-file .env.production exec -T analytics-db \
  pg_dump -U analytics -d analytics --format=custom > "$FILE"
echo "Sauvegarde écrite : $FILE"

find "$DEST" -name 'analytics-*.dump' -type f -mtime +"$KEEP_DAYS" -delete
