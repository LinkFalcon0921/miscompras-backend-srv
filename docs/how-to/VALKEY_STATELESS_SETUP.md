# How-To: Configuración Stateless con Valkey (`0.4.0`)

Esta guía práctica permite configurar el estado distribuido de `miscompras-backend-srv` (**caché**, **idempotencia atómica**, **rate limiting por `userId`** y **Pub/Sub para SSE**) usando **Valkey** en desarrollo local, Docker y Dokploy, o el modo **`InMemory`** sin Docker.

> **Fuente de verdad:** Todas las variables y valores por defecto provienen directamente de [`RedisConfig`](../../contracts/src/main/kotlin/com/miscompras/backend/contracts/config/ConfigContracts.kt) y [`DefaultEnvConfigLoader.kt`](../../src/main/kotlin/com/miscompras/backend/config/DefaultEnvConfigLoader.kt).

---

## 1. Variables de Entorno Exactas (`RedisConfig`)

| Variable de entorno (`ENV`) | Propiedad (`.properties`) | Obligatoria | Default | Ejemplo | Descripción |
| :--- | :--- | :---: | :---: | :--- | :--- |
| `REDIS_ENABLED` | `redis.enabled` | No | `false` | `true` | Activa los adaptadores Valkey/Lettuce. Si no se define, usa fallback legado `CACHE_ENGINE=redis`. |
| `REDIS_URI` | `redis.uri` | **Sí** si `REDIS_ENABLED=true` | `""` | `redis://:secret@valkey:6379/0` | URI RESP (`redis://` o `rediss://`). Fallback legado: `REDIS_URL` / `cache.redis.url`. |
| `REDIS_CONNECT_TIMEOUT_MS` | `redis.connectTimeoutMs` | No | `2000` | `2000` | Timeout de conexión TCP de Lettuce en milisegundos (`> 0`). |
| `REDIS_COMMAND_TIMEOUT_MS` | `redis.commandTimeoutMs` | No | `1000` | `1000` | Timeout por comando RESP en milisegundos (`> 0`). |
| `REDIS_KEY_PREFIX` | `redis.keyPrefix` | No | `mc` | `mc` | Prefijo raíz de llaves (`mc:{APP_ENV}:...`). No puede estar vacío ni contener `:`. |
| `REDIS_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS` | `redis.idempotencyInProgressTtlSeconds` | No | `60` | `60` | TTL en segundos del lock atómico `IN_PROGRESS` (`SET NX EX`). |
| `REDIS_IDEMPOTENCY_COMPLETED_TTL_SECONDS` | `redis.idempotencyCompletedTtlSeconds` | No | `86400` | `86400` | TTL en segundos para replay de respuestas `COMPLETED` (24 h). |
| `REDIS_DEFAULT_CACHE_TTL_SECONDS` | `redis.defaultCacheTtlSeconds` | No | `300` | `300` | TTL base en segundos para entradas de caché (`> 0`). |
| `CACHE_IN_MEMORY_MAX_ENTRIES` | `cache.inMemory.maxEntries` | No | `10000` | `10000` | Límite máximo de entradas en `InMemoryCacheStore` cuando `REDIS_ENABLED=false`. |

---

## 2. Escenario A — Desarrollo Local sin Docker (`InMemory`)

Ideal para tests unitarios rápidos (`./gradlew test`) y desarrollo offline sin contenedores.

```dotenv
APP_ENV=local
REDIS_ENABLED=false
CACHE_IN_MEMORY_MAX_ENTRIES=10000
```

Con `REDIS_ENABLED=false`, [`RedisModule.kt`](../../src/main/kotlin/com/miscompras/backend/di/RedisModule.kt) enlaza automáticamente los adaptadores *thread-safe* deterministas con `ClockProvider`:
- `CacheStore` → `InMemoryCacheStore`
- `IdempotencyStore` → `InMemoryIdempotencyStore`
- `RoomEventBroadcaster` → `InMemoryRoomEventBroadcaster` (`MutableSharedFlow`)
- `DistributedRateLimitStore` → `InMemoryRateLimitStore`

En este modo `/health/ready` reporta `200 OK` sin requerir Valkey.

---

## 3. Escenario B — Desarrollo Local con Valkey en Docker

Levanta una instancia local aislada con [`deploy/docker-compose.valkey.local.yml`](../../deploy/docker-compose.valkey.local.yml) (`valkey/valkey:8-alpine`):

```bash
docker compose -f deploy/docker-compose.valkey.local.yml up -d
```

Archivo `.env` local para conectar `miscompras-backend-srv`:

```dotenv
APP_ENV=local
REDIS_ENABLED=true
REDIS_URI=redis://:local-valkey-dev@localhost:6379/0
REDIS_CONNECT_TIMEOUT_MS=2000
REDIS_COMMAND_TIMEOUT_MS=1000
REDIS_KEY_PREFIX=mc
REDIS_IDEMPOTENCY_IN_PROGRESS_TTL_SECONDS=60
REDIS_IDEMPOTENCY_COMPLETED_TTL_SECONDS=86400
REDIS_DEFAULT_CACHE_TTL_SECONDS=300
```

El contenedor local aplica `--requirepass`, `--save "" --appendonly no` (sin persistencia en disco) y `--maxmemory 128mb --maxmemory-policy volatile-lru`.

---

## 4. Escenario C — Despliegue en Dokploy (`staging` / `production`)

