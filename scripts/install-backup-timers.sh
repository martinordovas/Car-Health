#!/usr/bin/env bash
set -euo pipefail

# Instala y activa los timers de systemd que ejecutan la copia diaria cifrada y
# la verificación semanal de restauración.
#
# Uso:
#   sudo ./scripts/install-backup-timers.sh
#   ./scripts/install-backup-timers.sh --dry-run
#
# Los units se generan a partir de deploy/systemd/*.in sustituyendo la ruta de
# este repositorio, así que funcionan aunque el proyecto no esté en /opt.

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
SYSTEMD_DIR="${SYSTEMD_DIR:-/etc/systemd/system}"
DRY_RUN=false
RUN_USER="${CARHEALTH_USER:-${SUDO_USER:-$(stat -c '%U' "$ROOT_DIR")}}"

if [[ "${1:-}" == "--dry-run" ]]; then
  DRY_RUN=true
elif [[ $# -gt 0 ]]; then
  echo "Opción desconocida: $1" >&2
  exit 1
fi

die() {
  echo "ERROR: $*" >&2
  exit 1
}

render() {
  local source="$1"
  local destination="$2"
  local escaped_root="${ROOT_DIR//&/\\&}"
  sed -e "s|@CARHEALTH_DIR@|$escaped_root|g" \
    -e "s|@CARHEALTH_USER@|$RUN_USER|g" \
    "$source" >"$destination"
  chmod 0644 "$destination"
}

if ! $DRY_RUN && [[ "$(id -u)" -ne 0 ]]; then
  die "Ejecuta el instalador con sudo (escribe en $SYSTEMD_DIR y systemd)."
fi

id -u "$RUN_USER" >/dev/null 2>&1 \
  || die "El usuario $RUN_USER no existe. Define CARHEALTH_USER con un usuario válido."

if ! id -nG "$RUN_USER" | tr ' ' '\n' | grep -qx docker; then
  echo "AVISO: $RUN_USER no pertenece al grupo docker; los timers no podrán ejecutar docker compose." >&2
  echo "       Añádelo con: sudo usermod -aG docker $RUN_USER" >&2
fi

[[ -x "$ROOT_DIR/scripts/backup.sh" ]] || die "No existe scripts/backup.sh."
[[ -x "$ROOT_DIR/scripts/restore.sh" ]] || die "No existe scripts/restore.sh."

units=(
  "carhealth-backup.service"
  "carhealth-backup.timer"
  "carhealth-backup-verify.service"
  "carhealth-backup-verify.timer"
)

for unit in "${units[@]}"; do
  template="$ROOT_DIR/deploy/systemd/$unit.in"
  destination="$SYSTEMD_DIR/$unit"
  [[ -f "$template" ]] || template="$ROOT_DIR/deploy/systemd/$unit"
  [[ -f "$template" ]] || die "Falta la plantilla $unit."

  if $DRY_RUN; then
    echo "--- $destination (User=$RUN_USER)"
    sed -e "s|@CARHEALTH_DIR@|${ROOT_DIR//&/\\&}|g" \
      -e "s|@CARHEALTH_USER@|$RUN_USER|g" \
      "$template"
  else
    render "$template" "$destination"
    echo "Instalado $destination"
  fi
done

if $DRY_RUN; then
  echo "[dry-run] Ejecutaría: systemctl daemon-reload"
  echo "[dry-run] Ejecutaría: systemctl enable --now carhealth-backup.timer carhealth-backup-verify.timer"
  exit 0
fi

systemctl daemon-reload
systemctl enable --now carhealth-backup.timer carhealth-backup-verify.timer

echo
systemctl list-timers --all 'carhealth-*' --no-pager
echo
echo "Timers activos. Los servicios se ejecutan como $RUN_USER."
echo "Primera copia manual de prueba:"
echo "  sudo systemctl start carhealth-backup.service"
echo "  journalctl -u carhealth-backup.service -n 50 --no-pager"
