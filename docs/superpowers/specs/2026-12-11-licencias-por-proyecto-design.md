# Licencias por proyecto — diseño

Fecha: 2026-12-11 · Estado: aprobado (2026-12-11)

## Intención

NEXUS renta la app de vuelo por contrato. Cada contrato es **un proyecto** con **X máquinas** (aerogeneradores) y uno o varios drones del cliente. El paquete contratado (ver `Cotización NEXUS · Inspección de aerogeneradores.pdf`) decide qué método de inspección se habilita. Cuando se agotan las máquinas, el proyecto queda bloqueado en todos los controles del cliente, **aun sin internet**, aunque borre datos, desinstale/reinstale o cambie de dron con el mismo control.

## Objetivos

- Licencia ligada a un proyecto, configurada por un admin de NEXUS desde el portal: paquete, máquinas contratadas, número de controles (≈ "x cantidad de drones").
- Paquetes (de la cotización):
  - **A · Three stop** → solo Three-stop (pala por pala, `FlightActivity`).
  - **A · One stop** → solo One Stop (`OneStopFlightActivity`).
  - **B · Integral** → los dos métodos.
- Cada instalación de la app queda ligada a **un control remoto** (número de serie del RC).
- Una turbina cuenta **una sola vez** por proyecto, sin importar método, reintentos o dron.
- **Máquina usada** = inspección completada al 100 % **y** confirmada en el servidor:
  - Paquete A: la app envía el registro de cierre (no hay fotos en el portal).
  - Paquete B: el importador sube las fotos (`ingest_manifest`).
- Funcionar sin señal en campo; el bloqueo no se puede evadir borrando datos o reinstalando.

## No-objetivos

- Facturación, precios por volumen o cobro dentro de la app.
- Protección total contra un APK modificado (se dificulta, no se impide; ver Riesgos).
- Restringir qué modelo de dron se usa: el saldo es del proyecto, no del dron.
- Vencimiento por fecha sin conexión (el reloj del teléfono no es confiable).

## Anti-objetivos (fracaso aunque "funcione")

- Que un piloto quede varado en campo a mitad de una turbina ya empezada.
- Que reinstalar, borrar datos o cambiar de dron regale máquinas.
- Que una turbina se cobre dos veces por un reintento (RTH, batería, vuelo abortado) o por usar los dos métodos.

## Enfoques considerados

1. **Paquete de permisos por control — ELEGIDO.** Con internet, la app pide un lote de permisos; el servidor los descuenta del saldo **al entregarlos**. Sin red, la app gasta del lote. Borrar datos pierde el lote local, pero el servidor ya lo había descontado. Al reconectar, la app reporta lo usado y devuelve lo que sobra.
   *Costo:* requiere internet para activar y recargar; los permisos no reportados de una instalación perdida se dan por usados (el admin puede liberarlos).
2. **Solo con internet** (autorizar cada turbina en línea). Más simple y seguro, pero inutilizable en parques sin señal. Descartado.
3. **Contador local escondido.** Una reinstalación lo borra. Descartado.

## Conceptos

- **Permiso:** derecho a inspeccionar una turbina. Al despegar la primera misión sobre una turbina, un permiso libre se **ata a esa turbina** (reservado). Reintentos sobre la misma turbina no gastan otro. Una turbina reservada puede terminarse después (otro día, otra batería, otro dron con el mismo control).
- **Lote (lease):** paquete de N permisos emitido a un control + instalación concretos, firmado por el servidor.
- **Estados de una máquina:** `reserved` (despegó, ocupa un permiso) → `completed` (100 %) → `confirmed` (cierre recibido: app en A, importador en B). Solo `confirmed` cuenta como máquina usada para el cliente; `reserved` y `completed` ya ocupan saldo para que nadie se pase del contrato (evita el truco de dejar el vuelo al 95 %).

## Saldo

```
disponible = máquinas_contratadas
           − máquinas con uso registrado (reserved | completed | confirmed)
           − permisos sin asignar en lotes abiertos
           − permisos perdidos (lotes de instalaciones abandonadas)
```

Cuando `disponible = 0` y no quedan permisos libres en ningún lote, no se puede **empezar** una turbina nueva en ningún control; las reservadas sí se pueden terminar. Cuando todas las máquinas están `confirmed`, la licencia pasa a `finished` y el proyecto se bloquea por completo.

## Quién vuela (decidido por el usuario)

