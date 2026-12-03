# Cifrado en reposo y copias de seguridad

Esta página describe cómo se protege la base de datos PostgreSQL de Car Health
y cómo se crean, cifran, verifican y restauran las copias de seguridad.

## Resumen

| Garantía | Valor |
| --- | --- |
| Cifrado en reposo | Volumen de PostgreSQL sobre LUKS (cifrado de disco del host) |
| Cifrado de copias | GPG simétrico, AES-256 + SHA-512 |
| Frecuencia | Diaria a las 03:30 (hora local del servidor) |
| RPO (pérdida máxima de datos) | 24 horas |
| RTO (tiempo máximo de recuperación) | 1 hora aproximadamente |
| Retención | 14 días, conservando siempre las 7 copias más recientes |
| Verificación | Semanal automática restaurando en una base temporal |
| Integridad | SHA-256 por copia + validación con `pg_restore --list` |

La copia diaria se ejecuta con `scripts/backup.sh` y la verificación con
`scripts/restore.sh --latest --verify`. Ambos se programan con los timers de
systemd de `deploy/systemd/` o, si lo prefieres, con cron.

Requisitos en el host: Docker con el plugin Compose, `gpg`, `sha256sum` y
`flock` (paquetes `gnupg` y `util-linux` en Debian).

## 1. Cifrado de los datos en reposo

Docker no cifra los volúmenes por sí mismo: el cifrado debe estar en el sistema
de archivos del host. Hay dos opciones válidas.

### Opción A: disco completo cifrado con LUKS (recomendada)

Si al instalar Debian elegiste cifrado LUKS para el disco raíz, `/var/lib/docker`
ya está cifrado y el volumen Docker `postgres_data` queda protegido sin cambios.
Compruébalo con:

```bash
lsblk -f
findmnt -no SOURCE,FSTYPE /
sudo cryptsetup status <nombre-del-volumen>
```

Si `findmnt` muestra un origen `/dev/mapper/...` o `lsblk` marca `crypto_LUKS`,
los datos en reposo ya están cifrados.

### Opción B: volumen dedicado LUKS

Si el disco raíz no está cifrado, crea un volumen LUKS para los datos de
PostgreSQL. **Sustituye `/dev/sdb` por el disco o partición correctos: el
formateo destruye su contenido.**

```bash
# 1. Crear el volumen cifrado (pedirá una passphrase).
sudo cryptsetup luksFormat --type luks2 /dev/sdb
sudo cryptsetup open /dev/sdb carhealth-data

# 2. Formatear y montar.
sudo mkfs.ext4 -L carhealth-data /dev/mapper/carhealth-data
sudo mkdir -p /srv/carhealth/postgres
sudo mount /dev/mapper/carhealth-data /srv/carhealth/postgres
sudo chmod 700 /srv/carhealth/postgres

# 3. Persistir el montaje.
echo 'carhealth-data UUID='"$(sudo blkid -s UUID -o value /dev/sdb)"' none luks,discard' \
  | sudo tee -a /etc/crypttab
echo '/dev/mapper/carhealth-data /srv/carhealth/postgres ext4 defaults 0 2' \
  | sudo tee -a /etc/fstab
```

No añadas `nofail` a la entrada de `/etc/fstab`: si LUKS no se desbloquea, es
preferible que el arranque se detenga a que PostgreSQL escriba en el disco sin
cifrar.

El propietario de `/srv/carhealth/postgres` lo ajusta el propio entrypoint de la
imagen de PostgreSQL al arrancar. Basta con que el directorio exista y tenga
permisos `700`.

Indica a Compose que use esa ruta en `.env`:

```dotenv
POSTGRES_DATA_DIR=/srv/carhealth/postgres
```

`docker-compose.yml` usa `POSTGRES_DATA_DIR` si está definida y, si no, el
volumen Docker `postgres_data`. Para volver al volumen gestionado, deja la
variable vacía o elimínala.

Comprueba que el volumen está realmente sobre LUKS:

```bash
findmnt -T /srv/carhealth/postgres -o TARGET,SOURCE,FSTYPE
sudo lsblk -no NAME,TYPE,MOUNTPOINTS
```

El origen debe ser un `/dev/mapper/...` cuyo tipo sea `crypt` (o un LVM cuya
cadena termine en un dispositivo `crypt`). Si aparece directamente una partición
con `ext4`, los datos no están cifrados.

Para el volumen Docker por defecto puedes localizar su ruta y comprobarla igual:

```bash
docker volume inspect carhealth_postgres_data --format '{{ .Mountpoint }}'
findmnt -T "$(docker volume inspect carhealth_postgres_data --format '{{ .Mountpoint }}')" \
  -o TARGET,SOURCE,FSTYPE
```

### Migrar un volumen existente al disco cifrado

