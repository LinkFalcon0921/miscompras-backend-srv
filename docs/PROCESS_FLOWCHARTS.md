# Diagramas de Flujo de Procesos (`miscompras-backend-srv` v0.8.0)

Este documento describe de forma visual y funcional cómo operan los procesos internos del backend hasta la versión **0.8.0**, incluyendo ramificaciones, validaciones, manejo de errores y códigos HTTP devueltos (`StandardErrorResponse` en `snake_case`), sin necesidad de inspeccionar clases o implementaciones.

---

## Convención Transversal de Respuestas de Error

Todos los errores rechazados por validación, autenticación, permisos, concurrencia o infraestructura pasan por `StatusPages` y devuelven `StandardErrorResponse`:

- `400 Bad Request` (`INVALID_PAYLOAD`): JSON malformado, parámetro faltante/inválido o sobre E2EE inválido.
- `401 Unauthorized` (`UNAUTHORIZED`): JWT ausente/expirado/inválido o `refresh_token` inválido/expirado/revocado.
- `403 Forbidden` (`FORBIDDEN`): El usuario autenticado no tiene permisos o membresía activa.
- `404 Not Found` (`NOT_FOUND`): Recurso inexistente o soft-deleted (en snapshot también protege contra enumeración anti-IDOR).
- `409 Conflict` (`IDEMPOTENCY_CONFLICT` / `VERSION_CONFLICT` / `CONFLICT`): Choque de `expectedVersion`, `Idempotency-Key` reutilizada con otro payload o estado incompatible.
- `413 Payload Too Large` (`PAYLOAD_BYTE_LIMIT_EXCEEDED`): El cuerpo supera el límite configurado.
- `422 Unprocessable Entity` (`VALIDATION_ERROR`): Falta `Idempotency-Key` o falla una regla de validación de entrada.
- `429 Too Many Requests` (`RATE_LIMIT_EXCEEDED`): Se superó la cuota del perfil (`Retry-After` incluido).
- `503 Service Unavailable` (`SERVICE_UNAVAILABLE`): Feature flag desactivado o dependencia caída.

---

## Categoría 1: Autenticación Anónima y Sesiones (`0.8.0`)

### 1.1 Crear o Reanudar Sesión Anónima (`POST /v1/auth/anonymous`)

Ruta pública sin JWT previo, protegida por `RateLimitProfile.AUTH_ANONYMOUS` (por IP) y gobernada por el feature flag `auth_anonymous_enabled`.

```mermaid
flowchart TD
    A["POST /v1/auth/anonymous"] --> B{"Rate Limit AUTH_ANONYMOUS"}
    B -- "Excedido" --> B1["429 RATE_LIMIT_EXCEEDED"]
    B -- "OK" --> C{"Flag auth_anonymous_enabled?"}
    C -- "false" --> C1["503 SERVICE_UNAVAILABLE"]
    C -- "true" --> D{"JWT_MODE == hmac (TokenIssuer activo)?"}
    D -- "No (jwks)" --> D1["503 SERVICE_UNAVAILABLE"]
    D -- "Sí" --> E{"device_installation_id válido (1..256 chars)?"}
    E -- "No / en blanco" --> E1["400 INVALID_PAYLOAD"]
    E -- "Sí" --> F["Calcular device_hash = SHA-256(pepper + device_id)"]
    F --> G{"¿Existe sesión activa en BD (revoked_at IS NULL y now < expires_at)?"}
    G -- "Sí (Reanudar)" --> H["Rotar refresh_token_hash manteniendo user_id y expires_at"]
    G -- "No (Nueva / Expirada / Revocada)" --> I["Eliminar registro previo de ese device_hash"]
    I --> J["Crear sesión en BD con nuevo user_id y expires_at = now + ANON_ACCOUNT_TTL_HOURS (máx 72h)"]
    H --> K["Emitir access_token JWT + refresh_token opaco"]
    J --> K
    K --> L["200 OK AuthSessionResponse (account_state = anonymous)"]
```

### 1.2 Renovar Sesión (`POST /v1/auth/refresh`) y Cerrar Sesión (`POST /v1/auth/logout`)