- **Rol nuevo `client_pilot`** (piloto del cliente): pertenece a la organización del cliente, vuela solo los proyectos que tiene asignados y **no** ve nada de personal NEXUS en el portal. Hecho en el plan 1 (rama NEXUS `licencias-piloto-cliente`): valor `client_pilot` en `org_member_role`, función `private.is_client_pilot_assigned(p)` (sin tocar `private.is_assigned`, que sigue siendo solo de técnicos/servicio) y políticas RLS ajustadas. Pendiente del usuario: revisar en la base viva las políticas de `pilots` y `wtgmFile`.
- **Proyecto sin licencia:** los técnicos internos de NEXUS (`technician`/`service`) vuelan sin licencia; un `client_pilot` queda bloqueado en cualquier proyecto sin licencia `active`. Las puertas de licencia en la app solo aplican a `client_pilot`.

## Servidor (repo NEXUS, Supabase)

Migración nueva en `NEXUS/supabase/migrations/`:

- `license_package` enum: `a_three_stop`, `a_one_stop`, `b_integral`.
- `licenses`: `project_id` (único), `package`, `machines_total`, `max_controllers`, `lease_size` (default 5), `status` (`active`, `suspended`, `finished`), auditoría.
- `license_controllers`: `license_id`, `rc_serial`, `label`, `install_id` activo, `activated_at`, `revoked_at`; único `(license_id, rc_serial)`.
- `license_leases`: `license_id`, `rc_serial`, `install_id`, `permits`, `status` (`open`, `closed`, `forfeited`), `issued_at`, `closed_at`, `returned`.
- `license_usages`: `license_id`, `asset_id`, `method`, `state`, `lease_id`, `rc_serial`, `aircraft_serial`, `client_event_id` (idempotencia), `reserved_at`, `completed_at`, `confirmed_at`; **único `(license_id, asset_id)`** → una turbina cuenta una vez.

Reglas:

- **Regla única "puede volar este proyecto":** `private.can_fly_project(p uuid) returns boolean` = `private.is_assigned(p) or private.is_client_pilot_assigned(p)`. `is_assigned` solo cuenta técnicos/servicio; `is_client_pilot_assigned` (plan 1) cuenta al piloto del cliente asignado y miembro activo de la organización del proyecto. Todas las políticas y funciones de licencias usan `can_fly_project`, nunca `is_assigned` sola.
- RLS: el admin lee/escribe todo; quien `can_fly_project` solo lee la licencia de sus proyectos. Toda escritura del piloto pasa por las funciones de abajo (security definer), nunca por la tabla.
- **Activar / pedir lote:** el piloto autenticado manda `project_id`, `rc_serial`, `install_id`. El servidor:
  1. Rechaza si la licencia no está `active`, el usuario no cumple `can_fly_project` o el `asset` no pertenece al proyecto.
  2. Registra el control si es nuevo y hay cupo (`max_controllers`); si no hay cupo, rechaza.
  3. Si el control ya tenía otra `install_id` con un lote abierto → ese lote pasa a `forfeited` (sus permisos sin reportar quedan como perdidos).
  4. Emite un lote de `min(lease_size, disponible)` permisos.
- **Reportar:** la app envía su bitácora (eventos reserved/completed con `client_event_id`); el servidor la aplica de forma idempotente, cierra el lote y devuelve los permisos no usados.
- **Confirmar:** paquete A → el reporte `completed` de la app confirma; paquete B → `ingest_manifest` marca `confirmed` la máquina del proyecto/turbina al subir las fotos (si no existía el uso, lo crea).
- Si llega un uso de un lote `forfeited` (p. ej. el importador sube fotos de una turbina volada con una instalación perdida), consume uno de sus permisos perdidos en lugar de sumar otro.
- **Firma del lote:** Supabase Edge Function `license-lease` (primera del repo) con llave privada Ed25519 en sus secretos. El lote firmado contiene: `lease_id`, `license_id`, `project_id`, `package`, `rc_serial`, `install_id`, `permits`, turbinas ya reservadas/completadas del proyecto, `issued_at`. La lógica de saldo vive en una función SQL que la Edge Function llama dentro de una transacción.

## App de vuelo (Nexus App)

- **Primera tarea del plan 3 — consulta exclusiva para la app (decidido por el usuario, 2026-12-11):** el `client_pilot` deja de leer directamente `projects`, `inspections`, `sites`, `assets` y `wind_turbine_specs`. RLS filtra por fila, no por columna, así que hoy un piloto lee también `projects.notes`, `projects.contacts`, `inspections.notes`, `pilot_name` y `assistant_name`, que pueden nombrar a personal NEXUS. Se crea una función security definer (p. ej. `public.app_flight_projects()`) que devuelve solo lo que la app usa: proyecto (id, nombre), parque y organización (nombres), turbinas (id, nombre, largo de pala) y estado de inspección por turbina (estado, fecha). La rama de piloto sale de `can_read_project`/`can_read_org`, `MainActivity` cambia sus consultas a esa función, y los técnicos internos siguen igual. Pruebas pgTAP: el piloto obtiene sus proyectos por la función y 0 filas al leer las tablas directamente.

