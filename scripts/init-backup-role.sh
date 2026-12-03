#!/usr/bin/env bash
set -euo pipefail

# Crea (o actualiza) el rol PostgreSQL de solo lectura que usa pg_dump.
#
# El rol no tiene contraseña: el backup se ejecuta dentro del contenedor y se
# conecta por el socket local (pg_hba.conf usa "trust" para conexiones locales).
# Así no hay credenciales adicionales que rotar ni exponer.
#
# Uso:
#   ./scripts/init-backup-role.sh

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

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

die() {
  echo "ERROR: $*" >&2
  exit 1
}

[[ "$BACKUP_DB_USER" =~ ^[a-z_][a-z0-9_]*$ ]] \
  || die "BACKUP_DB_USER no es un nombre de rol válido."

"${COMPOSE_CMD[@]}" ps -q postgres | grep -q . \
  || die "El contenedor postgres no está en ejecución. Arranca la stack con: docker compose up -d"

echo "Configurando el rol de backup '$BACKUP_DB_USER'..."

"${COMPOSE_CMD[@]}" exec -T postgres \
  psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 <<SQL
SELECT format('CREATE ROLE %I LOGIN', '$BACKUP_DB_USER')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '$BACKUP_DB_USER')
\gexec
GRANT pg_read_all_data TO "$BACKUP_DB_USER";
SQL

echo "Rol '$BACKUP_DB_USER' listo: solo lectura, sin contraseña y sin privilegios de escritura."
