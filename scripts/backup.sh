#!/usr/bin/env bash
set -euo pipefail

# Copia de seguridad cifrada de PostgreSQL.
#
# Flujo:
#   1. pg_dump en formato custom dentro del contenedor (rol de solo lectura).
#   2. Cifrado simétrico con GPG (AES-256) mientras se escribe en disco.
#   3. Validación del archivo descifrándolo y listando el archivo con pg_restore.
#   4. Checksum SHA-256 y retención por antigüedad.
#
# La clave de cifrado nunca se guarda junto a la copia. Genera una con:
#   mkdir -p secrets && openssl rand -base64 48 > secrets/backup.key
#   chmod 600 secrets/backup.key
#
# Uso:
#   ./scripts/backup.sh
#   ./scripts/backup.sh --verify      # verifica la copia más reciente
#   ./scripts/backup.sh --dry-run     # muestra el comando sin ejecutarlo

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

usage() {
  cat <<'EOF'
Uso: scripts/backup.sh [opciones]

Crea una copia cifrada de PostgreSQL y aplica la retención configurada.

Opciones:
  --verify     Verifica la copia más reciente restaurándola en una base temporal.
  --dry-run    Muestra las acciones sin ejecutar pg_dump ni escribir archivos.
  -h, --help   Muestra esta ayuda.

Variables (se leen de .env si existe):
  BACKUP_DIR                 Directorio de copias (por defecto ./backups).
  BACKUP_KEY_FILE            Clave simétrica GPG (por defecto ./secrets/backup.key).
  BACKUP_DB_USER             Rol de solo lectura para pg_dump (carhealth_backup).
  BACKUP_RETENTION_DAYS      Días que se conservan las copias (14).
  BACKUP_KEEP_MIN            Copias mínimas que nunca se borran (7).
  POSTGRES_DB, POSTGRES_USER Nombre de base y usuario administrador.
  COMPOSE_BIN                Comando de Compose (docker compose).
EOF
}

DRY_RUN=false
VERIFY=false

while (($# > 0)); do
  case "$1" in
    --verify) VERIFY=true ;;
    --dry-run) DRY_RUN=true ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      echo "Opción desconocida: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
  shift
done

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
BACKUP_DB_USER="${BACKUP_DB_USER:-carhealth_backup}"
BACKUP_RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
BACKUP_KEEP_MIN="${BACKUP_KEEP_MIN:-7}"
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

[[ "$BACKUP_RETENTION_DAYS" =~ ^[0-9]+$ ]] || die "BACKUP_RETENTION_DAYS debe ser un número entero."
[[ "$BACKUP_KEEP_MIN" =~ ^[0-9]+$ ]] || die "BACKUP_KEEP_MIN debe ser un número entero."
[[ "$BACKUP_DB_USER" =~ ^[a-z_][a-z0-9_]*$ ]] || die "BACKUP_DB_USER no es un nombre de rol válido."

command -v gpg >/dev/null || die "Falta gpg. Instálalo con: sudo apt install gnupg"
command -v sha256sum >/dev/null || die "Falta sha256sum (paquete coreutils)."
command -v flock >/dev/null || die "Falta flock (paquete util-linux)."

if [[ ! -f "$BACKUP_KEY_FILE" ]]; then
  die "No existe la clave de cifrado $BACKUP_KEY_FILE.
Genera una con:
  mkdir -p $(dirname "$BACKUP_KEY_FILE")
  openssl rand -base64 48 > $(printf '%q' "$BACKUP_KEY_FILE")
  chmod 600 $(printf '%q' "$BACKUP_KEY_FILE")
Guárdala también fuera del servidor: sin ella las copias son irrecuperables."
fi

if [[ ! -r "$BACKUP_KEY_FILE" ]]; then
  die "No se puede leer la clave $BACKUP_KEY_FILE. Revisa propietario y permisos (600)."
fi

key_mode="$(stat -c '%a' "$BACKUP_KEY_FILE")"
if [[ "$key_mode" != "600" && "$key_mode" != "400" ]]; then
  log "AVISO: $BACKUP_KEY_FILE tiene permisos $key_mode; se recomienda 600."
fi

gpg_decrypt() {
  gpg --batch --quiet --yes --pinentry-mode loopback \
    --passphrase-file "$BACKUP_KEY_FILE" \
    --decrypt "$1"
}

gpg_encrypt() {
  local output="$1"
  gpg --batch --quiet --yes --pinentry-mode loopback \
    --passphrase-file "$BACKUP_KEY_FILE" \
    --symmetric --cipher-algo AES256 --s2k-digest-algo SHA512 \
    --output "$output"
}

latest_backup() {
  find "$BACKUP_DIR" -maxdepth 1 -type f -name 'carhealth-*.dump.gpg' -printf '%f\n' 2>/dev/null \
    | sort \
    | tail -n 1
}