```mermaid
flowchart TD
    subgraph Refresh ["POST /v1/auth/refresh (Pública, AUTH_STRICT)"]
        R1["Recibe refresh_token"] --> R2{"Flag auth_anonymous_enabled y TokenIssuer?"}
        R2 -- "No" --> R2E["503 SERVICE_UNAVAILABLE"]
        R2 -- "Sí" --> R3{"refresh_token no vacío?"}
        R3 -- "Vacío" --> R3E["401 UNAUTHORIZED"]
        R3 -- "OK" --> R4["Buscar por SHA-256(refresh_token) en BD"]
        R4 --> R5{"¿Existe y revoked_at IS NULL y now < expires_at?"}
        R5 -- "No (inexistente, revocado o expirado)" --> R5E["401 UNAUTHORIZED"]
        R5 -- "Sí" --> R6["Rotación atómica de refresh_token_hash en BD (conservar expires_at)"]
        R6 -- "Conflicto concurrente (0 filas)" --> R5E
        R6 -- "OK" --> R7["Emitir nuevo access_token + nuevo refresh_token"]
        R7 --> R8["200 OK AuthSessionResponse"]
    end

    subgraph Logout ["POST /v1/auth/logout (Autenticada JWT, AUTH_STRICT)"]
        L1["Header Authorization: Bearer JWT"] --> L2{"JWT válido?"}
        L2 -- "No" --> L2E["401 UNAUTHORIZED"]
        L2 -- "Sí" --> L3["UPDATE anonymous_auth_sessions SET revoked_at = now WHERE user_id = sub"]
        L3 --> L4["200 OK { revoked: true/false }"]
    end
```

---

## Categoría 2: Bootstrap y Feature Flags (`GET /v1/bootstrap/config`)

```mermaid
flowchart TD
    A["GET /v1/bootstrap/config"] --> B{"Rate Limit PUBLIC_BOOTSTRAP (IP)"}
    B -- "Excedido" --> B1["429 RATE_LIMIT_EXCEEDED"]
    B -- "OK" --> C{"Resolver platform (query ?platform o header X-Flag-Platform)"}
    C -- "Vacío" --> D["Default: MOBILE"]
    C -- "Inválido" --> C1["403 FLAG_INELIGIBLE"]
    C -- "BACKEND" --> E{"Verificar X-Backend-Bootstrap-Secret"}
    E -- "Falta o inválido" --> E1["401 FLAG_UNAUTHORIZED"]
    E -- "Válido" --> F["Evaluar cadena CoR: Unleash -> CacheStore (L1+Valkey) -> EnvBootstrap"]
    D --> F
    F -- "Error de proveedor" --> F1["503 / 504 FLAG_PROVIDER_UNAVAILABLE"]
    F -- "OK" --> G["200 OK BootstrapConfigDto (quotas, versionInfo, flag_snapshot)"]
```

---

## Categoría 3: Gestión de Salas (`Rooms`) y Snapshot

### 3.1 Crear, Consultar, Actualizar, Eliminar y Restaurar Sala

Todas las mutaciones (`POST`, `PATCH`, `DELETE`) exigen JWT válido e `Idempotency-Key` en el header.

```mermaid
flowchart TD
    A["Request a /v1/rooms/**"] --> B{"JWT válido?"}
    B -- "No" --> B1["401 UNAUTHORIZED"]
    B -- "Sí" --> C{"Operación"}

    C -- "GET /v1/rooms" --> C1["Listar salas activas del usuario -> 200 OK"]
    C -- "GET /v1/rooms/{roomId}" --> C2{"¿Miembro activo y sala existe?"}
    C2 -- "No" --> C2E["403 FORBIDDEN / 404 NOT_FOUND"]
    C2 -- "Sí" --> C2O["200 OK RoomResponse"]

    C -- "POST /v1/rooms" --> M1{"Idempotency-Key y payload <= maxBodyBytes?"}
    M1 -- "Sin key" --> M1E["422 VALIDATION_ERROR"]
    M1 -- "Excede bytes" --> M1B["413 PAYLOAD_BYTE_LIMIT_EXCEEDED"]
    M1 -- "Key repetida otro body" --> M1C["409 IDEMPOTENCY_CONFLICT"]
    M1 -- "OK" --> M2{"Validar EncryptedEnvelope (E2EE)"}
    M2 -- "Inválido" --> M2E["400 INVALID_ENCRYPTED_ENVELOPE"]
    M2 -- "Válido" --> M3["Crear sala + miembro owner en BD + evento timeline -> 201 Created"]

    C -- "PATCH /v1/rooms/{roomId} o POST .../restore" --> U1{"Idempotency-Key + expectedVersion > 0?"}
    U1 -- "Inválido" --> U1E["400 / 422"]
    U1 -- "OK" --> U2{"¿Es owner/admin y expectedVersion coincide?"}
    U2 -- "Sin permiso" --> U2F["403 FORBIDDEN"]
    U2 -- "Versión desactualizada" --> U2C["409 VERSION_CONFLICT"]
    U2 -- "OK" --> U3["Actualizar/Restaurar sala + incrementar version -> 200 OK"]

    C -- "DELETE /v1/rooms/{roomId}?expectedVersion=N" --> D1{"¿Owner y expectedVersion coincide?"}
    D1 -- "No" --> D1E["403 FORBIDDEN / 409 CONFLICT"]
    D1 -- "Sí" --> D2["Soft-delete (deleted_at = now) + cooldown -> 200 OK"]
```

