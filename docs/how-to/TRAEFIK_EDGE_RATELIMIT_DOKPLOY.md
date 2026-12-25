# How-To: Rate Limit en Borde con Traefik en Dokploy (Capa 1)

Esta guía documenta la configuración de la **Capa 1 (Borde por IP)** en Traefik sobre Dokploy, complementaria a la **Capa 2 (Aplicación en Ktor + Valkey por `userId`)** definida en [ADR-003](../adr/ADR-003-rauthy-oidc-jwks-and-traefik-edge.md).

---

## 1. Reglas de Seguridad Obligatorias en Dokploy

1. **NUNCA editar `dynamic/dokploy.yml`** para añadir middlewares o rutas de `miscompras-backend-srv`. Cualquier actualización de Dokploy puede sobrescribirlo o romper el enrutamiento de la plataforma.
2. **Usar únicamente un archivo aislado:** crear `dynamic/miscompras-middlewares.yml` dentro del Traefik File System de Dokploy.
3. **Mantener el dashboard de Traefik cerrado al público:** no habilitar ni exponer `api.dashboard` en dominios públicos en ningún entorno (`staging` / `production`).

---

## 2. Archivo Aislado `dynamic/miscompras-middlewares.yml`

En el panel de Dokploy (**Settings → Traefik File System** o directorio `/etc/dokploy/traefik/dynamic/`), crea el archivo `miscompras-middlewares.yml` con el siguiente contenido listo para copiar:

```yaml
http:
  middlewares:
    miscompras-edge-ratelimit:
      rateLimit:
        average: 60
        burst: 120
        period: 1m
        sourceCriterion:
          ipStrategy:
            depth: 1
```

### Notas de configuración
- `average: 60` + `period: 1m` + `burst: 120`: permite ráfagas breves legítimas (ej. carga inicial o reconexión móvil) mientras absorbe inundaciones volumétricas por IP antes de tocar la JVM.
- `ipStrategy.depth: 1`: toma la IP cliente real cuando hay un proxy/CDN delante (ajusta `depth` a `0` si Traefik recibe el tráfico TCP directamente sin Cloudflare/proxy previo).

---

## 3. Vinculación en Dokploy (Primero en `staging`)

1. Crea y guarda `dynamic/miscompras-middlewares.yml` en Traefik.
2. En el servicio `miscompras-backend-srv` de **`staging`**, abre la pestaña **Domains / Advanced (Docker Labels)** y añade el middleware al router HTTP/HTTPS de la app:
   ```text
   traefik.http.routers.<router-name>.middlewares=miscompras-edge-ratelimit@file
   ```
   *(Asegúrate de usar el `<router-name>` asignado por Dokploy al dominio de `miscompras-backend-srv` y el sufijo `@file`).*
3. Redespliega o recarga las labels del servicio en `staging` y verifica enviando ráfagas > `120` peticiones desde una misma IP: Traefik responderá `429 Too Many Requests` directamente desde el borde sin consumir hilos de Ktor ni operaciones en Valkey.
4. Una vez validado en `staging`, replica exactamente el mismo archivo y label en `production`.

---

## 4. Convivencia con Capa 2 (Ktor + Valkey)

| Capa | Responsable | Criterio de llave | Objetivo |
| :--- | :--- | :--- | :--- |
| **Capa 1 (Borde)** | Traefik (`miscompras-edge-ratelimit@file`) | IP origen | Absorber ataques volumétricos y DDoS antes de entrar a la JVM. |
| **Capa 2 (Aplicación)** | Ktor + `DistributedRateLimitStore` (Valkey) | `userId` autenticado (`API_AUTHENTICATED`) o IP en rutas públicas/sensibles (`PUBLIC_BOOTSTRAP`, `AUTH_STRICT`) | Evitar abuso por cuenta autenticada y proteger endpoints críticos devolviendo `429` con envelope `AppError` + `Retry-After`. |