if $VERIFY; then
  [[ -d "$BACKUP_DIR" ]] || die "No existe el directorio de copias $BACKUP_DIR."
  latest="$(latest_backup)"
  [[ -n "$latest" ]] || die "No hay copias en $BACKUP_DIR."
  exec "$ROOT_DIR/scripts/restore.sh" "$BACKUP_DIR/$latest" --verify
fi

dump_cmd=(
  "${COMPOSE_CMD[@]}" exec -T postgres
  pg_dump -U "$BACKUP_DB_USER" -d "$POSTGRES_DB"
  --format=custom --compress=9 --no-owner --no-privileges
)

if $DRY_RUN; then
  printf '[dry-run] Ejecutaría: '
  printf '%q ' "${dump_cmd[@]}"
  printf '| gpg --symmetric --cipher-algo AES256 > %q\n' "$BACKUP_DIR/carhealth-<fecha>.dump.gpg"
  printf '[dry-run] Después validaría con pg_restore --list y aplicaría retención de %s días (mínimo %s copias).\n' \
    "$BACKUP_RETENTION_DAYS" "$BACKUP_KEEP_MIN"
  exit 0
fi

"${COMPOSE_CMD[@]}" ps -q postgres | grep -q . \
  || die "El contenedor postgres no está en ejecución. Arranca la stack con: docker compose up -d"

role_exists="$("${COMPOSE_CMD[@]}" exec -T postgres \
  psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc \
  "SELECT 1 FROM pg_roles WHERE rolname = '$BACKUP_DB_USER'")"
if [[ "$role_exists" != "1" ]]; then
  die "El rol $BACKUP_DB_USER no existe. Créalo una vez con: ./scripts/init-backup-role.sh"
fi

mkdir -p "$BACKUP_DIR"
chmod 700 "$BACKUP_DIR" 2>/dev/null \
  || log "AVISO: no se pudieron fijar los permisos 700 en $BACKUP_DIR."

exec 9>"$BACKUP_DIR/.backup.lock"
if ! flock -n 9; then
  die "Ya hay una copia de seguridad en curso."
fi

timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
name="carhealth-$timestamp.dump.gpg"
final_path="$BACKUP_DIR/$name"
partial_path="$BACKUP_DIR/.$name.partial"
checksum_path="$final_path.sha256"

cleanup() {
  rm -f "$partial_path"
}
trap cleanup EXIT

log "Creando copia de $POSTGRES_DB con el rol $BACKUP_DB_USER..."

if ! "${dump_cmd[@]}" | gpg_encrypt "$partial_path"; then
  die "Falló pg_dump o el cifrado."
fi

[[ -s "$partial_path" ]] || die "La copia resultante está vacía."

log "Validando el archivo cifrado con pg_restore --list..."
if ! gpg_decrypt "$partial_path" \
  | "${COMPOSE_CMD[@]}" exec -T postgres pg_restore --list >/dev/null; then
  die "La copia no supera la validación de pg_restore. No se publica."
fi

chmod 600 "$partial_path"
mv "$partial_path" "$final_path"
(
  cd "$BACKUP_DIR"
  sha256sum "$name" >"$name.sha256"
)
chmod 600 "$checksum_path"

size="$(du -h "$final_path" | cut -f1)"
log "Copia creada: $final_path ($size)"

prune_old_backups() {
  local files=() file date_part cutoff
  local total max_delete deleted

  mapfile -t files < <(
    find "$BACKUP_DIR" -maxdepth 1 -type f -name 'carhealth-*.dump.gpg' -printf '%f\n' \
      | sort
  )

  total="${#files[@]}"
  max_delete=$((total - BACKUP_KEEP_MIN))
  if ((max_delete <= 0)); then
    log "Retención aplicada: 0 copia(s) retirada(s), $total conservada(s)."
    return 0
  fi

  cutoff="$(date -u -d "-${BACKUP_RETENTION_DAYS} days" +%Y%m%d)"
  deleted=0

  for file in "${files[@]}"; do
    ((max_delete > 0)) || break
    date_part="${file#carhealth-}"
    date_part="${date_part%%T*}"
    if [[ "$date_part" < "$cutoff" ]]; then
      rm -f "$BACKUP_DIR/$file" "$BACKUP_DIR/$file.sha256"
      log "Retirada la copia $file (más antigua que $BACKUP_RETENTION_DAYS días)."
      max_delete=$((max_delete - 1))
      deleted=$((deleted + 1))
    fi
  done

  log "Retención aplicada: $deleted copia(s) retirada(s), $((total - deleted)) conservada(s)."
}

prune_old_backups

log "Hecho. Recuerda replicar las copias fuera del servidor y custodiar la clave."