### 3.2 Revisar una Zona / Snapshot Consistente (`GET /v1/rooms/{roomId}/snapshot`)

```mermaid
flowchart TD
    A["GET /v1/rooms/{roomId}/snapshot?includeDeleted=false|true"] --> B{"JWT válido?"}
    B -- "No" --> B1["401 UNAUTHORIZED"]
    B -- "Sí" --> C["Abrir transacción única REPEATABLE_READ"]
    C --> D{"¿Sala existe y no está soft-deleted?"}
    D -- "No" --> D1["404 NOT_FOUND"]
    D -- "Sí" --> E{"¿Actor es miembro activo de la sala?"}
    E -- "No (anti-IDOR)" --> E1["403 FORBIDDEN / 404 NOT_FOUND"]
    E -- "Sí" --> F["Leer en la misma transacción: Room + Members + Cards + Settlements"]
    F --> G["200 OK GetRoomSnapshotResponse (consistente con current_sequence)"]
```

---

## Categoría 4: Invitaciones y Miembros (Agregar, Gestionar o Eliminar Usuario)

```mermaid
flowchart TD
    subgraph CrearRevocar ["Crear / Revocar Invitación"]
        I1["POST /v1/rooms/{roomId}/invites (Idempotency-Key)"] --> I2{"¿Miembro con rol autorizado?"}
        I2 -- "No" --> I2E["403 FORBIDDEN"]
        I2 -- "Sí" --> I3["Generar token opaco + guardar SHA-256(token) + maxUses + expiresAt -> 201 Created"]
        I4["DELETE /v1/rooms/{roomId}/invites/{inviteId}"] --> I5["Marcar revoked_at = now -> 204 No Content"]
    end

    subgraph Canjear ["Agregar Usuario vía Invitación (POST /v1/invites/redeem)"]
        R1["POST /v1/invites/redeem (JWT + Idempotency-Key, AUTH_STRICT)"] --> R2["Buscar invitación por SHA-256(raw_token)"]
        R2 -- "No existe" --> R2E["404 NOT_FOUND"]
        R2 -- "Existe" --> R3{"¿revoked_at IS NULL y now < expires_at y current_uses < max_uses?"}
        R3 -- "No" --> R3E["409 CONFLICT / 400 INVALID_PAYLOAD"]
        R3 -- "Sí" --> R4["Incrementar uso atómico + insertar/reactivar en room_members + evento timeline"]
        R4 --> R5["200 OK RedeemedInviteResponse"]
    end

    subgraph GestionarMiembros ["Gestionar o Eliminar Usuario (/v1/rooms/{roomId}/members/**)"]
        M1["GET .../members"] --> M1O["Listar miembros activos -> 200 OK"]
        M2["PATCH .../members/{userId}/roles o /payment"] --> M2O{"¿Permisos suficientes?"}
        M2O -- "No" --> M2E["403 FORBIDDEN"]
        M2O -- "Sí" --> M2OK["Actualizar rol o estado de pago -> 200 OK"]
        M3["DELETE .../members/{userId}"] --> M3C{"¿Es auto-salida o expulsión por owner/admin?"}
        M3C -- "No" --> M2E
        M3C -- "Sí" --> M3OK["Soft-delete miembro en room_members -> 204 No Content"]
    end
```

