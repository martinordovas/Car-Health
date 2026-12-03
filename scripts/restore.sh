#!/usr/bin/env bash
set -euo pipefail

# Restauración y verificación de copias cifradas de PostgreSQL.
#
# Modos:
#   --verify                 Restaura en una base temporal, comprueba tablas y
#                            datos, y elimina la base temporal. No toca producción.
#   --target-db <nombre>     Restaura de verdad en esa base. Exige --force y
#                            RESTORE_CONFIRM=<nombre> para evitar accidentes.
#
# Uso:
#   ./scripts/restore.sh --latest --verify
#   ./scripts/restore.sh backups/carhealth-20261203T033000Z.dump.gpg --verify
#   ./scripts/restore.sh backups/carhealth-20261203T033000Z.dump.gpg \
#     --target-db carhealth --force
#
# Para una restauración real, detén antes el backend:
#   docker compose stop backend

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

usage() {
  cat <<'EOF'
Uso: scripts/restore.sh <archivo.dump.gpg> [opciones]
     scripts/restore.sh --latest [opciones]

Opciones:
  --verify                 Verifica la copia en una base temporal y la elimina.
  --latest                 Usa la copia más reciente de BACKUP_DIR.
  --target-db <nombre>     Base de destino para una restauración real.
  --force                  Confirma la restauración real (destructiva).
  -h, --help               Muestra esta ayuda.

Variables:
  RESTORE_CONFIRM=<nombre> Obligatoria para restaurar con --target-db.
  BACKUP_DIR, BACKUP_KEY_FILE, POSTGRES_DB, POSTGRES_USER, COMPOSE_BIN

La restauración real borra y recrea la base de destino. Detén el backend antes:
  docker compose stop backend
EOF
}

BACKUP_FILE=""
LATEST=false
VERIFY=false
TARGET_DB=""
FORCE=false

while (($# > 0)); do
  case "$1" in
    --latest) LATEST=true ;;
    --verify) VERIFY=true ;;
    --force) FORCE=true ;;
    --target-db)
      [[ $# -ge 2 ]] || {
        echo "Falta el nombre de la base tras --target-db." >&2
        exit 1
      }
      TARGET_DB="$2"
      shift
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    -*)
      echo "Opción desconocida: $1" >&2
      usage >&2
      exit 1
      ;;
    *)
      [[ -z "$BACKUP_FILE" ]] || {
        echo "Solo se admite un archivo de copia." >&2
        exit 1
      }
      BACKUP_FILE="$1"
      ;;
  esac
  shift
done

if $VERIFY && [[ -n "$TARGET_DB" ]]; then
  echo "Usa --verify o --target-db, no ambos." >&2
  exit 1
fi

if ! $VERIFY && [[ -z "$TARGET_DB" ]]; then
  echo "Indica --verify o --target-db <nombre>." >&2
  usage >&2
  exit 1
fi