```bash
# Con la stack parada para no copiar datos en caliente.
docker compose down

docker run --rm \
  -v carhealth_postgres_data:/from:ro \
  -v /srv/carhealth/postgres:/to \
  alpine sh -c 'cp -a /from/. /to/ && chmod 700 /to'

# Añade POSTGRES_DATA_DIR=/srv/carhealth/postgres a .env y arranca.
docker compose up -d
```

Comprueba que la base arranca y que los datos están ahí antes de borrar el
volumen antiguo.

## 2. Clave de cifrado de las copias

Las copias se cifran con una clave simétrica GPG. **Sin esa clave las copias son
irrecuperables.**

```bash
mkdir -p secrets
openssl rand -base64 48 > secrets/backup.key
chmod 600 secrets/backup.key
chmod 700 secrets
```

Custodia recomendada:

- El script necesita la clave en el servidor (`secrets/backup.key`) para poder
  automatizar. Custodia además una copia fuera del servidor (gestor de
  contraseñas, sobre sellado o almacén offline). No la subas a Git: `secrets/`
  está ignorado.
- No guardes la **única** copia de la clave en el mismo servidor ni en el mismo
  proveedor que las copias.
- Si sospechas que la clave se ha filtrado, genera una nueva y vuelve a cifrar
  las copias que quieras conservar. Las antiguas seguirán necesitando la clave
  anterior.
- La pérdida de la clave implica la pérdida definitiva de las copias. La pérdida
  de la base y de la clave a la vez es una pérdida total.

## 3. Rol de PostgreSQL para las copias

Las copias no usan el usuario de la aplicación. Se crea una vez un rol de solo
lectura, sin contraseña y sin privilegios de escritura:

```bash
./scripts/init-backup-role.sh
```

El script crea `carhealth_backup` (configurable con `BACKUP_DB_USER`) y le
concede `pg_read_all_data`. `pg_dump` se ejecuta dentro del contenedor y se
conecta por el socket local, por lo que no necesita contraseña ni expone
credenciales nuevas.

El usuario administrador de PostgreSQL sigue siendo necesario para restaurar,
porque hay que crear y borrar bases de datos.

## 4. Crear una copia manualmente

```bash
./scripts/backup.sh
```

Salida esperada:

```text
[...] Creando copia de carhealth con el rol carhealth_backup...
[...] Validando el archivo cifrado con pg_restore --list...
[...] Copia creada: /ruta/backups/carhealth-20261203T033000Z.dump.gpg (1.2M)
[...] Retención aplicada: 0 copia(s) retirada(s), 1 conservada(s).
```

Cada copia genera dos archivos:

```text
backups/carhealth-20261203T033000Z.dump.gpg
backups/carhealth-20261203T033000Z.dump.gpg.sha256
```

La retención se controla en `.env`:

```dotenv
BACKUP_DIR=./backups
BACKUP_KEY_FILE=./secrets/backup.key
BACKUP_DB_USER=carhealth_backup
BACKUP_RETENTION_DAYS=14
BACKUP_KEEP_MIN=7
```

Una copia solo se borra si supera `BACKUP_RETENTION_DAYS` **y** sobran más de
`BACKUP_KEEP_MIN` copias. El script usa un lock para evitar ejecuciones
simultáneas.

### Guardar las copias fuera del servidor

`BACKUP_DIR` debe apuntar preferiblemente a otro disco o a una ubicación que se
sincronice fuera del VPS (por ejemplo con `rclone` o `restic`). Una copia en el
mismo disco que la base de datos no protege frente a la pérdida del servidor.
Si usas una herramienta externa, añade la sincronización después de
`scripts/backup.sh`; el archivo ya está cifrado y puede viajar sin protección
adicional.

## 5. Automatización con systemd

```bash
sudo ./scripts/install-backup-timers.sh
```

El instalador genera los units con la ruta real del repositorio y activa:

| Timer | Cuándo | Qué hace |
| --- | --- | --- |
| `carhealth-backup.timer` | Todos los días a las 03:30 | `scripts/backup.sh` |
| `carhealth-backup-verify.timer` | Domingos a las 05:00 | `scripts/restore.sh --latest --verify` |

Los servicios se ejecutan con el usuario que lanzó `sudo` (o con el propietario
del repositorio si no hay `SUDO_USER`), para que las copias queden a su nombre y
pueda verificarlas sin `sudo`. Ese usuario debe pertenecer al grupo `docker`. Si
no es así, añádelo y vuelve a iniciar sesión:

```bash
sudo usermod -aG docker "$USER"
```

También puedes forzar otro usuario con `CARHEALTH_USER=<usuario>`. Ese usuario
debe poder leer `.env` y `secrets/backup.key`, y escribir en `BACKUP_DIR`.

Si el servidor estaba apagado a esa hora, `Persistent=true` ejecuta la tarea al
volver. Los timers añaden un retardo aleatorio para no coincidir con otros
trabajos.

Comprobar el estado:

```bash
systemctl list-timers --all 'carhealth-*'
sudo systemctl start carhealth-backup.service
journalctl -u carhealth-backup.service -n 50 --no-pager
journalctl -u carhealth-backup-verify.service -n 50 --no-pager
```

### Alternativa con cron

```cron
30 3 * * * cd "/ruta/a/Car-Health" && ./scripts/backup.sh >> /var/log/carhealth-backup.log 2>&1
0 5 * * 0 cd "/ruta/a/Car-Health" && ./scripts/restore.sh --latest --verify >> /var/log/carhealth-verify.log 2>&1
```

## 6. Verificar una copia

La verificación restaura la copia en una base temporal
(`carhealth_restore_check_*`), comprueba que existen tablas, usuarios, vehículos
y el historial de Flyway, y elimina la base temporal. **No toca la base de
producción.**

```bash
./scripts/restore.sh --latest --verify
# o una copia concreta:
./scripts/restore.sh backups/carhealth-20261203T033000Z.dump.gpg --verify
```

Salida esperada:

```text
[...] Comprobando checksum...
[...] Verificando carhealth-20261203T033000Z.dump.gpg en la base temporal carhealth_restore_check_...
[...] Comprobación correcta: 9 tablas, 3 usuarios, 4 vehículos, 2 migraciones (última: 2).
[...] Verificación completada. La base temporal se ha eliminado.
```

El timer semanal ejecuta esta prueba automáticamente. Además, haz una
restauración completa de ensayo al menos una vez al trimestre.

## 7. Restaurar de verdad

Una restauración real borra y recrea la base de destino. Detén primero el
backend para evitar conexiones y escrituras a medias:

```bash
docker compose stop backend

RESTORE_CONFIRM=carhealth \
  ./scripts/restore.sh backups/carhealth-20261203T033000Z.dump.gpg \
  --target-db carhealth --force

docker compose start backend
```

El script exige `--force` y la variable `RESTORE_CONFIRM` con el nombre exacto de
la base. Si el destino es la base de la aplicación y el backend sigue vivo, se
niega a continuar. También valida el checksum, descifra en streaming y restaura
con `--single-transaction`.

Comprobación posterior:

```bash
docker compose ps
docker compose exec -T backend curl -fsS http://localhost:8080/actuator/health
docker compose logs --tail=100 backend
```

Si la restauración era a otra base (por ejemplo `carhealth_staging`), no hace
falta parar el backend.

## 8. Permisos y cadena de custodia

| Recurso | Permisos | Propietario |
| --- | --- | --- |
| `secrets/` | `700` | usuario de despliegue |
| `secrets/backup.key` | `600` | usuario de despliegue |
| `backups/` | `700` | usuario de despliegue |
| `backups/*.dump.gpg` y `.sha256` | `600` | usuario de despliegue |
| `POSTGRES_DATA_DIR` | `700` (el entrypoint ajusta el propietario) | root / postgres |
| Rol `carhealth_backup` | `LOGIN`, `pg_read_all_data`, sin contraseña | PostgreSQL |

El script comprueba el modo de la clave y avisa si no es `600`. El acceso al
servidor debe limitarse a las personas que también puedan custodiar la clave;
quien tenga la clave y las copias puede leer toda la base de datos.

## 9. RPO y RTO

- **RPO = 24 h**: con una copia diaria, en el peor caso se pierden las
  operaciones del último día. Si necesitas menos, aumenta la frecuencia del
  timer o añade archivado de WAL (requiere configuración adicional de
  PostgreSQL).
- **RTO = 1 h**: restore de una base pequeña + arranque del backend +
  comprobaciones. El tiempo real depende del tamaño de la base y del disco.

## 10. Problemas frecuentes

| Síntoma | Causa probable | Solución |
| --- | --- | --- |
| `El rol carhealth_backup no existe` | No se ejecutó el inicializador | `./scripts/init-backup-role.sh` |
| `No existe la clave de cifrado` | Falta `secrets/backup.key` | Generarla y restaurar la copia custodiada |
| `El checksum no coincide` | Archivo corrupto o copia incompleta | Descartar esa copia y usar otra; investigar el disco |
| `pg_restore: error: could not execute query` | Copia de otra versión o base con objetos incompatibles | Restaurar en una base temporal y revisar el log |
| El backup tarda o falla por espacio | Disco lleno | Liberar espacio, ajustar retención o mover `BACKUP_DIR` |
| `Ya hay una copia en curso` | Otro proceso tiene el lock | Esperar a que termine; revisar `ps` y el log |

## 11. Referencias

- `scripts/backup.sh` — copia cifrada, validación y retención.
- `scripts/restore.sh` — verificación y restauración.
- `scripts/init-backup-role.sh` — rol de solo lectura.
- `scripts/install-backup-timers.sh` — timers de systemd.
- `deploy/systemd/` — plantillas de los units.
- `.env.example` — variables de configuración.