---

## Categoría 5: Tarjetas, Liquidaciones, Timeline y Tiempo Real (`SSE`)

### 5.1 Mutaciones E2EE (`Cards` y `Settlements`) y Timeline

```mermaid
flowchart TD
    A["POST/PATCH/DELETE /v1/rooms/{roomId}/cards o /settlements"] --> B{"JWT + Idempotency-Key + E2EE válido?"}
    B -- "Falta JWT" --> B1["401 UNAUTHORIZED"]
    B -- "Falta Key / body inválido" --> B2["422 / 400"]
    B -- "OK" --> C{"¿Miembro activo y expectedVersion válido?"}
    C -- "Sin permiso" --> C1["403 FORBIDDEN"]
    C -- "Conflicto de versión" --> C2["409 CONFLICT"]
    C -- "OK" --> D["Persistir en BD + incrementar current_sequence + publicar RoomEvent en Broadcaster"]
    D --> E["201 Created / 200 OK"]

    T1["GET /v1/rooms/{roomId}/timeline?afterSequence=N&limit=M"] --> T2{"¿Miembro activo y query válida?"}
    T2 -- "Query inválida" --> T2E["422 VALIDATION_ERROR"]
    T2 -- "Sin permiso" --> T2F["403 FORBIDDEN"]
    T2 -- "OK" --> T3["200 OK SequencePageResult (items, next_sequence, has_more)"]
```

### 5.2 Streaming en Tiempo Real (`GET /v1/rooms/{roomId}/stream`)

```mermaid
flowchart TD
    A["GET /v1/rooms/{roomId}/stream"] --> B{"JWT válido + Rate Limit API_AUTHENTICATED?"}
    B -- "No" --> B1["401 / 429"]
    B -- "Sí" --> C{"Pre-admisión: Flag sse_realtime_enabled?"}
    C -- "false" --> C1["503 SERVICE_UNAVAILABLE (JSON antes de abrir SSE)"]
    C -- "true" --> D{"¿Miembro activo y sala existente?"}
    D -- "No" --> D1["403 FORBIDDEN / 404 NOT_FOUND"]
    D -- "Sí" --> E["Abrir stream SSE (Cache-Control: no-cache, X-Accel-Buffering: no)"]
    E --> F{"¿Cursor Last-Event-ID / afterSequence atrasado?"}
    F -- "Sí (brecha > replayPageLimit)" --> F1["Emitir evento resync_required"]
    F -- "No" --> F2["Replay incremental desde BD"]
    F2 --> G["Loop en vivo: timeline_event + card_edit_lock + heartbeat (cada 25s)"]
    G --> H{"Cliente desconecta o ApplicationStopping?"}
    H -- "Sí" --> I["Liberar card_edit_lock del usuario y cerrar stream limpio"]
```

---

## Categoría 6: Salud del Servicio y Persistencia Dual (`SQLite` / `PostgreSQL`)

```mermaid
flowchart TD
    subgraph Arranque ["Arranque Fail-Fast y Migración Dual"]
        S1["DefaultEnvConfigLoader.load()"] --> S2{"Variables obligatorias y rangos válidos (incl. ANON_ACCOUNT_TTL_HOURS 1..72)?"}
        S2 -- "Error" --> S2E["Abortar arranque: ConfigValidationException (sin secretos)"]
        S2 -- "OK" --> S3["DatabaseRuntimeFactory.create(DB_ACCESS_MODE)"]
        S3 -- "r2dbc" --> S2E
        S3 -- "jdbc" --> S4{"DatabaseEngine"}
        S4 -- "POSTGRESQL" --> S5["Flyway classpath:db/migration/postgresql (V1..V3)"]
        S4 -- "TURSO_LIBSQL / SQLITE" --> S6["Flyway classpath:db/migration/sqlite (V1..V3)"]
    end

    subgraph Salud ["Endpoints de Salud"]
        H1["GET /health/live"] --> H1O["200 OK { status: UP }"]
        H2["GET /health/ready"] --> H3{"DB healthy y (Valkey disabled o healthy)?"}
        H3 -- "Sí" --> H3O["200 OK { status: UP }"]
        H3 -- "No" --> H3E["503 ServiceUnavailable { status: DOWN }"]
    end
```