if [[ -n "$TARGET_DB" && ! "$TARGET_DB" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
  echo "Nombre de base inválido: $TARGET_DB" >&2
  exit 1
fi

# Compose lee .env, pero systemd o cron no lo exportan al script.
if [[ -f "$ROOT_DIR/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$ROOT_DIR/.env"
  set +a
fi

COMPOSE_BIN="${COMPOSE_BIN:-docker compose}"
read -r -a COMPOSE_CMD <<<"$COMPOSE_BIN"

POSTGRES_DB="${POSTGRES_DB:-carhealth}"
POSTGRES_USER="${POSTGRES_USER:-postgres}"
BACKUP_DIR="${BACKUP_DIR:-./backups}"
BACKUP_KEY_FILE="${BACKUP_KEY_FILE:-./secrets/backup.key}"

resolve_path() {
  local path="$1"
  if [[ "$path" == /* ]]; then
    printf '%s\n' "$path"
  else
    printf '%s\n' "$ROOT_DIR/${path#./}"
  fi
}

BACKUP_DIR="$(resolve_path "$BACKUP_DIR")"
BACKUP_KEY_FILE="$(resolve_path "$BACKUP_KEY_FILE")"

log() {
  printf '[%s] %s\n' "$(date -u +%FT%TZ)" "$*"
}

die() {
  log "ERROR: $*" >&2
  exit 1
}

[[ -f "$BACKUP_KEY_FILE" ]] || die "No existe la clave de cifrado $BACKUP_KEY_FILE."
command -v gpg >/dev/null || die "Falta gpg. Instálalo con: sudo apt install gnupg."
command -v sha256sum >/dev/null || die "Falta sha256sum (paquete coreutils)."

if $LATEST; then
  [[ -z "$BACKUP_FILE" ]] || die "No combines --latest con un archivo."
  BACKUP_FILE="$(
    find "$BACKUP_DIR" -maxdepth 1 -type f -name 'carhealth-*.dump.gpg' -printf '%p\n' 2>/dev/null \
      | sort \
      | tail -n 1
  )"
  [[ -n "$BACKUP_FILE" ]] || die "No hay copias en $BACKUP_DIR."
fi

[[ -n "$BACKUP_FILE" ]] || die "Indica un archivo de copia o usa --latest."
[[ -f "$BACKUP_FILE" ]] || die "No existe el archivo $BACKUP_FILE."

BACKUP_FILE="$(cd -- "$(dirname -- "$BACKUP_FILE")" && pwd)/$(basename -- "$BACKUP_FILE")"

if [[ -f "$BACKUP_FILE.sha256" ]]; then
  log "Comprobando checksum..."
  (
    cd -- "$(dirname -- "$BACKUP_FILE")"
    sha256sum --check --quiet "$(basename -- "$BACKUP_FILE").sha256"
  ) || die "El checksum no coincide. La copia puede estar corrupta."
else
  log "AVISO: no hay archivo .sha256 para esta copia; se omite la comprobación de integridad."
fi

"${COMPOSE_CMD[@]}" ps -q postgres | grep -q . \
  || die "El contenedor postgres no está en ejecución. Arranca la stack con: docker compose up -d"

gpg_decrypt() {
  gpg --batch --quiet --yes --pinentry-mode loopback \
    --passphrase-file "$BACKUP_KEY_FILE" \
    --decrypt "$1"
}

psql_admin() {
  "${COMPOSE_CMD[@]}" exec -T postgres \
    psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 "$@"
}

psql_db() {
  local db="$1"
  shift
  "${COMPOSE_CMD[@]}" exec -T postgres \
    psql -U "$POSTGRES_USER" -d "$db" -v ON_ERROR_STOP=1 "$@"
}

restore_stream() {
  local db="$1"
  gpg_decrypt "$BACKUP_FILE" \
    | "${COMPOSE_CMD[@]}" exec -T postgres \
      pg_restore -U "$POSTGRES_USER" -d "$db" \
      --no-owner --no-privileges --exit-on-error --single-transaction
}

sanity_check() {
  local db="$1"
  local tables users vehicles migrations last_migration

  tables="$(psql_db "$db" -tAc \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")"
  users="$(psql_db "$db" -tAc "SELECT count(*) FROM users")"
  vehicles="$(psql_db "$db" -tAc "SELECT count(*) FROM vehicles")"
  migrations="$(psql_db "$db" -tAc "SELECT count(*) FROM flyway_schema_history")"
  last_migration="$(psql_db "$db" -tAc \
    "SELECT coalesce(max(version), 'sin versión') FROM flyway_schema_history")"

  [[ "$tables" -gt 0 ]] || die "La restauración no contiene tablas."
  [[ "$migrations" -gt 0 ]] || die "La restauración no contiene el historial de Flyway."

  log "Comprobación correcta: $tables tablas, $users usuarios, $vehicles vehículos, $migrations migraciones (última: $last_migration)."
}

if $VERIFY; then
  check_db="carhealth_restore_check_$(date -u +%Y%m%d%H%M%S)"

  cleanup() {
    psql_admin -c "DROP DATABASE IF EXISTS \"$check_db\" WITH (FORCE)" >/dev/null 2>&1 || true
  }
  trap cleanup EXIT

  log "Verificando $(basename -- "$BACKUP_FILE") en la base temporal $check_db..."
  psql_admin -c "CREATE DATABASE \"$check_db\"" >/dev/null
  restore_stream "$check_db"
  sanity_check "$check_db"

  cleanup
  trap - EXIT
  log "Verificación completada. La base temporal se ha eliminado."
  exit 0
fi

if [[ "$FORCE" != true ]]; then
  die "La restauración real es destructiva. Añade --force y exporta RESTORE_CONFIRM=$TARGET_DB."
fi

if [[ "${RESTORE_CONFIRM:-}" != "$TARGET_DB" ]]; then
  die "Confirma la base de destino con: RESTORE_CONFIRM=$TARGET_DB ./scripts/restore.sh ... --target-db $TARGET_DB --force"
fi

if [[ "$TARGET_DB" == "$POSTGRES_DB" ]]; then
  if "${COMPOSE_CMD[@]}" ps -q backend | grep -q .; then
    die "El backend sigue en ejecución. Deténlo con: docker compose stop backend"
  fi
fi

log "Restaurando $(basename -- "$BACKUP_FILE") en la base $TARGET_DB..."
psql_admin -c \
  "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '$TARGET_DB' AND pid <> pg_backend_pid()" \
  >/dev/null
psql_admin -c "DROP DATABASE IF EXISTS \"$TARGET_DB\" WITH (FORCE)" >/dev/null
psql_admin -c "CREATE DATABASE \"$TARGET_DB\"" >/dev/null
restore_stream "$TARGET_DB"
sanity_check "$TARGET_DB"

log "Restauración completada. Arranca el backend con: docker compose start backend"