- **Identidad de la instalación:** `install_id` UUID aleatorio generado la primera vez; desinstalar o borrar datos produce uno nuevo (eso es intencional: activa la regla de lote perdido).
- **Número de serie del control:** `RemoteControllerKey.KeySerialNumber` (confirmado en MSDK 5.20.1). El serial del dron, `FlightControllerKey.KeySerialNumber`, se guarda en cada uso solo para auditoría.
- **Almacén local** (`license/` paquete nuevo): lote firmado + bitácora de eventos, cifrados con una llave del Android Keystore. La app verifica la firma con la llave pública embebida; un lote alterado o de otro control/instalación se ignora.
- **Al iniciar sesión o elegir proyecto (con red):** reporta la bitácora pendiente y pide/recarga lote. Recarga automática cuando quedan pocos permisos libres.
- **Puertas en `MainActivity`:**
  - Botones de método: solo el método que permite el paquete.
  - Estado visible por proyecto: máquinas usadas / contratadas, permisos libres en este control, "sin conexión: N turbinas disponibles".
  - Elegir una turbina nueva exige un permiso libre; una turbina ya reservada/completada se puede volar siempre.
- **Puertas en vuelo:**
  - Antes de despegar: el RC conectado debe ser el del lote; si no, no despega.
  - Al iniciar la primera misión sobre la turbina (`OneStopFlightActivity` / `FlightActivity`) se escribe el evento `reserved` (ata el permiso a la turbina).
  - Al terminar al 100 % (los puntos donde hoy se muestra "finalizada con éxito", `MainActivity` caso 1 y caso 2) se escribe `completed`.
- Las pantallas de vuelo no se reestilizan; solo se agregan las puertas (regla vigente del proyecto).

## Portal (NEXUS web, `src/app/admin`)

Pestaña **Licencia** en el proyecto:

- Crear/editar: paquete, máquinas contratadas, número de controles, tamaño de lote, suspender.
- Controles registrados (serial, etiqueta, última actividad); quitar o reemplazar uno.
- Máquinas: turbina, estado (reservada/completada/confirmada), método, control, dron, fechas.
- Lotes: abiertos y perdidos, con botón **Liberar permisos perdidos** (devuelve saldo tras verificar con el cliente).

## Riesgos y límites conocidos

- **APK modificado:** quien parchee la app puede saltarse las puertas sin conexión. Mitigaciones: R8/ofuscación, verificación de firma del lote, y la auditoría del servidor al reconectar (usos de turbinas sin permiso, controles desconocidos). No hay garantía total.
- **Pérdida legítima de un teléfono** con lote abierto: los permisos se dan por usados hasta que el admin los libere.
- **Primera activación** de cada instalación necesita internet (hotspot basta).

## Decisiones tomadas por el diseñador (revisables)

- Tamaño de lote por defecto: 5 permisos, ajustable por licencia.
- Los controles se registran solos en la primera activación hasta `max_controllers`; el admin puede quitarlos.
- El permiso se ata a la turbina al **iniciar la primera misión**, no al despegar sin misión.
- Firma con Edge Function + Ed25519.
- Este documento no se hace commit hasta que lo pidas.
- **Confirmación en B:** una turbina queda `confirmed` cuando el importador sube capturas de esa turbina para el proyecto (no las corridas de IA). Si la subida llega sin saldo, se acepta y se marca como **excedente** para el admin: nunca se pierden fotos del cliente. En paquete A, subir fotos no crea ni confirma usos.
- **Turbinas reservadas sin terminar:** el admin puede liberar la reserva desde el portal. La licencia pasa a `finished` cuando las confirmadas = máquinas contratadas, o cuando el admin la cierra.
- **Cualquier control del proyecto** puede terminar una turbina reservada por otro (el lote lleva las reservadas del proyecto). Si dos controles sin red empiezan la misma turbina nueva, al reconciliar se devuelve el permiso duplicado.
- **Serial del control:** se lee al conectar el RC (sirve igual en control con pantalla o teléfono con RC-N); activar o recargar lote exige el control conectado.
- **APKs viejos:** se agrega versión mínima obligatoria (vía `UpdateManager`) para que las versiones sin licencias no puedan seguir usándose al tener red.

## Abierto para el constructor

- Nombres exactos de columnas/funciones, forma del JSON del lote, umbral de recarga.
- Pruebas: saldo con varios controles, reinstalación con lote abierto, reintentos idempotentes, confirmación por importador.