### 4.1 Creación del servicio Valkey en Dokploy
1. Dentro del mismo proyecto/red privada de Dokploy donde corre `miscompras-backend-srv`, crea un servicio de base de datos/contenedor con imagen `valkey/valkey:8-alpine` (ej. nombre interno `miscompras-valkey`).
2. Configura argumentos de arranque recomendados (`staging`: `256mb`, `production`: `>= 256mb–512mb` según carga):
   ```text
   valkey-server --requirepass <STRONG_PASSWORD> --save "" --appendonly no --maxmemory 256mb --maxmemory-policy volatile-lru
   ```
3. **Regla de seguridad obligatoria:** **NO expongas el puerto `6379` al público** ni asignes ningún dominio/Traefik route al servicio Valkey. Solo debe ser accesible por red privada interna de Docker/Dokploy.

### 4.2 Formato exacto de `REDIS_URI` y aislamiento de ambientes
En las variables de entorno de `miscompras-backend-srv` en Dokploy:

```dotenv
REDIS_ENABLED=true
REDIS_URI=redis://:<PASSWORD>@<service-name>:6379/0
REDIS_KEY_PREFIX=mc
```

- Ejemplo real: `redis://:MiClaveSegura@miscompras-valkey:6379/0`.
- Todas las llaves se aislan automáticamente por `REDIS_KEY_PREFIX` + `APP_ENV`:
  - Caché: `mc:{env}:cache:{namespace}:{id}`
  - Idempotencia: `mc:{env}:idem:{userId}:{idempotencyKey}`
  - Rate Limit: `mc:{env}:rl:{bucket}:{subject}`
  - Pub/Sub SSE: `mc:{env}:room:{roomId}:events`

### 4.3 Nota operativa sobre `--maxmemory-policy volatile-lru`
Mantener `--maxmemory-policy volatile-lru` evita errores `OOM` en escrituras de caché. Sin embargo, dado que Valkey almacena en la misma instancia caché prescindible junto con locks de **idempotencia** (`IN_PROGRESS` / `COMPLETED`) y contadores de **rate limiting** (todos con TTL), bajo saturación de memoria `volatile-lru` puede evictar llaves de idempotencia o rate limit antes de expirar.

**Mitigaciones obligatorias:**
1. Dimensionar `maxmemory` con holgura (`>= 256mb–512mb` en `staging`/`production`) y configurar una alerta de uso de memoria al **75%**.
2. **Ruta de escalado futuro:** si el tráfico crece, separar en 2 instancias de Valkey (una con `noeviction` dedicada a idempotencia/rate-limit y otra con `allkeys-lru` o `volatile-lru` para caché prescindible).

---

## 5. Verificación Rápida (Checklist Post-Instalación)

1. **Probes de salud:**
   - `GET /health/live` → `200 OK` (`{"status":"UP"}`).
   - `GET /health/ready` → `200 OK` con Valkey sano (`cache: "UP"`), o `503 Service Unavailable` si Valkey está caído (sin tumbar `/health/live`).
2. **Inspección Zero-Knowledge en Valkey:**
   ```bash
   docker exec -it <valkey-container> valkey-cli -a <PASSWORD> --scan --pattern "mc:*"
   ```
   Verifica que solo existan llaves `mc:{env}:...` y que ningún valor contenga texto plano sensible de usuario ni tokens JWT.
3. **Idempotencia y Rate Limit:**
   - Reintento con mismo `Idempotency-Key` + mismo body → replay de la respuesta original sin re-ejecutar.
   - Mismo `Idempotency-Key` + body distinto → `409 Conflict` con `error_code: "IDEMPOTENCY_CONFLICT"`.
   - Petición concurrente mientras el lock está activo → `409 Conflict` con `error_code: "IDEMPOTENCY_IN_PROGRESS"` y header `Retry-After`.
   - Exceso de cuota en ruta protegida → `429 Too Many Requests` (`RATE_LIMIT_EXCEEDED`) + header `Retry-After`.

---

## 6. Troubleshooting Breve

| Síntoma | Causa probable | Solución |
| :--- | :--- | :--- |
| Arranque abortado: `Missing required configuration property 'redis.uri' ... when REDIS_ENABLED=true` | `REDIS_ENABLED=true` sin `REDIS_URI` (o sin esquema `redis://` / `rediss://`) | Definir `REDIS_URI=redis://:<PASSWORD>@<host>:6379/0` o desactivar con `REDIS_ENABLED=false`. |
| `503` en `/health/ready` o `Valkey readiness ping failed` | Servicio Valkey inalcanzable, red privada distinta en Dokploy o `REDIS_CONNECT_TIMEOUT_MS` muy bajo | Confirmar que ambos servicios comparten red en Dokploy, validar el `<service-name>` y revisar logs de Valkey. |
| `WRONGPASS` / fallo de autenticación | Contraseña en `REDIS_URI` no coincide con `--requirepass` | Codificar caracteres especiales de la contraseña en URL (`%40`, `%2F`, etc.) y verificar `--requirepass`. |
| Timeouts intermitentes (`RedisCommandTimeoutException`) | `REDIS_COMMAND_TIMEOUT_MS` (`1000` ms) excedido por saturación | Revisar consumo de memoria (`INFO memory`) y latencia de red interna; ajustar `REDIS_COMMAND_TIMEOUT_MS` si aplica. |
