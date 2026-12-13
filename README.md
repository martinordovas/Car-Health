# carhealth.

[![CI main](https://github.com/martinordovas/Car-Health/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/martinordovas/Car-Health/actions/workflows/ci.yml)
[![CI develop](https://github.com/martinordovas/Car-Health/actions/workflows/ci.yml/badge.svg?branch=develop)](https://github.com/martinordovas/Car-Health/actions/workflows/ci.yml)

**Tu coche, en orden.**

Aplicación web _mobile-first_ y _offline-first_ para llevar el control real de un coche: repostajes, consumo, coste por kilómetro, mantenimiento, recambios, ahorro por gasolinera y libro de mantenimiento en PDF.

No es una hoja de cálculo con otro nombre: calcula lo que de verdad gasta el coche, compara tus repostajes contigo mismo y te deja apuntar un repostaje aunque estés en un parking sin cobertura.

![Dashboard de carhealth](docs/screenshots/02-dashboard-desktop.png)

---

## Índice

- [Qué incluye](#qué-incluye)
- [Stack técnico](#stack-técnico)
- [Arquitectura](#arquitectura)
- [Puesta en marcha en local](#puesta-en-marcha-en-local)
- [Cuenta de demostración](#cuenta-de-demostración)
- [Funcionamiento offline](#funcionamiento-offline)
- [Tests](#tests)
- [Integración continua](#integración-continua)
- [API REST](#api-rest)
- [Lógica de negocio](#lógica-de-negocio)
- [Capturas](#capturas)
- [Despliegue con Docker](#despliegue-con-docker)
- [Estructura del proyecto](#estructura-del-proyecto)
- [Seguridad y mantenimiento](#seguridad-y-mantenimiento)

---

## Qué incluye

### Garaje
- Alta, edición y eliminación de vehículos.
- Datos técnicos: marca, modelo, año, matrícula, VIN, código de motor, combustible, color, fecha y precio de compra.
- Foto real del coche, optimizada en el navegador y mostrada en el hero verde del dashboard y del garaje.
- Kilometraje actual y cambio rápido de vehículo activo.
- Plan de mantenimiento preventivo creado automáticamente para cada coche.

### Cuentas y acceso
- Registro con **verificación de correo obligatoria**.
- Código numérico de 6 dígitos, guardado como hash y válido durante **10 minutos**.
- Reenvío con límite de 60 segundos y máximo de 5 intentos por código.
- Correo HTML responsive, en español o inglés según el idioma activo, con código, caducidad y aviso de seguridad.
- El login queda bloqueado hasta que el correo esté verificado; la verificación correcta inicia sesión automáticamente.
- La cuenta demo se crea directamente verificada.

### Idiomas
- Interfaz completa en **español e inglés**, con selector en la cabecera, el login y las preferencias del garaje.
- Todos los textos viven en diccionarios JSON (`es.json` y `en.json`), incluidos botones, formularios, placeholders, aria-labels, avisos y errores.
- La preferencia se guarda en el dispositivo y se aplica también a fechas, números, monedas, gráficas y categorías.
- Los dos diccionarios se validan con un test de paridad de claves.

### Repostajes
- Registro de fecha, odómetro, litros, precio por litro, importe total, gasolinera y ubicación.
- Selector de fecha y hora propio en español e inglés, con calendario, navegación por meses y edición de hora, sin el control nativo del navegador.
- Búsqueda real de gasolineras, talleres y direcciones con OpenStreetMap/Photon.
- Categorías y tipos de lugar traducidos al idioma activo (gasolinera, taller, concesionario, ciudad, pico…).
- Botón **«Usar mi ubicación»** para pedir permiso al navegador, obtener las coordenadas y rellenar la dirección.
- Cálculo automático del **gasto** y del **consumo real entre depósitos llenos**.
- Comparación del precio pagado con la media histórica de esa estación y con el repostaje anterior.
- Ahorro estimado por repostaje y acumulado.
- Historial agrupado por mes, con litros, precio unitario, consumo y ahorro.
- Aviso de depósito parcial: los repostajes parciales no falsean el consumo.

### Mantenimiento
- Intervenciones preventivas, correctivas, mejoras y trámites legales.
- Mano de obra, recambios con referencia OEM, marca, cantidad y precio unitario.
- Vinculación de una intervención al plan preventivo para actualizar su próximo vencimiento.
- Estado del plan: **al día**, **próximo**, **vencido** o **sin datos**, calculado por kilómetros y por tiempo.
- Historial con coste desglosado y notas.
- **Dossier PDF** descargable con los datos del coche y su mantenimiento.

### Análisis
- KPIs del mes y de los últimos 30 días.
- Gasto de combustible y taller en los últimos 12 meses.
- Consumo real, evolución de precios y comparativa de gasolineras.
- Coste por kilómetro, litros repostados y ahorro acumulado.
- Dashboard con próximos mantenimientos y movimientos recientes.

### Experiencia
- Interfaz en español, responsive y pensada primero para el móvil.
- Tema claro y oscuro persistente.
- Instalable como PWA con iconos propios.
- Sin cobertura: los repostajes e intervenciones se guardan en el dispositivo y se sincronizan al volver la conexión.

---

## Stack técnico

| Capa | Tecnología |
| --- | --- |
| Backend | Java 21, Spring Boot 4.1.2, Spring MVC, Spring Data JPA, Spring Security |
| Autenticación | Access JWT corto + refresh token rotatorio, BCrypt |
| Correo | Spring Mail + SMTP; Mailpit opcional en local y código en el log |
| Base de datos | PostgreSQL 17 en Docker; H2 en modo PostgreSQL para desarrollo local |
| Migraciones | Flyway (`V1__init_schema.sql`, `V2__vehicle_photo.sql`) |
| Geocodificación | Photon / OpenStreetMap + geolocalización del navegador |
| Documentación | Springdoc OpenAPI 3 + Swagger UI |
| PDF | OpenPDF |
| Frontend | Angular 22, standalone components, Signals, zoneless |
| Idiomas | Español e inglés con diccionarios JSON, pipe `t` y `I18nService` |
| Estilos | Tailwind CSS 4, diseño propio con Plus Jakarta Sans |
| Estado offline | Angular Service Worker + IndexedDB (`idb`) |
| Tests | JUnit 5 + MockMvc; Vitest mediante el builder de Angular |
| Despliegue | Docker multi-stage, Nginx, Caddy con SSL automático |

---

## Arquitectura

```text
┌─────────────────────────────────────────────────────────────┐
│                         Navegador                           │
│  Angular 22 · Signals · Tailwind · PWA · IndexedDB          │
│                                                             │
│  GET  ──► caché IndexedDB ◄── service worker (app shell)    │
│  POST ──► cola offline ──► reintento con idempotencia       │
└───────────────────────────┬─────────────────────────────────┘
                            │ HTTPS · JWT Bearer
┌───────────────────────────▼─────────────────────────────────┐
│                    Caddy (SSL automático)                    │
│         /api/* · /swagger-ui* · /v3/api-docs*               │
└───────────────┬─────────────────────────────┬───────────────┘
                │                             │
┌───────────────▼──────────────┐  ┌───────────▼───────────────┐
│  Spring Boot 4               │  │  Nginx + build Angular    │
│  Controller → Service → Repo │  │  SPA + assets + PWA       │
│  JWT · OpenAPI · PDF         │  └───────────────────────────┘
└───────────────┬──────────────┘
                │ JDBC
┌───────────────▼──────────────┐
│  PostgreSQL 17 + Flyway      │
│  Volumen persistente         │
└──────────────────────────────┘
```

El backend expone recursos sin estado: cada petición protegida lleva `Authorization: Bearer <access-token>`, de modo que la misma API puede consumirse desde la web Angular, una futura app Kotlin o cualquier otro cliente. El access token dura 15 minutos; la sesión se renueva con un refresh token rotatorio guardado en una cookie `HttpOnly`, lo que permite revocar sesiones sin consultar la base de datos en cada petición.

---

## Puesta en marcha en local

### Requisitos

- **JDK 21** o superior.
- **Node.js 24 LTS** y npm (Angular 22 también funciona con Node 22 reciente).
- No hace falta PostgreSQL para desarrollo: el backend usa H2 en un archivo local.
- Docker y el plugin `docker compose` solo son necesarios para el despliegue.

### 1. Backend

```bash
cd backend
SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run
```

El perfil `dev` activa la consola H2, los datos de demostración, Swagger y permite que el código de verificación se escriba en el log si no hay SMTP. Sin `JWT_SECRET` genera un secreto efímero que cambia al reiniciar. Los perfiles `prod` (por defecto en Docker) y el arranque sin perfil no activan nada de eso y fallan si falta un secreto o el correo.

La primera ejecución crea `dbconfig/h2/carhealth.mv.db`, aplica Flyway y siembra los datos de demostración.

- API: <http://localhost:8080/api/v1>
- Swagger UI: <http://localhost:8080/swagger-ui.html>
- OpenAPI JSON: <http://localhost:8080/v3/api-docs>
- Healthcheck: <http://localhost:8080/api/v1/health>
- Healthcheck de Spring: <http://localhost:8080/actuator/health>
- Consola H2 (solo local): <http://localhost:8080/h2-console>

### 2. Frontend

En otra terminal:

```bash
cd frontend
npm install
npm start
```

Abre <http://localhost:4200>. El servidor de desarrollo redirige `/api` al backend en el puerto 8080 mediante `proxy.conf.json`.

### 3. Cuenta de demostración

| Campo | Valor |
| --- | --- |
| Correo | `demo@carhealth.app` |
| Contraseña | `demo1234` |

En desarrollo aparece además el botón **«Explorar con el garaje de Marta»** en la pantalla de acceso, que entra directamente con esta cuenta.

La cuenta demo incluye un Seat León 2021 («El León»), 18 repostajes repartidos por un año, cuatro intervenciones de mantenimiento y su plan preventivo.

### 4. Reiniciar los datos de demo

El seeder solo actúa si el usuario demo no existe. Para dejarlo todo limpio:

```bash
# Detén el backend con Ctrl+C
cd backend
rm -f ../dbconfig/h2/carhealth.*.db
./mvnw spring-boot:run
```

También puedes arrancar sin datos de demo:

```bash
SPRING_PROFILES_ACTIVE=dev DEMO_DATA=false ./mvnw spring-boot:run
```

### Correo de verificación en local con Mailpit

Mailpit es un servidor SMTP de pruebas: captura los correos en una bandeja local, pero **no los envía a Internet**. Es suficiente para probar el código de 6 dígitos y revisar el HTML real del correo.

La forma más cómoda en este proyecto es usar el script incluido, que no necesita Docker:

```bash
./scripts/mailpit.sh
```

- Bandeja web: <http://127.0.0.1:8025>
- SMTP para el backend: `127.0.0.1:1025`

En VS Code, selecciona la configuración **Backend + Mailpit** al arrancar el backend. Esa configuración activa el envío SMTP local y apunta a Mailpit. Si el backend ya estaba arrancado, reinícialo.

Si lo arrancas desde una terminal:

```bash
cd backend
SPRING_PROFILES_ACTIVE=dev MAIL_ENABLED=true MAIL_HOST=127.0.0.1 MAIL_PORT=1025 ./mvnw spring-boot:run
```

También puedes arrancar Mailpit con Docker:

```bash
docker run --rm \
  -p 127.0.0.1:1025:1025 \
  -p 127.0.0.1:8025:8025 \
  axllent/mailpit:v1.34.0
```

Con Docker Compose, el servicio está en el perfil `mail` y solo se levanta cuando lo pides:

```bash
docker compose --profile mail up -d mailpit
```

En ese caso, si el backend también corre dentro de Compose, usa `MAIL_HOST=mailpit`; si corre en tu máquina, usa `MAIL_HOST=127.0.0.1`.

En el perfil `dev`, si `MAIL_ENABLED=false` el código de 6 dígitos se escribe en el log del backend. Fuera de `dev`/`test` eso no está permitido: el backend falla al arrancar para no filtrar códigos en los registros de producción.

Para enviar correos reales, cambia a un proveedor SMTP y verifica el dominio remitente. Lo tienes explicado en [Despliegue con Docker](#despliegue-con-docker).

### Variables de entorno útiles en local

| Variable | Por defecto | Uso |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `dev` en local; `prod` en Docker | Activa los valores seguros de desarrollo o producción |
| `PORT` | `8080` | Puerto del backend |
| `DB_URL` | H2 en `../dbconfig/h2/carhealth` (desde `backend/`) | URL JDBC; en Docker apunta a PostgreSQL |
| `DB_USERNAME` | `sa` | Usuario de base de datos |
| `DB_PASSWORD` | vacío | Contraseña de base de datos |
| `JWT_SECRET` | vacío en dev (efímero); obligatorio en prod | Firma de los access tokens; mínimo 32 bytes |
| `JWT_ACCESS_EXPIRATION_MINUTES` | `15` | Duración del access token |
| `JWT_REFRESH_EXPIRATION_DAYS` | `30` | Duración del refresh token rotatorio |
| `COOKIE_SECURE` | `false` en dev; `true` en prod | La cookie de refresco solo se envía por HTTPS |
| `LOGIN_MAX_ATTEMPTS` | `5` | Fallos permitidos por IP + cuenta antes del bloqueo |
| `LOGIN_MAX_ATTEMPTS_PER_IP` | `30` | Fallos permitidos por IP antes del bloqueo |
| `LOGIN_WINDOW_MINUTES` | `15` | Ventana de conteo de fallos |
| `LOGIN_BLOCK_MINUTES` | `15` | Bloqueo inicial; se duplica con nuevos fallos |
| `LOGIN_MAX_BLOCK_HOURS` | `24` | Tope del backoff exponencial |
| `DEMO_DATA` | `true` en dev; `false` en prod | Crea la cuenta demo; en prod aborta el arranque |
| `CORS_ORIGINS` | `http://localhost:4200` | Orígenes permitidos, separados por comas |
| `SPRINGDOC_ENABLED` | `true` en dev; `false` en prod | Activa Swagger y OpenAPI |
| `H2_CONSOLE` | `true` en dev; `false` en prod | Activa la consola H2 |
| `MAIL_ENABLED` | `false` en dev; obligatorio `true` en prod | En dev sin SMTP el código se escribe en el log; en prod no se permite |
| `MAIL_HOST` | `localhost` | Servidor SMTP |
| `MAIL_PORT` | `1025` | Puerto SMTP |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | vacío | Credenciales SMTP |
| `MAIL_SMTP_AUTH` / `MAIL_SMTP_STARTTLS` | `false` | Autenticación y STARTTLS del servidor SMTP |
| `MAIL_FROM` / `MAIL_FROM_NAME` | `no-reply@carhealth.local` / `Car Health` | Remitente del correo |

---

## Funcionamiento offline

La app está diseñada para que perder cobertura no te haga perder un repostaje.

1. **App shell**: el service worker de Angular precarga HTML, CSS, JS, fuentes e iconos. Si ya has abierto la app, puedes recargarla sin conexión.
2. **Lecturas**: el interceptor de `offline-cache` guarda en IndexedDB las respuestas GET por usuario y vehículo. Si la red falla, se sirve la última copia disponible y se muestra el aviso de modo offline.
3. **Escrituras**: si guardas un repostaje o una intervención sin conexión, la petición se guarda en una cola persistente con una vista previa. La UI la muestra como **pendiente**.
4. **Sincronización**: al recuperar la conexión, la cola se reproduce en orden. Cada mutación lleva un `clientMutationId`; el backend lo usa para no crear duplicados si el reintento se cruza con una respuesta perdida.
5. **Aislamiento**: las respuestas y la cola se filtran por usuario, de modo que cerrar sesión o cambiar de cuenta no mezcla datos.
6. **Estado real de conexión**: además de los eventos `online`/`offline` del navegador, la app consulta `GET /api/v1/health` cada 10 segundos. Así detecta también cuando hay red pero el backend no responde, y muestra «Sin conexión» o «Servidor no disponible» en lugar de un falso «En línea».

Los elementos pendientes se pueden reintentar o descartar desde la interfaz. Las operaciones que no son de creación (editar o borrar un coche, por ejemplo) requieren conexión. La búsqueda de lugares y el geocodificado inverso necesitan red; el resto de la app sigue funcionando con la copia local.

La estrategia se verificó con una build de producción y Playwright: recarga offline con service worker, alta de repostaje sin red, sincronización automática al volver online y creación de un único registro en el servidor.

---

## Diccionario de textos

La interfaz no contiene textos literales: todo pasa por `frontend/src/app/i18n/es.json` y `en.json`. Los diccionarios están organizados por secciones anidadas y comparten las mismas claves en ambos idiomas:

```json
{
  "dashboard": {
    "emptyTitle": "Tu garaje está esperando.",
    "vehicleToday": "Así va {vehicle} hoy."
  },
  "maintenance": {
    "partsCount": {
      "one": "1 recambio",
      "other": "{count} recambios"
    }
  }
}
```

Las claves se siguen escribiendo con la ruta completa (`dashboard.vehicleToday`, `maintenance.partsCount.one`). `I18nService` aplana internamente los diccionarios y `TranslationKey` se genera automáticamente a partir del JSON español, así que añadir una sección nueva no requiere tocar tipos ni configuración.

En las plantillas se usa el pipe `t`; para textos generados en TypeScript se inyecta `I18nService`:

```html
<h1>{{ 'dashboard.emptyTitle' | t }}</h1>
<p>{{ 'dashboard.vehicleToday' | t: { vehicle: vehicle.name } }}</p>
```

```ts
this.toast.success(this.i18n.t('garage.toastUpdated'));
```

`I18nService` guarda la preferencia en `localStorage`, actualiza `<html lang>`, el título y la meta descripción, y propaga el idioma a fechas, números, moneda y etiquetas. Para añadir otro idioma basta con crear su JSON, registrarlo en `core/i18n.ts` y añadir la opción al selector.

---

## Tests

### Backend

```bash
cd backend
./mvnw test
```

El test de integración `ApiFlowIntegrationTest` levanta la aplicación con H2 en memoria y cubre, entre otras cosas:

- registro, verificación por correo, login con access token y rechazo de credenciales incorrectas;
- rotación y revocación de refresh tokens, reutilización de tokens y cierre de todas las sesiones;
- rate limiting por IP + cuenta, tiempos de respuesta homogéneos y auditoría de eventos;
- caducidad de access tokens y arranque seguro en el perfil `prod`;
- códigos de verificación caducados, intentos incorrectos y reenvío con cooldown;
- creación de vehículo y generación automática de su plan preventivo;
- alta de repostajes, consumo full-to-full y resumen de ahorro;
- idempotencia de mutaciones offline y aislamiento de datos entre usuarios;
- intervenciones con recambios y actualización del odómetro;
- dashboard, estadísticas y dossier PDF;
- validación de peticiones, borrado de vehículos y correo duplicado.

#### PostgreSQL 17 (Testcontainers)

H2 no reproduce los tipos, índices ni constraints de PostgreSQL, así que las migraciones Flyway y las consultas críticas también se validan contra el motor real:

```bash
cd backend
./mvnw verify -Ppostgres-it
```

El perfil `postgres-it` levanta `postgres:17-alpine` con Testcontainers (necesita Docker) y ejecuta los tests `*IT`:

- `FlywayMigrationIT`: aplica todas las migraciones desde cero, comprueba tipos `NUMERIC`/`TIMESTAMPTZ`, índices y constraints, y migra una base de datos que ya tiene datos (V1–V2 → V3) sin perderlos.
- `ApiFlowPostgresIT`: repite el flujo funcional completo contra PostgreSQL.
- `PostgresPersistenceIT`: precisión decimal y de instantes, unicidad de mutaciones offline, `CHECK`, borrado en cascada y revocación de refresh tokens.

`./mvnw test` sigue funcionando sin Docker y sin levantar el contenedor.

### Frontend

```bash
cd frontend
npm test
```

Incluye tests de las utilidades de formato (euros, kilómetros, fechas, etiquetas y estados), de la priorización de resultados de la búsqueda de lugares, del selector de fecha y hora y de la paridad de claves entre los diccionarios de idioma con Vitest.

### Build de producción

```bash
cd frontend
npm run build
```

El resultado queda en `frontend/dist/frontend/browser`, que es exactamente lo que copia la imagen de Nginx.

---

## Integración continua

El workflow [`.github/workflows/ci.yml`](.github/workflows/ci.yml) se lanza en cada **push a `main` y `develop`** (incluidos los merges) y en cada **pull request** dirigido a esas ramas. Los tests corren en paralelo:

| Job | Comprobaciones |
| --- | --- |
| `Backend tests (JUnit)` | `./mvnw verify` con JDK 21: JUnit 5 + MockMvc sobre H2 en memoria y empaquetado del JAR. |
| `Backend tests (PostgreSQL 17)` | `./mvnw verify -Ppostgres-it` con JDK 21 y Testcontainers: migraciones Flyway reales y tests de integración contra `postgres:17-alpine`. |
| `Frontend tests (Vitest)` | `npm test` con Vitest y `npm run build` con la configuración de producción. |
| `CI OK` | Resume los tres jobs: solo pasa si todos han terminado en verde. |

Así, un pull request se valida antes del merge y, una vez integrado, `main` o `develop` vuelven a ejecutar toda la suite sobre el commit resultante. Para impedir merges con tests en rojo, activa la protección de rama y marca `CI OK` como *required status check*.

El despliegue al VPS no se automatiza todavía: necesita las credenciales del servidor configuradas como *secrets* del repositorio. Cuando existan, basta con añadir un job de despliegue que dependa de `CI OK` y se ejecute solo en `main`.

---

## API REST

Todas las rutas, salvo registro, login, verificación de correo, reenvío de código, refresh, logout y healthcheck, requieren la cabecera:

```http
Authorization: Bearer <token>
```

### Estado del servicio

| Método | Ruta | Descripción |
| --- | --- | --- |
| `GET` | `/api/v1/health` | Healthcheck público de la API |

### Autenticación

| Método | Ruta | Descripción |
| --- | --- | --- |
| `POST` | `/api/v1/auth/register` | Crea la cuenta y envía el código de verificación (sin token todavía) |
| `POST` | `/api/v1/auth/verify-email` | Verifica el código, activa la cuenta y devuelve un access token + cookie de refresco |
| `POST` | `/api/v1/auth/resend-verification` | Reenvía el código con límite de 60 segundos |
| `POST` | `/api/v1/auth/login` | Inicia sesión; devuelve 403 si el correo no está verificado |
| `POST` | `/api/v1/auth/refresh` | Rota la cookie de refresco y devuelve un access token nuevo |
| `POST` | `/api/v1/auth/logout` | Revoca la sesión actual y limpia la cookie |
| `POST` | `/api/v1/auth/logout-all` | Cierra todas las sesiones e invalida los tokens previos |
| `GET` | `/api/v1/auth/me` | Perfil del usuario autenticado |
| `PATCH` | `/api/v1/auth/me` | Actualiza el nombre visible |
| `POST` | `/api/v1/auth/change-password` | Cambia la contraseña e invalida todas las sesiones |

`POST /auth/register` devuelve `verificationRequired`, `email`, `expiresInSeconds` y `resendAfterSeconds`, pero **no un token**. `POST /auth/verify-email` devuelve el access token (15 min) y el usuario, y fija la cookie de refresco (30 días). Si se intenta entrar con una cuenta sin verificar, el login responde `403` con `verificationRequired: true` y los segundos restantes de código y reenvío. Las llamadas a `/auth/refresh` y `/auth/logout` se autentican con esa cookie, no con el access token.

### Vehículos y análisis

| Método | Ruta | Descripción |
| --- | --- | --- |
| `GET` | `/api/v1/vehicles` | Garaje del usuario |
| `POST` | `/api/v1/vehicles` | Añade un vehículo |
| `GET` | `/api/v1/vehicles/{id}` | Detalle del vehículo |
| `PUT` | `/api/v1/vehicles/{id}` | Actualiza el vehículo |
| `DELETE` | `/api/v1/vehicles/{id}` | Elimina el vehículo y sus datos |
| `GET` | `/api/v1/vehicles/{id}/dashboard` | KPIs, próximos mantenimientos y actividad |
| `GET` | `/api/v1/vehicles/{id}/stats` | Series mensuales, consumo, precios y estaciones |
| `GET` | `/api/v1/vehicles/{id}/dossier.pdf` | Libro de mantenimiento en PDF |

### Repostajes

| Método | Ruta | Descripción |
| --- | --- | --- |
| `GET` | `/api/v1/vehicles/{id}/fuel-logs` | Historial de repostajes |
| `POST` | `/api/v1/vehicles/{id}/fuel-logs` | Registra un repostaje y calcula consumo/ahorro |
| `GET` | `/api/v1/vehicles/{id}/fuel-logs/stats` | Totales y series para gráficas |

Ejemplo de alta:

```json
{
  "date": "2026-11-12T18:15:00",
  "odometer": 48320,
  "liters": 39.9,
  "pricePerLiter": 1.515,
  "totalCost": 60.45,
  "stationName": "Ballenoil",
  "stationLocation": "Ballenoil · Leganés",
  "fullTank": true,
  "boardComputerAvg": 6.1,
  "clientMutationId": "7f6f20d4-7d3d-4a6e-9d0f-2f6b6a5c1e21"
}
```

La respuesta incluye `consumption` y un objeto `savings` con el precio de referencia, el ahorro unitario, el ahorro total y un mensaje listo para mostrar.

### Mantenimiento

| Método | Ruta | Descripción |
| --- | --- | --- |
| `GET` | `/api/v1/vehicles/{id}/maintenance-rules` | Plan preventivo con estado y próximos vencimientos |
| `POST` | `/api/v1/vehicles/{id}/maintenance-rules` | Añade una regla al plan |
| `DELETE` | `/api/v1/vehicles/{id}/maintenance-rules/{ruleId}` | Elimina una regla |
| `GET` | `/api/v1/vehicles/{id}/service-records` | Historial de intervenciones |
| `POST` | `/api/v1/vehicles/{id}/service-records` | Registra intervención, mano de obra y recambios |

Los errores se devuelven como `ProblemDetail` (`application/problem+json`) con `status`, `title` y `detail`, y errores de validación en `errors`.

La documentación interactiva completa está en **Swagger UI**: `/swagger-ui.html`.

---

## Lógica de negocio

### Ahorro por gasolinera

Al registrar un repostaje se elige un precio de referencia:

1. Si hay repostajes previos en la **misma estación**, se usa su media ponderada por litros.
2. Si no hay historial de esa estación, se usa el **repostaje anterior** del vehículo.
3. Si es el primero, no hay comparación todavía.

```text
ahorro unitario = precio de referencia − precio actual
ahorro total    = ahorro unitario × litros actuales
% más barato    = ahorro unitario / precio de referencia × 100
```

El resultado se devuelve en `savings` y se muestra en la UI como «Has echado un 4,2 % más barato que la media de esta gasolinera».

### Consumo real full-to-full

Solo se calcula entre depósitos completos:

```text
consumo = litros repostados desde el último depósito completo
          ────────────────────────────────────────────────────
          diferencia de odómetro entre ambos depósitos completos
```

Los repostajes parciales intermedios suman litros, pero no se usan como punto de corte. Así el consumo no se dispara artificialmente al llenar medio depósito.

### Mantenimiento preventivo

Cada regla define un intervalo en kilómetros, en meses o ambos. El backend calcula el próximo vencimiento a partir de la última intervención vinculada (o de la línea base del vehículo) y devuelve:

- `remainingKm` y `remainingDays`;
- estado `OVERDUE`, `DUE_SOON`, `OK` o `UNKNOWN`;
- próxima fecha y próximo kilómetro.

La UI muestra los vencidos y próximos en el dashboard y en la pantalla de mantenimiento.

### Idempotencia offline

`FuelLogRequest` y `ServiceRecordRequest` aceptan `clientMutationId`. Antes de insertar, el servicio busca ese identificador; si ya existe, devuelve el registro existente en lugar de duplicarlo. Es la pieza que hace segura la reproducción de la cola offline.

---

## Capturas

### Escritorio

| Dashboard | Repostajes |
| --- | --- |
| ![Dashboard](docs/screenshots/02-dashboard-desktop.png) | ![Repostajes](docs/screenshots/03-fuel-desktop.png) |

| Estadísticas | Mantenimiento |
| --- | --- |
| ![Estadísticas](docs/screenshots/07-stats-desktop.png) | ![Mantenimiento](docs/screenshots/05-services-desktop.png) |

| Nuevo repostaje | Mi garaje |
| --- | --- |
| ![Nuevo repostaje](docs/screenshots/04-fuel-form-desktop.png) | ![Mi garaje](docs/screenshots/08-garage-desktop.png) |

### Móvil

| Dashboard | Repostajes | Estadísticas |
| --- | --- | --- |
| ![Dashboard móvil](docs/screenshots/09-dashboard-mobile.png) | ![Repostajes móvil](docs/screenshots/10-fuel-mobile.png) | ![Estadísticas móvil](docs/screenshots/12-stats-mobile.png) |

### Interfaz en inglés

El selector **ES / EN** cambia toda la aplicación al instante y recuerda la preferencia en el dispositivo.

![Dashboard en inglés](docs/screenshots/16-dashboard-english.png)

### Verificación de correo

La cuenta se activa introduciendo el código de 6 dígitos recibido. El código caduca a los 10 minutos y el correo se adapta al idioma activo.

| Pantalla de verificación | Correo HTML |
| --- | --- |
| ![Pantalla de verificación](docs/screenshots/17-email-verification.png) | ![Correo de verificación](docs/screenshots/18-verification-email.png) |

### Búsqueda de ubicación real

Al escribir el nombre de una gasolinera, taller o dirección, la app consulta OpenStreetMap/Photon y muestra coincidencias con su dirección. El botón **«Usar mi ubicación»** pide permiso al navegador y rellena la ubicación actual.

![Búsqueda de ubicación](docs/screenshots/15-fuel-location.png)

---

## Despliegue con Docker

El repositorio incluye una stack completa: PostgreSQL, backend, frontend y Caddy como proxy inverso con HTTPS automático.

### 1. Preparar el entorno

```bash
cp .env.example .env
openssl rand -base64 48   # úsalo como POSTGRES_PASSWORD
openssl rand -base64 48   # úsalo como JWT_SECRET
```

Edita `.env`:

```dotenv
SPRING_PROFILES_ACTIVE=prod
POSTGRES_DB=carhealth
POSTGRES_USER=carhealth
POSTGRES_PASSWORD=<secreto-largo>
JWT_SECRET=<secreto-de-al-menos-32-bytes>
JWT_ACCESS_EXPIRATION_MINUTES=15
JWT_REFRESH_EXPIRATION_DAYS=30
COOKIE_SECURE=true

# Producción con dominio y HTTPS automático:
SITE_ADDRESS=carhealth.tudominio.com

# En local/pruebas por HTTP usa el perfil dev y COOKIE_SECURE=false:
# SPRING_PROFILES_ACTIVE=dev
# COOKIE_SECURE=false
# SITE_ADDRESS=http://localhost

DEMO_DATA=false
# Swagger desactivado por defecto en producción:
SPRINGDOC_ENABLED=false
CORS_ORIGINS=http://localhost

# Correo real de verificación (ejemplo con un SMTP estándar):
MAIL_ENABLED=true
MAIL_HOST=smtp.tu-proveedor.com
MAIL_PORT=587
MAIL_USERNAME=<usuario-smtp>
MAIL_PASSWORD=<contraseña-smtp>
MAIL_SMTP_AUTH=true
MAIL_SMTP_STARTTLS=true
MAIL_SMTP_SSL=false
MAIL_FROM=no-reply@tudominio.com
MAIL_FROM_NAME="Car Health"
```

En producción `MAIL_ENABLED=true` es obligatorio: si el correo está desactivado, el backend no arranca para no escribir códigos de verificación en los logs. Para un entorno local por HTTP puedes usar `SPRING_PROFILES_ACTIVE=dev`, `COOKIE_SECURE=false` y `MAIL_ENABLED=false`; en ese perfil el código de 6 dígitos sí aparece en el log. Para revisar el correo HTML sin enviarlo a Internet, usa [Mailpit](#correo-de-verificación-en-local-con-mailpit).

> `DEMO_DATA=false` evita crear la cuenta demo en producción. Si intentas activarlo con el perfil `prod`, el backend rechaza el arranque.

> Al actualizar desde una versión anterior, Flyway aplica la migración `V3__auth_sessions_and_audit.sql`. Los JWT antiguos dejan de ser válidos porque no incluyen `token_version`; los usuarios tendrán que iniciar sesión una vez. A partir de ahí, el access token dura 15 minutos y el refresh token rota cada 30 días.

### 2. Levantar la stack

```bash
docker compose up -d --build
```

Servicios:

| Servicio | Función | Puerto |
| --- | --- | --- |
| `caddy` | Entrada HTTP/HTTPS, proxy y certificados | `80`, `443` |
| `frontend` | Nginx con el build de Angular | interno `80` |
| `backend` | API Spring Boot | interno `8080` |
| `postgres` | PostgreSQL 17 con volumen persistente (cifrado con LUKS en producción) | interno `5432` |
| `mailpit` | Bandeja de correo de pruebas, solo con el perfil `mail` | `1025`, `8025` |

El perfil `mail` no se levanta con `docker compose up -d`; solo se inicia cuando lo pides expresamente. En producción no lo necesitas.

Comprobaciones:

```bash
docker compose ps
docker compose logs -f caddy
curl -fsS https://carhealth.tudominio.com/api/v1/health
```

Caddy enruta `/api/*`, `/swagger-ui*` y `/v3/api-docs*` al backend, y el resto al frontend. En el primer arranque, Flyway crea el esquema en PostgreSQL.

El endpoint `/actuator/health` comprueba la API y la base de datos, pero no el SMTP: si el correo falla, el registro puede fallar, pero el servicio sigue considerándose sano.

### 2.1 Despliegue con Cloudflare Tunnel (sin abrir 80/443)

Cloudflare Tunnel permite publicar la app sin abrir puertos en el servidor:
`cloudflared` hace una conexión saliente a Cloudflare y esta enruta el tráfico
hasta Caddy por la red interna de Docker.

```text
Navegador → Cloudflare (HTTPS) → túnel → cloudflared → caddy:80 → frontend/backend
```

Requisitos:

- Docker Compose 2.24 o superior.
- Una cuenta de Cloudflare y, para un túnel permanente, un dominio añadido a Cloudflare.
- El token del túnel: **Zero Trust → Networks → Tunnels → Create a tunnel**.
  Añade un Public Hostname que apunte a `http://caddy:80`.

Prepara el entorno de preproducción:

```bash
cp .env.preprod .env
chmod 600 .env
# Rellena CLOUDFLARE_TUNNEL_TOKEN, SMTP y CORS_ORIGINS.
```

El `.env` de túnel usa:

```dotenv
SITE_ADDRESS=:80
CLOUDFLARE_TUNNEL_TOKEN=<token>
CORS_ORIGINS=https://pre.tudominio.com
COMPOSE_PROJECT_NAME=carhealth-preprod
```

Arranca la stack con el override:

```bash
docker compose -f docker-compose.yml -f docker-compose.preprod.yml up -d --build
docker compose -f docker-compose.yml -f docker-compose.preprod.yml ps
docker compose -f docker-compose.yml -f docker-compose.preprod.yml logs -f cloudflared
```

En los logs de `cloudflared` debe aparecer `Registered tunnel connection`.
Después comprueba:

```bash
curl -fsS https://pre.tudominio.com/api/v1/health
```

No abras 80/443 en el firewall. Solo necesitas SSH y salida a Internet para
`cloudflared`.

#### Túnel temporal sin dominio

Para una prueba rápida puedes usar un Quick Tunnel. Arranca primero los servicios
internos y luego lanza el túnel:

```bash
docker compose -f docker-compose.yml -f docker-compose.preprod.yml up -d postgres backend frontend caddy
docker compose -f docker-compose.yml -f docker-compose.preprod.yml run --rm --no-deps cloudflared tunnel --url http://caddy:80
```

La URL `https://algo-random.trycloudflare.com` cambia al reiniciar y no tiene
Cloudflare Access. Úsala solo para validar el despliegue.

#### Notas de seguridad

- `Caddyfile.preprod` lee `CF-Connecting-IP` para que el rate limit de login
  siga viendo la IP real del cliente. No fijes el Host Header a `localhost` en
  el Public Hostname: `AuthRequestGuard` compara `Origin` con `Host`.
- `Caddyfile.preprod` es una variante de `Caddyfile`; si cambias rutas,
  cabeceras o proxies, mantén ambos archivos sincronizados.
- Protege preproducción con Cloudflare Access o una allowlist de IPs.
- `CLOUDFLARE_TUNNEL_TOKEN` y `.env` son secretos: no se suben a Git.
- Si compartes host con producción, mantén `COMPOSE_PROJECT_NAME` distinto para
  no compartir contenedores ni volúmenes.

### 3. Actualizar una instancia

```bash
git pull
docker compose up -d --build
```

Los volúmenes `postgres_data`, `caddy_data` y `caddy_config` se conservan.

### 4. Copias de seguridad

En producción, los datos viven en un volumen sobre un sistema de archivos cifrado
con LUKS y las copias se cifran con GPG (AES-256):

```bash
# Una sola vez: rol de solo lectura para pg_dump.
./scripts/init-backup-role.sh

# Copia manual cifrada, validada y con retención.
./scripts/backup.sh

# Verificación: restaura en una base temporal y la elimina.
./scripts/restore.sh --latest --verify

# Automatización: copia diaria y verificación semanal con systemd.
sudo ./scripts/install-backup-timers.sh
```

Objetivos: **RPO 24 h** y **RTO ~1 h**, con retención de 14 días y conservación
de las 7 copias más recientes. La guía completa —LUKS, custodia de la clave,
restauración real, permisos y solución de problemas— está en
[docs/backups.md](docs/backups.md).

### Desarrollo con PostgreSQL (opcional)

El backend acepta cualquier PostgreSQL mediante variables:

```bash
DB_URL=jdbc:postgresql://localhost:5432/carhealth \
DB_USERNAME=carhealth \
DB_PASSWORD=carhealth \
./mvnw spring-boot:run
```

---

## Estructura del proyecto

```text
.
├── backend/
│   ├── src/main/java/com/carhealth/api/
│   │   ├── config/          # Seguridad, OpenAPI y datos demo
│   │   ├── controller/      # Endpoints REST
│   │   ├── domain/          # Entidades JPA
│   │   ├── dto/             # Requests y responses
│   │   ├── error/           # ProblemDetail y excepciones
│   │   ├── repository/      # Spring Data JPA
│   │   ├── security/        # JWT y filtro Bearer
│   │   └── service/         # Lógica de negocio, estadísticas y PDF
│   ├── src/main/resources/
│   │   └── db/migration/    # Flyway
│   ├── src/test/            # Integración con H2 y PostgreSQL 17
│   ├── Dockerfile
│   └── pom.xml
├── frontend/
│   ├── src/app/
│   │   ├── core/            # Auth, modelos, stores, caché, cola offline e i18n
│   │   ├── features/        # Auth, dashboard, fuel, maintenance, stats, garage
│   │   ├── i18n/            # Diccionarios es.json y en.json
│   │   ├── layout/          # Shell con sidebar, bottom nav y FAB
│   │   └── shared/          # Iconos, gráficas, modales, idioma y componentes UI
│   ├── public/              # Iconos PWA y fuentes
│   ├── ngsw-config.json
│   ├── Dockerfile
│   └── nginx.conf
├── dbconfig/
│   ├── h2/                  # Datos H2 locales (ignorados por Git)
│   └── README.md            # Operación de la base de datos
├── docs/
│   ├── backups.md           # Cifrado en reposo, copias, RPO/RTO y restauración
│   └── screenshots/
├── deploy/
│   └── systemd/             # Timers de copia diaria y verificación semanal
├── scripts/
│   ├── backup.sh            # Copia cifrada, validación y retención
│   ├── restore.sh           # Verificación y restauración real
│   ├── init-backup-role.sh  # Rol PostgreSQL de solo lectura
│   ├── install-backup-timers.sh
│   └── mailpit.sh           # Arranca Mailpit local sin Docker
├── secrets/                 # Clave de cifrado local (ignorada por Git)
├── docker-compose.yml
├── docker-compose.preprod.yml
├── Caddyfile
├── Caddyfile.preprod
├── .env.example
└── AGENTS.md                # Especificación funcional original
```

---

## Seguridad y mantenimiento

- **Sesiones**: access token JWT corto (15 minutos por defecto) y refresh token rotatorio de 30 días. El refresh token se guarda hasheado en la base de datos y viaja en una cookie `HttpOnly`, `Secure` y `SameSite=Strict`. Si se reutiliza un token ya rotado se revoca toda la familia.
- **Revocación**: cada usuario tiene una `token_version` incluida en el JWT. Cambiar la contraseña o llamar a `POST /api/v1/auth/logout-all` la incrementa y revoca todos los refresh tokens, de modo que los access tokens anteriores dejan de valer de inmediato.
- **Secretos JWT**: `JWT_SECRET` no tiene valor por defecto. En `prod` el backend no arranca si falta o mide menos de 32 bytes; en `dev`/`test` puede generar uno efímero. Usa un valor aleatorio largo y distinto por entorno. Al rotarlo se invalidan los access tokens; para invalidar también los refresh tokens, llama a `logout-all` o cambia la contraseña (incrementa `token_version`).
- **Contraseñas**: se almacenan con BCrypt; nunca se devuelven en las respuestas. Los intentos de login usan un hash dummy para que un correo inexistente tarde lo mismo que uno real y no se pueda enumerar por tiempo.
- **Fuerza bruta**: tras 5 fallos por IP + cuenta (30 por IP) se aplica un bloqueo temporal con backoff exponencial. Los intentos bloqueados y los eventos de autenticación quedan en la tabla `auth_events`.
- **Verificación de correo**: los códigos de 6 dígitos también se almacenan con BCrypt, caducan a los 10 minutos y tienen un máximo de 5 intentos. No se entrega ningún token antes de verificar la cuenta.
- **Recuperación de contraseña**: el esquema incluye `password_reset_tokens` con hash, caducidad y marca de uso para poder añadir el flujo sin almacenar tokens en claro.
- **CSP y HSTS**: Nginx y Caddy añaden `Content-Security-Policy` estricta, `Strict-Transport-Security`, `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy` y `Permissions-Policy`. El script de tema es un archivo externo y el build de Angular no inserta scripts inline.
- **Token en el navegador**: el access token vive solo en memoria; nunca se guarda en `localStorage`. Al recargar, la app renueva la sesión con la cookie de refresco.
- **Aislamiento**: cada consulta comprueba la propiedad del vehículo. Un usuario no puede leer ni modificar datos de otro.
- **Validación**: los DTO usan Jakarta Validation y los errores se normalizan a `ProblemDetail`.
- **Perfiles**: `dev` activa H2, demo y Swagger; `prod` (y el arranque sin perfil) los desactiva. `DEMO_DATA=true` fuera de `dev`/`test` aborta el arranque.
- **Correo**: fuera de `dev`/`test`, `MAIL_ENABLED=false` aborta el arranque para no filtrar códigos de verificación en los logs.
- **Cifrado en reposo**: el volumen de PostgreSQL debe vivir sobre LUKS. Las copias se cifran con GPG AES-256, se validan con `pg_restore` y se verifican restaurándolas en una base temporal. Ver [docs/backups.md](docs/backups.md).
- **Copias de seguridad**: diarias a las 03:30, retención de 14 días, RPO 24 h y RTO ~1 h. `pg_dump` usa un rol de solo lectura sin contraseña; los archivos y la clave quedan con permisos `600`.
- **Secretos**: `.env` está ignorado por Git. No subas nunca la contraseña de PostgreSQL ni el secreto JWT.
- **HTTPS**: Caddy obtiene y renueva los certificados automáticamente si `SITE_ADDRESS` es un dominio real con DNS apuntando al servidor. La geolocalización del navegador exige HTTPS (o `localhost`).
- **Geocodificación**: la búsqueda de lugares se envía a `photon.komoot.io`, que usa datos de OpenStreetMap. No se envía el token JWT ni datos del vehículo; solo el texto buscado y, si usas «Usar mi ubicación», las coordenadas. Photon no permite forzar el idioma de los nombres propios (`lang=es` no está soportado): los nombres se muestran tal y como están en OpenStreetMap y la interfaz traduce las categorías al español. Si prefieres no depender de un servicio externo, se puede cambiar el proveedor en `place-search.service.ts`.
- **Actualizaciones**: el service worker sirve la app desde caché; Nginx fuerza `no-cache` para `ngsw-worker.js`, `index.html` y `theme-init.js` para que las versiones nuevas lleguen en la siguiente carga.

---

<p align="center">
  <strong>carhealth.</strong> · Tu garaje, en orden.<br />
  Hecho para quien cuida lo que conduce.
</p>
